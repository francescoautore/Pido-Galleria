package it.pidogalleria.app

import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import java.util.Locale

object GalleryHelper {
    const val SAVED_ALBUM = "Foto e video salvati"

    private val HEX_NAME = Regex("^[0-9a-f]{32}\\.(mp4|mov|webm)$")

    /**
     * Riconosce i video scaricati dai social dal percorso e dal nome del file. È un'euristica:
     * TikTok salva spesso con un nome di 32 caratteri esadecimali, le app di download e i social
     * usano cartelle con il proprio nome. WhatsApp e Telegram sono esclusi di proposito,
     * perché contengono soprattutto video personali ricevuti da contatti.
     */
    fun socialSource(file: MediaFile): String? {
        if (file.kind != "video" && !file.mimeType.startsWith("video/")) return null
        val path = (Uri.parse(file.uri).path ?: file.uri).lowercase(Locale.ROOT)
        val name = file.displayName.lowercase(Locale.ROOT)
        fun has(vararg keys: String) = keys.any { it in path }
        return when {
            has("tiktok", "snaptik", "ssstik", "musically", "musical.ly", "tikmate") || HEX_NAME.matches(name) -> "TikTok"
            has("instagram", "instasave", "insaver", "reels") -> "Instagram"
            has("facebook", "/fb_", "fbdown") -> "Facebook"
            has("snapchat") -> "Snapchat"
            has("twitter", "twdown", "/x_video") -> "X / Twitter"
            has("youtube", "ytdown", "savefrom", "vidmate", "snaptube", "videoder") -> "YouTube e app di download"
            else -> null
        }
    }

    /**
     * Foto e video che la galleria non mostra: non sono nel MediaStore perché stanno in cartelle
     * nascoste o con file .nomedia. Esclude miniature, cache, cestino e immagini minuscole
     * (icone, sticker), che non sono foto vere.
     */
    fun notInGallery(context: Context, media: List<MediaFile>): List<MediaFile> {
        val indexed = HashSet<String>()
        listOf(
            MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL),
            MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
        ).forEach { collection ->
            runCatching {
                context.contentResolver.query(collection, arrayOf(MediaStore.MediaColumns.DATA), null, null, null)?.use { cursor ->
                    while (cursor.moveToNext()) cursor.getString(0)?.let { indexed += it }
                }
            }
        }
        // Se la galleria non risponde non si può dire cosa manca: meglio non proporre nulla.
        if (indexed.isEmpty()) return emptyList()
        return media.filter { file ->
            if (file.kind != "image" && file.kind != "video") return@filter false
            val path = Uri.parse(file.uri).path ?: return@filter false
            if (path in indexed) return@filter false
            val lower = path.lowercase(Locale.ROOT)
            val segments = lower.split('/')
            val junk = segments.any { it in JUNK_FOLDERS || it.startsWith(".trash") } ||
                file.displayName.startsWith(".") ||
                (file.kind == "image" && file.sizeBytes < 30 * 1024)
            !junk
        }.sortedBy { it.displayName.lowercase(Locale.ROOT) }
    }

    data class MoveResult(val moved: List<Pair<MediaFile, File>>, val failed: Int)

    /** Sposta i file nell'album "Foto e video salvati" (Pictures) e li fa indicizzare dalla galleria. */
    fun moveToSavedAlbum(context: Context, files: List<MediaFile>): MoveResult {
        @Suppress("DEPRECATION")
        val target = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), SAVED_ALBUM)
        if (!target.isDirectory && !target.mkdirs()) return MoveResult(emptyList(), files.size)
        val moved = ArrayList<Pair<MediaFile, File>>()
        var failed = 0
        files.forEach { item ->
            val source = Uri.parse(item.uri).path?.let(::File)
            if (source == null || !source.isFile) {
                failed++
                return@forEach
            }
            val destination = uniqueDestination(target, source.name)
            val ok = try {
                source.renameTo(destination) || run {
                    source.inputStream().use { input -> destination.outputStream().use { input.copyTo(it) } }
                    destination.setLastModified(source.lastModified())
                    if (destination.length() == source.length() && source.delete()) {
                        true
                    } else {
                        if (destination.length() != source.length()) destination.delete()
                        false
                    }
                }
            } catch (_: Exception) {
                destination.delete()
                false
            }
            if (ok) moved += item to destination else failed++
        }
        if (moved.isNotEmpty()) {
            MediaScannerConnection.scanFile(context, moved.map { it.second.absolutePath }.toTypedArray(), null, null)
        }
        return MoveResult(moved, failed)
    }

    private fun uniqueDestination(folder: File, name: String): File {
        var candidate = File(folder, name)
        var counter = 1
        val base = name.substringBeforeLast('.', name)
        val extension = name.substringAfterLast('.', "").let { if (it.isEmpty()) "" else ".$it" }
        while (candidate.exists()) {
            candidate = File(folder, "$base ($counter)$extension")
            counter++
        }
        return candidate
    }

    private val JUNK_FOLDERS = setOf(
        ".thumbnails", "thumbnails", ".thumbs", "thumbs", "cache", ".cache", "stickers", ".stickers",
        "wallpaper", "wallpapers", ".trash", "trash", ".recycle", "recycle bin", "lost.dir", ".tmp", "temp", "tmp"
    )
}
