package it.pidogalleria.app

import android.content.Context
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.util.Objects

/**
 * Risultato del confronto salvato su file. Il confronto di decine di migliaia di file richiede
 * minuti: viene fatto in background (anche ad app chiusa) e l'interfaccia legge solo questo file.
 * La "firma" del catalogo dice se il risultato salvato corrisponde ancora ai file indicizzati.
 */
internal object GroupsStore {
    private const val FILE_NAME = "groups-cache.bin"
    private const val VERSION = 2 // 2: screenshot a gruppi da 50
    private val lock = Any()

    class RawGroup(val id: String, val kind: String, val label: String, val type: String, val uris: List<String>)
    class Raw(val signature: Long, val socialUris: List<String>, val editedScreenshots: List<String>, val groups: List<RawGroup>)

    /** Impronta del catalogo, indipendente dall'ordine e dalle spunte "Mantieni". */
    fun signature(media: Collection<MediaFile>): Long {
        var sum = 0L
        var mixed = 0L
        media.forEach { file ->
            val hash = Objects.hash(
                file.uri, file.displayName, file.kind, file.sizeBytes, file.dateAdded, file.durationMs, file.sha256,
                file.perceptualHash, file.audioTitleKey, file.videoHashes, file.videoWidth, file.videoHeight
            ).toLong()
            sum += hash
            mixed = mixed xor (hash * -7046029254386353131L + 0x632BE59BD9B4E019L)
        }
        return sum * 31L + mixed + media.size
    }

    /** Esegue il confronto su tutto il catalogo e lo salva. Restituisce il risultato. */
    suspend fun computeAndSave(context: Context): GroupsResult {
        val media = AppDatabase.get(context).mediaDao().getAll()
        val signature = signature(media)
        val result = buildGroups(media)
        save(context, signature, result)
        return result
    }

    fun save(context: Context, signature: Long, result: GroupsResult) {
        write(
            context,
            Raw(
                signature,
                result.socialUris.toList(),
                result.editedScreenshots.toList(),
                result.groups.map { RawGroup(it.id, it.kind, it.label, it.type.name, it.files.map { file -> file.uri }) }
            )
        )
    }

    fun load(context: Context): Raw? = synchronized(lock) {
        val file = File(context.filesDir, FILE_NAME)
        if (!file.isFile) return null
        runCatching {
            DataInputStream(BufferedInputStream(file.inputStream(), 64 * 1024)).use { input ->
                if (input.readInt() != VERSION) return null
                val signature = input.readLong()
                fun readList(): List<String> = List(input.readInt()) { input.readUTF() }
                val social = readList()
                val edited = readList()
                val groups = List(input.readInt()) {
                    RawGroup(input.readUTF(), input.readUTF(), input.readUTF(), input.readUTF(), readList())
                }
                Raw(signature, social, edited, groups)
            }
        }.getOrNull()
    }

    private fun write(context: Context, raw: Raw) {
        synchronized(lock) { writeLocked(context, raw) }
    }

    private fun writeLocked(context: Context, raw: Raw) {
        val target = File(context.filesDir, FILE_NAME)
        val temp = File(context.filesDir, "$FILE_NAME.tmp")
        DataOutputStream(BufferedOutputStream(temp.outputStream(), 64 * 1024)).use { out ->
            out.writeInt(VERSION)
            out.writeLong(raw.signature)
            fun writeList(list: List<String>) {
                out.writeInt(list.size)
                list.forEach { out.writeUTF(it) }
            }
            writeList(raw.socialUris)
            writeList(raw.editedScreenshots)
            out.writeInt(raw.groups.size)
            raw.groups.forEach { group ->
                out.writeUTF(group.id)
                out.writeUTF(group.kind)
                out.writeUTF(group.label)
                out.writeUTF(group.type)
                writeList(group.uris)
            }
        }
        if (!temp.renameTo(target)) {
            target.delete()
            temp.renameTo(target)
        }
    }

    /**
     * Ricostruisce i gruppi con i file attuali del catalogo. I file che non esistono più vengono
     * tolti; i gruppi rimasti con un solo file spariscono (tranne screenshot e video dei social).
     */
    fun resolve(raw: Raw, media: List<MediaFile>): GroupsResult {
        val byUri = HashMap<String, MediaFile>(media.size * 2)
        media.forEach { byUri[it.uri] = it }
        val groups = raw.groups.mapNotNull { group ->
            val type = runCatching { GroupType.valueOf(group.type) }.getOrNull() ?: return@mapNotNull null
            val files = group.uris.mapNotNull { byUri[it] }
            val minimum = if (type == GroupType.SCREENSHOTS || type == GroupType.SOCIAL_VIDEOS) 1 else 2
            // I file delle app di note (Samsung Notes, Keep, …) non si mescolano con gli altri:
            // un gruppo misto diventa due gruppi separati.
            val (notes, others) = files.partition { GalleryHelper.isNote(it) }
            listOfNotNull(
                others.takeIf { it.size >= minimum }?.let { MediaGroup(group.id, group.kind, group.label, it, type) },
                notes.takeIf { it.size >= minimum }?.let {
                    MediaGroup(if (others.isEmpty()) group.id else "${group.id}~note", group.kind, group.label, it, type)
                }
            )
        }.flatten()
        return GroupsResult(
            groups,
            raw.socialUris.filterTo(HashSet()) { it in byUri },
            raw.editedScreenshots.filterTo(HashSet()) { it in byUri }
        )
    }

    /**
     * Aggiorna il risultato salvato dopo eliminazioni o spostamenti fatti dall'app, così non serve
     * rifare tutto il confronto. Va chiamato prima di aggiornare il catalogo nel database.
     * [renamed]: vecchio uri -> (nuovo uri, nuovo nome).
     */
    suspend fun applyChanges(context: Context, removed: Set<String>, renamed: Map<String, Pair<String, String>> = emptyMap()) {
        if (removed.isEmpty() && renamed.isEmpty()) return
        val raw = load(context) ?: return
        val current = AppDatabase.get(context).mediaDao().getAll()
        val wasUpToDate = raw.signature == signature(current)
        val expected = current.mapNotNull { file ->
            when {
                file.uri in removed -> null
                file.uri in renamed -> renamed.getValue(file.uri).let { (uri, name) -> file.copy(uri = uri, displayName = name) }
                else -> file
            }
        }
        fun map(list: List<String>) = list.mapNotNull { uri -> if (uri in removed) null else renamed[uri]?.first ?: uri }
        write(
            context,
            Raw(
                // Se il risultato era già vecchio resta tale: verrà rifatto il confronto.
                if (wasUpToDate) signature(expected) else raw.signature,
                map(raw.socialUris),
                map(raw.editedScreenshots),
                raw.groups.map { RawGroup(it.id, it.kind, it.label, it.type, map(it.uris)) }
            )
        )
    }
}
