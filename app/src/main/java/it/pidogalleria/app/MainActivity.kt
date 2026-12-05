package it.pidogalleria.app

import android.Manifest
import android.content.Context
import android.content.Intent
import android.os.Environment
import android.os.StatFs
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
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
import androidx.compose.foundation.border
import androidx.compose.ui.draw.alpha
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
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.ExperimentalFoundationApi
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
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.ui.platform.LocalContext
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
    // Audio in ascolto (barra in alto) e audio da rinominare.
    private var nowPlaying by mutableStateOf<MediaFile?>(null)
    private var playing by mutableStateOf(false)
    private var renameTarget by mutableStateOf<MediaFile?>(null)
    private var resumeHandler: (() -> Unit)? = null
    // Memoria liberata, aggiornata in tempo reale durante l'eliminazione.
    private var deleteProgress by mutableStateOf<DeleteProgress?>(null)
    private var freedTotal by mutableStateOf(0L)
    private val notificationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    /** Su Android 13+ serve il permesso per avvisare quando il confronto in background è finito. */
    private fun askNotificationPermissionOnce() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) return
        val prefs = getSharedPreferences("scan", MODE_PRIVATE)
        if (prefs.getBoolean("notifications_asked", false)) return
        prefs.edit().putBoolean("notifications_asked", true).apply()
        notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        db = AppDatabase.get(this)
        askNotificationPermissionOnce()
        // Analisi delle immagini sensibili nuove (riprende da dove era rimasta).
        val startPrefs = getSharedPreferences("scan", MODE_PRIVATE)
        if (MediaScanner.hasStorageAccess(this) && !startPrefs.getBoolean("running", false) && !startPrefs.getBoolean("analyses_paused", false)) {
            SensitiveWorker.enqueue(this)
            ChildVoiceWorker.enqueue(this)
            JunkWorker.enqueue(this)
        }
        freedTotal = getSharedPreferences("scan", MODE_PRIVATE).getLong("freed_total", 0L)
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
            var groupsStamp by remember { mutableStateOf(0L) }
            var groupsRunning by remember { mutableStateOf(false) }
            var freeSpace by remember { mutableStateOf(0L) }
            var sensitiveStatus by remember { mutableStateOf(SensitiveStatus(false, 0, 0, "", 0L)) }
            var childStatus by remember { mutableStateOf(SensitiveStatus(false, 0, 0, "", 0L)) }
            var junkStatus by remember { mutableStateOf(SensitiveStatus(false, 0, 0, "", 0L)) }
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
                    groupsStamp = prefs.getLong("groups_stamp", 0L)
                    groupsRunning = prefs.getBoolean("groups_running", false)
                    sensitiveStatus = SensitiveStatus(
                        running = prefs.getBoolean("sensitive_running", false),
                        done = prefs.getInt("sensitive_done", 0),
                        total = prefs.getInt("sensitive_total", 0),
                        status = prefs.getString("sensitive_status", "") ?: "",
                        stamp = prefs.getLong("sensitive_stamp", 0L)
                    )
                    junkStatus = SensitiveStatus(
                        running = prefs.getBoolean("junk_running", false),
                        done = prefs.getInt("junk_done", 0),
                        total = prefs.getInt("junk_total", 0),
                        status = prefs.getString("junk_status", "") ?: "",
                        stamp = prefs.getLong("junk_stamp", 0L)
                    )
                    childStatus = SensitiveStatus(
                        running = prefs.getBoolean("child_running", false),
                        done = prefs.getInt("child_done", 0),
                        total = prefs.getInt("child_total", 0),
                        status = prefs.getString("child_status", "") ?: "",
                        stamp = prefs.getLong("child_stamp", 0L)
                    )
                    freeSpace = runCatching { StatFs(Environment.getExternalStorageDirectory().path).availableBytes }.getOrDefault(0L)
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
            var pendingMove by remember { mutableStateOf(emptyList<MediaFile>()) }
            var pendingMoveScope by remember { mutableStateOf("") }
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
                    onMoveHidden = { files, scope -> pendingMove = files; pendingMoveScope = scope; showMoveConfirm = true },
                    groupsStamp = groupsStamp,
                    groupsRunning = groupsRunning,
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
                    onPlay = { file -> playAudio(file) },
                    onDeleteClick = { selected, scope -> pendingItems = selected; pendingScope = scope; showDeleteConfirm = true },
                    deleteProgress = deleteProgress,
                    freedTotal = freedTotal,
                    freeSpace = freeSpace,
                    sensitiveStatus = sensitiveStatus,
                    onSaveAudio = ::saveAudio,
                    childStatus = childStatus,
                    junkStatus = junkStatus,
                    onRename = { renameTarget = it },
                    onStop = {
                        ScanWorker.stopAll(this@MainActivity)
                        Toast.makeText(this@MainActivity, "Scansione e analisi fermate", Toast.LENGTH_SHORT).show()
                    },
                    onRestart = {
                        if (!hasFullAccess) showAccessRationale = true
                        else lifecycleScope.launch(Dispatchers.IO) { ScanWorker.restartFromScratch(this@MainActivity) }
                    }
                )
                // Barra dell'audio in ascolto: tenendola premuta 3 secondi si rinomina l'audio.
                nowPlaying?.let { file ->
                    NowPlayingBar(
                        file = file,
                        playing = playing,
                        onTogglePause = ::togglePause,
                        onStop = ::stopAudio,
                        onRename = { renameTarget = file }
                    )
                }
                renameTarget?.let { file ->
                    RenameDialog(
                        file = file,
                        onConfirm = { name -> renameTarget = null; renameFile(file, name) },
                        onDismiss = { renameTarget = null }
                    )
                }
            }
            if (showDeleteConfirm) {
                AlertDialog(
                    onDismissRequest = { showDeleteConfirm = false },
                    title = { Text("Conferma eliminazione") },
                    text = { Text("$pendingScope: ${pendingItems.size} file spuntati per l’eliminazione (${formatSize(pendingItems.sumOf { it.sizeBytes })}). Il resto non viene toccato e i file senza spunta rossa sono esclusi. Verranno eliminati solo dopo questa conferma.") },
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
                    text = { Text("$pendingMoveScope: ${pendingMove.size} foto e video verranno spostati nell’album “${GalleryHelper.SAVED_ALBUM}” (cartella Immagini) e diventeranno visibili in galleria. Le app che li avevano salvati non li troveranno più nella cartella originale.") },
                    confirmButton = {
                        TextButton(onClick = {
                            showMoveConfirm = false
                            moveToGallery(pendingMove)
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
                GalleryHelper.moveAndRecord(this@MainActivity, files, GalleryHelper.SAVED_ALBUM)
            }
            val message = if (result.failed == 0) "${result.moved.size} file ora sono in galleria, album “${GalleryHelper.SAVED_ALBUM}”"
            else "${result.moved.size} spostati in galleria; ${result.failed} non spostati"
            Toast.makeText(this@MainActivity, message, Toast.LENGTH_LONG).show()
        }
    }

    /** Sposta gli audio scelti nella cartella Musica/Audio salvati. */
    private fun saveAudio(files: List<MediaFile>) {
        if (files.isEmpty()) return
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                GalleryHelper.moveAndRecord(this@MainActivity, files, GalleryHelper.AUDIO_ALBUM, Environment.DIRECTORY_MUSIC)
            }
            val message = if (result.failed == 0) "${result.moved.size} audio spostati in Musica/“${GalleryHelper.AUDIO_ALBUM}”"
            else "${result.moved.size} audio spostati; ${result.failed} non spostati"
            Toast.makeText(this@MainActivity, message, Toast.LENGTH_LONG).show()
        }
    }

    override fun onResume() {
        super.onResume()
        resumeHandler?.invoke()
    }

    private fun playAudio(file: MediaFile) {
        try {
            player?.release()
            player = MediaPlayer.create(this, Uri.parse(file.uri))?.also { current ->
                current.setOnCompletionListener {
                    it.release()
                    if (player === it) {
                        player = null
                        playing = false
                    }
                }
                current.start()
            }
            if (player == null) {
                nowPlaying = null
                playing = false
                Toast.makeText(this, "Impossibile riprodurre questo audio", Toast.LENGTH_SHORT).show()
            } else {
                nowPlaying = file
                playing = true
            }
        } catch (_: Exception) { Toast.makeText(this, "Impossibile riprodurre questo audio", Toast.LENGTH_SHORT).show() }
    }

    private fun togglePause() {
        val current = player
        if (current == null) {
            nowPlaying?.let(::playAudio)
            return
        }
        if (current.isPlaying) {
            current.pause()
            playing = false
        } else {
            current.start()
            playing = true
        }
    }

    private fun stopAudio() {
        player?.release()
        player = null
        playing = false
        nowPlaying = null
    }

    private fun renameFile(file: MediaFile, newName: String) {
        lifecycleScope.launch {
            val (destination, error) = withContext(Dispatchers.IO) { GalleryHelper.rename(this@MainActivity, file, newName) }
            if (destination == null) {
                Toast.makeText(this@MainActivity, error ?: "Impossibile rinominare", Toast.LENGTH_LONG).show()
            } else {
                if (nowPlaying?.uri == file.uri) nowPlaying = file.copy(uri = Uri.fromFile(destination).toString(), displayName = destination.name)
                Toast.makeText(this@MainActivity, "Rinominato in “${destination.name}”", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun deleteSelectedFiles(files: List<MediaFile>) {
        if (files.isEmpty()) return
        if (!MediaScanner.hasStorageAccess(this)) {
            Toast.makeText(this, "L’accesso ai file non è più attivo. Riabilitalo nelle Impostazioni.", Toast.LENGTH_LONG).show()
            return
        }
        if (deleteProgress?.finished == false) {
            Toast.makeText(this, "Attendi la fine dell’eliminazione in corso", Toast.LENGTH_SHORT).show()
            return
        }
        val prefs = getSharedPreferences("scan", MODE_PRIVATE)
        val startTotal = prefs.getLong("freed_total", 0L)
        deleteProgress = DeleteProgress(0, files.size, 0L, finished = false)
        lifecycleScope.launch {
            val (deleted, failed) = withContext(Dispatchers.IO) {
                val deleted = mutableListOf<String>()
                var failed = 0
                var freed = 0L
                var lastUpdate = 0L
                files.forEachIndexed { index, item ->
                    val uri = Uri.parse(item.uri)
                    val path = uri.path
                    val file = if (uri.scheme == "file" && path != null) File(path) else null
                    val size = file?.length() ?: 0L
                    if (file != null && file.isFile && file.delete()) {
                        deleted += item.uri
                        freed += size
                    } else failed++
                    // Aggiornamento in tempo reale (al massimo ogni 80 ms per non rallentare).
                    val now = System.currentTimeMillis()
                    if (now - lastUpdate >= 80 || index == files.lastIndex) {
                        lastUpdate = now
                        withContext(Dispatchers.Main) {
                            deleteProgress = DeleteProgress(index + 1, files.size, freed, finished = false)
                            freedTotal = startTotal + freed
                        }
                    }
                }
                prefs.edit().putLong("freed_total", startTotal + freed).apply()
                withContext(Dispatchers.Main) {
                    deleteProgress = DeleteProgress(deleted.size, files.size, freed, finished = true)
                    freedTotal = startTotal + freed
                }
                runCatching { GroupsStore.applyChanges(this@MainActivity, removed = deleted.toSet()) }
                deleted.chunked(500).forEach { db.mediaDao().deleteUris(it) }
                deleted to failed
            }
            val freedText = formatSize(deleteProgress?.freedBytes ?: 0L)
            val message = if (failed == 0) "Eliminati ${deleted.size} file · liberati $freedText" else "Eliminati ${deleted.size} (liberati $freedText); $failed non eliminati"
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


private enum class MediaFilter { ALL, SIMILAR, PHOTOS, SCREENSHOTS, JUNK_IMAGES, SENSITIVE, VIDEOS, SOCIAL_VIDEOS, AUDIO, WHATSAPP_AUDIO, CHILD, DOCUMENTS, NOTES, OTHER }

private val FILTER_LABELS = listOf(
    MediaFilter.ALL to "Doppioni", MediaFilter.SIMILAR to "Simili", MediaFilter.PHOTOS to "Foto", MediaFilter.SCREENSHOTS to "Screenshot", MediaFilter.JUNK_IMAGES to "Non foto", MediaFilter.SENSITIVE to "Sensibili", MediaFilter.VIDEOS to "Video", MediaFilter.SOCIAL_VIDEOS to "Video social",
    MediaFilter.AUDIO to "Audio", MediaFilter.WHATSAPP_AUDIO to "Audio di WhatsApp", MediaFilter.CHILD to "Audio con bambini", MediaFilter.DOCUMENTS to "Documenti", MediaFilter.NOTES to "Note", MediaFilter.OTHER to "Altri file"
)

/** Gruppi di file simili (non copie identiche): categoria "Simili". */
private val SIMILAR_TYPES = setOf(GroupType.SIMILAR_PHOTO, GroupType.SIMILAR_VIDEO, GroupType.SIMILAR_AUDIO, GroupType.SIMILAR_NAME)

/** Avanzamento di un'eliminazione, aggiornato file per file. */
internal data class DeleteProgress(val done: Int, val total: Int, val freedBytes: Long, val finished: Boolean)

private const val GROUPS_PER_BATCH = 50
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
    hiddenMedia: List<MediaFile>, onMoveHidden: (List<MediaFile>, String) -> Unit,
    groupsStamp: Long, groupsRunning: Boolean,
    onAnalyzePhotos: suspend (List<MediaFile>, (Int, Int) -> Unit) -> Unit,
    scanning: Boolean, lastScanText: String, backgroundEnabled: Boolean,
    progressFraction: Float, progressCurrent: Int, progressTotal: Int, progressStage: String,
    hasAccess: Boolean, onScan: () -> Unit, onRequestAccess: () -> Unit,
    onBackgroundChange: (Boolean) -> Unit, onKeepChange: (MediaFile, Boolean) -> Unit,
    onPlay: (MediaFile) -> Unit, onDeleteClick: (List<MediaFile>, String) -> Unit,
    deleteProgress: DeleteProgress?, freedTotal: Long, freeSpace: Long,
    sensitiveStatus: SensitiveStatus,
    onSaveAudio: (List<MediaFile>) -> Unit,
    childStatus: SensitiveStatus,
    junkStatus: SensitiveStatus,
    onRename: (MediaFile) -> Unit,
    onStop: () -> Unit,
    onRestart: () -> Unit
) {
    val context = LocalContext.current
    var filter by rememberSaveable { mutableStateOf(MediaFilter.ALL) }
    // Il confronto gira in background (GroupsWorker / ScanWorker) e salva il risultato su file:
    // qui si legge soltanto. Se il risultato salvato è vecchio lo si mostra comunque (senza i file
    // spariti) e intanto si avvia un nuovo confronto, che continua anche ad app chiusa.
    val groupsState by produceState<Pair<GroupsResult, Boolean>?>(initialValue = null, media, groupsStamp, scanning) {
        val current = media ?: return@produceState
        val loaded = withContext(Dispatchers.Default) {
            val signature = GroupsStore.signature(current)
            val raw = withContext(Dispatchers.IO) { GroupsStore.load(context) }
            when {
                raw != null -> GroupsStore.resolve(raw, current) to (raw.signature == signature)
                current.isEmpty() -> GroupsResult(emptyList(), emptySet()) to true
                else -> null
            }
        }
        value = loaded
        // Dopo "Ferma" il confronto non riparte da solo: riparte con la prossima scansione.
        val paused = context.getSharedPreferences("scan", Context.MODE_PRIVATE).getBoolean("analyses_paused", false)
        if (loaded?.second != true && !scanning && !paused) GroupsWorker.enqueue(context)
    }
    val groupsResult = groupsState?.first
    val groupsUpToDate = groupsState?.second == true
    val allGroups = groupsResult?.groups
    val socialUris = groupsResult?.socialUris.orEmpty()
    val editedScreenshots = groupsResult?.editedScreenshots.orEmpty()
    val hiddenUris = remember(hiddenMedia) { hiddenMedia.mapTo(HashSet()) { it.uri } }
    fun sourceOf(file: MediaFile) = GalleryHelper.sourceOf(file, inGallery = file.uri !in hiddenUris)
    val noteUris = remember(media) { media.orEmpty().filter { GalleryHelper.isNote(it) }.mapTo(HashSet()) { it.uri } }
    fun isNoteGroup(group: MediaGroup) = group.files.all { it.uri in noteUris }
    val groups = remember(allGroups, filter, noteUris) {
        allGroups?.filter { group ->
            // Le note (Samsung Notes, Keep, …) hanno una categoria a parte e non compaiono nelle altre.
            val note = isNoteGroup(group)
            // Doppioni (copie identiche) e simili stanno in categorie diverse.
            val similar = group.type in SIMILAR_TYPES
            when (filter) {
                MediaFilter.ALL -> !note && !similar
                MediaFilter.SIMILAR -> !note && similar
                MediaFilter.NOTES -> note
                MediaFilter.PHOTOS -> !note && !similar && group.kind == "image" && group.type != GroupType.SCREENSHOTS
                MediaFilter.SCREENSHOTS -> !note && group.type == GroupType.SCREENSHOTS
                MediaFilter.VIDEOS -> !note && !similar && group.kind == "video"
                MediaFilter.AUDIO -> !note && !similar && group.kind == "audio"
                MediaFilter.DOCUMENTS -> !note && !similar && group.kind == "document"
                MediaFilter.OTHER -> !note && !similar && group.kind == "file"
                MediaFilter.SENSITIVE, MediaFilter.CHILD, MediaFilter.WHATSAPP_AUDIO, MediaFilter.JUNK_IMAGES, MediaFilter.SOCIAL_VIDEOS -> false
            }
        }
    }
    // Scaglioni uno sotto l'altro nella stessa pagina. Negli screenshot ogni scaglione è un
    // gruppo di 30 screenshot; altrove 30 gruppi. Gli scaglioni sono stabili: dopo
    // un'eliminazione i gruppi dello scaglione successivo non scalano in quello appena verificato.
    val batchSize = if (filter == MediaFilter.SCREENSHOTS) 1 else GROUPS_PER_BATCH
    val batchers = remember { HashMap<MediaFilter, StableBatcher<String>>() }
    val batches = remember(groups, batchSize, filter) {
        batchers.getOrPut(filter) { StableBatcher() }.split(groups.orEmpty(), batchSize) { it.id }
    }
    val keepers = remember(groups, photoStats, socialUris) {
        groups.orEmpty().associate { it.id to pickKeeper(it, photoStats, socialUris) }
    }
    // Default: nei gruppi si tiene solo il migliore; i video scaricati dai social sono sempre spuntati.
    fun isKept(group: MediaGroup, file: MediaFile): Boolean =
        keepFlags[file.uri] ?: when (group.type) {
            GroupType.SCREENSHOTS -> file.uri in editedScreenshots
            else -> file.uri !in socialUris && (group.keepAllByDefault || file.uri == keepers[group.id])
        }
    val candidatesByBatch = remember(batches, keepFlags, keepers) {
        batches.associate { batch -> batch.number to batch.items.flatMap { group -> group.files.filterNot { isKept(group, it) } }.distinctBy { it.uri } }
    }
    val allCandidates = remember(candidatesByBatch) { candidatesByBatch.values.flatten().distinctBy { it.uri } }
    val totalCandidates = allCandidates.size
    // Audio tenuti da spostare in "Audio salvati" (seconda spunta, facoltativa).
    val audioSaveFlags = remember { mutableStateMapOf<String, Boolean>() }
    fun inAudioAlbum(file: MediaFile) = GalleryHelper.AUDIO_ALBUM.lowercase() in (Uri.parse(file.uri).path ?: "").lowercase().split('/')
    // Audio con voci di bambini (ascoltati in background da ChildVoiceWorker).
    val childData by produceState<Map<String, ChildVoiceStore.Result>?>(initialValue = null, childStatus.stamp) {
        value = withContext(Dispatchers.IO) { ChildVoiceStore.load(context) }
    }
    val childFiles = remember(childData, media) {
        val byUri = media.orEmpty().associateBy { it.uri }
        childData?.filter { it.value.found }?.mapNotNull { (uri, result) -> byUri[uri]?.takeIf { !GalleryHelper.isInAudioAlbum(it) }?.let { it to result.score } }
            ?.sortedByDescending { it.second }
    }
    val childUris = remember(childFiles) { childFiles.orEmpty().mapTo(HashSet()) { it.first.uri } }
    // Audio di WhatsApp già ascoltati e senza voci di bambini, dal più recente.
    val whatsAppAll = remember(media) { media.orEmpty().filter { GalleryHelper.isWhatsAppAudio(it) } }
    val whatsAppFiles = remember(whatsAppAll, childData) {
        childData?.let { data ->
            whatsAppAll.filter { file -> data[file.uri]?.let { !it.found && it.signature == ChildVoiceStore.signatureOf(file) } == true }
                .sortedByDescending { it.dateAdded }
                .map { it to 0f }
        }
    }
    val whatsAppPending = whatsAppAll.size - (whatsAppFiles?.size ?: 0) - whatsAppAll.count { it.uri in childUris }
    // Scaglioni da 50, stabili come gli altri.
    val audioBatchers = remember { HashMap<MediaFilter, StableBatcher<String>>() }
    val childBatches = remember(childFiles) {
        childFiles?.let { list -> audioBatchers.getOrPut(MediaFilter.CHILD) { StableBatcher() }.split(list, AUDIO_PER_BATCH) { it.first.uri } }
    }
    val whatsAppBatches = remember(whatsAppFiles) {
        whatsAppFiles?.let { list -> audioBatchers.getOrPut(MediaFilter.WHATSAPP_AUDIO) { StableBatcher() }.split(list, AUDIO_PER_BATCH) { it.first.uri } }
    }
    val audioToSave = if (filter == MediaFilter.CHILD || filter == MediaFilter.WHATSAPP_AUDIO) {
        (if (filter == MediaFilter.CHILD) childFiles else whatsAppFiles).orEmpty().map { it.first }
            .filter { audioSaveFlags[it.uri] == true && !inAudioAlbum(it) }
    } else {
        groups.orEmpty().filter { it.kind == "audio" }
            .flatMap { group -> group.files.filter { isKept(group, it) && audioSaveFlags[it.uri] == true && !inAudioAlbum(it) } }
            .distinctBy { it.uri }
    }
    val hasSimilarPhotos = remember(allGroups) { allGroups.orEmpty().any { it.type == GroupType.SIMILAR_PHOTO } }

    val listState = rememberLazyListState()
    // Scaglione visibile sullo schermo, dedotto dalla chiave degli elementi ("b-2", "g-2-…", "f-2-…").
    val visibleBatch by remember {
        derivedStateOf {
            listState.layoutInfo.visibleItemsInfo.firstNotNullOfOrNull { info ->
                (info.key as? String)?.split('-')?.getOrNull(1)?.toIntOrNull()
            }
        }
    }
    val currentBatch = batches.firstOrNull { it.number == visibleBatch } ?: batches.firstOrNull()
    val batchCandidates = currentBatch?.let { candidatesByBatch[it.number] }.orEmpty()
    val categoryName = FILTER_LABELS.first { it.first == filter }.second

    // Analisi delle foto simili, nell'ordine in cui compaiono scorrendo.
    var analysisProgress by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    LaunchedEffect(allGroups) {
        val similar = allGroups.orEmpty().filter { it.type == GroupType.SIMILAR_PHOTO }
        if (similar.isEmpty()) return@LaunchedEffect
        val ordered = similar.flatMap { it.files }.distinctBy { it.uri }
        try {
            onAnalyzePhotos(ordered) { done, total -> analysisProgress = done to total }
        } finally {
            analysisProgress = null
        }
    }

    var visibleCounts by remember { mutableStateOf(emptyMap<String, Int>()) }
    var viewer by remember { mutableStateOf<Pair<MediaGroup, Int>?>(null) }
    // Griglia dei file fuori galleria: tutti partono spuntati per l'eliminazione. Mostra la
    // categoria scelta; le note stanno solo nella categoria "Note".
    var showHiddenGrid by rememberSaveable { mutableStateOf(false) }
    var hiddenViewer by remember { mutableStateOf<Int?>(null) }
    val hiddenActions = remember { mutableStateMapOf<String, HiddenAction>() }
    fun hiddenActionOf(file: MediaFile) = hiddenActions[file.uri] ?: HiddenAction.DELETE
    val hiddenInCategory = remember(hiddenMedia, filter) {
        hiddenMedia.filter { file ->
            val note = GalleryHelper.isNote(file)
            when (filter) {
                MediaFilter.ALL -> !note
                MediaFilter.NOTES -> note
                MediaFilter.PHOTOS -> !note && file.kind == "image" && !isScreenshot(file)
                MediaFilter.SCREENSHOTS -> !note && isScreenshot(file)
                MediaFilter.VIDEOS -> !note && file.kind == "video"
                else -> false
            }
        }
    }
    val hiddenBatchers = remember { HashMap<MediaFilter, StableBatcher<String>>() }
    val hiddenBatches = remember(hiddenInCategory, filter) {
        hiddenBatchers.getOrPut(filter) { StableBatcher() }.split(hiddenInCategory, HIDDEN_PER_BATCH) { it.uri }
    }

    // Sezione "Sensibili".
    val scope = rememberCoroutineScope()
    val sensitiveData by produceState<SensitiveStore.Data?>(initialValue = null, sensitiveStatus.stamp) {
        value = withContext(Dispatchers.IO) { SensitiveStore.load(context) }
    }
    val mediaByUri = remember(media) { media.orEmpty().associateBy { it.uri } }
    val sensitiveFindings = remember(sensitiveData, mediaByUri) {
        sensitiveData?.findings?.mapNotNull { finding -> mediaByUri[finding.uri]?.let { finding to it } }
            ?.sortedByDescending { it.first.foundAt }
    }
    // "Non foto" e "Video social": già spuntati per l'eliminazione (salvo diversa scelta).
    val junkData by produceState<Map<String, JunkStore.Entry>?>(initialValue = null, junkStatus.stamp) {
        value = withContext(Dispatchers.IO) { JunkStore.load(context) }
    }
    val junkMarks = remember { mutableStateMapOf<String, Boolean>() }
    var junkReason by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(filter) { junkReason = null }
    val junkAll = remember(junkData, mediaByUri) {
        junkData?.mapNotNull { (uri, entry) ->
            if (entry.reasons.isEmpty()) null else mediaByUri[uri]?.takeIf { entry.signature == JunkStore.signatureOf(it) }?.let { it to entry }
        }
    }
    val junkOfFilter = remember(junkAll, filter) {
        junkAll?.filter { (file, _) -> if (filter == MediaFilter.SOCIAL_VIDEOS) file.kind == "video" else file.kind == "image" }
            ?.sortedWith(compareBy<Pair<MediaFile, JunkStore.Entry>>({ if (it.second.preselect) 0 else 1 }, { -it.first.dateAdded }))
    }
    val junkReasons = remember(junkOfFilter) {
        junkOfFilter.orEmpty().flatMap { it.second.reasons }.groupingBy { it }.eachCount().toList().sortedByDescending { it.second }
    }
    val junkShown = remember(junkOfFilter, junkReason) { junkOfFilter?.filter { junkReason == null || junkReason in it.second.reasons } }
    val junkBatchers = remember { HashMap<String, StableBatcher<String>>() }
    val junkBatches = remember(junkShown, filter, junkReason) {
        junkShown?.let { list -> junkBatchers.getOrPut("$filter|$junkReason") { StableBatcher() }.split(list, JUNK_PER_BATCH) { it.first.uri } }
    }
    fun isJunkMarked(file: MediaFile) = junkMarks[file.uri] ?: (junkData?.get(file.uri)?.preselect == true)
    val junkCurrentBatch = junkBatches?.let { list -> list.firstOrNull { it.number == visibleBatch } ?: list.firstOrNull() }
    val junkBatchToDelete = junkCurrentBatch?.items.orEmpty().map { it.first }.filter(::isJunkMarked)
    val junkAllToDelete = junkShown.orEmpty().map { it.first }.filter(::isJunkMarked)
    var junkViewer by remember { mutableStateOf<Pair<List<MediaFile>, Int>?>(null) }

    // Spunte "elimina" nelle sezioni Sensibili e audio; menu del tocco lungo (condividi, apri, elimina).
    val deleteMarks = remember { mutableStateMapOf<String, Boolean>() }
    var menuTarget by remember { mutableStateOf<Pair<MediaFile, (() -> Unit)?>?>(null) }
    val sectionFiles: List<MediaFile> = when (filter) {
        MediaFilter.SENSITIVE -> sensitiveFindings.orEmpty().map { it.second }
        MediaFilter.CHILD -> childFiles.orEmpty().map { it.first }
        MediaFilter.WHATSAPP_AUDIO -> whatsAppFiles.orEmpty().map { it.first }
        else -> emptyList()
    }
    val sectionToDelete = sectionFiles.filter { deleteMarks[it.uri] == true }.distinctBy { it.uri }
    var showPasswords by remember { mutableStateOf(false) }
    var showRestartConfirm by remember { mutableStateOf(false) }
    // Dopo un'azione con i pulsanti in basso su uno scaglione, lo schermo va all'inizio del successivo.
    var scrollTarget by remember { mutableStateOf<Pair<String, Long>?>(null) }
    LaunchedEffect(groups, junkShown, sensitiveFindings, childFiles, whatsAppFiles) {
        val (key, since) = scrollTarget ?: return@LaunchedEffect
        if (System.currentTimeMillis() - since > 15 * 60_000L) {
            scrollTarget = null
            return@LaunchedEffect
        }
        delay(300)
        listState.scrollToKey(key)
        scrollTarget = null
    }
    fun nextBatchKey(numbers: List<Int>, current: Int?, keyOf: (Int) -> String): Pair<String, Long>? {
        val position = numbers.indexOf(current ?: return null)
        return numbers.getOrNull(position + 1)?.let { keyOf(it) to System.currentTimeMillis() }
    }
    var showNoteWarning by remember { mutableStateOf(false) }
    var sensitiveViewer by remember { mutableStateOf<MediaFile?>(null) }

    Scaffold(containerColor = Paper, bottomBar = {
        Surface(color = Color.White, shadowElevation = 12.dp) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
                FreedSpaceBar(deleteProgress, freedTotal, freeSpace)
                if (filter == MediaFilter.JUNK_IMAGES || filter == MediaFilter.SOCIAL_VIDEOS) {
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(top = 8.dp)) {
                        Button(
                            onClick = {
                                val prefix = if (filter == MediaFilter.JUNK_IMAGES) "j" else "v"
                                scrollTarget = nextBatchKey(junkBatches.orEmpty().map { it.number }, junkCurrentBatch?.number) { "$prefix-$it-h" }
                                onDeleteClick(junkBatchToDelete, "Scaglione ${junkCurrentBatch?.number} · $categoryName")
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = BatchOrange, contentColor = Color.White),
                            enabled = junkBatchToDelete.isNotEmpty() && deleteProgress?.finished != false,
                            modifier = Modifier.weight(1f).height(56.dp),
                            shape = RoundedCornerShape(16.dp),
                            contentPadding = PaddingValues(horizontal = 8.dp)
                        ) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Text("Cancella scaglione ${junkCurrentBatch?.number ?: ""}", fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text("${junkBatchToDelete.size} file · ${formatSize(junkBatchToDelete.sumOf { it.sizeBytes })}", style = MaterialTheme.typography.labelSmall, maxLines = 1)
                            }
                        }
                        Button(
                            onClick = { scrollTarget = null; onDeleteClick(junkAllToDelete, "Tutti gli spuntati · $categoryName" + (junkReason?.let { " · $it" } ?: "")) },
                            enabled = junkAllToDelete.isNotEmpty() && deleteProgress?.finished != false,
                            colors = ButtonDefaults.buttonColors(containerColor = DeleteRed, contentColor = Color.White),
                            modifier = Modifier.weight(1f).height(56.dp),
                            shape = RoundedCornerShape(16.dp),
                            contentPadding = PaddingValues(horizontal = 8.dp)
                        ) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Text("Cancella tutti", fontWeight = FontWeight.Bold, maxLines = 1)
                                Text("${junkAllToDelete.size} file · ${formatSize(junkAllToDelete.sumOf { it.sizeBytes })}", style = MaterialTheme.typography.labelSmall, maxLines = 1)
                            }
                        }
                    }
                }
                if (filter == MediaFilter.SENSITIVE || filter == MediaFilter.CHILD || filter == MediaFilter.WHATSAPP_AUDIO) {
                    Button(
                        onClick = { onDeleteClick(sectionToDelete, "Categoria $categoryName") },
                        enabled = sectionToDelete.isNotEmpty() && deleteProgress?.finished != false,
                        colors = ButtonDefaults.buttonColors(containerColor = DeleteRed, contentColor = Color.White),
                        modifier = Modifier.fillMaxWidth().padding(top = 8.dp).height(52.dp),
                        shape = RoundedCornerShape(16.dp)
                    ) {
                        Icon(Icons.Default.DeleteOutline, contentDescription = null)
                        Text("  Cancella ${sectionToDelete.size} spuntati (${formatSize(sectionToDelete.sumOf { it.sizeBytes })})", fontWeight = FontWeight.SemiBold)
                    }
                }
                if (audioToSave.isNotEmpty()) {
                    OutlinedButton(
                        onClick = { onSaveAudio(audioToSave); audioToSave.forEach { audioSaveFlags.remove(it.uri) } },
                        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                        shape = RoundedCornerShape(14.dp)
                    ) { Text("Sposta ${audioToSave.size} audio in “${GalleryHelper.AUDIO_ALBUM}”", color = Sage, fontWeight = FontWeight.SemiBold) }
                }
                if (filter !in setOf(MediaFilter.CHILD, MediaFilter.WHATSAPP_AUDIO, MediaFilter.SENSITIVE, MediaFilter.JUNK_IMAGES, MediaFilter.SOCIAL_VIDEOS)) Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(top = 8.dp)) {
                    Button(
                        onClick = {
                            scrollTarget = nextBatchKey(batches.map { it.number }, currentBatch?.number) { "b-$it" }
                            onDeleteClick(batchCandidates, if (batches.size > 1) "Scaglione ${currentBatch?.number}" else "Categoria $categoryName")
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = BatchOrange, contentColor = Color.White),
                        enabled = batchCandidates.isNotEmpty() && deleteProgress?.finished != false,
                        modifier = Modifier.weight(1f).height(56.dp),
                        shape = RoundedCornerShape(16.dp),
                        contentPadding = PaddingValues(horizontal = 8.dp)
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(if (batches.size > 1) "Cancella scaglione ${currentBatch?.number}" else "Cancella", fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text("${batchCandidates.size} file · ${formatSize(batchCandidates.sumOf { it.sizeBytes })}", style = MaterialTheme.typography.labelSmall, maxLines = 1)
                        }
                    }
                    Button(
                        onClick = { scrollTarget = null; onDeleteClick(allCandidates, "Tutti gli spuntati della categoria $categoryName") },
                        enabled = allCandidates.isNotEmpty() && deleteProgress?.finished != false,
                        colors = ButtonDefaults.buttonColors(containerColor = DeleteRed, contentColor = Color.White),
                        modifier = Modifier.weight(1f).height(56.dp),
                        shape = RoundedCornerShape(16.dp),
                        contentPadding = PaddingValues(horizontal = 8.dp)
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text("Cancella tutti · $categoryName", fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text("$totalCandidates file · ${formatSize(allCandidates.sumOf { it.sizeBytes })}", style = MaterialTheme.typography.labelSmall, maxLines = 1)
                        }
                    }
                }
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
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 14.dp)) {
                                Button(onClick = onScan, enabled = !scanning, shape = RoundedCornerShape(13.dp)) {
                                    Icon(Icons.Default.Search, contentDescription = null)
                                    Text(if (scanning) "  Scansione avviata" else "  Scansiona tutto")
                                }
                                // Ferma la scansione e le analisi in background.
                                val anythingRunning = scanning || groupsRunning || sensitiveStatus.running || childStatus.running || junkStatus.running
                                if (anythingRunning) {
                                    OutlinedButton(
                                        onClick = onStop,
                                        shape = RoundedCornerShape(13.dp),
                                        border = androidx.compose.foundation.BorderStroke(1.dp, Color.White)
                                    ) { Text("Ferma", color = Color.White) }
                                }
                            }
                            TextButton(onClick = { showRestartConfirm = true }) {
                                Text("Ricomincia da capo", color = Color(0xFFE1E8E1))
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
                        FILTER_LABELS.forEach { (value, label) ->
                            FilterChip(selected = filter == value, onClick = { filter = value }, label = { Text(label) })
                        }
                    }
                    if (hiddenInCategory.isNotEmpty()) {
                        Card(colors = CardDefaults.cardColors(containerColor = Color.White), shape = RoundedCornerShape(18.dp), modifier = Modifier.padding(top = 12.dp)) {
                            Column(Modifier.fillMaxWidth().padding(16.dp)) {
                                Text(
                                    if (filter == MediaFilter.NOTES) "${hiddenInCategory.size} immagini delle note non sono in galleria"
                                    else "${hiddenInCategory.size} foto e video non sono in galleria",
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text("Stanno in cartelle nascoste o escluse dalla galleria. In “Rivedi” sono in griglia, a scaglioni da 50, già spuntati per l’eliminazione: un tocco li segna da spostare nell’album “${GalleryHelper.SAVED_ALBUM}”, due tocchi li lasciano dove sono.", color = Muted, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 4.dp))
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 8.dp)) {
                                    OutlinedButton(onClick = { showHiddenGrid = true }) { Text("Rivedi") }
                                    Button(onClick = { onMoveHidden(hiddenInCategory, "Tutti i file fuori galleria ($categoryName)") }) { Text("Metti tutto in galleria") }
                                }
                            }
                        }
                    }
                    if (hasSimilarPhotos && filter == MediaFilter.SIMILAR) {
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
                        batches.size > 1 -> "${groups.size} gruppi simili in ${batches.size} scaglioni · $totalCandidates candidati in tutto (${formatSize(allCandidates.sumOf { it.sizeBytes })})"
                        else -> "${groups.size} gruppi simili · $totalCandidates candidati in tutto"
                    }
                    Text(summary, color = Muted, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 7.dp))
                    if (groups != null && !groupsUpToDate && !scanning) {
                        Card(colors = CardDefaults.cardColors(containerColor = Color(0xFFE8EEE8)), shape = RoundedCornerShape(14.dp), modifier = Modifier.padding(top = 8.dp)) {
                            Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = Sage)
                                Text(
                                    "Questi risultati vengono dal confronto precedente. Il nuovo confronto prosegue in background anche ad app chiusa: al termine riceverai una notifica.",
                                    color = Muted, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(start = 10.dp)
                                )
                            }
                        }
                    }
                }
            }
            when {
                filter == MediaFilter.JUNK_IMAGES || filter == MediaFilter.SOCIAL_VIDEOS -> junkGridItems(
                    keyPrefix = if (filter == MediaFilter.JUNK_IMAGES) "j" else "v",
                    title = if (filter == MediaFilter.JUNK_IMAGES) "Immagini che non sono foto" else "Video scaricati dai social",
                    description = if (filter == MediaFilter.JUNK_IMAGES)
                        "Meme, buongiornissimi, GIF, disegni e grafiche, immagini sfocate o tutte nere, prodotti, oggetti e panorami senza persone. Riconosciuti sul telefono, senza internet. Partono spuntati per l’eliminazione, tranne oggetti e panorami fotografati con la fotocamera."
                    else
                        "Video non girati con la fotocamera, con scritte o loghi sovrimpressi (TikTok, Reels, @nomi…) o con musica in sottofondo. Partono spuntati per l’eliminazione.",
                    status = junkStatus,
                    batches = junkBatches,
                    totalFiles = junkShown?.size ?: 0,
                    reasons = junkReasons,
                    selectedReason = junkReason,
                    onReasonChange = { junkReason = it },
                    isMarked = ::isJunkMarked,
                    onMarkChange = { file, value -> junkMarks[file.uri] = value },
                    onOpen = { file ->
                        val list = junkShown.orEmpty().map { it.first }
                        junkViewer = list to list.indexOfFirst { it.uri == file.uri }.coerceAtLeast(0)
                    },
                    onMenu = { file ->
                        menuTarget = file to {
                            val list = junkShown.orEmpty().map { it.first }
                            junkViewer = list to list.indexOfFirst { it.uri == file.uri }.coerceAtLeast(0)
                        }
                    },
                    onAnalyze = { JunkWorker.enqueue(context, userRequested = true) },
                    activeNumber = junkCurrentBatch?.number
                )
                filter == MediaFilter.CHILD -> audioSectionItems(
                    keyPrefix = "child",
                    title = "Audio con bambini",
                    description = "Gli audio vengono ascoltati sul telefono, senza internet, con il riconoscimento dei suoni di Google (YAMNet): parlato e canto di bambini, balbettio, pianto e risate di neonato, bambini che giocano. Funziona meglio con bambini piccoli. I più sicuri sono in alto.",
                    emptyText = if (childStatus.running) "Nessun audio con voci di bambini finora." else "Nessun audio con voci di bambini trovato.",
                    status = childStatus,
                    batches = childBatches,
                    totalFiles = childFiles?.size ?: 0,
                    pendingText = null,
                    showScore = true,
                    isSaveChecked = { audioSaveFlags[it.uri] == true },
                    canSave = { !inAudioAlbum(it) },
                    onSaveChange = { file, value -> audioSaveFlags[file.uri] = value },
                    onPlay = onPlay,
                    onAnalyze = { ChildVoiceWorker.enqueue(context, userRequested = true) },
                    isDeleteChecked = { deleteMarks[it.uri] == true },
                    onDeleteChange = { file, value -> deleteMarks[file.uri] = value },
                    onMenu = { file -> menuTarget = file to { onPlay(file) } }
                )
                filter == MediaFilter.WHATSAPP_AUDIO -> audioSectionItems(
                    keyPrefix = "wa",
                    title = "Audio di WhatsApp",
                    description = "Vocali e audio di WhatsApp (anche Business) in cui non sono state sentite voci di bambini; quelli con bambini stanno in “Audio con bambini”. Dal più recente.",
                    emptyText = if (childStatus.running) "Nessun audio di WhatsApp ascoltato finora." else "Nessun audio di WhatsApp senza bambini.",
                    status = childStatus,
                    batches = whatsAppBatches,
                    totalFiles = whatsAppFiles?.size ?: 0,
                    pendingText = if (whatsAppPending > 0) "$whatsAppPending audio di WhatsApp ancora da ascoltare: compariranno qui o in “Audio con bambini”." else null,
                    showScore = false,
                    isSaveChecked = { audioSaveFlags[it.uri] == true },
                    canSave = { !inAudioAlbum(it) },
                    onSaveChange = { file, value -> audioSaveFlags[file.uri] = value },
                    onPlay = onPlay,
                    onAnalyze = { ChildVoiceWorker.enqueue(context, userRequested = true) },
                    isDeleteChecked = { deleteMarks[it.uri] == true },
                    onDeleteChange = { file, value -> deleteMarks[file.uri] = value },
                    onMenu = { file -> menuTarget = file to { onPlay(file) } }
                )
                filter == MediaFilter.SENSITIVE -> sensitiveItems(
                    status = sensitiveStatus,
                    findings = sensitiveFindings,
                    showPasswords = showPasswords,
                    onTogglePasswords = { showPasswords = !showPasswords },
                    onAnalyze = { SensitiveWorker.enqueue(context, userRequested = true) },
                    onCreateNote = { showNoteWarning = true },
                    onCopy = {
                        val clipboard = context.getSystemService(android.content.ClipboardManager::class.java)
                        val clip = android.content.ClipData.newPlainText("Account", SensitiveStore.noteText(sensitiveFindings.orEmpty().map { it.first }))
                        // Android 13+: il contenuto copiato non viene mostrato nell'anteprima.
                        clip.description.extras = android.os.PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
                        clipboard?.setPrimaryClip(clip)
                        Toast.makeText(context, "Account copiati", Toast.LENGTH_SHORT).show()
                    },
                    onOpen = { file -> sensitiveViewer = file },
                    isDeleteChecked = { deleteMarks[it.uri] == true },
                    onDeleteChange = { file, value -> deleteMarks[file.uri] = value },
                    onMenu = { file -> menuTarget = file to { sensitiveViewer = file } },
                    onDismiss = { finding, file ->
                        scope.launch {
                            val ok = withContext(Dispatchers.IO) { SensitiveStore.dismiss(context, finding, file) }
                            Toast.makeText(context, if (ok) "Rimessa al suo posto" else "Impossibile rimetterla al suo posto", Toast.LENGTH_SHORT).show()
                        }
                    }
                )
                media == null || groups == null -> item(key = "loading") {
                    Card(colors = CardDefaults.cardColors(containerColor = Color.White), shape = RoundedCornerShape(18.dp)) {
                        Row(Modifier.fillMaxWidth().padding(20.dp), verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 3.dp, color = Sage)
                            Text(
                                when {
                                    media == null -> "Caricamento dei risultati della scansione…"
                                    scanning -> "Il confronto partirà al termine della scansione, in background."
                                    else -> "Confronto di ${media.size} file in corso in background. Puoi chiudere l’app: al termine riceverai una notifica."
                                },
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
                else -> batches.forEachIndexed { position, batch ->
                    val batchIndex = batch.number
                    // Lo scaglione a cui si riferisce il pulsante in basso è evidenziato; gli altri sono attenuati.
                    val active = batches.size == 1 || batchIndex == currentBatch?.number
                    val itemAlpha = if (active) 1f else INACTIVE_ALPHA
                    if (batches.size > 1) {
                        item(key = "b-$batchIndex", contentType = "batch-header") {
                            val checked = candidatesByBatch[batchIndex].orEmpty()
                            BatchHeader(
                                number = batchIndex,
                                first = position == 0,
                                groupCount = batch.items.size,
                                candidates = checked.size,
                                candidateBytes = checked.sumOf { it.sizeBytes },
                                active = active
                            )
                        }
                    }
                    batch.items.forEach { group ->
                        // Ogni file è un elemento separato della LazyColumn: anche un gruppo con migliaia
                        // di file viene disegnato solo per la parte visibile sullo schermo.
                        val shown = minOf(group.files.size, visibleCounts[group.id] ?: INITIAL_FILES_PER_GROUP)
                        item(key = "g-$batchIndex-${group.id}", contentType = "group-header") {
                            Box(Modifier.alpha(itemAlpha)) { GroupHeader(group) }
                        }
                        itemsIndexed(
                            group.files.subList(0, shown),
                            key = { _, file -> "f-$batchIndex-${group.id}-${file.uri}" },
                            contentType = { _, _ -> "file-row" }
                        ) { index, file ->
                            Box(Modifier.alpha(itemAlpha)) { FileRow(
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
                                onOpen = { viewer = group to index },
                                saveAudio = if (group.kind == "audio" && isKept(group, file) && !inAudioAlbum(file)) audioSaveFlags[file.uri] == true else null,
                                onSaveAudioChange = { audioSaveFlags[file.uri] = it },
                                childVoice = file.uri in childUris,
                                onLongPress = {
                                    menuTarget = file to when {
                                        file.isPreviewable() -> ({ viewer = group to index })
                                        group.kind == "audio" -> ({ onPlay(file) })
                                        else -> null
                                    }
                                }
                            ) }
                        }
                        item(key = "e-$batchIndex-${group.id}", contentType = "group-footer") {
                            val checked = group.files.filterNot { isKept(group, it) }
                            Box(Modifier.alpha(itemAlpha)) {
                                GroupFooter(
                                    hidden = group.files.size - shown,
                                    checkedCount = checked.size,
                                    onShowMore = { visibleCounts = visibleCounts + (group.id to shown + MORE_FILES_STEP) },
                                    onDelete = { onDeleteClick(checked, "Gruppo “${group.label}”") }
                                )
                            }
                        }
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
    if (showNoteWarning) {
        AlertDialog(
            onDismissRequest = { showNoteWarning = false },
            title = { Text("Creare la nota con le password?") },
            text = {
                Text("Si apre la scelta dell’app di note (Samsung Notes, Keep, …) con tutti gli account già scritti: tocca Salva nell’app. Le password saranno in chiaro nella nota e, se l’app di note si sincronizza (Google, Samsung Cloud), anche nel cloud. Per tenerle al sicuro è meglio un gestore di password.")
            },
            confirmButton = {
                TextButton(onClick = {
                    showNoteWarning = false
                    val text = SensitiveStore.noteText(sensitiveFindings.orEmpty().map { it.first })
                    val send = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_SUBJECT, "Account")
                        putExtra(Intent.EXTRA_TITLE, "Account")
                        putExtra(Intent.EXTRA_TEXT, text)
                    }
                    runCatching { context.startActivity(Intent.createChooser(send, "Salva la nota in…")) }
                        .onFailure { Toast.makeText(context, "Nessuna app di note trovata", Toast.LENGTH_LONG).show() }
                }) { Text("Crea nota") }
            },
            dismissButton = { TextButton(onClick = { showNoteWarning = false }) { Text("Annulla") } }
        )
    }
    sensitiveViewer?.let { file ->
        val files = sensitiveFindings.orEmpty().map { it.second }
        MediaViewer(
            files = files,
            startIndex = files.indexOfFirst { it.uri == file.uri }.coerceAtLeast(0),
            isKept = { true },
            isSuggested = { false },
            details = { f -> sensitiveFindings.orEmpty().firstOrNull { it.second.uri == f.uri }?.first?.let { "${it.category.label} · ${it.reasons.joinToString()}" } ?: "" },
            onKeepChange = { _, _ -> },
            onDismiss = { sensitiveViewer = null },
            showKeep = false
        )
    }
    if (showHiddenGrid) {
        HiddenMediaGrid(
            title = if (filter == MediaFilter.NOTES) "immagini delle note fuori galleria" else "foto e video fuori galleria · $categoryName",
            files = hiddenInCategory,
            batches = hiddenBatches,
            deleteProgress = deleteProgress,
            freedTotal = freedTotal,
            freeSpace = freeSpace,
            actionOf = ::hiddenActionOf,
            // Un tocco: tolta la spunta di eliminazione, passa da sola allo spostamento in galleria
            // (un altro tocco la rimette da eliminare).
            onTap = { file ->
                hiddenActions[file.uri] = if (hiddenActionOf(file) == HiddenAction.DELETE) HiddenAction.MOVE else HiddenAction.DELETE
            },
            // Due tocchi: resta dov'è, né eliminato né spostato (di nuovo due tocchi: da eliminare).
            onDoubleTap = { file ->
                hiddenActions[file.uri] = if (hiddenActionOf(file) == HiddenAction.KEEP) HiddenAction.DELETE else HiddenAction.KEEP
            },
            onMenu = { file, index -> menuTarget = file to { hiddenViewer = index } },
            onDelete = { files, scope -> onDeleteClick(files, scope) },
            onMove = { files, scope -> onMoveHidden(files, scope) },
            onDismiss = { showHiddenGrid = false }
        )
    }
    if (showRestartConfirm) {
        AlertDialog(
            onDismissRequest = { showRestartConfirm = false },
            title = { Text("Ricominciare da capo?") },
            text = {
                Text("Si fermano scansione e analisi, si cancellano i risultati calcolati (duplicati, voci di bambini, Non foto, Video social) e si riparte con una scansione completa di tutti i file. Nessun file viene eliminato o spostato; le spunte “Mantieni” e le immagini già trovate in “Sensibili” restano. Può richiedere molto tempo.")
            },
            confirmButton = { TextButton(onClick = { showRestartConfirm = false; onRestart() }) { Text("Ricomincia") } },
            dismissButton = { TextButton(onClick = { showRestartConfirm = false }) { Text("Annulla") } }
        )
    }
    junkViewer?.let { (files, start) ->
        MediaViewer(
            files = files,
            startIndex = start,
            isKept = { !isJunkMarked(it) },
            isSuggested = { false },
            details = { file -> junkData?.get(file.uri)?.reasons?.joinToString(" · ").orEmpty() + " · ${formatSize(file.sizeBytes)}" },
            onKeepChange = { file, keep -> junkMarks[file.uri] = !keep },
            onDismiss = { junkViewer = null },
            onWhatsApp = { ShareHelper.shareToWhatsApp(context, it) },
            onShare = { ShareHelper.share(context, listOf(it)) }
        )
    }
    menuTarget?.let { (file, open) ->
        FileActionsDialog(
            file = file,
            onShare = { ShareHelper.share(context, listOf(file)) },
            onOpen = open,
            onDelete = { onDeleteClick(listOf(file), "File “${file.displayName}”") },
            onRename = { onRename(file) },
            onDismiss = { menuTarget = null }
        )
    }
    hiddenViewer?.let { start ->
        MediaViewer(
            files = hiddenInCategory,
            startIndex = start,
            isKept = { hiddenActionOf(it) != HiddenAction.DELETE },
            isSuggested = { false },
            details = { file -> "Fonte: ${sourceOf(file).label} · ${fileDetails(file, null)} · cartella ${Uri.parse(file.uri).path?.substringBeforeLast('/')?.substringAfterLast('/') ?: ""}" },
            onKeepChange = { file, keep -> hiddenActions[file.uri] = if (keep) HiddenAction.MOVE else HiddenAction.DELETE },
            onDismiss = { hiddenViewer = null }
        )
    }
}

@Composable
private fun BatchHeader(number: Int, first: Boolean, groupCount: Int, candidates: Int, candidateBytes: Long, active: Boolean) {
    ActiveBatchCard(
        number = number,
        active = active,
        subtitle = "${if (groupCount == 1) "1 gruppo" else "$groupCount gruppi"} · $candidates file spuntati per l’eliminazione (${formatSize(candidateBytes)})",
        modifier = Modifier.padding(top = if (first) 0.dp else 10.dp, bottom = 12.dp)
    )
}

internal const val INACTIVE_ALPHA = 0.45f

/** Arancione del pulsante "Cancella scaglione" e dello scaglione a cui si riferisce. */
internal val BatchOrange = Color(0xFFE67E22)

/**
 * Intestazione di uno scaglione. Quello attivo (il primo visibile sullo schermo, a cui si
 * riferisce il pulsante in basso) è verde pieno; gli altri sono grigi.
 */
@Composable
internal fun ActiveBatchCard(
    number: Int, active: Boolean, subtitle: String, modifier: Modifier = Modifier,
    actions: @Composable () -> Unit = {}
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = if (active) BatchOrange else Color(0xFFE4E2DC)),
        shape = RoundedCornerShape(16.dp),
        modifier = modifier.fillMaxWidth().then(if (active) Modifier.border(3.dp, Color(0xFFB34E00), RoundedCornerShape(16.dp)) else Modifier)
    ) {
        Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    if (active) "▶ Scaglione $number · attivo" else "Scaglione $number",
                    fontWeight = FontWeight.Bold, color = if (active) Color.White else Muted
                )
                Text(subtitle, color = if (active) Color(0xFFFFF1E3) else Muted, style = MaterialTheme.typography.bodySmall)
                if (active) {
                    Text("I pulsanti in basso agiscono su questo scaglione", color = Color.White, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold)
                }
            }
            actions()
        }
    }
}

