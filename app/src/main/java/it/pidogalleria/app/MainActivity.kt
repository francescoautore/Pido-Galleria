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
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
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
            var criterion by remember {
                mutableStateOf(runCatching { KeepCriterion.valueOf(prefs.getString("keep_criterion", null) ?: "") }.getOrDefault(KeepCriterion.RESOLUTION))
            }
            var pendingBatch by remember { mutableStateOf(0) }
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
                    criterion = criterion,
                    onCriterionChange = { value ->
                        criterion = value
                        prefs.edit().putString("keep_criterion", value.name).apply()
                    },
                    onAnalyzePhotos = { files, withFaces, onProgress -> analyzePhotos(files, withFaces, onProgress) },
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
                    onDeleteClick = { selected, batchNumber -> pendingItems = selected; pendingBatch = batchNumber; showDeleteConfirm = true }
                )
            }
            if (showDeleteConfirm) {
                AlertDialog(
                    onDismissRequest = { showDeleteConfirm = false },
                    title = { Text("Conferma eliminazione") },
                    text = { Text("Scaglione $pendingBatch: ${pendingItems.size} file spuntati per l’eliminazione. Gli altri scaglioni non vengono toccati e i file contrassegnati Mantieni sono esclusi. Verranno eliminati solo dopo questa conferma.") },
                    confirmButton = {
                        TextButton(onClick = {
                            showDeleteConfirm = false
                            deleteSelectedFiles(pendingItems)
                        }) { Text("Continua") }
                    },
                    dismissButton = { TextButton(onClick = { showDeleteConfirm = false }) { Text("Annulla") } }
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
                        old != null && old.facesAnalyzed -> PhotoAnalyzer.Faces(old.faces, old.engagedFaces)
                        else -> null
                    }
                    buffer += PhotoStats(
                        uri = file.uri,
                        width = quality?.width ?: 0,
                        height = quality?.height ?: 0,
                        sharpness = quality?.sharpness ?: 0.0,
                        faces = faces?.total ?: 0,
                        engagedFaces = faces?.engaged ?: 0,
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

private enum class GroupType { EXACT, SIMILAR_PHOTO, SIMILAR_AUDIO, SIMILAR_NAME }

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
private enum class MediaFilter { ALL, PHOTOS, AUDIO, DOCUMENTS, OTHER }
enum class KeepCriterion { RESOLUTION, SMILES }

private const val GROUPS_PER_BATCH = 30
private const val INITIAL_FILES_PER_GROUP = 20
private const val MORE_FILES_STEP = 100

/** Quale file del gruppo tenere: per le foto simili secondo il criterio scelto, altrimenti il più grande. */
private fun pickKeeper(group: MediaGroup, stats: Map<String, PhotoStats>, criterion: KeepCriterion): String? {
    if (group.type != GroupType.SIMILAR_PHOTO) return group.largestUri
    fun statsOf(file: MediaFile) = stats[file.uri]?.takeIf { it.matches(file) }
    val byQuality = compareBy<MediaFile>({ statsOf(it)?.pixels ?: 0L }, { statsOf(it)?.sharpness ?: 0.0 }, { it.sizeBytes })
    val comparator = if (criterion == KeepCriterion.SMILES) {
        compareBy<MediaFile> { statsOf(it)?.takeIf { s -> s.facesAnalyzed }?.engagedFaces ?: -1 }.then(byQuality)
    } else {
        byQuality
    }
    return group.files.maxWithOrNull(comparator)?.uri
}

private fun fileDetails(file: MediaFile, stats: PhotoStats?): String = buildString {
    if (stats != null && stats.width > 0) append("${stats.width}×${stats.height} · ")
    append(formatSize(file.sizeBytes))
    if (file.durationMs > 0) append(" · ${formatDuration(file.durationMs)}")
    if (stats != null && stats.facesAnalyzed) {
        append(" · ")
        append(
            when {
                stats.faces == 0 -> "nessun volto"
                else -> "${stats.engagedFaces} di ${stats.faces} ${if (stats.faces == 1) "volto sorride" else "volti sorridono"} in camera"
            }
        )
    }
}

@Composable
private fun PidoScreen(
    media: List<MediaFile>?, keepFlags: Map<String, Boolean>, photoStats: Map<String, PhotoStats>,
    criterion: KeepCriterion, onCriterionChange: (KeepCriterion) -> Unit,
    onAnalyzePhotos: suspend (List<MediaFile>, Boolean, (Int, Int) -> Unit) -> Unit,
    scanning: Boolean, lastScanText: String, backgroundEnabled: Boolean,
    progressFraction: Float, progressCurrent: Int, progressTotal: Int, progressStage: String,
    hasAccess: Boolean, onScan: () -> Unit, onRequestAccess: () -> Unit,
    onBackgroundChange: (Boolean) -> Unit, onKeepChange: (MediaFile, Boolean) -> Unit,
    onPlay: (MediaFile) -> Unit, onDeleteClick: (List<MediaFile>, Int) -> Unit
) {
    var filter by rememberSaveable { mutableStateOf(MediaFilter.ALL) }
    var batchIndex by rememberSaveable { mutableStateOf(0) }
    // null = gruppi ancora in elaborazione. Il calcolo dipende solo dal contenuto del catalogo,
    // non dal filtro né dalle spunte "Mantieni".
    val allGroups by produceState<List<MediaGroup>?>(initialValue = null, media) {
        if (media != null) value = withContext(Dispatchers.Default) { buildGroups(media) }
    }
    val groups = remember(allGroups, filter) {
        allGroups?.filter { group ->
            when (filter) {
                MediaFilter.ALL -> true
                MediaFilter.PHOTOS -> group.kind == "image"
                MediaFilter.AUDIO -> group.kind == "audio"
                MediaFilter.DOCUMENTS -> group.kind == "document"
                MediaFilter.OTHER -> group.kind == "file"
            }
        }
    }
    val batches = remember(groups) { groups.orEmpty().chunked(GROUPS_PER_BATCH) }
    val currentBatchIndex = batchIndex.coerceIn(0, (batches.size - 1).coerceAtLeast(0))
    val batch = batches.getOrNull(currentBatchIndex).orEmpty()
    val keepers = remember(groups, photoStats, criterion) {
        groups.orEmpty().associate { it.id to pickKeeper(it, photoStats, criterion) }
    }
    fun isKept(group: MediaGroup, file: MediaFile): Boolean =
        keepFlags[file.uri] ?: (group.keepAllByDefault || file.uri == keepers[group.id])
    val batchCandidates = remember(batch, keepFlags, keepers) {
        batch.flatMap { group -> group.files.filterNot { isKept(group, it) } }
    }
    val totalCandidates = remember(groups, keepFlags, keepers) {
        groups.orEmpty().sumOf { group -> group.files.count { !isKept(group, it) } }
    }
    val hasSimilarPhotos = remember(allGroups) { allGroups.orEmpty().any { it.type == GroupType.SIMILAR_PHOTO } }

    // Analisi delle foto simili: prima quelle dello scaglione aperto, poi le altre.
    // Il rilevamento volti, più lento, gira solo con il criterio "sorrisi".
    var analysisProgress by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    LaunchedEffect(allGroups, criterion, currentBatchIndex, filter) {
        val similar = allGroups.orEmpty().filter { it.type == GroupType.SIMILAR_PHOTO }
        if (similar.isEmpty()) return@LaunchedEffect
        val first = batch.filter { it.type == GroupType.SIMILAR_PHOTO }.flatMap { it.files }
        val ordered = (first + similar.flatMap { it.files }).distinctBy { it.uri }
        try {
            onAnalyzePhotos(ordered, criterion == KeepCriterion.SMILES) { done, total -> analysisProgress = done to total }
        } finally {
            analysisProgress = null
        }
    }

    var visibleCounts by remember { mutableStateOf(emptyMap<String, Int>()) }
    var viewer by remember { mutableStateOf<Pair<MediaGroup, Int>?>(null) }
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    fun goToBatch(index: Int) {
        batchIndex = index
        scope.launch { listState.scrollToItem(1) }
    }

    Scaffold(containerColor = Paper, bottomBar = {
        Surface(color = Color.White, shadowElevation = 12.dp) {
            Button(
                onClick = { onDeleteClick(batchCandidates, currentBatchIndex + 1) },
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
                            MediaFilter.ALL to "Tutti", MediaFilter.PHOTOS to "Foto", MediaFilter.AUDIO to "Audio",
                            MediaFilter.DOCUMENTS to "Documenti", MediaFilter.OTHER to "Altri file e video"
                        ).forEach { (value, label) ->
                            FilterChip(selected = filter == value, onClick = { filter = value; batchIndex = 0 }, label = { Text(label) })
                        }
                    }
                    if (hasSimilarPhotos) {
                        Text("Nelle foto simili tieni quella con…", color = Muted, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 10.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
                            FilterChip(selected = criterion == KeepCriterion.RESOLUTION, onClick = { onCriterionChange(KeepCriterion.RESOLUTION) }, label = { Text("Definizione migliore") })
                            FilterChip(selected = criterion == KeepCriterion.SMILES, onClick = { onCriterionChange(KeepCriterion.SMILES) }, label = { Text("Più sorrisi verso la fotocamera") })
                        }
                        analysisProgress?.let { (done, total) ->
                            LinearProgressIndicator(progress = { if (total == 0) 0f else done.toFloat() / total }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp), color = Sage)
                            Text(
                                "${if (criterion == KeepCriterion.SMILES) "Analisi di volti e definizione" else "Analisi della definizione"}: $done di $total foto. Le spunte si aggiornano man mano.",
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
                            firstGroup = currentBatchIndex * GROUPS_PER_BATCH + 1,
                            lastGroup = currentBatchIndex * GROUPS_PER_BATCH + batch.size,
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
                            suggested = group.type == GroupType.SIMILAR_PHOTO && file.uri == keepers[group.id],
                            details = fileDetails(file, photoStats[file.uri]?.takeIf { it.matches(file) }),
                            onKeepChange = onKeepChange,
                            onPlay = onPlay,
                            onOpen = { viewer = group to index }
                        )
                    }
                    item(key = "e-${group.id}", contentType = "group-footer") {
                        GroupFooter(
                            hidden = group.files.size - shown,
                            onShowMore = { visibleCounts = visibleCounts + (group.id to shown + MORE_FILES_STEP) }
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
            isSuggested = { group.type == GroupType.SIMILAR_PHOTO && it.uri == keepers[group.id] },
            details = { fileDetails(it, photoStats[it.uri]?.takeIf { s -> s.matches(it) }) },
            onKeepChange = onKeepChange,
            onDismiss = { viewer = null }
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
    group: MediaGroup, file: MediaFile, keep: Boolean, suggested: Boolean, details: String,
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
                    Text(file.displayName, maxLines = 2, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Medium)
                    Text(details, color = Muted, style = MaterialTheme.typography.bodySmall)
                    if (suggested) Text("Consigliata da tenere", color = Sage, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold)
                    if (group.kind == "document" || group.kind == "file") {
                        val folder = Uri.parse(file.uri).path?.substringBeforeLast('/')?.substringAfterLast('/') ?: ""
                        Text(folder, maxLines = 1, overflow = TextOverflow.Ellipsis, color = Muted, style = MaterialTheme.typography.labelSmall)
                    }
                    if (previewable) Text("Tocca per vedere a schermo intero", color = Muted, style = MaterialTheme.typography.labelSmall)
                    if (group.kind == "audio") TextButton(onClick = { onPlay(file) }, contentPadding = PaddingValues(0.dp)) { Text("Ascolta") }
                }
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Checkbox(checked = keep, onCheckedChange = { onKeepChange(file, it) })
                    Text("Mantieni", style = MaterialTheme.typography.labelSmall, color = Muted)
                }
            }
        }
    }
}

@Composable
private fun GroupFooter(hidden: Int, onShowMore: () -> Unit) {
    Column {
        Surface(color = Color.White, shape = RoundedCornerShape(bottomStart = 20.dp, bottomEnd = 20.dp), modifier = Modifier.fillMaxWidth()) {
            if (hidden > 0) {
                Column(Modifier.padding(horizontal = 14.dp)) {
                    HorizontalDivider(color = Color(0xFFEDEDE8))
                    OutlinedButton(onClick = onShowMore, modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp)) {
                        Text("Mostra altri ${minOf(hidden, MORE_FILES_STEP)} (ne restano $hidden)")
                    }
                }
            } else {
                Spacer(Modifier.height(8.dp))
            }
        }
        Spacer(Modifier.height(12.dp))
    }
}

