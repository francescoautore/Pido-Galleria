package it.pidogalleria.app

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import com.google.android.gms.tasks.Tasks
import com.google.android.gms.tflite.java.TfLite
import org.tensorflow.lite.InterpreterApi
import java.io.Closeable
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.TimeUnit

/**
 * YAMNet (riconoscimento dei suoni di Google, 521 classi AudioSet) con il motore TensorFlow Lite
 * di Google Play Services. Usato per le voci di bambini e per la musica nei video.
 */
internal class YamNet private constructor(private val interpreter: InterpreterApi) : Closeable {

    /** Punteggi (0–1) delle 521 classi per ogni finestra da circa un secondo. */
    fun windows(samples: FloatArray, maxWindows: Int, shouldStop: () -> Boolean = { false }): List<FloatArray> {
        val input = interpreter.getInputTensor(0)
        val window = input.shape().fold(1) { acc, value -> acc * value }.takeIf { it > 0 } ?: WINDOW
        val output = interpreter.getOutputTensor(0)
        val classes = output.shape().last()
        val outputBuffer = ByteBuffer.allocateDirect(output.numBytes()).order(ByteOrder.nativeOrder())
        val inputBuffer = ByteBuffer.allocateDirect(window * 4).order(ByteOrder.nativeOrder())
        val result = ArrayList<FloatArray>()
        var start = 0
        while (start < samples.size && result.size < maxWindows && !shouldStop()) {
            inputBuffer.rewind()
            for (i in 0 until window) inputBuffer.putFloat(if (start + i < samples.size) samples[start + i] else 0f)
            inputBuffer.rewind()
            outputBuffer.rewind()
            interpreter.run(inputBuffer, outputBuffer)
            outputBuffer.rewind()
            val raw = FloatArray(output.numBytes() / 4) { outputBuffer.float }
            // Più righe in uscita (una per frame): massimo per classe.
            val scores = FloatArray(classes)
            var row = 0
            while (row * classes < raw.size) {
                for (c in 0 until classes) {
                    val value = raw.getOrElse(row * classes + c) { 0f }
                    if (value > scores[c]) scores[c] = value
                }
                row++
            }
            result += scores
            start += window
        }
        return result
    }

    override fun close() = interpreter.close()

    companion object {
        private const val MODEL = "yamnet.tflite"
        private const val WINDOW = 15_600 // 0,975 s a 16 kHz

        /** Classi musicali di AudioSet: da "Music" (132) a "Scary music" (276). */
        val MUSIC_CLASSES = 132..276

        /** Prepara il motore; lancia un'eccezione se Google Play Services non è ancora pronto. */
        fun open(context: Context): YamNet {
            Tasks.await(TfLite.initialize(context), 60, TimeUnit.SECONDS)
            val model = context.assets.open(MODEL).use { it.readBytes() }
            val buffer = ByteBuffer.allocateDirect(model.size).order(ByteOrder.nativeOrder()).put(model).also { it.rewind() }
            return YamNet(InterpreterApi.create(buffer, InterpreterApi.Options().setRuntime(InterpreterApi.Options.TfLiteRuntime.FROM_SYSTEM_ONLY)))
        }

    /** Decodifica fino a [maxSeconds] secondi della traccia audio (anche dei video) in mono a 16 kHz. */
            fun decodeMono16k(path: String, maxSeconds: Int): FloatArray? {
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
                val maxFrames = maxSeconds * 48_000L
                while (!outputDone && mono.size < maxFrames * 2) {
                    if (!inputDone) {
                        val index = codec.dequeueInputBuffer(10_000)
                        if (index >= 0) {
                            val buffer = codec.getInputBuffer(index)!!
                            val size = extractor.readSampleData(buffer, 0)
                            if (size < 0 || extractor.sampleTime > maxSeconds * 1_000_000L) {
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
    }
}
