package it.pidogalleria.app

import android.content.Intent
import android.media.MediaPlayer
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.InsertDriveFile
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import coil.compose.AsyncImage
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import coil.Coil
import coil.ImageLoader
import coil.decode.VideoFrameDecoder
import kotlinx.coroutines.ensureActive
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedButton
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import java.util.Locale
import java.io.File

private val Sage = Color(0xFF386B55)
private val Paper = Color(0xFFF4F2EB)
private val Ink = Color(0xFF20251F)
private val Muted = Color(0xFF6D746D)
internal val DeleteRed = Color(0xFFC62828)

class MainActivity : ComponentActivity() {
    private lateinit var db: AppDatabase
    private var player: MediaPlayer? = null
    private var resumeHandler: (() -> Unit)? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        db = AppDatabase.get(this)
        // Miniature anche per i video (primo fotogramma).
        Coil.setImageLoader(ImageLoader.Builder(this).components { add(VideoFrameDecoder.Factory()) }.build())
        lifecycleScope.launch(Dispatchers.IO) { runCatching { db.photoStatsDao().deleteOrphans() } }
        setContent {
            // I flow vanno creati una sola volta: ricrearli a ogni ricomposizione riavvia la query
            // su tutto il catalogo. I flag "Mantieni" sono osservati a parte, così una spunta non
            // costringe a ricalcolare tutti i gruppi.
            val mediaFlow = remember {
                db.mediaDao().observeAll()
                    .map { list -> list.map { if (it.keepForNow == null) it else it.copy(keepForNow = null) } }
                    .distinctUntilChanged()
                    .flowOn(Dispatchers.Default)
            }
            val keepFlagsFlow = remember {
                db.mediaDao().observeKeepFlags().map { flags -> flags.associate { it.uri to it.keepForNow } }
            }
            val statsFlow = remember {
                db.photoStatsDao().observeAll().map { list -> list.associateBy { it.uri } }.flowOn(Dispatchers.Default)
            }
            val allMedia by mediaFlow.collectAsState(initial = null)
            val photoStats by statsFlow.collectAsState(initial = emptyMap())
            val keepFlags by keepFlagsFlow.collectAsState(initial = emptyMap())
            var scanning by remember { mutableStateOf(false) }
            var lastScanText by remember { mutableStateOf("Nessuna scansione ancora") }
            var progressFraction by remember { mutableStateOf(0f) }
            var progressCurrent by remember { mutableStateOf(0) }
            var progressTotal by remember { mutableStateOf(0) }
            var progressStage by remember { mutableStateOf("Pronto") }
            val prefs = remember { getSharedPreferences("scan", MODE_PRIVATE) }
            var hasFullAccess by remember { mutableStateOf(MediaScanner.hasStorageAccess(this@MainActivity)) }
            var showAccessRationale by remember { mutableStateOf(false) }
            var scanAfterAccessGrant by remember { mutableStateOf(false) }
            LaunchedEffect(Unit) {
                while (true) {
                    scanning = prefs.getBoolean("running", false)
                    val time = prefs.getLong("last_scan", 0L)
                    val error = prefs.getString("last_error", null)
                    progressFraction = prefs.getFloat("progress_fraction", 0f).coerceIn(0f, 1f)
                    progressCurrent = prefs.getInt("progress_current", 0)
                    progressTotal = prefs.getInt("progress_total", 0)
                    progressStage = prefs.getString("progress_stage", "Pronto") ?: "Pronto"
                    lastScanText = when {
                        error != null -> "Errore scansione: $error"
                        time > 0L -> "Ultima scansione: ${java.text.SimpleDateFormat("dd/MM, HH:mm", Locale.ITALY).format(java.util.Date(time))} · ${prefs.getInt("last_count", 0)} file"
                        else -> "Nessuna scansione ancora"
                    }
                    delay(400)
                }
            }
            // Foto e video presenti sul telefono ma non visibili nella galleria.
            val hiddenMedia by produceState<List<MediaFile>>(initialValue = emptyList(), allMedia) {
                val current = allMedia
                value = if (current == null) emptyList() else withContext(Dispatchers.IO) {
                    runCatching { GalleryHelper.notInGallery(this@MainActivity, current) }.getOrDefault(emptyList())
                }
            }
            var showMoveConfirm by remember { mutableStateOf(false) }
            var pendingScope by remember { mutableStateOf("") }
            var backgroundEnabled by remember { mutableStateOf(prefs.getBoolean("background_enabled", false)) }
            var showDeleteConfirm by remember { mutableStateOf(false) }
            var pendingItems by remember { mutableStateOf(emptyList<MediaFile>()) }
            DisposableEffect(Unit) {
                resumeHandler = {
                    hasFullAccess = MediaScanner.hasStorageAccess(this@MainActivity)
                    if (scanAfterAccessGrant) {
                        scanAfterAccessGrant = false
                        if (hasFullAccess) {
                            ScanWorker.scanNow(this@MainActivity)
                            scanning = true
                            Toast.makeText(this@MainActivity, "Accesso concesso: scansione avviata", Toast.LENGTH_SHORT).show()
                        } else {
                            Toast.makeText(this@MainActivity, "Per scansionare attiva ‘Consenti accesso a tutti i file’", Toast.LENGTH_LONG).show()
                        }
                    }
                }
                onDispose { resumeHandler = null }
            }

            val openStorageSettings = {
                scanAfterAccessGrant = true
                try {
                    startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION).apply {
                        data = Uri.parse("package:$packageName")
                    })
                } catch (_: Exception) {
                    try {
                        startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
                    } catch (_: Exception) {
                        scanAfterAccessGrant = false
                        Toast.makeText(this@MainActivity, "Impossibile aprire le impostazioni di accesso ai file", Toast.LENGTH_LONG).show()
                    }
                }
            }
            val startScan = {
                ScanWorker.scanNow(this@MainActivity)
                scanning = true
                Toast.makeText(this@MainActivity, "Scansione avviata", Toast.LENGTH_SHORT).show()
            }

            MaterialTheme(colorScheme = MaterialTheme.colorScheme.copy(primary = Sage, background = Paper, surface = Color.White, onBackground = Ink, onSurface = Ink)) {
                PidoScreen(
                    media = allMedia,
                    keepFlags = keepFlags,
                    photoStats = photoStats,
                    hiddenMedia = hiddenMedia,
                    onMoveHiddenClick = { showMoveConfirm = true },
                    onAnalyzePhotos = { files, onProgress -> analyzePhotos(files, true, onProgress) },
                    scanning = scanning,
                    lastScanText = lastScanText,
                    backgroundEnabled = backgroundEnabled,
                    hasAccess = hasFullAccess,
                    progressFraction = progressFraction,
                    progressCurrent = progressCurrent,
                    progressTotal = progressTotal,
                    progressStage = progressStage,
                    onScan = { if (hasFullAccess) startScan() else showAccessRationale = true },
                    onRequestAccess = { showAccessRationale = true },
                    onBackgroundChange = { enabled ->
                        if (enabled && !hasFullAccess) {
                            showAccessRationale = true
                        } else {
                            backgroundEnabled = enabled
                            prefs.edit().putBoolean("background_enabled", enabled).apply()
                            ScanWorker.setBackgroundEnabled(this@MainActivity, enabled)
                        }
                    },
                    onKeepChange = { file, keep -> lifecycleScope.launch { db.mediaDao().setKeep(file.uri, keep) } },
                    onPlay = { file -> playAudio(Uri.parse(file.uri)) },
                    onDeleteClick = { selected, scope -> pendingItems = selected; pendingScope = scope; showDeleteConfirm = true }
                )
            }
            if (showDeleteConfirm) {
                AlertDialog(
                    onDismissRequest = { showDeleteConfirm = false },
                    title = { Text("Conferma eliminazione") },
                    text = { Text("$pendingScope: ${pendingItems.size} file spuntati per l’eliminazione. Il resto non viene toccato e i file senza spunta rossa sono esclusi. Verranno eliminati solo dopo questa conferma.") },
                    confirmButton = {
                        TextButton(onClick = {
                            showDeleteConfirm = false
                            deleteSelectedFiles(pendingItems)
                        }) { Text("Continua") }
                    },
                    dismissButton = { TextButton(onClick = { showDeleteConfirm = false }) { Text("Annulla") } }
                )
            }
            if (showMoveConfirm) {
                AlertDialog(
                    onDismissRequest = { showMoveConfirm = false },
                    title = { Text("Mettere in galleria?") },
                    text = { Text("${hiddenMedia.size} foto e video non compaiono nella galleria perché stanno in cartelle nascoste. Verranno spostati nell’album “${GalleryHelper.SAVED_ALBUM}” (cartella Immagini) e diventeranno visibili. Le app che li avevano salvati non li troveranno più nella cartella originale.") },
                    confirmButton = {
                        TextButton(onClick = {
                            showMoveConfirm = false
                            moveToGallery(hiddenMedia)
                        }) { Text("Sposta in galleria") }
                    },
                    dismissButton = { TextButton(onClick = { showMoveConfirm = false }) { Text("Annulla") } }
                )
            }
            if (showAccessRationale) {
                AlertDialog(
                    onDismissRequest = { showAccessRationale = false },
                    title = { Text("Accesso alla memoria condivisa") },
                    text = { Text("Per confrontare foto, audio, documenti e altri file, Android deve autorizzare Pido Galleria ad accedere ai file nello spazio condiviso. I contenuti e le impronte restano sul telefono. Le cartelle private delle altre app non sono accessibili. Nelle Impostazioni attiva ‘Consenti accesso a tutti i file’; puoi anche annullare.") },
                    confirmButton = {
                        TextButton(onClick = { showAccessRationale = false; openStorageSettings() }) { Text("Apri impostazioni") }
                    },
                    dismissButton = { TextButton(onClick = { showAccessRationale = false }) { Text("Non ora") } }
                )
            }
        }
    }

    /**
     * Calcola definizione (e volti, se richiesto) delle foto indicate, saltando quelle già analizzate
     * e non modificate. Salva a blocchi così le spunte consigliate si aggiornano durante l'analisi.
     */
    private suspend fun analyzePhotos(files: List<MediaFile>, withFaces: Boolean, onProgress: (Int, Int) -> Unit) = withContext(Dispatchers.Default) {
        val dao = db.photoStatsDao()
        val existing = dao.getAll().associateBy { it.uri }
        val todo = files.filter { file ->
            val stats = existing[file.uri]
            stats == null || !stats.matches(file) || (withFaces && !stats.facesAnalyzed)
        }
        if (todo.isEmpty()) return@withContext
        val detector = if (withFaces) PhotoAnalyzer.createFaceDetector() else null
        try {
            val buffer = ArrayList<PhotoStats>()
            todo.forEachIndexed { index, file ->
                ensureActive()
                val path = Uri.parse(file.uri).path
                if (path != null) {
                    val old = existing[file.uri]?.takeIf { it.matches(file) }
                    val quality = if (old != null) PhotoAnalyzer.Quality(old.width, old.height, old.sharpness) else PhotoAnalyzer.quality(path)
                    val faces = when {
                        detector != null -> PhotoAnalyzer.faces(detector, path)
                        old != null && old.facesAnalyzed -> PhotoAnalyzer.Faces(old.faces, old.lookingFaces, old.engagedFaces)
                        else -> null
                    }
                    buffer += PhotoStats(
                        uri = file.uri,
                        width = quality?.width ?: 0,
                        height = quality?.height ?: 0,
                        sharpness = quality?.sharpness ?: 0.0,
                        faces = faces?.total ?: 0,
                        engagedFaces = faces?.engaged ?: 0,
                        lookingFaces = faces?.looking ?: 0,
                        facesAnalyzed = faces != null || (withFaces && detector != null),
                        sizeBytes = file.sizeBytes,
                        dateModified = file.dateAdded
                    )
                }
                if (buffer.size >= 20 || index == todo.lastIndex) {
                    if (buffer.isNotEmpty()) dao.upsertAll(buffer.toList())
                    buffer.clear()
                    withContext(Dispatchers.Main) { onProgress(index + 1, todo.size) }
                }
            }
        } finally {
            detector?.close()
        }
    }

    private fun moveToGallery(files: List<MediaFile>) {
        if (files.isEmpty()) return
        Toast.makeText(this, "Spostamento di ${files.size} file in “${GalleryHelper.SAVED_ALBUM}”…", Toast.LENGTH_SHORT).show()
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                val result = GalleryHelper.moveToSavedAlbum(this@MainActivity, files)
                result.moved.forEach { (item, destination) ->
                    runCatching { db.mediaDao().moveUri(item.uri, Uri.fromFile(destination).toString(), destination.name) }
                }
                result
            }
            val message = if (result.failed == 0) "${result.moved.size} file ora sono in galleria, album “${GalleryHelper.SAVED_ALBUM}”"
            else "${result.moved.size} spostati in galleria; ${result.failed} non spostati"
            Toast.makeText(this@MainActivity, message, Toast.LENGTH_LONG).show()
        }
    }

    override fun onResume() {
        super.onResume()
        resumeHandler?.invoke()
    }

    private fun playAudio(uri: Uri) {
        try {
            player?.release()
            player = MediaPlayer.create(this, uri)?.also { current ->
                current.setOnCompletionListener { it.release(); if (player === it) player = null }
                current.start()
            }
            if (player == null) Toast.makeText(this, "Impossibile riprodurre questo audio", Toast.LENGTH_SHORT).show()
        } catch (_: Exception) { Toast.makeText(this, "Impossibile riprodurre questo audio", Toast.LENGTH_SHORT).show() }
    }

    private fun deleteSelectedFiles(files: List<MediaFile>) {
        if (files.isEmpty()) return
        if (!MediaScanner.hasStorageAccess(this)) {
            Toast.makeText(this, "L’accesso ai file non è più attivo. Riabilitalo nelle Impostazioni.", Toast.LENGTH_LONG).show()
            return
        }
        Toast.makeText(this, "Eliminazione di ${files.size} file in corso…", Toast.LENGTH_SHORT).show()
        lifecycleScope.launch {
            val (deleted, failed) = withContext(Dispatchers.IO) {
                val deleted = mutableListOf<String>()
                var failed = 0
                files.forEach { item ->
                    val uri = Uri.parse(item.uri)
                    val path = uri.path
                    val file = if (uri.scheme == "file" && path != null) File(path) else null
                    if (file != null && file.isFile && file.delete()) deleted += item.uri else failed++
                }
                deleted.chunked(500).forEach { db.mediaDao().deleteUris(it) }
                deleted to failed
            }
            val message = if (failed == 0) "Eliminati ${deleted.size} file" else "Eliminati ${deleted.size}; ${failed} non eliminati"
            Toast.makeText(this@MainActivity, message, Toast.LENGTH_LONG).show()
        }
    }

    override fun onDestroy() {
        resumeHandler = null
        player?.release()
        player = null
        super.onDestroy()
    }
}