private fun buildGroups(media: List<MediaFile>): List<MediaGroup> {
    val result = mutableListOf<MediaGroup>()
    val used = mutableSetOf<String>()
    media.filter { it.sha256.isNotBlank() && it.sizeBytes > 0 }.groupBy { it.sha256 }.values.filter { it.size > 1 }.forEach { matches ->
        val kind = matches.map { it.kind }.distinct().singleOrNull() ?: "file"
        result += MediaGroup("exact-${matches.first().sha256}", kind, "Copie identiche", matches, GroupType.EXACT)
        used += matches.map { it.uri }
    }

    val remainingImages = media.filter { it.kind == "image" && it.uri !in used }
    val imageTree = PerceptualHashTree()
    remainingImages.forEach { item -> item.perceptualHash?.let { imageTree.add(it, item) } }
    imageTree.groups().filter { it.size > 1 }.forEachIndexed { index, group ->
        result += MediaGroup("photo-similar-$index-${group.first().uri.hashCode()}", "image", "Foto visivamente simili", group, GroupType.SIMILAR_PHOTO)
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

    result += similarNameGroups(media.filter { it.uri !in used })
    // Le chiavi della LazyColumn devono essere uniche, altrimenti l'app si chiude.
    val seenIds = HashSet<String>()
    val unique = result.mapIndexed { index, group -> if (seenIds.add(group.id)) group else group.copy(id = "${group.id}-$index") }
    return unique.sortedWith(
        compareBy<MediaGroup> {
            when (it.kind) {
                "image" -> 0
                "audio" -> 1
                "document" -> 2
                else -> 3
            }
        }.thenBy { it.label }
    )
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

private fun formatDuration(ms: Long): String {
    val totalSeconds = ms / 1000
    return "%d:%02d".format(totalSeconds / 60, totalSeconds % 60)
}
