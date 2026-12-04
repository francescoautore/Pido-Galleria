package it.pidogalleria.app

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import androidx.work.BackoffPolicy
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.google.android.gms.tasks.Tasks
import com.google.android.gms.tflite.java.TfLite
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import org.tensorflow.lite.InterpreterApi
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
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
        var interpreter: InterpreterApi? = null
        try {
            // Il motore di TensorFlow Lite arriva da Google Play Services: l'app resta leggera.
            try {
                Tasks.await(TfLite.initialize(context), 60, TimeUnit.SECONDS)
            } catch (e: Exception) {
                prefs.edit().putBoolean("child_running", false)
                    .putString("child_status", "In attesa che Google Play Services prepari il riconoscimento dei suoni. Riprovo tra poco.").apply()
                return Result.retry()
            }
            val model = context.assets.open(MODEL).use { it.readBytes() }
            val buffer = ByteBuffer.allocateDirect(model.size).order(ByteOrder.nativeOrder()).put(model).also { it.rewind() }
            val engine = InterpreterApi.create(buffer, InterpreterApi.Options().setRuntime(InterpreterApi.Options.TfLiteRuntime.FROM_SYSTEM_ONLY))
            interpreter = engine

            val known = ChildVoiceStore.load(context)
            val audios = AppDatabase.get(context).mediaDao().getAll()
                .filter { it.kind == "audio" && known[it.uri]?.signature != ChildVoiceStore.signatureOf(it) }
                // Prima gli audio di WhatsApp, poi gli altri; dal più recente.
                .sortedWith(compareBy<MediaFile>({ if (GalleryHelper.isWhatsAppAudio(it)) 0 else 1 }, { -it.dateAdded }))
            val total = audios.size
            var done = 0
            var found = 0
            audios.chunked(CHUNK).forEach { chunk ->
                if (isStopped) return Result.success()
                val results = chunk.map { file -> file to listen(engine, file) }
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
        } catch (e: Exception) {
            prefs.edit().putBoolean("child_running", false).putString("child_status", "Ascolto interrotto: ${e.message ?: "errore"}").apply()
            return if (runAttemptCount < 3) Result.retry() else Result.failure()
        } finally {
            interpreter?.close()
        }
    }

    override suspend fun getForegroundInfo(): ForegroundInfo =
        Notifications.progressInfo(applicationContext, "Ricerca di voci di bambini negli audio")

    /**
     * Punteggio (0–1) e se ci sono chiaramente voci di bambini. L'audio è diviso in finestre da
     * circa un secondo; servono almeno due finestre sopra soglia (una sola per audio brevissimi).
     */
    private fun listen(interpreter: InterpreterApi, file: MediaFile): Pair<Float, Boolean>? {
        val samples = decodeMono16k(file) ?: return null
        val input = interpreter.getInputTensor(0)
        val window = input.shape().fold(1) { acc, value -> acc * value }.takeIf { it > 0 } ?: WINDOW
        val output = interpreter.getOutputTensor(0)
        val classes = output.shape().last()
        val outputBuffer = ByteBuffer.allocateDirect(output.numBytes()).order(ByteOrder.nativeOrder())
        val inputBuffer = ByteBuffer.allocateDirect(window * 4).order(ByteOrder.nativeOrder())
        var hits = 0
        var windows = 0
        var best = 0f
        var start = 0
        while (start < samples.size && windows < MAX_WINDOWS) {
            inputBuffer.rewind()
            for (i in 0 until window) inputBuffer.putFloat(if (start + i < samples.size) samples[start + i] else 0f)
            inputBuffer.rewind()
            outputBuffer.rewind()
            interpreter.run(inputBuffer, outputBuffer)
            outputBuffer.rewind()
            val scores = FloatArray(output.numBytes() / 4) { outputBuffer.float }
            // Più righe in uscita (una per frame): si prende il massimo per classe.
            var child = 0f
            var row = 0
            while (row * classes < scores.size) {
                CHILD_CLASSES.forEach { index ->
                    val value = scores.getOrElse(row * classes + index) { 0f }
                    if (value > child) child = value
                }
                row++
            }
            if (child > best) best = child
            if (child >= THRESHOLD) hits++
            windows++
            start += window
        }
        val clear = hits >= 2 || (windows <= 3 && hits >= 1) || best >= STRONG
        return best to clear
    }

    /** Decodifica fino a [MAX_SECONDS] secondi in mono a 16 kHz, valori tra -1 e 1. */
    private fun decodeMono16k(file: MediaFile): FloatArray? {
        val path = Uri.parse(file.uri).path ?: return null
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(path)
            val track = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: return null
            extractor.selectTrack(track)
            val format = extractor.getTrackFormat(track)
            var sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
            codec.configure(format, null, null, 0)
            codec.start()
            val info = MediaCodec.BufferInfo()
            val mono = FloatArrayBuilder()
            var floatPcm = false
            var inputDone = false
            var outputDone = false
            val maxFrames = MAX_SECONDS * 48_000L
            while (!outputDone && mono.size < maxFrames * 2) {
                if (!inputDone) {
                    val index = codec.dequeueInputBuffer(10_000)
                    if (index >= 0) {
                        val buffer = codec.getInputBuffer(index)!!
                        val size = extractor.readSampleData(buffer, 0)
                        if (size < 0 || extractor.sampleTime > MAX_SECONDS * 1_000_000L) {
                            codec.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(index, 0, size, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                val out = codec.dequeueOutputBuffer(info, 10_000)
                when {
                    out == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val newFormat = codec.outputFormat
                        sampleRate = newFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        channels = newFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        floatPcm = newFormat.containsKey(MediaFormat.KEY_PCM_ENCODING) &&
                            newFormat.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
                    }
                    out >= 0 -> {
                        val buffer = codec.getOutputBuffer(out)!!.order(ByteOrder.nativeOrder())
                        buffer.position(info.offset)
                        buffer.limit(info.offset + info.size)
                        val channelCount = channels.coerceAtLeast(1)
                        if (floatPcm) {
                            val floats = buffer.asFloatBuffer()
                            while (floats.remaining() >= channelCount) {
                                var sum = 0f
                                repeat(channelCount) { sum += floats.get() }
                                mono.add(sum / channelCount)
                            }
                        } else {
                            val shorts = buffer.asShortBuffer()
                            while (shorts.remaining() >= channelCount) {
                                var sum = 0f
                                repeat(channelCount) { sum += shorts.get() / 32768f }
                                mono.add(sum / channelCount)
                            }
                        }
                        codec.releaseOutputBuffer(out, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                    }
                }
            }
            return resample(mono.toArray(), sampleRate, 16_000)
        } catch (e: Exception) {
            return null
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            extractor.release()
        }
    }

    private fun resample(input: FloatArray, from: Int, to: Int): FloatArray {
        if (from == to || from <= 0) return input
        val ratio = from.toDouble() / to
        val length = (input.size / ratio).toInt()
        return FloatArray(length) { i ->
            val position = i * ratio
            val index = position.toInt()
            val fraction = (position - index).toFloat()
            val a = input.getOrElse(index) { 0f }
            val b = input.getOrElse(index + 1) { a }
            a + (b - a) * fraction
        }
    }

    private class FloatArrayBuilder {
        private var data = FloatArray(16_000 * 10)
        var size = 0
            private set

        fun add(value: Float) {
            if (size == data.size) data = data.copyOf(data.size * 2)
            data[size++] = value
        }

        fun toArray(): FloatArray = data.copyOf(size)
    }

    companion object {
        const val NAME = "pido-child-voices"
        private const val MODEL = "yamnet.tflite"
        private const val CHUNK = 10
        private const val WINDOW = 15_600 // 0,975 s a 16 kHz
        private const val MAX_SECONDS = 180
        private const val MAX_WINDOWS = 190
        private const val THRESHOLD = 0.3f
        private const val STRONG = 0.7f

        /**
         * Classi AudioSet di YAMNet: parlato di bambini (1), balbettio (4), bambini che gridano (10),
         * risata di neonato (14), pianto di neonato (20), bambino che canta (29), bambini che giocano (66).
         */
        private val CHILD_CLASSES = intArrayOf(1, 4, 10, 14, 20, 29, 66)

        fun enqueue(context: Context) {
            context.getSharedPreferences("scan", Context.MODE_PRIVATE).edit().putBoolean("child_running", true).apply()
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