private enum class GroupType { EXACT, SIMILAR_PHOTO, SIMILAR_VIDEO, SIMILAR_AUDIO, SIMILAR_NAME, SOCIAL_VIDEOS, SCREENSHOTS }

private data class MediaGroup(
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
private enum class MediaFilter { ALL, PHOTOS, SCREENSHOTS, VIDEOS, AUDIO, DOCUMENTS, OTHER }

private data class GroupsResult(
    val groups: List<MediaGroup>,
    val socialUris: Set<String>,
    /** Screenshot modificati (frecce, scritte, ritagli): non vengono spuntati. */
    val editedScreenshots: Set<String> = emptySet()
)

private const val SCREENSHOTS_PER_GROUP = 30

private const val GROUPS_PER_BATCH = 30
private const val INITIAL_FILES_PER_GROUP = 30
private const val MORE_FILES_STEP = 100

/**
 * Quale file del gruppo tenere.
 * Foto simili: prima chi ha più persone che guardano la fotocamera, poi più sorrisi, poi la
 * definizione (risoluzione e nitidezza). Video simili: risoluzione più alta. Video dei social: nessuno.
 * I video scaricati dai social perdono sempre il confronto.
 */
private fun pickKeeper(group: MediaGroup, stats: Map<String, PhotoStats>, socialUris: Set<String>): String? {
    fun statsOf(file: MediaFile) = stats[file.uri]?.takeIf { it.matches(file) }
    val notSocial = compareBy<MediaFile> { if (it.uri in socialUris) 0 else 1 }
    val comparator = when (group.type) {
        GroupType.SOCIAL_VIDEOS, GroupType.SCREENSHOTS -> return null
        GroupType.SIMILAR_PHOTO -> compareBy<MediaFile>(
            { statsOf(it)?.takeIf { s -> s.facesAnalyzed }?.lookingFaces ?: -1 },
            { statsOf(it)?.takeIf { s -> s.facesAnalyzed }?.engagedFaces ?: -1 },
            { statsOf(it)?.pixels ?: 0L },
            { statsOf(it)?.sharpness ?: 0.0 },
            { it.sizeBytes }
        )
        GroupType.SIMILAR_VIDEO, GroupType.EXACT -> notSocial.thenBy { (it.videoWidth ?: 0).toLong() * (it.videoHeight ?: 0) }.thenBy { it.sizeBytes }
        else -> compareBy { it.sizeBytes }
    }
    return group.files.maxWithOrNull(comparator)?.uri
}

private fun fileDetails(file: MediaFile, stats: PhotoStats?): String = buildString {
    if (stats != null && stats.width > 0) append("${stats.width}×${stats.height} · ")
    else if ((file.videoWidth ?: 0) > 0) append("${file.videoWidth}×${file.videoHeight} · ")
    append(formatSize(file.sizeBytes))
    if (file.dateAdded > 0) append(" · ${formatDate(file.dateAdded)}")
    if (file.durationMs > 0) append(" · ${formatDuration(file.durationMs)}")
    if (stats != null && stats.facesAnalyzed) {
        append(" · ")
        append(
            when {
                stats.faces == 0 -> "nessun volto"
                else -> "${stats.lookingFaces} di ${stats.faces} guardano in camera, ${stats.engagedFaces} sorridono"
            }
        )
    }
}

@Composable
private fun PidoScreen(
    media: List<MediaFile>?, keepFlags: Map<String, Boolean>, photoStats: Map<String, PhotoStats>,
    hiddenMedia: List<MediaFile>, onMoveHiddenClick: () -> Unit,
    onAnalyzePhotos: suspend (List<MediaFile>, (Int, Int) -> Unit) -> Unit,
    scanning: Boolean, lastScanText: String, backgroundEnabled: Boolean,
    progressFraction: Float, progressCurrent: Int, progressTotal: Int, progressStage: String,
    hasAccess: Boolean, onScan: () -> Unit, onRequestAccess: () -> Unit,
    onBackgroundChange: (Boolean) -> Unit, onKeepChange: (MediaFile, Boolean) -> Unit,
    onPlay: (MediaFile) -> Unit, onDeleteClick: (List<MediaFile>, String) -> Unit
) {
    var filter by rememberSaveable { mutableStateOf(MediaFilter.ALL) }
    var batchIndex by rememberSaveable { mutableStateOf(0) }
    // null = gruppi ancora in elaborazione. Il calcolo dipende solo dal contenuto del catalogo,
    // non dal filtro né dalle spunte "Mantieni".
    val groupsResult by produceState<GroupsResult?>(initialValue = null, media) {
        if (media != null) value = withContext(Dispatchers.Default) { buildGroups(media) }
    }
    val allGroups = groupsResult?.groups
    val socialUris = groupsResult?.socialUris.orEmpty()
    val editedScreenshots = groupsResult?.editedScreenshots.orEmpty()
    val hiddenUris = remember(hiddenMedia) { hiddenMedia.mapTo(HashSet()) { it.uri } }
    fun sourceOf(file: MediaFile) = GalleryHelper.sourceOf(file, inGallery = file.uri !in hiddenUris)
    val groups = remember(allGroups, filter) {
        allGroups?.filter { group ->
            when (filter) {
                MediaFilter.ALL -> true
                MediaFilter.PHOTOS -> group.kind == "image" && group.type != GroupType.SCREENSHOTS
                MediaFilter.SCREENSHOTS -> group.type == GroupType.SCREENSHOTS
                MediaFilter.VIDEOS -> group.kind == "video"
                MediaFilter.AUDIO -> group.kind == "audio"
                MediaFilter.DOCUMENTS -> group.kind == "document"
                MediaFilter.OTHER -> group.kind == "file"
            }
        }
    }
    // Negli screenshot ogni scaglione è un gruppo di 30 screenshot; altrove 30 gruppi.
    val batchSize = if (filter == MediaFilter.SCREENSHOTS) 1 else GROUPS_PER_BATCH
    val batches = remember(groups, batchSize) { groups.orEmpty().chunked(batchSize) }
    val currentBatchIndex = batchIndex.coerceIn(0, (batches.size - 1).coerceAtLeast(0))
    val batch = batches.getOrNull(currentBatchIndex).orEmpty()
    val keepers = remember(groups, photoStats, socialUris) {
        groups.orEmpty().associate { it.id to pickKeeper(it, photoStats, socialUris) }
    }
    // Default: nei gruppi si tiene solo il migliore; i video scaricati dai social sono sempre spuntati.
    fun isKept(group: MediaGroup, file: MediaFile): Boolean =
        keepFlags[file.uri] ?: when (group.type) {
            GroupType.SCREENSHOTS -> file.uri in editedScreenshots
            else -> file.uri !in socialUris && (group.keepAllByDefault || file.uri == keepers[group.id])
        }
    val batchCandidates = remember(batch, keepFlags, keepers) {
        batch.flatMap { group -> group.files.filterNot { isKept(group, it) } }
    }
    val totalCandidates = remember(groups, keepFlags, keepers) {
        groups.orEmpty().sumOf { group -> group.files.count { !isKept(group, it) } }
    }
    val hasSimilarPhotos = remember(allGroups) { allGroups.orEmpty().any { it.type == GroupType.SIMILAR_PHOTO } }

    // Analisi delle foto simili: prima quelle dello scaglione aperto, poi le altre.
    var analysisProgress by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    LaunchedEffect(allGroups, currentBatchIndex, filter) {
        val similar = allGroups.orEmpty().filter { it.type == GroupType.SIMILAR_PHOTO }
        if (similar.isEmpty()) return@LaunchedEffect
        val first = batch.filter { it.type == GroupType.SIMILAR_PHOTO }.flatMap { it.files }
        val ordered = (first + similar.flatMap { it.files }).distinctBy { it.uri }
        try {
            onAnalyzePhotos(ordered) { done, total -> analysisProgress = done to total }
        } finally {
            analysisProgress = null
        }
    }

    var visibleCounts by remember { mutableStateOf(emptyMap<String, Int>()) }
    var viewer by remember { mutableStateOf<Pair<MediaGroup, Int>?>(null) }
    var hiddenViewer by remember { mutableStateOf<Int?>(null) }
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    fun goToBatch(index: Int) {
        batchIndex = index
        scope.launch { listState.scrollToItem(1) }
    }

    Scaffold(containerColor = Paper, bottomBar = {
        Surface(color = Color.White, shadowElevation = 12.dp) {
            Button(
                onClick = { onDeleteClick(batchCandidates, if (batches.size > 1) "Scaglione ${currentBatchIndex + 1}" else "Tutti i gruppi") },
                enabled = batchCandidates.isNotEmpty(),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp).height(54.dp),
                shape = RoundedCornerShape(16.dp)
            ) {
                Icon(Icons.Default.DeleteOutline, contentDescription = null)
                Text(
                    if (batches.size > 1) "  Elimina scaglione ${currentBatchIndex + 1}: ${batchCandidates.size} file"
                    else "  Rivedi ed elimina ${batchCandidates.size}",
                    fontWeight = FontWeight.SemiBold
                )
            }
        }
    }) { padding ->
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize().padding(padding).padding(horizontal = 18.dp)
        ) {
            item(key = "header") {
                Column(Modifier.padding(top = 24.dp, bottom = 12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Surface(color = Sage, shape = RoundedCornerShape(14.dp), modifier = Modifier.size(42.dp)) {
                            Icon(Icons.Default.Image, contentDescription = null, tint = Color.White, modifier = Modifier.padding(9.dp))
                        }
                        Column(Modifier.padding(start = 12.dp)) {
                            Text("Pido Galleria", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                            Text("La tua raccolta, senza doppioni", style = MaterialTheme.typography.bodyMedium, color = Muted)
                        }
                    }
                    Spacer(Modifier.height(18.dp))
                    Card(colors = CardDefaults.cardColors(containerColor = Sage), shape = RoundedCornerShape(20.dp)) {
                        Column(Modifier.fillMaxWidth().padding(18.dp)) {
                            Text(if (scanning) "Scansione in corso" else "Controlla foto e file", color = Color.White, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                            Text(if (scanning) "Analisi locale dello spazio condiviso." else lastScanText, color = Color(0xFFE1E8E1), modifier = Modifier.padding(top = 4.dp))
                            if (scanning && progressTotal == 0) {
                                LinearProgressIndicator(modifier = Modifier.fillMaxWidth().padding(top = 12.dp), color = Color.White, trackColor = Color(0xFF73917F))
                                Text("$progressStage · $progressCurrent file trovati", color = Color(0xFFE1E8E1), style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 5.dp))
                            } else if (progressTotal > 0) {
                                LinearProgressIndicator(progress = progressFraction, modifier = Modifier.fillMaxWidth().padding(top = 12.dp), color = Color.White, trackColor = Color(0xFF73917F))
                                Text("${String.format(Locale.ITALY, "%.1f", progressFraction * 100f)}% · $progressCurrent / $progressTotal file accessibili", color = Color(0xFFE1E8E1), style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 5.dp))
                                Text(progressStage, color = Color(0xFFE1E8E1), style = MaterialTheme.typography.bodySmall)
                            }
                            Button(onClick = onScan, enabled = !scanning, modifier = Modifier.padding(top = 14.dp), shape = RoundedCornerShape(13.dp)) {
                                Icon(Icons.Default.Search, contentDescription = null)
                                Text(if (scanning) "  Scansione avviata" else "  Scansiona tutto")
                            }
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    Card(colors = CardDefaults.cardColors(containerColor = Color.White), shape = RoundedCornerShape(18.dp)) {
                        Column(Modifier.padding(16.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Default.Security, tint = Sage, contentDescription = null)
                                Text("  Analisi privata", fontWeight = FontWeight.SemiBold)
                            }
                            Text(if (hasAccess) "Accesso allo spazio condiviso attivo. File e impronte restano sul telefono." else "Per cercare anche documenti e altri file, concedi l’accesso a tutti i file.", color = Muted, modifier = Modifier.padding(top = 6.dp))
                            if (!hasAccess) TextButton(onClick = onRequestAccess) { Text("Concedi accesso completo") }
                        }
                    }
                    Row(Modifier.fillMaxWidth().padding(top = 14.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Scansione in background", fontWeight = FontWeight.SemiBold)
                            Text("Controllo periodico ogni 12 ore, quando la batteria lo consente", color = Muted, style = MaterialTheme.typography.bodySmall)
                        }
                        Switch(checked = backgroundEnabled, onCheckedChange = onBackgroundChange)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth().padding(top = 8.dp).horizontalScroll(rememberScrollState())) {
                        listOf(
                            MediaFilter.ALL to "Tutti", MediaFilter.PHOTOS to "Foto", MediaFilter.SCREENSHOTS to "Screenshot", MediaFilter.VIDEOS to "Video",
                            MediaFilter.AUDIO to "Audio", MediaFilter.DOCUMENTS to "Documenti", MediaFilter.OTHER to "Altri file"
                        ).forEach { (value, label) ->
                            FilterChip(selected = filter == value, onClick = { filter = value; batchIndex = 0 }, label = { Text(label) })
                        }
                    }
                    if (hiddenMedia.isNotEmpty()) {
                        Card(colors = CardDefaults.cardColors(containerColor = Color.White), shape = RoundedCornerShape(18.dp), modifier = Modifier.padding(top = 12.dp)) {
                            Column(Modifier.fillMaxWidth().padding(16.dp)) {
                                Text("${hiddenMedia.size} foto e video non sono in galleria", fontWeight = FontWeight.SemiBold)
                                Text("Stanno in cartelle nascoste o escluse dalla galleria. Puoi spostarli nell’album “${GalleryHelper.SAVED_ALBUM}”.", color = Muted, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 4.dp))
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 8.dp)) {
                                    OutlinedButton(onClick = { hiddenViewer = 0 }) { Text("Rivedi") }
                                    Button(onClick = onMoveHiddenClick) { Text("Metti in galleria") }
                                }
                            }
                        }
                    }
                    if (hasSimilarPhotos) {
                        Text("Foto simili: resta spuntata per l’eliminazione ogni foto tranne la migliore (più persone che guardano la fotocamera, poi più sorrisi, poi definizione).", color = Muted, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 10.dp))
                        analysisProgress?.let { (done, total) ->
                            LinearProgressIndicator(progress = { if (total == 0) 0f else done.toFloat() / total }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp), color = Sage)
                            Text(
                                "Analisi di volti e definizione: $done di $total foto. Le spunte si aggiornano man mano.",
                                color = Muted, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 4.dp)
                            )
                        }
                    }
                    val summary = when {
                        media == null -> "Caricamento del catalogo…"
                        groups == null -> "Ricerca dei duplicati tra ${media.size} file…"
                        else -> "${groups.size} gruppi simili · $totalCandidates candidati in tutto"
                    }
                    Text(summary, color = Muted, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 7.dp))
                    if (batches.size > 1) {
                        BatchNavigator(
                            index = currentBatchIndex,
                            count = batches.size,
                            firstGroup = currentBatchIndex * batchSize + 1,
                            lastGroup = currentBatchIndex * batchSize + batch.size,
                            totalGroups = groups.orEmpty().size,
                            candidates = batchCandidates.size,
                            onSelect = ::goToBatch
                        )
                    }
                }
            }
            when {
                media == null || groups == null -> item(key = "loading") {
                    Card(colors = CardDefaults.cardColors(containerColor = Color.White), shape = RoundedCornerShape(18.dp)) {
                        Row(Modifier.fillMaxWidth().padding(20.dp), verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 3.dp, color = Sage)
                            Text(
                                if (media == null) "Caricamento dei risultati della scansione…" else "Confronto di ${media.size} file in corso. Può richiedere qualche secondo.",
                                color = Muted,
                                modifier = Modifier.padding(start = 14.dp)
                            )
                        }
                    }
                }
                groups.isEmpty() -> item(key = "empty") {
                    Card(colors = CardDefaults.cardColors(containerColor = Color.White), shape = RoundedCornerShape(18.dp)) {
                        Text(if (media.isEmpty()) "Nessun file indicizzato. Concedi l’accesso e avvia una scansione." else "Non ci sono gruppi di duplicati in questa categoria.", modifier = Modifier.padding(20.dp), color = Muted)
                    }
                }
                else -> batch.forEach { group ->
                    // Ogni file è un elemento separato della LazyColumn: anche un gruppo con migliaia
                    // di file viene disegnato solo per la parte visibile sullo schermo.
                    val shown = minOf(group.files.size, visibleCounts[group.id] ?: INITIAL_FILES_PER_GROUP)
                    item(key = "g-${group.id}", contentType = "group-header") {
                        GroupHeader(group)
                    }
                    itemsIndexed(
                        group.files.subList(0, shown),
                        key = { _, file -> "f-${group.id}-${file.uri}" },
                        contentType = { _, _ -> "file-row" }
                    ) { index, file ->
                        FileRow(
                            group = group,
                            file = file,
                            keep = isKept(group, file),
                            suggested = group.type != GroupType.SIMILAR_NAME && group.type != GroupType.SOCIAL_VIDEOS && group.files.size > 1 && file.uri == keepers[group.id],
                            social = file.uri in socialUris,
                            editedScreenshot = group.type == GroupType.SCREENSHOTS && file.uri in editedScreenshots,
                            source = sourceOf(file),
                            details = fileDetails(file, photoStats[file.uri]?.takeIf { it.matches(file) }),
                            onKeepChange = onKeepChange,
                            onPlay = onPlay,
                            onOpen = { viewer = group to index }
                        )
                    }
                    item(key = "e-${group.id}", contentType = "group-footer") {
                        val checked = group.files.filterNot { isKept(group, it) }
                        GroupFooter(
                            hidden = group.files.size - shown,
                            checkedCount = checked.size,
                            onShowMore = { visibleCounts = visibleCounts + (group.id to shown + MORE_FILES_STEP) },
                            onDelete = { onDeleteClick(checked, "Gruppo “${group.label}”") }
                        )
                    }
                }
            }
            if (batches.size > 1 && currentBatchIndex < batches.size - 1) {
                item(key = "next-batch") {
                    OutlinedButton(onClick = { goToBatch(currentBatchIndex + 1) }, modifier = Modifier.fillMaxWidth()) {
                        Text("Vai allo scaglione ${currentBatchIndex + 2} di ${batches.size}")
                    }
                }
            }
            item(key = "bottom-space") { Spacer(Modifier.height(10.dp)) }
        }
    }

    viewer?.let { (group, start) ->
        // Nel visore si scorrono solo foto e video del gruppo.
        val previewable = group.files.filter { it.isPreviewable() }
        val startFile = group.files.getOrNull(start)
        MediaViewer(
            files = previewable,
            startIndex = previewable.indexOfFirst { it.uri == startFile?.uri }.coerceAtLeast(0),
            isKept = { isKept(group, it) },
            isSuggested = { group.type != GroupType.SIMILAR_NAME && group.type != GroupType.SOCIAL_VIDEOS && it.uri == keepers[group.id] },
            details = { "Fonte: ${sourceOf(it).label} · ${fileDetails(it, photoStats[it.uri]?.takeIf { s -> s.matches(it) })}" },
            onKeepChange = onKeepChange,
            onDismiss = { viewer = null }
        )
    }
    hiddenViewer?.let { start ->
        MediaViewer(
            files = hiddenMedia,
            startIndex = start,
            isKept = { true },
            isSuggested = { false },
            details = { file -> "Fonte: ${sourceOf(file).label} · ${fileDetails(file, null)} · cartella ${Uri.parse(file.uri).path?.substringBeforeLast('/')?.substringAfterLast('/') ?: ""}" },
            onKeepChange = { _, _ -> },
            onDismiss = { hiddenViewer = null },
            showKeep = false
        )
    }
}

