package it.pidogalleria.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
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
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetector
import com.google.mlkit.vision.face.FaceDetectorOptions
import com.google.mlkit.vision.label.ImageLabeler
import com.google.mlkit.vision.label.ImageLabeling
import com.google.mlkit.vision.label.defaults.ImageLabelerOptions
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.sqrt

/** Immagini che non sono foto normali e video scaricati dai social, con i motivi. */
internal object JunkStore {
    private const val FILE_NAME = "junk.json"
    private val mutex = Mutex()

    /** [reasons] vuoto = file normale. [preselect] = parte spuntato per l'eliminazione. */
    data class Entry(val signature: String, val reasons: List<String>, val preselect: Boolean)

    fun signatureOf(file: MediaFile) = "${file.sizeBytes}|${file.dateAdded}"

    fun load(context: Context): HashMap<String, Entry> {
        val map = HashMap<String, Entry>()
        val file = File(context.filesDir, FILE_NAME)
        if (!file.isFile) return map
        runCatching {
            val json = JSONObject(file.readText())
            json.keys().forEach { key ->
                val item = json.getJSONObject(key)
                val reasons = item.optJSONArray("r") ?: JSONArray()
                map[key] = Entry(item.optString("s"), List(reasons.length()) { reasons.getString(it) }, item.optBoolean("p"))
            }
        }
        return map
    }

    suspend fun update(context: Context, change: (HashMap<String, Entry>) -> Unit) {
        mutex.withLock {
            val map = load(context)
            change(map)
            val json = JSONObject()
            map.forEach { (key, value) ->
                json.put(key, JSONObject().put("s", value.signature).put("r", JSONArray(value.reasons)).put("p", value.preselect))
            }
            val temp = File(context.filesDir, "$FILE_NAME.tmp")
            temp.writeText(json.toString())
            val target = File(context.filesDir, FILE_NAME)
            if (!temp.renameTo(target)) {
                target.delete()
                temp.renameTo(target)
            }
        }
        context.getSharedPreferences("scan", Context.MODE_PRIVATE).edit().putLong("junk_stamp", System.currentTimeMillis()).apply()
    }
}

/**
 * Cerca, sul telefono e senza internet:
 * - immagini che non sono foto normali: GIF, immagini tutte nere, molto sfocate, buongiornissimi,
 *   meme e immagini con scritte, disegni e grafiche, prodotti, oggetti e panorami senza persone;
 * - video scaricati dai social con scritte o loghi sovrimpressi o musica in sottofondo.
 * Continua anche ad app chiusa e riprende da dove era rimasto.
 */
class JunkWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val context = applicationContext
        val prefs = context.getSharedPreferences("scan", Context.MODE_PRIVATE)
        prefs.edit().putBoolean("junk_running", true).putString("junk_status", "Preparazione dell’analisi…").apply()
        runCatching { setForeground(Notifications.progressInfo(context, "Ricerca di immagini e video da buttare")) }
        val faces = FaceDetection.getClient(
            FaceDetectorOptions.Builder().setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST).setMinFaceSize(0.08f).build()
        )
        val labeler = ImageLabeling.getClient(ImageLabelerOptions.Builder().setConfidenceThreshold(0.55f).build())
        val ocr = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        // La musica nei video si riconosce con YAMNet; se non è ancora pronto i video aspettano.
        val yamNet = runCatching { YamNet.open(context) }.getOrNull()
        try {
            val known = JunkStore.load(context)
            val all = AppDatabase.get(context).mediaDao().getAll()
            val todo = all.filter { file ->
                known[file.uri]?.signature != JunkStore.signatureOf(file) && when (file.kind) {
                    "image" -> !isScreenshot(file) && !GalleryHelper.isNote(file) && !inFolder(file, GalleryHelper.CHECK_ALBUM)
                    "video" -> yamNet != null && !isCameraPath(file)
                    else -> false
                }
            }.sortedWith(compareBy<MediaFile>({ if (isCameraPath(it)) 1 else 0 }, { -it.dateAdded }))
            val total = todo.size
            var done = 0
            var found = 0
            todo.chunked(CHUNK).forEach { chunk ->
                if (stopRequested()) return stopped(prefs)
                val results = chunk.asSequence().takeWhile { !stopRequested() }.map { file ->
                    file to runCatching {
                        if (file.kind == "video") analyzeVideo(file, ocr, yamNet!!) else analyzeImage(file, faces, labeler, ocr)
                    }.getOrNull()
                }.toList()
                JunkStore.update(context) { map ->
                    results.forEach { (file, verdict) ->
                        map[file.uri] = JunkStore.Entry(JunkStore.signatureOf(file), verdict?.first.orEmpty(), verdict?.second == true)
                    }
                }
                done += chunk.size
                found += results.count { !it.second?.first.isNullOrEmpty() }
                prefs.edit().putInt("junk_done", done).putInt("junk_total", total)
                    .putString("junk_status", "Analizzati $done di $total file · $found da buttare").apply()
                if (done % (CHUNK * 10) == 0) {
                    runCatching { setForeground(Notifications.progressInfo(context, "Immagini e video da buttare: $done di $total")) }
                }
            }
            prefs.edit().putBoolean("junk_running", false)
                .putString("junk_status", if (yamNet == null) "Immagini analizzate. I video aspettano il riconoscimento dei suoni di Google Play Services." else "Analisi completata")
                .putLong("junk_stamp", System.currentTimeMillis()).apply()
            if (found > 0) {
                Notifications.show(context, "Immagini e video da buttare", "Trovati $found file tra meme, buongiornissimi, GIF, immagini sfocate o nere e video dei social. Tocca per rivederli.", id = Notifications.JUNK_ID)
            }
            return if (yamNet == null) Result.retry() else Result.success()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            prefs.edit().putBoolean("junk_running", false).putString("junk_status", "Analisi interrotta: ${e.message ?: "errore"}").apply()
            return if (runAttemptCount < 3) Result.retry() else Result.failure()
        } finally {
            faces.close()
            labeler.close()
            ocr.close()
            yamNet?.close()
        }
    }

    override suspend fun getForegroundInfo(): ForegroundInfo =
        Notifications.progressInfo(applicationContext, "Ricerca di immagini e video da buttare")

    /** "Ferma" premuto (o lavoro annullato): ci si ferma al file in corso. */
    private fun stopRequested(): Boolean =
        isStopped || applicationContext.getSharedPreferences("scan", Context.MODE_PRIVATE).getBoolean("analyses_paused", false)

    private fun stopped(prefs: android.content.SharedPreferences): Result {
        prefs.edit().putBoolean("junk_running", false).putString("junk_status", "Analisi fermata").apply()
        return Result.success()
    }

    private fun inFolder(file: MediaFile, folder: String): Boolean =
        folder.lowercase(Locale.ROOT) in (Uri.parse(file.uri).path ?: "").lowercase(Locale.ROOT).split('/')

    private fun isCameraPath(file: MediaFile): Boolean {
        val path = (Uri.parse(file.uri).path ?: "").lowercase(Locale.ROOT)
        return "/dcim/camera/" in path || "/dcim/100andro" in path || "/dcim/100media" in path
    }

    /** Motivi e se partire spuntato; null se non si riesce a leggere. */
    private fun analyzeImage(file: MediaFile, faces: FaceDetector, labeler: ImageLabeler, ocr: TextRecognizer): Pair<List<String>, Boolean>? {
        val path = Uri.parse(file.uri).path ?: return null
        val name = file.displayName.lowercase(Locale.ROOT)
        if (name.endsWith(".gif") || file.mimeType == "image/gif") return listOf(GIF) to true

        val exif = runCatching { ExifInterface(path) }.getOrNull()
        val camera = isCameraPath(file) || !exif?.getAttribute(ExifInterface.TAG_MAKE).isNullOrBlank() || !exif?.getAttribute(ExifInterface.TAG_MODEL).isNullOrBlank()
        val bitmap = decode(path, 512) ?: return null
        try {
            val stats = pixelStats(bitmap)
            val reasons = mutableListOf<String>()
            if (stats.meanLuma < 0.07 && stats.stdLuma < 0.06) reasons += BLACK
            else if (stats.stdLuma > 0.04 && stats.laplacianVariance < 18.0) reasons += BLURRY

            val rotation = runCatching { exif?.rotationDegrees ?: 0 }.getOrDefault(0)
            val image = InputImage.fromBitmap(bitmap, rotation)
            val faceCount = runCatching { Tasks.await(faces.process(image), 20, TimeUnit.SECONDS).size }.getOrDefault(0)
            val labels = runCatching { Tasks.await(labeler.process(image), 20, TimeUnit.SECONDS) }.getOrDefault(emptyList())
                .map { it.text.lowercase(Locale.ROOT) to it.confidence }
            val labelNames = labels.map { it.first }.toSet()
            val people = faceCount > 0 || labelNames.any { it in PERSON_LABELS }

            // Scritte: solo per immagini che non vengono dalla fotocamera.
            if (!camera) {
                val text = runCatching { Tasks.await(ocr.process(image), 20, TimeUnit.SECONDS).text }.getOrDefault("")
                val normalized = SensitiveDetector.normalize(text)
                val words = normalized.split(Regex("[^\\p{L}\\p{N}]+")).count { it.length >= 2 }
                when {
                    GREETINGS.any { it in normalized } -> reasons += GREETING
                    words >= 4 -> reasons += MEME
                }
                if (!people && stats.flatness > 0.62 && stats.colors < 260) reasons += DRAWING
                if (!people && labelNames.any { it in PRODUCT_LABELS }) reasons += PRODUCT
            }
            if (!people && reasons.isEmpty() && labels.isNotEmpty()) reasons += NO_PEOPLE

            // Si parte spuntati, tranne gli oggetti e i panorami fotografati con la fotocamera:
            // possono essere foto di viaggio, meglio deciderli a mano.
            val preselect = reasons.any { it != NO_PEOPLE } || (reasons.isNotEmpty() && !camera)
            return reasons to preselect
        } finally {
            bitmap.recycle()
        }
    }

    /** Video dai social: scritte o loghi su più fotogrammi, oppure musica in sottofondo. */
    private fun analyzeVideo(file: MediaFile, ocr: TextRecognizer, yamNet: YamNet): Pair<List<String>, Boolean>? {
        val path = Uri.parse(file.uri).path ?: return null
        val source = GalleryHelper.socialSource(file)
        val lowerPath = path.lowercase(Locale.ROOT)
        val downloaded = source != null || listOf("whatsapp", "telegram", "download", "messenger", "signal").any { it in lowerPath }

        // Scritte e loghi: testo letto su tre fotogrammi.
        val frameTexts = mutableListOf<Set<String>>()
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(path)
            val duration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: file.durationMs
            listOf(0.15, 0.5, 0.85).forEach { position ->
                val frame = retriever.getScaledFrameAtTime((duration * position * 1000).toLong(), MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 720, 1280)
                    ?: return@forEach
                try {
                    val text = runCatching { Tasks.await(ocr.process(InputImage.fromBitmap(frame, 0)), 20, TimeUnit.SECONDS).text }.getOrDefault("")
                    frameTexts += SensitiveDetector.normalize(text).split(Regex("[^\\p{L}\\p{N}@_.]+")).filter { it.length >= 3 }.toSet()
                } finally {
                    frame.recycle()
                }
            }
        } catch (_: Exception) {
        } finally {
            runCatching { retriever.release() }
        }
        val repeated = frameTexts.flatten().groupingBy { it }.eachCount().any { it.value >= 2 }
        val watermark = frameTexts.flatten().any { it.startsWith("@") || it == "tiktok" || it == "capcut" || it == "reels" || it == "instagram" }
        val overlay = watermark || repeated || frameTexts.any { it.size >= 4 }

        // Musica: almeno un terzo delle finestre del primo minuto.
        val samples = YamNet.decodeMono16k(path, 60)
        val music = samples != null && yamNet.windows(samples, 62) { stopRequested() }.let { windows ->
            windows.isNotEmpty() && windows.count { scores -> YamNet.MUSIC_CLASSES.maxOf { scores.getOrElse(it) { 0f } } >= 0.4f } * 3 >= windows.size
        }

        val reasons = mutableListOf<String>()
        if (overlay) reasons += OVERLAY
        if (music) reasons += MUSIC
        if (reasons.isEmpty() || (!downloaded && !watermark)) return emptyList<String>() to false
        reasons.add(0, source ?: "Scaricato")
        return reasons to true
    }

    private class PixelStats(val meanLuma: Double, val stdLuma: Double, val laplacianVariance: Double, val flatness: Double, val colors: Int)

    private fun pixelStats(bitmap: Bitmap): PixelStats {
        val width = bitmap.width
        val height = bitmap.height
        val pixels = IntArray(width * height)
        bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
        val luma = FloatArray(pixels.size)
        val bins = IntArray(4096)
        var sum = 0.0
        var flat = 0
        var pairs = 0
        for (i in pixels.indices) {
            val p = pixels[i]
            val r = (p shr 16) and 0xFF
            val g = (p shr 8) and 0xFF
            val b = p and 0xFF
            luma[i] = (0.299f * r + 0.587f * g + 0.114f * b) / 255f
            sum += luma[i]
            bins[((r shr 4) shl 8) or ((g shr 4) shl 4) or (b shr 4)]++
            if (i % width != 0) {
                val q = pixels[i - 1]
                val diff = abs(r - ((q shr 16) and 0xFF)) + abs(g - ((q shr 8) and 0xFF)) + abs(b - (q and 0xFF))
                if (diff <= 6) flat++
                pairs++
            }
        }
        val mean = sum / luma.size
        var variance = 0.0
        luma.forEach { variance += (it - mean) * (it - mean) }
        // Varianza del laplaciano (in scala 0–255): bassa = immagine sfocata.
        var lapSum = 0.0
        var lapSq = 0.0
        var count = 0
        for (y in 1 until height - 1) for (x in 1 until width - 1) {
            val i = y * width + x
            val value = 255.0 * (luma[i - 1] + luma[i + 1] + luma[i - width] + luma[i + width] - 4 * luma[i])
            lapSum += value
            lapSq += value * value
            count++
        }
        val lapMean = if (count == 0) 0.0 else lapSum / count
        val lapVariance = if (count == 0) 0.0 else lapSq / count - lapMean * lapMean
        val threshold = pixels.size / 1000
        return PixelStats(mean, sqrt(variance / luma.size), lapVariance, if (pairs == 0) 0.0 else flat.toDouble() / pairs, bins.count { it > threshold })
    }

    private fun decode(path: String, maxSide: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxSide) sample *= 2
        val decoded = runCatching { BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample }) }.getOrNull() ?: return null
        val scale = maxSide.toFloat() / maxOf(decoded.width, decoded.height)
        if (scale >= 1f) return decoded
        val scaled = Bitmap.createScaledBitmap(decoded, (decoded.width * scale).toInt().coerceAtLeast(1), (decoded.height * scale).toInt().coerceAtLeast(1), true)
        if (scaled !== decoded) decoded.recycle()
        return scaled
    }

    companion object {
        const val NAME = "pido-junk"
        private const val CHUNK = 20

        const val GIF = "GIF"
        const val BLACK = "Tutta nera"
        const val BLURRY = "Sfocata"
        const val GREETING = "Buongiornissimo"
        const val MEME = "Meme o scritte"
        const val DRAWING = "Disegno o grafica"
        const val PRODUCT = "Prodotto"
        const val NO_PEOPLE = "Oggetto o panorama senza persone"
        const val OVERLAY = "Scritte o loghi"
        const val MUSIC = "Musica in sottofondo"

        private val GREETINGS = listOf(
            "buongiorno", "buon giorno", "buonanotte", "buona notte", "buona giornata", "buona serata", "buon pomeriggio",
            "buona domenica", "buon lunedi", "buon martedi", "buon mercoledi", "buon giovedi", "buon venerdi", "buon sabato",
            "buon weekend", "buon fine settimana", "buona settimana", "felice giornata", "dolce notte", "sogni d'oro",
            "buon compleanno", "auguri", "buone feste", "buon natale", "buona pasqua", "buon anno", "felice anno",
            "buon caffe", "un abbraccio", "un bacio", "serena giornata", "sereno weekend", "good morning", "good night"
        )
        private val PERSON_LABELS = setOf(
            "person", "selfie", "smile", "baby", "child", "crowd", "team", "bride", "groom", "beard", "moustache",
            "hand", "skin", "eyelash", "ear", "muscle", "people", "girl", "boy", "man", "woman"
        )
        private val PRODUCT_LABELS = setOf(
            "shoe", "sneakers", "bag", "handbag", "sunglasses", "jewellery", "jewelry", "watch", "clothing", "jacket", "dress",
            "jeans", "shirt", "toy", "mobile phone", "television", "computer", "laptop", "furniture", "couch", "chair",
            "bed", "lamp", "cosmetics", "perfume", "bottle", "car", "bicycle", "motorcycle", "product", "gadget", "headphones"
        )

        /**
         * [userRequested]: avviato con un pulsante (annulla "Ferma"). Gli avvii automatici non
         * partono se l'utente ha premuto "Ferma".
         */
        fun enqueue(context: Context, userRequested: Boolean = false) {
            val prefs = context.getSharedPreferences("scan", Context.MODE_PRIVATE)
            if (userRequested) prefs.edit().putBoolean("analyses_paused", false).apply()
            else if (prefs.getBoolean("analyses_paused", false)) return
            prefs.edit().putBoolean("junk_running", true).apply()
            WorkManager.getInstance(context).enqueueUniqueWork(
                NAME, ExistingWorkPolicy.KEEP,
                OneTimeWorkRequestBuilder<JunkWorker>().setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 5, TimeUnit.MINUTES).build()
            )
        }

        fun cancel(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork(NAME)
        }
    }
}
