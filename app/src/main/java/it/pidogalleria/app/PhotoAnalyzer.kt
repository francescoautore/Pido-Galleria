package it.pidogalleria.app

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import androidx.exifinterface.media.ExifInterface
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetector
import com.google.mlkit.vision.face.FaceDetectorOptions
import kotlin.math.abs

/**
 * Analisi locale delle foto: risoluzione, nitidezza e volti. Nessun dato lascia il telefono:
 * il rilevamento volti di ML Kit usa un modello incluso nell'app.
 */
object PhotoAnalyzer {
    data class Quality(val width: Int, val height: Int, val sharpness: Double)
    data class Faces(val total: Int, val looking: Int, val engaged: Int)

    fun createFaceDetector(): FaceDetector = FaceDetection.getClient(
        FaceDetectorOptions.Builder()
            .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST)
            .setClassificationMode(FaceDetectorOptions.CLASSIFICATION_MODE_ALL)
            .setMinFaceSize(0.08f)
            .build()
    )

    /** Risoluzione reale (rispettando la rotazione EXIF) e nitidezza come varianza del Laplaciano. */
    fun quality(path: String): Quality? = try {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            null
        } else {
            val rotation = rotationOf(path)
            val (width, height) = if (rotation == 90 || rotation == 270) bounds.outHeight to bounds.outWidth else bounds.outWidth to bounds.outHeight
            val bitmap = decodeSampled(path, bounds, 512, rotation)
            val sharpness = bitmap?.let { laplacianVariance(it).also { _ -> it.recycle() } } ?: 0.0
            Quality(width, height, sharpness)
        }
    } catch (_: Throwable) {
        null
    }

    /**
     * Conta i volti e quelli "coinvolti": sorridono, hanno gli occhi aperti e guardano
     * verso la fotocamera (testa poco ruotata).
     */
    fun faces(detector: FaceDetector, path: String): Faces? = try {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        val bitmap = if (bounds.outWidth > 0 && bounds.outHeight > 0) decodeSampled(path, bounds, 1280, rotationOf(path)) else null
        if (bitmap == null) {
            null
        } else {
            try {
                val faces = Tasks.await(detector.process(InputImage.fromBitmap(bitmap, 0)))
                val looking = faces.filter { face ->
                    val eyesOpen = (face.leftEyeOpenProbability ?: 1f) >= 0.4f && (face.rightEyeOpenProbability ?: 1f) >= 0.4f
                    val facingCamera = abs(face.headEulerAngleY) <= 18f && abs(face.headEulerAngleX) <= 18f
                    eyesOpen && facingCamera
                }
                val engaged = looking.count { (it.smilingProbability ?: 0f) >= 0.6f }
                Faces(faces.size, looking.size, engaged)
            } finally {
                bitmap.recycle()
            }
        }
    } catch (_: Throwable) {
        null
    }

    private fun rotationOf(path: String): Int = try {
        when (ExifInterface(path).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
            ExifInterface.ORIENTATION_ROTATE_90, ExifInterface.ORIENTATION_TRANSPOSE -> 90
            ExifInterface.ORIENTATION_ROTATE_180 -> 180
            ExifInterface.ORIENTATION_ROTATE_270, ExifInterface.ORIENTATION_TRANSVERSE -> 270
            else -> 0
        }
    } catch (_: Exception) {
        0
    }

    private fun decodeSampled(path: String, bounds: BitmapFactory.Options, maxSide: Int, rotation: Int): Bitmap? {
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxSide) sample *= 2
        val options = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        var bitmap = BitmapFactory.decodeFile(path, options) ?: return null
        val longest = maxOf(bitmap.width, bitmap.height)
        if (longest > maxSide) {
            val factor = maxSide.toFloat() / longest
            val scaled = Bitmap.createScaledBitmap(bitmap, (bitmap.width * factor).toInt().coerceAtLeast(1), (bitmap.height * factor).toInt().coerceAtLeast(1), true)
            if (scaled !== bitmap) bitmap.recycle()
            bitmap = scaled
        }
        if (rotation != 0) {
            val rotated = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, Matrix().apply { postRotate(rotation.toFloat()) }, true)
            if (rotated !== bitmap) bitmap.recycle()
            bitmap = rotated
        }
        return bitmap
    }

    private fun laplacianVariance(bitmap: Bitmap): Double {
        val width = bitmap.width
        val height = bitmap.height
        if (width < 3 || height < 3) return 0.0
        val pixels = IntArray(width * height)
        bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
        val gray = DoubleArray(pixels.size) { index ->
            val pixel = pixels[index]
            0.299 * ((pixel shr 16) and 255) + 0.587 * ((pixel shr 8) and 255) + 0.114 * (pixel and 255)
        }
        var sum = 0.0
        var sumSquares = 0.0
        var count = 0
        for (y in 1 until height - 1) {
            for (x in 1 until width - 1) {
                val center = y * width + x
                val value = 4 * gray[center] - gray[center - 1] - gray[center + 1] - gray[center - width] - gray[center + width]
                sum += value
                sumSquares += value * value
                count++
            }
        }
        val mean = sum / count
        return sumSquares / count - mean * mean
    }
}