@Composable
private fun BatchNavigator(index: Int, count: Int, firstGroup: Int, lastGroup: Int, totalGroups: Int, candidates: Int, onSelect: (Int) -> Unit) {
    Card(colors = CardDefaults.cardColors(containerColor = Color(0xFFE8EEE8)), shape = RoundedCornerShape(16.dp), modifier = Modifier.padding(top = 10.dp)) {
        Column(Modifier.fillMaxWidth().padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton(onClick = { onSelect(index - 1) }, enabled = index > 0, contentPadding = PaddingValues(horizontal = 12.dp)) { Text("‹ Prec.") }
                Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("Scaglione ${index + 1} di $count", fontWeight = FontWeight.Bold)
                    Text("Gruppi $firstGroup–$lastGroup di $totalGroups", color = Muted, style = MaterialTheme.typography.bodySmall)
                }
                OutlinedButton(onClick = { onSelect(index + 1) }, enabled = index < count - 1, contentPadding = PaddingValues(horizontal = 12.dp)) { Text("Succ. ›") }
            }
            Text("$candidates file spuntati per l’eliminazione in questo scaglione", color = Muted, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth().padding(top = 6.dp).horizontalScroll(rememberScrollState())) {
                for (page in 0 until count) {
                    FilterChip(selected = page == index, onClick = { onSelect(page) }, label = { Text("${page + 1}") })
                }
            }
        }
    }
}

