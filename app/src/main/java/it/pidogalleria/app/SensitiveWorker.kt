package it.pidogalleria.app

import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.Rect
import android.net.Uri
import androidx.exifinterface.media.ExifInterface
import androidx.work.BackoffPolicy
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.common.MlKitException
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit

/**
 * Immagini sensibili trovate e immagini già analizzate. Resta nella memoria privata dell'app:
 * nessun'altra app può leggerla.
 */
internal object SensitiveStore {
    private const val FILE_NAME = "sensitive.json"
    private val mutex = Mutex()

    data class Finding(
        val uri: String,
        val name: String,
        val originalPath: String,
        val category: SensitiveDetector.Category,
        val reasons: List<String>,
        val credentials: List<SensitiveDetector.Credential>,
        val foundAt: Long
    )

    class Data(
        val analyzed: HashMap<String, String> = HashMap(),
        val findings: MutableList<Finding> = mutableListOf(),
        val dismissed: HashSet<String> = HashSet()
    )

    fun signatureOf(file: MediaFile) = "${file.sizeBytes}|${file.dateAdded}"

    fun load(context: Context): Data {
        val file = File(context.filesDir, FILE_NAME)
        if (!file.isFile) return Data()
        return runCatching {
            val json = JSONObject(file.readText())
            val data = Data()
            json.optJSONObject("analyzed")?.let { analyzed -> analyzed.keys().forEach { data.analyzed[it] = analyzed.getString(it) } }
            json.optJSONArray("dismissed")?.let { array -> for (i in 0 until array.length()) data.dismissed += array.getString(i) }
            json.optJSONArray("findings")?.let { array ->
                for (i in 0 until array.length()) {
                    val item = array.getJSONObject(i)
                    val credentials = item.optJSONArray("credentials") ?: JSONArray()
                    val reasons = item.optJSONArray("reasons") ?: JSONArray()
                    data.findings += Finding(
                        uri = item.getString("uri"),
                        name = item.optString("name"),
                        originalPath = item.optString("originalPath"),
                        category = runCatching { SensitiveDetector.Category.valueOf(item.getString("category")) }.getOrDefault(SensitiveDetector.Category.ACCOUNT),
                        reasons = List(reasons.length()) { reasons.getString(it) },
                        credentials = List(credentials.length()) {
                            val c = credentials.getJSONObject(it)
                            SensitiveDetector.Credential(c.optString("service"), c.optString("user"), c.optString("password"))
                        },
                        foundAt = item.optLong("foundAt")
                    )
                }
            }
            data
        }.getOrDefault(Data())
    }

    private fun save(context: Context, data: Data) {
        val json = JSONObject()
        json.put("analyzed", JSONObject().apply { data.analyzed.forEach { (key, value) -> put(key, value) } })
        json.put("dismissed", JSONArray(data.dismissed.toList()))
        json.put("findings", JSONArray().apply {
            data.findings.forEach { finding ->
                put(JSONObject().apply {
                    put("uri", finding.uri)
                    put("name", finding.name)
                    put("originalPath", finding.originalPath)
                    put("category", finding.category.name)
                    put("reasons", JSONArray(finding.reasons))
                    put("credentials", JSONArray().apply {
                        finding.credentials.forEach { c ->
                            put(JSONObject().put("service", c.service).put("user", c.user).put("password", c.password))
                        }
                    })
                    put("foundAt", finding.foundAt)
                })
            }
        })
        val temp = File(context.filesDir, "$FILE_NAME.tmp")
        temp.writeText(json.toString())
        val target = File(context.filesDir, FILE_NAME)
        if (!temp.renameTo(target)) {
            target.delete()
            temp.renameTo(target)
        }
    }

    /** Legge, modifica e salva in un colpo solo (app e lavoro in background non si sovrascrivono). */
    suspend fun update(context: Context, change: (Data) -> Unit) {
        mutex.withLock {
            val data = load(context)
            change(data)
            save(context, data)
        }
        context.getSharedPreferences("scan", Context.MODE_PRIVATE).edit().putLong("sensitive_stamp", System.currentTimeMillis()).apply()
    }

    /** "Non è sensibile": rimette l'immagine al suo posto e non la segnala più. */
    suspend fun dismiss(context: Context, finding: Finding, file: MediaFile?): Boolean {
        val restored = if (file != null && finding.originalPath.isNotEmpty() && Uri.parse(finding.uri).path != finding.originalPath) {
            GalleryHelper.restore(context, file, finding.originalPath) ?: return false
        } else null
        val newUri = restored?.let { Uri.fromFile(it).toString() } ?: finding.uri
        update(context) { data ->
            data.findings.removeAll { it.uri == finding.uri }
            data.dismissed += newUri
            if (file != null) data.analyzed[newUri] = signatureOf(file)
        }
        return true
    }

