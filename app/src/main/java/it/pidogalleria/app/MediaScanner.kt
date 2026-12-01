package it.pidogalleria.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Environment
import android.os.SystemClock
import android.os.storage.StorageManager
import android.webkit.MimeTypeMap
import java.io.File
import java.security.MessageDigest
import java.util.ArrayDeque
import java.util.Locale
import kotlin.math.cos

object MediaScanner {
    fun hasStorageAccess(context: Context): Boolean =
        Environment.isExternalStorageManager()

    fun scan(
        context: Context,
        previous: Map<String, MediaFile>,
        token: Long,
        onProgress: (fraction: Float, completedFiles: Int, totalFiles: Int, stage: String) -> Unit
    ): List<MediaFile> {
        if (!hasStorageAccess(context)) throw SecurityException("Concedi l’accesso a tutti i file per avviare la scansione")

        val files = collectFiles(context, onProgress)
        val total = files.size
        if (total == 0) {
            onProgress(1f, 0, 0, "Nessun file accessibile trovato")
            return emptyList()
        }

        val output = ArrayList<MediaFile>(total)
        var lastReportAt = 0L
        var lastReportedFraction = -1f
        fun report(fraction: Float, completed: Int, stage: String, force: Boolean = false) {
            val bounded = fraction.coerceIn(0f, 1f)
            val now = SystemClock.elapsedRealtime()
            if (force || bounded - lastReportedFraction >= 0.002f || now - lastReportAt >= 300L) {
                onProgress(bounded, completed.coerceIn(0, total), total, stage)
                lastReportedFraction = bounded
                lastReportAt = now
            }
        }

        files.forEachIndexed { index, file ->
            val uri = Uri.fromFile(file)
            val uriString = uri.toString()
            val old = previous[uriString]
            val bytes = file.length().coerceAtLeast(0L)
            val modifiedAtMillis = file.lastModified().coerceAtLeast(0L)
            val extension = file.extension.lowercase(Locale.ROOT)
            val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension) ?: "application/octet-stream"
            val kind = kindFor(mime, extension)
            val unchanged = old != null && old.sizeBytes == bytes && old.dateAdded == modifiedAtMillis && old.sha256.isNotBlank()

            val sha = if (unchanged) {
                old!!.sha256
            } else {
                sha256(file) { bytesRead ->
                    val part = if (bytes == 0L) 1f else (bytesRead.toFloat() / bytes).coerceIn(0f, 1f)
                    report((index + part * 0.85f) / total, index, "Calcolo impronte dei file")
                }
            }

            val perceptual = when {
                kind != "image" -> null
                unchanged -> old?.perceptualHash
                else -> perceptualHash(context, uri)
            }
            val (duration, audioTitle) = if (kind == "audio") {
                if (unchanged && old != null) old.durationMs to old.audioTitleKey
                else audioInfo(file)
            } else 0L to ""
            // Video: durata, risoluzione e impronte di tre fotogrammi per trovare i video simili.
            val video = if (kind == "video") {
                if (unchanged && old != null && old.videoHashes != null) {
                    VideoInfo(old.durationMs, old.videoWidth ?: 0, old.videoHeight ?: 0, old.videoHashes)
                } else {
                    videoInfo(file)
                }
            } else null

            output += MediaFile(
                uri = uriString,
                displayName = file.name.ifBlank { "File senza nome" },
                kind = kind,
                mimeType = mime,
                sizeBytes = bytes,
                dateAdded = modifiedAtMillis,
                durationMs = video?.durationMs ?: duration,
                sha256 = sha,
                perceptualHash = perceptual,
                audioTitleKey = audioTitle,
                keepForNow = old?.keepForNow,
                videoHashes = video?.hashes,
                videoWidth = video?.width,
                videoHeight = video?.height,
                scanToken = token
            )
            report((index + 1f) / total, index + 1, "Analizzati ${index + 1} di $total file", force = index == total - 1)
        }
        onProgress(1f, total, total, "Scansione completata")
        return output
    }

    private fun collectFiles(
        context: Context,
        onProgress: (fraction: Float, completedFiles: Int, totalFiles: Int, stage: String) -> Unit
    ): List<File> {
        val roots = try {
            val manager = context.getSystemService(StorageManager::class.java)
            manager.storageVolumes.mapNotNull { it.directory?.takeIf { directory -> directory.isDirectory } }
                .ifEmpty { listOf(Environment.getExternalStorageDirectory()) }
        } catch (_: Exception) {
            listOf(Environment.getExternalStorageDirectory())
        }.distinctBy { runCatching { it.canonicalPath }.getOrDefault(it.absolutePath) }

        val stack = ArrayDeque<Pair<File, File>>()
        roots.forEach { stack.addLast(it to it) }
        val seenDirectories = HashSet<String>()
        val seenFiles = HashSet<String>()
        val files = ArrayList<File>()
        var visitedDirectories = 0
        var lastUpdate = SystemClock.elapsedRealtime()

        while (stack.isNotEmpty()) {
            val (root, current) = stack.removeLast()
            try {
                if (current.isDirectory) {
                    val path = current.canonicalPath
                    if (!seenDirectories.add(path) || isProtectedAppDirectory(root, current)) continue
                    visitedDirectories++
                    current.listFiles()?.forEach { child -> stack.addLast(root to child) }
                } else if (current.isFile && current.canRead()) {
                    val path = runCatching { current.canonicalPath }.getOrDefault(current.absolutePath)
                    if (seenFiles.add(path)) files += current
                }
            } catch (_: SecurityException) {
                // Alcune directory sono deliberatamente non accessibili su Android.
            } catch (_: Exception) {
                // Un singolo file rimosso o non leggibile non deve fermare la scansione.
            }
            val now = SystemClock.elapsedRealtime()
            if (visitedDirectories % 128 == 0 || now - lastUpdate >= 500L) {
                onProgress(0f, files.size, 0, "Elenco file accessibili: ${files.size} trovati")
                lastUpdate = now
            }
        }
        files.sortBy { it.absolutePath.lowercase(Locale.ROOT) }
        onProgress(0f, 0, files.size, "Inizio analisi dei file")
        return files
    }

    private fun isProtectedAppDirectory(root: File, directory: File): Boolean {
        val relative = runCatching {
            directory.canonicalPath.removePrefix(root.canonicalPath).trimStart(File.separatorChar)
        }.getOrDefault("")
        val parts = relative.split(File.separatorChar)
        return parts.size >= 2 && parts[0].equals("Android", ignoreCase = true) &&
            (parts[1].equals("data", ignoreCase = true) || parts[1].equals("obb", ignoreCase = true))
    }

    private fun kindFor(mime: String, extension: String): String = when {
        mime.startsWith("image/") -> "image"
        mime.startsWith("audio/") -> "audio"
        mime.startsWith("video/") -> "video"
        extension in DOCUMENT_EXTENSIONS -> "document"
        else -> "file"
    }

    private fun sha256(file: File, onBytesRead: (Long) -> Unit): String = try {
        val digest = MessageDigest.getInstance("SHA-256")
        var count = 0L
        file.inputStream().buffered().use { input ->
            val buffer = ByteArray(128 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
                count += read
                onBytesRead(count)
            }
        }
        digest.digest().joinToString("") { "%02x".format(it) }
    } catch (_: Exception) {
        ""
    }

    private fun audioInfo(file: File): Pair<Long, String> {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(file.absolutePath)
            val duration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            val title = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)
                ?.takeIf { it.isNotBlank() } ?: file.nameWithoutExtension
            duration to normalize(title)
        } catch (_: Exception) {
            0L to normalize(file.nameWithoutExtension)
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun perceptualHash(context: Context, uri: Uri): Long? {
        return try {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (bounds.outWidth / sample > 512 || bounds.outHeight / sample > 512) sample *= 2
        val options = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.RGB_565
        }
        val source = context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) } ?: return null
        val result = hashBitmap(source)
        source.recycle()
        result
        } catch (_: Exception) {
            null
        }
    }

    /** Hash percettivo DCT a 64 bit di un'immagine (usato per foto e fotogrammi video). */
    fun hashBitmap(source: Bitmap): Long {
        val bitmap = Bitmap.createScaledBitmap(source, 32, 32, true)
        val values = DoubleArray(1024)
        for (y in 0 until 32) for (x in 0 until 32) {
            val pixel = bitmap.getPixel(x, y)
            values[y * 32 + x] = 0.299 * ((pixel shr 16) and 255) +
                0.587 * ((pixel shr 8) and 255) + 0.114 * (pixel and 255)
        }
        if (bitmap !== source) bitmap.recycle()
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
        return result
    }

    private data class VideoInfo(val durationMs: Long, val width: Int, val height: Int, val hashes: String)

    private fun videoInfo(file: File): VideoInfo {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(file.absolutePath)
            val duration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            val width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            val height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            val hashes = if (duration > 0) {
                listOf(0.25, 0.5, 0.75).mapNotNull { position ->
                    val timeUs = (duration * position * 1000).toLong()
                    runCatching {
                        retriever.getScaledFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 96, 96)
                    }.getOrNull()?.let { frame -> hashBitmap(frame).also { frame.recycle() } }
                }
            } else emptyList()
            VideoInfo(duration, width, height, hashes.joinToString(","))
        } catch (_: Exception) {
            VideoInfo(0L, 0, 0, "")
        } finally {
            runCatching { retriever.release() }
        }
    }

    fun normalize(value: String): String {
        val name = value.substringAfterLast('/').substringAfterLast('\\').substringBeforeLast('.', value)
        return name.lowercase(Locale.ROOT)
            .replace(Regex("\\s*\\(\\d+\\)$"), "")
            .replace(Regex("(?i)(?:[\\s._-]*(?:copy|copie|copia|duplicate|duplicato|dup)(?:[\\s._-]*\\d+)?)$"), "")
            .replace(Regex("[^\\p{L}\\p{N}]"), "")
    }

    private val DOCUMENT_EXTENSIONS = setOf(
        "pdf", "doc", "docx", "odt", "rtf", "txt", "md", "csv", "xls", "xlsx", "ods",
        "ppt", "pptx", "odp", "epub", "mobi", "pages", "numbers", "key", "xml", "json"
    )
}
