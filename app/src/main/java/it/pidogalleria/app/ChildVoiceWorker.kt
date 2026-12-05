package it.pidogalleria.app

import android.content.Context
import android.net.Uri
import androidx.work.BackoffPolicy
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

/** Audio già ascoltati e audio con voci di bambini. Nella memoria privata dell'app. */
internal object ChildVoiceStore {
    private const val FILE_NAME = "child-voices.json"
    private val mutex = Mutex()

    /** Punteggio 0–1 della presenza di voci di bambini; [found] se è chiara. */
    data class Result(val signature: String, val score: Float, val found: Boolean)

    fun signatureOf(file: MediaFile) = "${file.sizeBytes}|${file.dateAdded}"

    fun load(context: Context): HashMap<String, Result> {
        val file = File(context.filesDir, FILE_NAME)
        val map = HashMap<String, Result>()
        if (!file.isFile) return map
        runCatching {
            val json = JSONObject(file.readText())
            json.keys().forEach { key ->
                val item = json.getJSONObject(key)
                map[key] = Result(item.optString("s"), item.optDouble("p", 0.0).toFloat(), item.optBoolean("f"))
            }
        }
        return map
    }

    /** Dopo una rinomina il risultato segue il file. */
    suspend fun rename(context: Context, oldUri: String, newUri: String) {
        update(context) { map -> map.remove(oldUri)?.let { map[newUri] = it } }
    }

    suspend fun update(context: Context, change: (HashMap<String, Result>) -> Unit) {
        mutex.withLock {
            val map = load(context)
            change(map)
            val json = JSONObject()
            map.forEach { (key, value) -> json.put(key, JSONObject().put("s", value.signature).put("p", value.score.toDouble()).put("f", value.found)) }
            val temp = File(context.filesDir, "$FILE_NAME.tmp")
            temp.writeText(json.toString())
            val target = File(context.filesDir, FILE_NAME)
            if (!temp.renameTo(target)) {
                target.delete()
                temp.renameTo(target)
            }
        }
        context.getSharedPreferences("scan", Context.MODE_PRIVATE).edit().putLong("child_stamp", System.currentTimeMillis()).apply()
    }
}

/**
 * Ascolta gli audio sul telefono con YAMNet (riconoscimento dei suoni di Google, senza internet)
 * e segna quelli con voci di bambini: parlato di bambini, balbettio, pianto o risate di neonato,
 * bambini che cantano, giocano o gridano. Continua anche ad app chiusa e riprende da dove era.
 */
class ChildVoiceWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val context = applicationContext
        val prefs = context.getSharedPreferences("scan", Context.MODE_PRIVATE)
        prefs.edit().putBoolean("child_running", true).putString("child_status", "Preparazione dell’ascolto degli audio…").apply()
        runCatching { setForeground(Notifications.progressInfo(context, "Ricerca di voci di bambini negli audio")) }
        var yamNet: YamNet? = null
        try {
            // Il motore di TensorFlow Lite arriva da Google Play Services: l'app resta leggera.
            val engine = try {
                YamNet.open(context)
            } catch (e: Exception) {
                prefs.edit().putBoolean("child_running", false)
                    .putString("child_status", "In attesa che Google Play Services prepari il riconoscimento dei suoni. Riprovo tra poco.").apply()
                return Result.retry()
            }
            yamNet = engine
            val known = ChildVoiceStore.load(context)
            val audios = AppDatabase.get(context).mediaDao().getAll()
                // Gli audio già in "Audio salvati" non si controllano.
                .filter { it.kind == "audio" && !GalleryHelper.isInAudioAlbum(it) && known[it.uri]?.signature != ChildVoiceStore.signatureOf(it) }
                // Prima gli audio di WhatsApp, poi gli altri; dal più recente.
                .sortedWith(compareBy<MediaFile>({ if (GalleryHelper.isWhatsAppAudio(it)) 0 else 1 }, { -it.dateAdded }))
            val total = audios.size
            var done = 0
            var found = 0
            audios.chunked(CHUNK).forEach { chunk ->
                if (stopRequested()) return stopped(prefs)
                val results = chunk.asSequence().takeWhile { !stopRequested() }.map { file -> file to listen(engine, file) }.toList()
                ChildVoiceStore.update(context) { map ->
                    results.forEach { (file, score) ->
                        map[file.uri] = ChildVoiceStore.Result(ChildVoiceStore.signatureOf(file), score?.first ?: 0f, score?.second == true)
                    }
                }
                done += chunk.size
                found += results.count { it.second?.second == true }
                prefs.edit().putInt("child_done", done).putInt("child_total", total)
                    .putString("child_status", "Ascoltati $done di $total audio · $found con voci di bambini").apply()
                if (done % (CHUNK * 5) == 0) {
                    runCatching { setForeground(Notifications.progressInfo(context, "Voci di bambini: $done di $total audio")) }
                }
            }
            val all = ChildVoiceStore.load(context).values.count { it.found }
            prefs.edit().putBoolean("child_running", false)
                .putString("child_status", "Ascolto completato · $all audio con voci di bambini")
                .putLong("child_stamp", System.currentTimeMillis()).apply()
            if (found > 0) {
                Notifications.show(context, "Audio con voci di bambini", "Trovati $found nuovi audio con voci di bambini ($all in tutto). Tocca per ascoltarli.", id = Notifications.CHILD_ID)
            }
            return Result.success()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            prefs.edit().putBoolean("child_running", false).putString("child_status", "Ascolto interrotto: ${e.message ?: "errore"}").apply()
            return if (runAttemptCount < 3) Result.retry() else Result.failure()
        } finally {
            yamNet?.close()
        }
    }

    override suspend fun getForegroundInfo(): ForegroundInfo =
        Notifications.progressInfo(applicationContext, "Ricerca di voci di bambini negli audio")

    /** "Ferma" premuto (o lavoro annullato): ci si ferma al file in corso. */
    private fun stopRequested(): Boolean =
        isStopped || applicationContext.getSharedPreferences("scan", Context.MODE_PRIVATE).getBoolean("analyses_paused", false)

    private fun stopped(prefs: android.content.SharedPreferences): Result {
        prefs.edit().putBoolean("child_running", false).putString("child_status", "Ascolto fermato").apply()
        return Result.success()
    }

    /**
     * Punteggio (0–1) e se ci sono chiaramente voci di bambini. L'audio è diviso in finestre da
     * circa un secondo; servono almeno due finestre sopra soglia (una sola per audio brevissimi).
     */
    private fun listen(yamNet: YamNet, file: MediaFile): Pair<Float, Boolean>? {
        val path = Uri.parse(file.uri).path ?: return null
        val samples = YamNet.decodeMono16k(path, MAX_SECONDS) ?: return null
        val windows = yamNet.windows(samples, MAX_WINDOWS) { stopRequested() }
        if (stopRequested()) return null
        var hits = 0
        var best = 0f
        windows.forEach { scores ->
            val child = CHILD_CLASSES.maxOf { scores.getOrElse(it) { 0f } }
            if (child > best) best = child
            if (child >= THRESHOLD) hits++
        }
        val clear = hits >= 2 || (windows.size <= 3 && hits >= 1) || best >= STRONG
        return best to clear
    }

    companion object {
        const val NAME = "pido-child-voices"
        private const val CHUNK = 10
        private const val MAX_SECONDS = 180
        private const val MAX_WINDOWS = 190
        private const val THRESHOLD = 0.3f
        private const val STRONG = 0.7f

        /**
         * Classi AudioSet di YAMNet: parlato di bambini (1), balbettio (4), bambini che gridano (10),
         * risata di neonato (14), pianto di neonato (20), bambino che canta (29), bambini che giocano (66).
         */
        private val CHILD_CLASSES = intArrayOf(1, 4, 10, 14, 20, 29, 66)

        /**
         * [userRequested]: avviato con un pulsante (annulla "Ferma"). Gli avvii automatici non
         * partono se l'utente ha premuto "Ferma".
         */
        fun enqueue(context: Context, userRequested: Boolean = false) {
            val prefs = context.getSharedPreferences("scan", Context.MODE_PRIVATE)
            if (userRequested) prefs.edit().putBoolean("analyses_paused", false).apply()
            else if (prefs.getBoolean("analyses_paused", false)) return
            prefs.edit().putBoolean("child_running", true).apply()
            WorkManager.getInstance(context).enqueueUniqueWork(
                NAME, ExistingWorkPolicy.KEEP,
                OneTimeWorkRequestBuilder<ChildVoiceWorker>().setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 1, TimeUnit.MINUTES).build()
            )
        }

        fun cancel(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork(NAME)
        }
    }
}
