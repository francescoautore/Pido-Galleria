package it.pidogalleria.app

import android.net.Uri
import java.util.Locale

// Confronto del catalogo: raggruppa copie identiche, foto/video/audio simili, screenshot,
// video dei social e file con nomi simili. Usato sia dall'interfaccia sia dai worker in background.

internal enum class GroupType { EXACT, SIMILAR_PHOTO, SIMILAR_VIDEO, SIMILAR_AUDIO, SIMILAR_NAME, SOCIAL_VIDEOS, SCREENSHOTS }

internal data class MediaGroup(
    val id: String,
    val kind: String,
    val label: String,
    val files: List<MediaFile>,
    val type: GroupType
) {
    val keepAllByDefault: Boolean get() = type == GroupType.SIMILAR_NAME
    val largestUri: String? = files.maxByOrNull { it.sizeBytes }?.uri
    val totalBytes: Long = files.sumOf { it.sizeBytes }
}

internal data class GroupsResult(
    val groups: List<MediaGroup>,
    val socialUris: Set<String>,
    /** Screenshot modificati (frecce, scritte, ritagli): non vengono spuntati. */
    val editedScreenshots: Set<String> = emptySet()
)

internal const val SCREENSHOTS_PER_GROUP = 30

internal fun buildGroups(media: List<MediaFile>): GroupsResult {
    val socialUris = media.filter { GalleryHelper.socialSource(it) != null }.mapTo(HashSet()) { it.uri }
    val result = mutableListOf<MediaGroup>()
    val used = mutableSetOf<String>()
    media.filter { it.sha256.isNotBlank() && it.sizeBytes > 0 }.groupBy { it.sha256 }.values.filter { it.size > 1 }.forEach { matches ->
        val kind = matches.map { it.kind }.distinct().singleOrNull() ?: "file"
        // Ordine cronologico: la copia più recente in alto.
        val chronological = matches.sortedWith(compareByDescending<MediaFile> { it.dateAdded }.thenBy { it.displayName.lowercase(Locale.ROOT) })
        result += MediaGroup("exact-${matches.first().sha256}", kind, "Copie identiche", chronological, GroupType.EXACT)
        used += matches.map { it.uri }
    }

    // Gli screenshot hanno una categoria a parte: niente confronto "foto simili" (le schermate
    // della stessa app si somigliano tutte).
    val screenshots = media.filter { it.kind == "image" && isScreenshot(it) }
    val screenshotUris = screenshots.mapTo(HashSet()) { it.uri }
    val remainingImages = media.filter { it.kind == "image" && it.uri !in used && it.uri !in screenshotUris }
    val imageTree = PerceptualHashTree()
    remainingImages.forEach { item -> item.perceptualHash?.let { imageTree.add(it, item) } }
    imageTree.groups().filter { it.size > 1 }.forEachIndexed { index, group ->
        result += MediaGroup("photo-similar-$index-${group.first().uri.hashCode()}", "image", "Foto visivamente simili", group, GroupType.SIMILAR_PHOTO)
        used += group.map { it.uri }
    }

    // Video simili: durata quasi uguale e fotogrammi al 25%, 50% e 75% visivamente uguali.
    val remainingVideos = media.filter { it.kind == "video" && it.uri !in used && it.durationMs > 0 && !it.videoHashes.isNullOrBlank() }
        .sortedBy { it.durationMs }
    val videoHashes = remainingVideos.map { video -> video.videoHashes!!.split(',').mapNotNull { it.toLongOrNull() } }
    val videoParents = IntArray(remainingVideos.size) { it }
    fun videoRoot(index: Int): Int {
        var current = index
        while (videoParents[current] != current) {
            videoParents[current] = videoParents[videoParents[current]]
            current = videoParents[current]
        }
        return current
    }
    for (i in remainingVideos.indices) {
        val base = remainingVideos[i].durationMs
        val tolerance = maxOf(1500L, (base * 0.03).toLong())
        var j = i + 1
        while (j < remainingVideos.size && remainingVideos[j].durationMs - base <= tolerance) {
            val a = videoHashes[i]
            val b = videoHashes[j]
            if (a.size == b.size && a.isNotEmpty()) {
                val distances = a.indices.map { java.lang.Long.bitCount(a[it] xor b[it]) }
                if (distances.average() <= 10.0 && distances.max() <= 16) {
                    val ri = videoRoot(i)
                    val rj = videoRoot(j)
                    if (ri != rj) videoParents[rj] = ri
                }
            }
            j++
        }
    }
    remainingVideos.indices.groupBy { videoRoot(it) }.values.filter { it.size > 1 }.forEach { indexes ->
        val group = indexes.map { remainingVideos[it] }
        result += MediaGroup("video-similar-${group.first().uri.hashCode()}", "video", "Video visivamente simili", group, GroupType.SIMILAR_VIDEO)
        used += group.map { it.uri }
    }

    val remainingAudio = media.filter { it.kind == "audio" && it.uri !in used }
    val audioByTitle = remainingAudio.filter { it.audioTitleKey.isNotBlank() && it.durationMs > 0 }.groupBy { it.audioTitleKey }
    audioByTitle.values.forEach { sameTitle ->
        val clusters = mutableListOf<MutableList<MediaFile>>()
        sameTitle.sortedBy { it.durationMs }.forEach { item ->
            val cluster = clusters.firstOrNull { group ->
                val base = group.first().durationMs
                kotlin.math.abs(item.durationMs - base) <= maxOf(1500L, (base * 0.02).toLong())
            }
            if (cluster != null) cluster += item else clusters += mutableListOf(item)
        }
        clusters.filter { it.size > 1 }.forEachIndexed { index, group ->
            result += MediaGroup("audio-similar-${sameTitle.first().audioTitleKey.hashCode()}-$index-${group.first().uri.hashCode()}", "audio", "Audio probabilmente simili", group, GroupType.SIMILAR_AUDIO)
            used += group.map { it.uri }
        }
    }

    // Screenshot non già tra le copie identiche: dal più recente, a gruppi di 30.
    val remainingScreenshots = screenshots.filter { it.uri !in used }.sortedByDescending { it.dateAdded }
    val editedScreenshots = findEditedScreenshots(screenshots)
    remainingScreenshots.chunked(SCREENSHOTS_PER_GROUP).forEachIndexed { index, chunk ->
        val from = index * SCREENSHOTS_PER_GROUP + 1
        result += MediaGroup(
            "screenshots-$index",
            "image",
            "Screenshot ${from}–${from + chunk.size - 1} di ${remainingScreenshots.size}",
            chunk,
            GroupType.SCREENSHOTS
        )
        used += chunk.map { it.uri }
    }

    // Video scaricati dai social non già in altri gruppi: un gruppo per provenienza, tutti spuntati.
    media.filter { it.uri in socialUris && it.uri !in used }
        .groupBy { GalleryHelper.socialSource(it) ?: "Social" }
        .forEach { (source, videos) ->
            result += MediaGroup("social-$source", "video", "Video scaricati da $source", videos.sortedByDescending { it.dateAdded }, GroupType.SOCIAL_VIDEOS)
            used += videos.map { it.uri }
        }

    // Il confronto per nome vale solo per documenti, audio e altri file: per foto e video
    // conta il contenuto visivo, e nomi tipo IMG_0001/IMG_0002 sono foto diverse.
    result += similarNameGroups(media.filter { it.uri !in used && it.kind != "image" && it.kind != "video" })
    // Le chiavi della LazyColumn devono essere uniche, altrimenti l'app si chiude.
    val seenIds = HashSet<String>()
    val unique = result.mapIndexed { index, group -> if (seenIds.add(group.id)) group else group.copy(id = "${group.id}-$index") }
    val sorted = unique.sortedWith(
        compareBy<MediaGroup> {
            when (it.kind) {
                "image" -> 0
                "video" -> 1
                "audio" -> 2
                "document" -> 3
                else -> 4
            }
        }.thenBy { if (it.type == GroupType.SCREENSHOTS) 1 else 0 }
            .thenBy { if (it.type == GroupType.SCREENSHOTS) it.id.substringAfter("screenshots-").toIntOrNull() ?: 0 else 0 }
            .thenBy { it.label }
    )
    return GroupsResult(sorted, socialUris, editedScreenshots)
}

