package it.pidogalleria.app

import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import java.security.MessageDigest
import java.util.Locale
import kotlin.math.cos

object MediaScanner {
    fun hasImageAccess(context: Context): Boolean = granted(context, "android.permission.READ_MEDIA_IMAGES") ||
        granted(context, "android.permission.READ_MEDIA_VISUAL_USER_SELECTED") || granted(context, "android.permission.READ_EXTERNAL_STORAGE")

    fun hasAudioAccess(context: Context): Boolean = granted(context, "android.permission.READ_MEDIA_AUDIO") || granted(context, "android.permission.READ_EXTERNAL_STORAGE")

    fun scan(context: Context, previous: Map<String, MediaFile>, token: Long): List<MediaFile> {
        val output = mutableListOf<MediaFile>()
        if (hasImageAccess(context)) {
            val collection = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            val projection = arrayOf(MediaStore.Images.Media._ID, MediaStore.Images.Media.DISPLAY_NAME, MediaStore.Images.Media.SIZE, MediaStore.Images.Media.DATE_ADDED, MediaStore.Images.Media.MIME_TYPE)
            context.contentResolver.query(collection, projection, null, null, "${MediaStore.Images.Media.DATE_ADDED} DESC")?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
                val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DISPLAY_NAME)
                val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.SIZE)
                val dateCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DATE_ADDED)
                val mimeCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.MIME_TYPE)
                while (cursor.moveToNext()) {
                    val uri = ContentUris.withAppendedId(collection, cursor.getLong(idCol))
                    val name = cursor.getString(nameCol) ?: "Immagine"
                    output += indexOne(context, previous[uri.toString()], uri, name, "image", cursor.getString(mimeCol) ?: "image/*", cursor.getLong(sizeCol), cursor.getLong(dateCol), 0L, token)
                }
            }
        }
        if (hasAudioAccess(context)) {
            val collection = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
            val projection = arrayOf(MediaStore.Audio.Media._ID, MediaStore.Audio.Media.DISPLAY_NAME, MediaStore.Audio.Media.SIZE, MediaStore.Audio.Media.DATE_ADDED, MediaStore.Audio.Media.MIME_TYPE, MediaStore.Audio.Media.DURATION, MediaStore.Audio.Media.TITLE)
            context.contentResolver.query(collection, projection, null, null, "${MediaStore.Audio.Media.DATE_ADDED} DESC")?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
                val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DISPLAY_NAME)
                val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.SIZE)
                val dateCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DATE_ADDED)
                val mimeCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.MIME_TYPE)
                val durationCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
                val titleCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
                while (cursor.moveToNext()) {
                    val uri = ContentUris.withAppendedId(collection, cursor.getLong(idCol))
                    val name = cursor.getString(nameCol) ?: "Audio"
                    val title = cursor.getString(titleCol).orEmpty().ifBlank { name }
                    output += indexOne(context, previous[uri.toString()], uri, name, "audio", cursor.getString(mimeCol) ?: "audio/*", cursor.getLong(sizeCol), cursor.getLong(dateCol), cursor.getLong(durationCol), token, title)
                }
            }
        }
        return output
    }

    private fun indexOne(context: Context, old: MediaFile?, uri: Uri, name: String, kind: String, mime: String, size: Long, date: Long, duration: Long, token: Long, title: String = ""): MediaFile {
        if (old != null && old.sizeBytes == size && old.dateAdded == date && old.sha256.isNotBlank()) {
            return old.copy(scanToken = token, displayName = name, mimeType = mime, durationMs = duration)
        }
        val sha = sha256(context, uri)
        val pHash = if (kind == "image") perceptualHash(context, uri) else null
        return MediaFile(uri.toString(), name, kind, mime, size, date, duration, sha, pHash, if (kind == "audio") normalize(title) else "", old?.keepForNow, token)
    }

    private fun sha256(context: Context, uri: Uri): String = try {
        val digest = MessageDigest.getInstance("SHA-256")
        context.contentResolver.openInputStream(uri)?.use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        digest.digest().joinToString("") { "%02x".format(it) }
    } catch (_: Exception) { "" }

    private fun perceptualHash(context: Context, uri: Uri): Long? {
        return try {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (bounds.outWidth / sample > 512 || bounds.outHeight / sample > 512) sample *= 2
        val options = BitmapFactory.Options().apply { inSampleSize = sample; inPreferredConfig = Bitmap.Config.RGB_565 }
        val source = context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) } ?: return null
        val bitmap = Bitmap.createScaledBitmap(source, 32, 32, true)
        if (bitmap !== source) source.recycle()
        val values = DoubleArray(1024)
        for (y in 0 until 32) for (x in 0 until 32) {
            val pixel = bitmap.getPixel(x, y)
            values[y * 32 + x] = 0.299 * ((pixel shr 16) and 255) + 0.587 * ((pixel shr 8) and 255) + 0.114 * (pixel and 255)
        }
        bitmap.recycle()
        val cosine = Array(8) { u -> DoubleArray(32) { x -> cos((2 * x + 1) * u * Math.PI / 64.0) } }
        val low = DoubleArray(64)
        for (u in 0 until 8) for (v in 0 until 8) {
            var sum = 0.0
            for (y in 0 until 32) for (x in 0 until 32) sum += values[y * 32 + x] * cosine[u][x] * cosine[v][y]
            low[u * 8 + v] = sum
        }
        val median = low.drop(1).sorted()[31]
        var result = 0L
        for (index in 1 until 64) if (low[index] > median) result = result or (1L shl (index - 1))
        result
        } catch (_: Exception) { null }
    }

    fun normalize(value: String): String {
        val lower = value.lowercase(Locale.ROOT)
        return lower.substringBeforeLast('.', lower).replace(Regex("\\s*\\(\\d+\\)$"), "").replace(Regex("[^\\p{L}\\p{N}]"), "")
    }

    private fun granted(context: Context, permission: String): Boolean = try {
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
    } catch (_: Exception) { false }
}
