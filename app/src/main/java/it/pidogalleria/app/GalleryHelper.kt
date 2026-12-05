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
    /** Album in cui finiscono le immagini con password, dati di account e documenti. */
    const val CHECK_ALBUM = "Controllare"
    /** Cartella (in Musica) per gli audio da tenere che l'utente sceglie di raccogliere. */
    const val AUDIO_ALBUM = "Audio salvati"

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

    enum class SourceKind { MESSAGING, SOCIAL, CAMERA, GALLERY, DOWNLOAD, NOTES, OTHER }

    /**
     * App di note da cui proviene il file (Samsung Notes, Google Keep, ColorNote, OneNote, …),
     * dedotta da cartella, nome del pacchetto ed estensione. Null se non è un file di note.
     */
    fun noteAppOf(file: MediaFile): String? {
        val path = (Uri.parse(file.uri).path ?: file.uri).lowercase(Locale.ROOT)
        val segments = path.split('/')
        val folders = segments.dropLast(1)
        val name = segments.lastOrNull().orEmpty()
        fun has(vararg keys: String) = keys.any { it in path }
        return when {
            has("samsung notes", "samsungnotes", "samsung_notes", "com.samsung.android.app.notes", "/snote", "s note", "s-note", "snotes") ||
                name.startsWith("samsung notes") || name.startsWith("samsungnotes") ||
                name.substringAfterLast('.', "") in setOf("sdoc", "sdocx", "spd", "snb") -> "Samsung Notes"
            has("com.google.android.keep", "google keep", "googlekeep") || folders.contains("keep") || name.startsWith("keep_") -> "Google Keep"
            has("colornote", "com.socialnmobile") -> "ColorNote"
            has("onenote") || name.substringAfterLast('.', "") in setOf("one", "onepkg") -> "OneNote"
            has("evernote") || name.endsWith(".enex") -> "Evernote"
            has("notability", "noteshelf", "goodnotes", "squid", "nebo", "simplenote", "notesmaster") -> "App di note"
            folders.any { it == "notes" || it == "note" || it == "notebook" || it == "notebooks" || it == "memo" || it == "memos" || it == "quick note" } -> "Note"
            else -> null
        }
    }

    fun isNote(file: MediaFile): Boolean = noteAppOf(file) != null

    /** Audio di WhatsApp (anche Business): vocali e audio ricevuti o inviati. */
    fun isWhatsAppAudio(file: MediaFile): Boolean =
        file.kind == "audio" && "whatsapp" in (Uri.parse(file.uri).path ?: file.uri).lowercase(Locale.ROOT)
    data class Source(val label: String, val kind: SourceKind)

    /**
     * Provenienza del file, dedotta dal percorso: app di messaggistica, social, fotocamera,
     * screenshot, download, galleria (foto e video visibili nella galleria) o altra cartella.
     */
    fun sourceOf(file: MediaFile, inGallery: Boolean): Source {
        val path = (Uri.parse(file.uri).path ?: file.uri).lowercase(Locale.ROOT)
        val segments = path.split('/')
        fun has(vararg keys: String) = keys.any { it in path }
        val social = socialSource(file)
        val note = noteAppOf(file)
        return when {
            note != null -> Source("Note · $note", SourceKind.NOTES)
            has("whatsapp") -> Source("WhatsApp", SourceKind.MESSAGING)
            has("telegram") -> Source("Telegram", SourceKind.MESSAGING)
            has("signal") && has("/signal") -> Source("Signal", SourceKind.MESSAGING)
            has("messenger") -> Source("Messenger", SourceKind.MESSAGING)
            social != null -> Source(social, SourceKind.SOCIAL)
            has("instagram") -> Source("Instagram", SourceKind.SOCIAL)
            has("facebook") -> Source("Facebook", SourceKind.SOCIAL)
            has("snapchat") -> Source("Snapchat", SourceKind.SOCIAL)
            has("tiktok") -> Source("TikTok", SourceKind.SOCIAL)
            has("twitter") -> Source("X / Twitter", SourceKind.SOCIAL)
            "screenshots" in segments || "screenrecorder" in segments || "screen recordings" in segments -> Source("Screenshot", SourceKind.CAMERA)
            segments.contains("dcim") && (segments.contains("camera") || segments.contains("100andro") || segments.contains("100media")) -> Source("Fotocamera", SourceKind.CAMERA)
            "download" in segments || "downloads" in segments -> Source("Download", SourceKind.DOWNLOAD)
            (file.kind == "image" || file.kind == "video") && inGallery -> Source("Galleria", SourceKind.GALLERY)
            (file.kind == "image" || file.kind == "video") -> Source("Fuori galleria", SourceKind.OTHER)
            else -> {
                val folder = path.substringBeforeLast('/').substringAfterLast('/').ifBlank { "memoria" }
                Source("Altro · $folder", SourceKind.OTHER)
            }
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
            // I file appena spostati nell'album potrebbero non essere ancora indicizzati dalla galleria.
            if (segments.contains(SAVED_ALBUM.lowercase(Locale.ROOT)) || segments.contains(CHECK_ALBUM.lowercase(Locale.ROOT))) return@filter false
            val junk = segments.any { it in JUNK_FOLDERS || it.startsWith(".trash") } ||
                file.displayName.startsWith(".") ||
                (file.kind == "image" && file.sizeBytes < 30 * 1024)
            !junk
        }.sortedBy { it.displayName.lowercase(Locale.ROOT) }
    }

    data class MoveResult(val moved: List<Pair<MediaFile, File>>, val failed: Int)

    /** Sposta i file nell'album "Foto e video salvati" (Pictures) e li fa indicizzare dalla galleria. */
    fun moveToSavedAlbum(context: Context, files: List<MediaFile>): MoveResult = moveToAlbum(context, files, SAVED_ALBUM)

    /** Sposta i file in un album (di default nella cartella Immagini) e li fa indicizzare. */
    fun moveToAlbum(context: Context, files: List<MediaFile>, album: String, baseDirectory: String = Environment.DIRECTORY_PICTURES): MoveResult {
        @Suppress("DEPRECATION")
        val target = File(Environment.getExternalStoragePublicDirectory(baseDirectory), album)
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
            if (moveFile(source, destination)) moved += item to destination else failed++
        }
        if (moved.isNotEmpty()) {
            MediaScannerConnection.scanFile(
                context, (moved.map { it.second.absolutePath } + moved.mapNotNull { Uri.parse(it.first.uri).path }).toTypedArray(), null, null
            )
        }
        return MoveResult(moved, failed)
    }

    /**
     * Sposta i file e aggiorna subito catalogo e risultato del confronto, così non serve una
     * nuova scansione. Usato sia dall'app sia dai lavori in background.
     */
    suspend fun moveAndRecord(context: Context, files: List<MediaFile>, album: String, baseDirectory: String = Environment.DIRECTORY_PICTURES): MoveResult {
        val result = moveToAlbum(context, files, album, baseDirectory)
        recordMoves(context, result.moved.associate { (item, destination) -> item.uri to destination })
        return result
    }

    /** Rimette un file nella cartella da cui era stato spostato. Restituisce il nuovo file o null. */
    suspend fun restore(context: Context, file: MediaFile, originalPath: String): File? {
        val source = Uri.parse(file.uri).path?.let(::File) ?: return null
        if (!source.isFile) return null
        val original = File(originalPath)
        val folder = original.parentFile ?: return null
        if (!folder.isDirectory && !folder.mkdirs()) return null
        val destination = if (original.exists()) uniqueDestination(folder, original.name) else original
        if (!moveFile(source, destination)) return null
        MediaScannerConnection.scanFile(context, arrayOf(destination.absolutePath, source.absolutePath), null, null)
        recordMoves(context, mapOf(file.uri to destination))
        return destination
    }

    fun isInAudioAlbum(file: MediaFile): Boolean =
        AUDIO_ALBUM.lowercase(Locale.ROOT) in (Uri.parse(file.uri).path ?: "").lowercase(Locale.ROOT).split('/')

    /**
     * Rinomina un file nella sua cartella (l'estensione resta quella originale).
     * Restituisce il nuovo file oppure un messaggio d'errore.
     */
    suspend fun rename(context: Context, file: MediaFile, newName: String): Pair<File?, String?> {
        val source = Uri.parse(file.uri).path?.let(::File) ?: return null to "File non trovato"
        if (!source.isFile) return null to "File non trovato"
        val extension = source.name.substringAfterLast('.', "")
        var clean = newName.trim().replace(Regex("[\\\\/:*?\"<>|\\n\\r\\t]"), "_").trim('.', ' ')
        if (clean.isEmpty()) return null to "Scrivi un nome"
        if (extension.isNotEmpty() && !clean.lowercase(Locale.ROOT).endsWith(".${extension.lowercase(Locale.ROOT)}")) clean = "$clean.$extension"
        if (clean == source.name) return source to null
        val destination = File(source.parentFile, clean)
        if (destination.exists()) return null to "Esiste già un file con questo nome"
        if (!source.renameTo(destination)) return null to "Impossibile rinominare il file"
        MediaScannerConnection.scanFile(context, arrayOf(destination.absolutePath, source.absolutePath), null, null)
        recordMoves(context, mapOf(file.uri to destination))
        runCatching { ChildVoiceStore.rename(context, file.uri, Uri.fromFile(destination).toString()) }
        return destination to null
    }

    private suspend fun recordMoves(context: Context, moves: Map<String, File>) {
        if (moves.isEmpty()) return
        val renamed = moves.mapValues { (_, destination) -> Uri.fromFile(destination).toString() to destination.name }
        // Prima il risultato del confronto, poi il catalogo: così non serve rifare il confronto.
        runCatching { GroupsStore.applyChanges(context, removed = emptySet(), renamed = renamed) }
        val dao = AppDatabase.get(context).mediaDao()
        renamed.forEach { (old, value) -> runCatching { dao.moveUri(old, value.first, value.second) } }
    }

    private fun moveFile(source: File, destination: File): Boolean = try {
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