    /** Testo della nota con tutti gli accessi trovati. */
    fun noteText(findings: List<Finding>): String {
        val credentials = findings.flatMap { finding -> finding.credentials.map { it to finding.name } }
            .filter { (c, _) -> c.password.isNotEmpty() || c.user.isNotEmpty() }
            .distinctBy { (c, _) -> Triple(c.service.lowercase(), c.user, c.password) }
        return buildString {
            append("Account trovati da Pido Galleria\n")
            append("${credentials.size} accessi letti dalle immagini della cartella “${GalleryHelper.CHECK_ALBUM}”. Controlla che siano giusti.\n")
            credentials.sortedBy { it.first.service.lowercase() }.forEach { (c, source) ->
                append("\n• ${c.service}\n")
                if (c.user.isNotEmpty()) append("  Utente: ${c.user}\n")
                if (c.password.isNotEmpty()) append("  Password: ${c.password}\n")
                append("  (da $source)\n")
            }
        }
    }
}

/**
 * Analizza col riconoscimento del testo (sul telefono) foto, screenshot e immagini delle note.
 * Le immagini con password, dati di account, documenti o dati di carte vengono spostate
 * nell'album "Controllare" e gli accessi trovati vengono salvati per la nota. Continua anche ad
 * app chiusa e riprende da dove era rimasto.
 */
class SensitiveWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val context = applicationContext
        val prefs = context.getSharedPreferences("scan", Context.MODE_PRIVATE)
        prefs.edit().putBoolean("sensitive_running", true).putString("sensitive_status", "Preparazione dell’analisi…").apply()
        runCatching { setForeground(Notifications.progressInfo(context, "Ricerca di immagini sensibili")) }
        val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        try {
            val known = SensitiveStore.load(context)
            val images = AppDatabase.get(context).mediaDao().getAll()
                .filter { it.kind == "image" && it.sizeBytes >= MIN_BYTES }
                .filter { known.analyzed[it.uri] != SensitiveStore.signatureOf(it) && it.uri !in known.dismissed }
                // Prima screenshot e note, poi le altre immagini dalla più recente.
                .sortedWith(compareBy<MediaFile>({ if (isScreenshot(it)) 0 else if (GalleryHelper.isNote(it)) 1 else 2 }, { -it.dateAdded }))
            val total = images.size
            var done = 0
            var found = 0
            images.chunked(CHUNK).forEach { chunk ->
                if (stopRequested()) return stopped(prefs)
                val results = chunk.asSequence().takeWhile { !stopRequested() }.map { file -> file to analyze(recognizer, file) }.toList()
                val sensitive = results.filter { it.second?.category != null }
                // Le immagini sensibili vanno nell'album "Controllare" (se non ci sono già).
                val toMove = sensitive.map { it.first }.filterNot { inCheckAlbum(it) }
                val moved = if (toMove.isEmpty()) emptyMap() else GalleryHelper.moveAndRecord(context, toMove, GalleryHelper.CHECK_ALBUM)
                    .moved.associate { (item, destination) -> item.uri to destination }
                SensitiveStore.update(context) { data ->
                    results.forEach { (file, analysis) ->
                        val destination = moved[file.uri]
                        val uri = destination?.let { Uri.fromFile(it).toString() } ?: file.uri
                        data.analyzed.remove(file.uri)
                        data.analyzed[uri] = SensitiveStore.signatureOf(file)
                        val found = analysis ?: return@forEach
                        val category = found.category ?: return@forEach
                        data.findings.removeAll { it.uri == uri }
                        data.findings += SensitiveStore.Finding(
                            uri = uri,
                            name = destination?.name ?: file.displayName,
                            originalPath = if (destination != null) Uri.parse(file.uri).path.orEmpty() else "",
                            category = category,
                            reasons = found.reasons,
                            credentials = found.credentials,
                            foundAt = System.currentTimeMillis()
                        )
                    }
                }
                done += chunk.size
                found += sensitive.size
                prefs.edit()
                    .putInt("sensitive_done", done)
                    .putInt("sensitive_total", total)
                    .putString("sensitive_status", "Analizzate $done di $total immagini · $found sensibili")
                    .apply()
                if (done % (CHUNK * 4) == 0) {
                    runCatching { setForeground(Notifications.progressInfo(context, "Immagini sensibili: $done di $total")) }
                }
            }
            val all = SensitiveStore.load(context).findings
            val accounts = all.sumOf { finding -> finding.credentials.count { it.password.isNotEmpty() || it.user.isNotEmpty() } }
            prefs.edit()
                .putBoolean("sensitive_running", false)
                .putString("sensitive_status", "Analisi completata · ${all.size} immagini sensibili")
                .putLong("sensitive_stamp", System.currentTimeMillis())
                .apply()
            if (found > 0) {
                Notifications.show(
                    context, "Immagini sensibili trovate",
                    "$found nuove immagini con password, account o documenti spostate in “${GalleryHelper.CHECK_ALBUM}”. Account trovati in tutto: $accounts. Tocca per vederli.",
                    id = Notifications.SENSITIVE_ID
                )
            }
            return Result.success()
        } catch (e: ModuleNotReady) {
            // Il modulo di lettura del testo arriva da Google Play Services: si riprova più tardi.
            prefs.edit().putBoolean("sensitive_running", false)
                .putString("sensitive_status", "In attesa che Google Play Services scarichi il modulo di lettura del testo. Riprovo tra poco.").apply()
            return Result.retry()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            prefs.edit().putBoolean("sensitive_running", false).putString("sensitive_status", "Analisi interrotta: ${e.message ?: "errore"}").apply()
            return if (runAttemptCount < 3) Result.retry() else Result.failure()
        } finally {
            recognizer.close()
        }
    }

    override suspend fun getForegroundInfo(): ForegroundInfo =
        Notifications.progressInfo(applicationContext, "Ricerca di immagini sensibili")

    /** "Ferma" premuto (o lavoro annullato): ci si ferma al file in corso. */
    private fun stopRequested(): Boolean =
        isStopped || applicationContext.getSharedPreferences("scan", Context.MODE_PRIVATE).getBoolean("analyses_paused", false)

    private fun stopped(prefs: android.content.SharedPreferences): Result {
        prefs.edit().putBoolean("sensitive_running", false).putString("sensitive_status", "Analisi fermata").apply()
        return Result.success()
    }

    private class ModuleNotReady : Exception()

    private fun inCheckAlbum(file: MediaFile): Boolean {
        val segments = (Uri.parse(file.uri).path ?: "").lowercase().split('/')
        return GalleryHelper.CHECK_ALBUM.lowercase() in segments
    }

    /** Legge il testo dell'immagine e lo analizza. Null se l'immagine non si può leggere. */
    private fun analyze(recognizer: com.google.mlkit.vision.text.TextRecognizer, file: MediaFile): SensitiveDetector.Analysis? {
        val path = Uri.parse(file.uri).path ?: return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > MAX_SIDE) sample *= 2
        val bitmap = runCatching { BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample }) }.getOrNull() ?: return null
        val rotation = runCatching { ExifInterface(path).rotationDegrees }.getOrDefault(0)
        return try {
            val text = Tasks.await(recognizer.process(InputImage.fromBitmap(bitmap, rotation)), 30, TimeUnit.SECONDS)
            val rows = rowsOf(text)
            if (rows.isEmpty()) SensitiveDetector.Analysis(null, emptyList(), emptyList())
            else SensitiveDetector.analyze(rows, file.displayName)
        } catch (e: ExecutionException) {
            val cause = e.cause
            if (cause is MlKitException && cause.errorCode == MlKitException.UNAVAILABLE) throw ModuleNotReady()
            null
        } catch (e: Exception) {
            null
        } finally {
            bitmap.recycle()
        }
    }

    /** Righe di testo dall'alto in basso; etichetta e valore affiancati finiscono sulla stessa riga. */
    private fun rowsOf(text: Text): List<String> {
        val lines = text.textBlocks.flatMap { it.lines }.mapNotNull { line -> line.boundingBox?.let { it to line.text } }
        if (lines.isEmpty()) return text.text.lines()
        val sorted = lines.sortedBy { it.first.centerY() }
        val rows = mutableListOf<MutableList<Pair<Rect, String>>>()
        sorted.forEach { line ->
            val row = rows.lastOrNull()
            val reference = row?.first()?.first
            if (row != null && reference != null && kotlin.math.abs(reference.centerY() - line.first.centerY()) < reference.height() / 2) row += line
            else rows += mutableListOf(line)
        }
        return rows.map { row -> row.sortedBy { it.first.left }.joinToString("  ") { it.second } }
    }

    companion object {
        const val NAME = "pido-sensitive"
        private const val CHUNK = 25
        private const val MAX_SIDE = 2600
        private const val MIN_BYTES = 8_000L

        /**
         * [userRequested]: avviato con un pulsante (annulla "Ferma"). Gli avvii automatici non
         * partono se l'utente ha premuto "Ferma".
         */
        fun enqueue(context: Context, userRequested: Boolean = false) {
            val prefs = context.getSharedPreferences("scan", Context.MODE_PRIVATE)
            if (userRequested) prefs.edit().putBoolean("analyses_paused", false).apply()
            else if (prefs.getBoolean("analyses_paused", false)) return
            prefs.edit().putBoolean("sensitive_running", true).apply()
            WorkManager.getInstance(context).enqueueUniqueWork(
                NAME, ExistingWorkPolicy.KEEP,
                OneTimeWorkRequestBuilder<SensitiveWorker>().setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 1, TimeUnit.MINUTES).build()
            )
        }

        fun cancel(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork(NAME)
        }
    }
}