/**
 * Memoria liberata in tempo reale: durante un'eliminazione mostra l'avanzamento e i byte già
 * liberati; altrimenti il totale liberato con l'app e lo spazio libero del telefono.
 */
@Composable
internal fun FreedSpaceBar(progress: DeleteProgress?, freedTotal: Long, freeSpace: Long) {
    Column(Modifier.fillMaxWidth()) {
        if (progress != null && !progress.finished) {
            LinearProgressIndicator(
                progress = { if (progress.total == 0) 0f else progress.done.toFloat() / progress.total },
                modifier = Modifier.fillMaxWidth(), color = DeleteRed, trackColor = Color(0xFFF3D6D6)
            )
            Text(
                "Eliminazione ${progress.done} di ${progress.total} · liberati ${formatSize(progress.freedBytes)}",
                fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 4.dp)
            )
        } else if (progress != null) {
            Text(
                "Ultima eliminazione: ${progress.done} file · liberati ${formatSize(progress.freedBytes)}",
                fontWeight = FontWeight.SemiBold, color = Sage, style = MaterialTheme.typography.bodySmall
            )
        }
        Text(
            "Memoria liberata in totale: ${formatSize(freedTotal)}${if (freeSpace > 0) " · spazio libero: ${formatSize(freeSpace)}" else ""}",
            color = Muted, style = MaterialTheme.typography.bodySmall
        )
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

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FileRow(
    group: MediaGroup, file: MediaFile, keep: Boolean, suggested: Boolean, social: Boolean, editedScreenshot: Boolean, source: GalleryHelper.Source, details: String,
    onKeepChange: (MediaFile, Boolean) -> Unit, onPlay: (MediaFile) -> Unit, onOpen: () -> Unit,
    saveAudio: Boolean? = null, onSaveAudioChange: (Boolean) -> Unit = {}, childVoice: Boolean = false,
    onLongPress: () -> Unit = {}
) {
    val previewable = file.isPreviewable()
    Surface(color = Color.White, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 14.dp)) {
            HorizontalDivider(color = Color(0xFFEDEDE8))
            Row(
                // Tocco: apri (o ascolta). Tenendo premuto: condividi, apri o elimina.
                Modifier.fillMaxWidth().combinedClickable(
                    onClick = { if (previewable) onOpen() else if (group.kind == "audio") onPlay(file) },
                    onLongClick = onLongPress
                ).padding(vertical = 8.dp),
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
                    if (childVoice) Text(CHILD_VOICE_LABEL, color = Color(0xFF8A4FB5), style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold)
                    if (group.kind == "audio") TextButton(onClick = { onPlay(file) }, contentPadding = PaddingValues(0.dp)) { Text("Ascolta") }
                    // Seconda spunta (facoltativa) per gli audio tenuti: raccoglierli in "Audio salvati".
                    if (saveAudio != null) {
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.clickable { onSaveAudioChange(!saveAudio) }) {
                            Checkbox(
                                checked = saveAudio,
                                onCheckedChange = onSaveAudioChange,
                                colors = CheckboxDefaults.colors(checkedColor = Sage, uncheckedColor = Sage, checkmarkColor = Color.White)
                            )
                            Text("Sposta in “${GalleryHelper.AUDIO_ALBUM}”", style = MaterialTheme.typography.labelSmall, color = Sage)
                        }
                    }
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
        GalleryHelper.SourceKind.NOTES -> Color(0xFFFFF6C8) to Color(0xFF7A6200)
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


internal fun formatSize(bytes: Long): String = when {
    bytes >= 1024L * 1024L * 1024L -> String.format(Locale.ITALY, "%.1f GB", bytes / (1024.0 * 1024.0 * 1024.0))
    bytes >= 1024L * 1024L -> String.format(Locale.ITALY, "%.1f MB", bytes / (1024.0 * 1024.0))
    bytes >= 1024L -> String.format(Locale.ITALY, "%.0f KB", bytes / 1024.0)
    else -> "$bytes B"
}


private fun formatDate(millis: Long): String =
    java.text.SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.ITALY).format(java.util.Date(millis))

private fun formatDuration(ms: Long): String {
    val totalSeconds = ms / 1000
    return "%d:%02d".format(totalSeconds / 60, totalSeconds % 60)
}