internal fun isScreenshot(file: MediaFile): Boolean {
    val path = (Uri.parse(file.uri).path ?: file.uri).lowercase(Locale.ROOT)
    val name = file.displayName.lowercase(Locale.ROOT)
    return path.split('/').any { it == "screenshots" || it == "screenshot" || it == "schermate" } ||
        name.startsWith("screenshot") || name.startsWith("schermata")
}

private val EDIT_NAME_HINT = Regex("(edit|modific|markup|annot|disegn|ritaglio|crop)|(_\\d{1,2}|\\(\\d+\\)|~\\d+)$")
private val EDITOR_SOFTWARE = listOf("editor", "markup", "snapseed", "photoshop", "lightroom", "picsart", "canva", "gimp", "pixlr", "polarr")

/**
 * Screenshot modificati (frecce, scritte, ritagli). In caso di dubbio lo screenshot è
 * considerato modificato e quindi tenuto:
 * - esiste una versione quasi identica più vecchia: quella più recente è la copia annotata;
 * - il nome contiene segni di modifica (edit, markup, _1, (1), ~2…);
 * - i metadati EXIF indicano un editor di foto.
 */
private fun findEditedScreenshots(screenshots: List<MediaFile>): Set<String> {
    val edited = HashSet<String>()
    screenshots.forEach { file ->
        val base = file.displayName.substringBeforeLast('.').lowercase(Locale.ROOT)
        if (EDIT_NAME_HINT.containsMatchIn(base)) edited += file.uri
    }
    val hashed = screenshots.filter { it.perceptualHash != null }.sortedBy { it.dateAdded }
    for (i in hashed.indices) {
        for (j in i + 1 until hashed.size) {
            val older = hashed[i]
            val newer = hashed[j]
            if (older.sha256 == newer.sha256) continue
            if (java.lang.Long.bitCount(older.perceptualHash!! xor newer.perceptualHash!!) <= 4) edited += newer.uri
        }
    }
    screenshots.filter { it.uri !in edited }.forEach { file ->
        val path = Uri.parse(file.uri).path ?: return@forEach
        val software = runCatching {
            androidx.exifinterface.media.ExifInterface(path).getAttribute(androidx.exifinterface.media.ExifInterface.TAG_SOFTWARE)
        }.getOrNull()?.lowercase(Locale.ROOT).orEmpty()
        if (EDITOR_SOFTWARE.any { it in software }) edited += file.uri
    }
    return edited
}

