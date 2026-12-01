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
            val allMedia by mediaFlow.collectAsState(initial = null)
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
                    onDeleteClick = { selected -> pendingItems = selected; showDeleteConfirm = true }
                )
            }
            if (showDeleteConfirm) {
                AlertDialog(
                    onDismissRequest = { showDeleteConfirm = false },
                    title = { Text("Conferma eliminazione") },
                    text = { Text("Hai selezionato ${pendingItems.size} file. Verranno eliminati solo dopo questa conferma. I file contrassegnati Mantieni sono esclusi.") },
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

private data class MediaGroup(
    val id: String,
    val kind: String,
    val label: String,
    val files: List<MediaFile>,
    val keepAllByDefault: Boolean = false
) {
    val suggestedUri: String? = files.maxByOrNull { it.sizeBytes }?.uri
    val totalBytes: Long = files.sumOf { it.sizeBytes }

    fun isKept(file: MediaFile, keepFlags: Map<String, Boolean>): Boolean =
        keepFlags[file.uri] ?: (keepAllByDefault || file.uri == suggestedUri)
}
private enum class MediaFilter { ALL, PHOTOS, AUDIO, DOCUMENTS, OTHER }

private const val INITIAL_FILES_PER_GROUP = 20
private const val MORE_FILES_STEP = 100

@Composable
private fun PidoScreen(
    media: List<MediaFile>?, keepFlags: Map<String, Boolean>, scanning: Boolean, lastScanText: String, backgroundEnabled: Boolean,
    progressFraction: Float, progressCurrent: Int, progressTotal: Int, progressStage: String,
    hasAccess: Boolean, onScan: () -> Unit, onRequestAccess: () -> Unit,
    onBackgroundChange: (Boolean) -> Unit, onKeepChange: (MediaFile, Boolean) -> Unit,
    onPlay: (MediaFile) -> Unit, onDeleteClick: (List<MediaFile>) -> Unit
) {
    var filter by rememberSaveable { mutableStateOf(MediaFilter.ALL) }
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
    val deleteCandidates = remember(groups, keepFlags) {
        groups.orEmpty().flatMap { group -> group.files.filterNot { group.isKept(it, keepFlags) } }
    }
    var visibleCounts by remember { mutableStateOf(emptyMap<String, Int>()) }
    Scaffold(containerColor = Paper, bottomBar = {
        Surface(color = Color.White, shadowElevation = 12.dp) {
            Button(
                onClick = { onDeleteClick(deleteCandidates) },
                enabled = deleteCandidates.isNotEmpty(),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp).height(54.dp),
                shape = RoundedCornerShape(16.dp)
            ) {
                Icon(Icons.Default.DeleteOutline, contentDescription = null)
                Text("  Rivedi ed elimina ${deleteCandidates.size}", fontWeight = FontWeight.SemiBold)
            }
        }
    }) { padding ->
        LazyColumn(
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
                        FilterChip(selected = filter == MediaFilter.ALL, onClick = { filter = MediaFilter.ALL }, label = { Text("Tutti") })
                        FilterChip(selected = filter == MediaFilter.PHOTOS, onClick = { filter = MediaFilter.PHOTOS }, label = { Text("Foto") })
                        FilterChip(selected = filter == MediaFilter.AUDIO, onClick = { filter = MediaFilter.AUDIO }, label = { Text("Audio") })
                        FilterChip(selected = filter == MediaFilter.DOCUMENTS, onClick = { filter = MediaFilter.DOCUMENTS }, label = { Text("Documenti") })
                        FilterChip(selected = filter == MediaFilter.OTHER, onClick = { filter = MediaFilter.OTHER }, label = { Text("Altri file") })
                    }
                    val summary = when {
                        media == null -> "Caricamento del catalogo…"
                        groups == null -> "Ricerca dei duplicati tra ${media.size} file…"
                        else -> "${groups.size} gruppi simili · ${deleteCandidates.size} candidati"
                    }
                    Text(summary, color = Muted, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 7.dp))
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
                else -> groups.forEach { group ->
                    // Ogni file è un elemento separato della LazyColumn: anche un gruppo con migliaia
                    // di file viene disegnato solo per la parte visibile sullo schermo.
                    val shown = minOf(group.files.size, visibleCounts[group.id] ?: INITIAL_FILES_PER_GROUP)
                    item(key = "g-${group.id}", contentType = "group-header") {
                        GroupHeader(group)
                    }
                    items(
                        group.files.subList(0, shown),
                        key = { file -> "f-${group.id}-${file.uri}" },
                        contentType = { "file-row" }
                    ) { file ->
                        FileRow(
                            group = group,
                            file = file,
                            keep = group.isKept(file, keepFlags),
                            onKeepChange = onKeepChange,
                            onPlay = onPlay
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
            item(key = "bottom-space") { Spacer(Modifier.height(10.dp)) }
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
private fun FileRow(group: MediaGroup, file: MediaFile, keep: Boolean, onKeepChange: (MediaFile, Boolean) -> Unit, onPlay: (MediaFile) -> Unit) {
    Surface(color = Color.White, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 14.dp)) {
            HorizontalDivider(color = Color(0xFFEDEDE8))
            Row(Modifier.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                if (group.kind == "image") {
                    AsyncImage(model = Uri.parse(file.uri), contentDescription = file.displayName, modifier = Modifier.size(62.dp).background(Color(0xFFE9E7E0), RoundedCornerShape(10.dp)))
                } else {
                    Surface(color = Color(0xFFF1F0EA), shape = RoundedCornerShape(10.dp), modifier = Modifier.size(62.dp)) {
                        Icon(if (group.kind == "audio") Icons.Default.MusicNote else Icons.Default.InsertDriveFile, contentDescription = null, tint = Sage, modifier = Modifier.padding(15.dp))
                    }
                }
                Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                    Text(file.displayName, maxLines = 2, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Medium)
                    Text("${formatSize(file.sizeBytes)}${if (file.durationMs > 0) " · ${formatDuration(file.durationMs)}" else ""}", color = Muted, style = MaterialTheme.typography.bodySmall)
                    if (group.kind == "document" || group.kind == "file") {
                        val folder = Uri.parse(file.uri).path?.substringBeforeLast('/')?.substringAfterLast('/') ?: ""
                        Text(folder, maxLines = 1, overflow = TextOverflow.Ellipsis, color = Muted, style = MaterialTheme.typography.labelSmall)
                    }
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
        result += MediaGroup("exact-${matches.first().sha256}", kind, "Copie identiche", matches)
        used += matches.map { it.uri }
    }

    val remainingImages = media.filter { it.kind == "image" && it.uri !in used }
    val imageTree = PerceptualHashTree()
    remainingImages.forEach { item -> item.perceptualHash?.let { imageTree.add(it, item) } }
    imageTree.groups().filter { it.size > 1 }.forEachIndexed { index, group ->
        result += MediaGroup("photo-similar-$index-${group.first().uri.hashCode()}", "image", "Foto visivamente simili", group)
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
            result += MediaGroup("audio-similar-${sameTitle.first().audioTitleKey.hashCode()}-$index-${group.first().uri.hashCode()}", "audio", "Audio probabilmente simili", group)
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
                    keepAllByDefault = true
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