@Composable
private fun GroupHeader(group: MediaGroup) {
    Surface(color = Color.White, shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp), modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(start = 14.dp, end = 14.dp, top = 14.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Surface(color = Color(0xFFE8EEE8), shape = CircleShape, modifier = Modifier.size(34.dp)) {
                Icon(
                    when (group.kind) {
                        "image" -> Icons.Default.Image
                        "audio" -> Icons.Default.MusicNote
                        "video" -> Icons.Default.PlayArrow
                        else -> Icons.Default.InsertDriveFile
                    },
                    contentDescription = null,
                    tint = Sage,
                    modifier = Modifier.padding(8.dp)
                )
            }
            Column(Modifier.weight(1f).padding(start = 10.dp)) {
                Text(group.label, fontWeight = FontWeight.Bold)
                Text("${group.files.size} elementi · ${formatSize(group.totalBytes)}", color = Muted, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable
private fun FileRow(
    group: MediaGroup, file: MediaFile, keep: Boolean, suggested: Boolean, social: Boolean, editedScreenshot: Boolean, source: GalleryHelper.Source, details: String,
    onKeepChange: (MediaFile, Boolean) -> Unit, onPlay: (MediaFile) -> Unit, onOpen: () -> Unit
) {
    val previewable = file.isPreviewable()
    Surface(color = Color.White, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 14.dp)) {
            HorizontalDivider(color = Color(0xFFEDEDE8))
            Row(
                Modifier.fillMaxWidth().then(if (previewable) Modifier.clickable(onClick = onOpen) else Modifier).padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (previewable) {
                    Box(Modifier.size(62.dp)) {
                        AsyncImage(
                            model = Uri.parse(file.uri),
                            contentDescription = file.displayName,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize().clip(RoundedCornerShape(10.dp)).background(Color(0xFFE9E7E0))
                        )
                        if (file.isVideo()) PlayBadge(Modifier.align(Alignment.Center))
                    }
                } else {
                    Surface(color = Color(0xFFF1F0EA), shape = RoundedCornerShape(10.dp), modifier = Modifier.size(62.dp)) {
                        Icon(if (group.kind == "audio") Icons.Default.MusicNote else Icons.Default.InsertDriveFile, contentDescription = null, tint = Sage, modifier = Modifier.padding(15.dp))
                    }
                }
                Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(file.displayName, maxLines = 2, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f, fill = false))
                        SourceBadge(source, Modifier.padding(start = 6.dp))
                    }
                    Text(details, color = Muted, style = MaterialTheme.typography.bodySmall)
                    if (suggested) Text("Consigliata da tenere", color = Sage, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold)
                    if (editedScreenshot) Text("Screenshot modificato · tenuto", color = Sage, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold)
                    if (social) Text("Video scaricato da social", color = Color(0xFFB3261E), style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold)
                    if (group.kind == "document" || group.kind == "file" || group.kind == "video") {
                        val folder = Uri.parse(file.uri).path?.substringBeforeLast('/')?.substringAfterLast('/') ?: ""
                        Text(folder, maxLines = 1, overflow = TextOverflow.Ellipsis, color = Muted, style = MaterialTheme.typography.labelSmall)
                    }
                    if (previewable) Text("Tocca per vedere a schermo intero", color = Muted, style = MaterialTheme.typography.labelSmall)
                    if (group.kind == "audio") TextButton(onClick = { onPlay(file) }, contentPadding = PaddingValues(0.dp)) { Text("Ascolta") }
                }
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    // Spunta rossa = file da eliminare.
                    Checkbox(
                        checked = !keep,
                        onCheckedChange = { toDelete -> onKeepChange(file, !toDelete) },
                        colors = CheckboxDefaults.colors(checkedColor = DeleteRed, uncheckedColor = DeleteRed, checkmarkColor = Color.White)
                    )
                    Text(if (keep) "Tieni" else "Elimina", style = MaterialTheme.typography.labelSmall, color = if (keep) Muted else DeleteRed, fontWeight = if (keep) FontWeight.Normal else FontWeight.SemiBold)
                }
            }
        }
    }
}