private fun similarNameGroups(items: List<MediaFile>): List<MediaGroup> {
    val result = mutableListOf<MediaGroup>()
    val byFolder = items.filter { MediaScanner.normalize(it.displayName).length >= 5 }
        .groupBy { Uri.parse(it.uri).path?.substringBeforeLast('/') ?: it.uri }
    byFolder.forEach { (folder, files) ->
        val byKey = files.groupBy { MediaScanner.normalize(it.displayName) }.toSortedMap()
        val entries = byKey.entries.toList()
        val parents = IntArray(entries.size) { it }
        fun root(index: Int): Int {
            var current = index
            while (parents[current] != current) {
                parents[current] = parents[parents[current]]
                current = parents[current]
            }
            return current
        }
        fun join(a: Int, b: Int) {
            val ra = root(a)
            val rb = root(b)
            if (ra != rb) parents[rb] = ra
        }

        for (i in entries.indices) {
            val stop = minOf(entries.size, i + 81)
            for (j in i + 1 until stop) {
                if (namesAreSimilar(entries[i].key, entries[j].key)) join(i, j)
            }
        }

        entries.indices.groupBy { root(it) }.values.forEach { indexes ->
            val group = indexes.flatMap { entries[it].value }.sortedBy { it.displayName.lowercase(Locale.ROOT) }
            if (group.size > 1) {
                val kind = group.map { it.kind }.distinct().singleOrNull() ?: "file"
                result += MediaGroup(
                    id = "name-similar-${folder.hashCode()}-${group.first().uri.hashCode()}",
                    kind = kind,
                    label = "Nomi di file molto simili",
                    files = group,
                    type = GroupType.SIMILAR_NAME
                )
            }
        }
    }
    return result
}

private fun namesAreSimilar(first: String, second: String): Boolean {
    if (first == second || minOf(first.length, second.length) < 5) return false
    val maxLength = maxOf(first.length, second.length)
    val maximumDifference = maxOf(1, (maxLength * 0.18f).toInt())
    if (kotlin.math.abs(first.length - second.length) > maximumDifference) return false
    val distance = levenshteinDistance(first, second, maximumDifference)
    return distance <= maximumDifference && 1f - distance.toFloat() / maxLength >= 0.82f
}

private fun levenshteinDistance(first: String, second: String, limit: Int): Int {
    var previous = IntArray(second.length + 1) { it }
    for (i in first.indices) {
        val current = IntArray(second.length + 1)
        current[0] = i + 1
        var rowMinimum = current[0]
        for (j in second.indices) {
            current[j + 1] = minOf(
                current[j] + 1,
                previous[j + 1] + 1,
                previous[j] + if (first[i] == second[j]) 0 else 1
            )
            rowMinimum = minOf(rowMinimum, current[j + 1])
        }
        if (rowMinimum > limit) return limit + 1
        previous = current
    }
    return previous[second.length]
}

internal class PerceptualHashTree {
    private data class Node(val hash: Long, val files: MutableList<MediaFile> = mutableListOf(), val children: MutableMap<Int, Node> = mutableMapOf())
    private var root: Node? = null
    private val clusters = mutableListOf<MutableList<MediaFile>>()

    fun add(hash: Long, item: MediaFile) {
        val match = find(root, hash)
        if (match != null) {
            match.files += item
            return
        }
        var node = root
        if (node == null) {
            val created = Node(hash, mutableListOf(item))
            root = created
            clusters += created.files
            return
        }
        var current: Node = node
        while (true) {
            val distance = java.lang.Long.bitCount(hash xor current.hash)
            if (distance <= 9) {
                current.files += item
                return
            }
            val child = current.children[distance]
            if (child == null) {
                val created = Node(hash, mutableListOf(item))
                current.children[distance] = created
                clusters += created.files
                return
            }
            current = child
        }
    }

    private fun find(node: Node?, hash: Long): Node? {
        if (node == null) return null
        val distance = java.lang.Long.bitCount(hash xor node.hash)
        if (distance <= 9) return node
        val lower = maxOf(0, distance - 9)
        val upper = minOf(64, distance + 9)
        for (edge in lower..upper) {
            val found = find(node.children[edge], hash)
            if (found != null) return found
        }
        return null
    }

    fun groups(): List<MutableList<MediaFile>> = clusters
}