/** Etichetta colorata con la provenienza del file. */
@Composable
private fun SourceBadge(source: GalleryHelper.Source, modifier: Modifier = Modifier) {
    val (background, foreground) = when (source.kind) {
        GalleryHelper.SourceKind.MESSAGING -> Color(0xFFDDF3E4) to Color(0xFF1B6B3A)
        GalleryHelper.SourceKind.SOCIAL -> Color(0xFFFCE1E4) to Color(0xFFA3172E)
        GalleryHelper.SourceKind.CAMERA -> Color(0xFFE1ECFA) to Color(0xFF1F4E8C)
        GalleryHelper.SourceKind.GALLERY -> Color(0xFFE8EEE8) to Sage
        GalleryHelper.SourceKind.DOWNLOAD -> Color(0xFFFFF0D6) to Color(0xFF8A5A00)
        GalleryHelper.SourceKind.OTHER -> Color(0xFFEDEDE8) to Muted
    }
    Surface(color = background, shape = RoundedCornerShape(6.dp), modifier = modifier) {
        Text(
            source.label,
            color = foreground,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
        )
    }
}

@Composable
private fun GroupFooter(hidden: Int, checkedCount: Int, onShowMore: () -> Unit, onDelete: () -> Unit) {
    Column {
        Surface(color = Color.White, shape = RoundedCornerShape(bottomStart = 20.dp, bottomEnd = 20.dp), modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(horizontal = 14.dp)) {
                HorizontalDivider(color = Color(0xFFEDEDE8))
                if (hidden > 0) {
                    OutlinedButton(onClick = onShowMore, modifier = Modifier.fillMaxWidth().padding(top = 10.dp)) {
                        Text("Mostra altri ${minOf(hidden, MORE_FILES_STEP)} (ne restano $hidden)")
                    }
                }
                // Elimina solo i file spuntati di questo gruppo (anche quelli non ancora mostrati).
                Button(
                    onClick = onDelete,
                    enabled = checkedCount > 0,
                    colors = ButtonDefaults.buttonColors(containerColor = DeleteRed, contentColor = Color.White),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp)
                ) {
                    Icon(Icons.Default.DeleteOutline, contentDescription = null)
                    Text(
                        if (checkedCount > 0) "  Conferma eliminazione dei file spuntati ($checkedCount)" else "  Nessun file spuntato",
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }
        // Spazio ampio tra un gruppo di doppioni e il successivo.
        Spacer(Modifier.height(28.dp))
    }
}

private fun buildGroups(media: List<MediaFile>): GroupsResult {
    val socialUris = media.filter { GalleryHelper.socialSource(it) != null }.mapTo(HashSet()) { it.uri }
    val result = mutableListOf<MediaGroup>()
    val used = mutableSetOf<String>()
    // Gli screenshot hanno una categoria a parte che li contiene tutti, doppioni o no:
    // niente "copie identiche" né "foto simili" (le schermate della stessa app si somigliano tutte).
    val screenshots = media.filter { it.kind == "image" && isScreenshot(it) }
    val screenshotUris = screenshots.mapTo(HashSet()) { it.uri }
    media.filter { it.sha256.isNotBlank() && it.sizeBytes > 0 && it.uri !in screenshotUris }.groupBy { it.sha256 }.values.filter { it.size > 1 }.forEach { matches ->
        val kind = matches.map { it.kind }.distinct().singleOrNull() ?: "file"
        // Ordine cronologico: la copia più recente in alto.
        val chronological = matches.sortedWith(compareByDescending<MediaFile> { it.dateAdded }.thenBy { it.displayName.lowercase(Locale.ROOT) })
        result += MediaGroup("exact-${matches.first().sha256}", kind, "Copie identiche", chronological, GroupType.EXACT)
        used += matches.map { it.uri }
    }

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

    // Tutti gli screenshot, dal più recente, a gruppi di 30.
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

private fun isScreenshot(file: MediaFile): Boolean {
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

private fun formatSize(bytes: Long): String = when {
    bytes >= 1024L * 1024L * 1024L -> String.format(Locale.ITALY, "%.1f GB", bytes / (1024.0 * 1024.0 * 1024.0))
    bytes >= 1024L * 1024L -> String.format(Locale.ITALY, "%.1f MB", bytes / (1024.0 * 1024.0))
    bytes >= 1024L -> String.format(Locale.ITALY, "%.0f KB", bytes / 1024.0)
    else -> "$bytes B"
}

private class PerceptualHashTree {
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

private fun formatDate(millis: Long): String =
    java.text.SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.ITALY).format(java.util.Date(millis))

private fun formatDuration(ms: Long): String {
    val totalSeconds = ms / 1000
    return "%d:%02d".format(totalSeconds / 60, totalSeconds % 60)
}
