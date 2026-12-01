package it.pidogalleria.app

import android.Manifest
import android.app.Activity
import android.content.ContentUris
import android.content.IntentSender
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.PlayArrow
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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import coil.compose.AsyncImage
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.runtime.produceState
import java.util.Locale

private val Sage = Color(0xFF386B55)
private val Paper = Color(0xFFF4F2EB)
private val Ink = Color(0xFF20251F)
private val Muted = Color(0xFF6D746D)

class MainActivity : ComponentActivity() {
    private lateinit var db: AppDatabase
    private lateinit var deleteLauncher: androidx.activity.result.ActivityResultLauncher<IntentSenderRequest>
    private var pendingDeleteUris: List<String> = emptyList()
    private var player: MediaPlayer? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        db = AppDatabase.get(this)
        deleteLauncher = registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
            if (result.resultCode == Activity.RESULT_OK && pendingDeleteUris.isNotEmpty()) {
                lifecycleScope.launch { db.mediaDao().deleteUris(pendingDeleteUris) }
                Toast.makeText(this, "Elementi eliminati", Toast.LENGTH_SHORT).show()
            } else if (result.resultCode != Activity.RESULT_OK) {
                Toast.makeText(this, "Nessun elemento eliminato", Toast.LENGTH_SHORT).show()
            }
            pendingDeleteUris = emptyList()
        }
        setContent {
            val allMedia by db.mediaDao().observeAll().collectAsState(initial = emptyList())
            var scanning by remember { mutableStateOf(false) }
            var lastScanText by remember { mutableStateOf("Nessuna scansione ancora") }
            val prefs = remember { getSharedPreferences("scan", MODE_PRIVATE) }
            LaunchedEffect(Unit) {
                while (true) {
                    scanning = prefs.getBoolean("running", false)
                    val time = prefs.getLong("last_scan", 0L)
                    val error = prefs.getString("last_error", null)
                    lastScanText = when {
                        error != null -> "Errore scansione: $error"
                        time > 0L -> "Ultima scansione: ${java.text.SimpleDateFormat("dd/MM, HH:mm", Locale.ITALY).format(java.util.Date(time))} · ${prefs.getInt("last_count", 0)} file"
                        else -> "Nessuna scansione ancora"
                    }
                    delay(1200)
                }
            }
            var backgroundEnabled by remember { mutableStateOf(prefs.getBoolean("background_enabled", false)) }
            val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { grants ->
                if (grants.values.any { it }) {
                    ScanWorker.scanNow(this)
                    scanning = true
                    Toast.makeText(this, "Scansione avviata", Toast.LENGTH_SHORT).show()
                    if (backgroundEnabled) ScanWorker.setBackgroundEnabled(this, true)
                } else {
                    backgroundEnabled = false
                    prefs.edit().putBoolean("background_enabled", false).apply()
                    Toast.makeText(this, "Concedi l’accesso alle immagini e agli audio per avviare la scansione", Toast.LENGTH_LONG).show()
                }
            }
            var showDeleteConfirm by remember { mutableStateOf(false) }
            var pendingItems by remember { mutableStateOf(emptyList<MediaFile>()) }

            val askMediaAccess = {
                val requested = when {
                    Build.VERSION.SDK_INT >= 34 -> arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_AUDIO, "android.permission.READ_MEDIA_VISUAL_USER_SELECTED")
                    Build.VERSION.SDK_INT >= 33 -> arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_AUDIO)
                    Build.VERSION.SDK_INT >= 29 -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
                    else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE)
                }
                permissionLauncher.launch(requested)
            }
            val hasMediaAccess = hasMediaPermissions()

            MaterialTheme(colorScheme = MaterialTheme.colorScheme.copy(primary = Sage, background = Paper, surface = Color.White, onBackground = Ink, onSurface = Ink)) {
                PidoScreen(
                    media = allMedia,
                    scanning = scanning,
                    lastScanText = lastScanText,
                    backgroundEnabled = backgroundEnabled,
                    hasAccess = hasMediaAccess,
                    onScan = { if (hasMediaPermissions()) { ScanWorker.scanNow(this); scanning = true; Toast.makeText(this, "Scansione avviata", Toast.LENGTH_SHORT).show() } else askMediaAccess() },
                    onRequestAccess = askMediaAccess,
                    onBackgroundChange = { enabled ->
                        if (enabled && !hasMediaPermissions()) askMediaAccess()
                        backgroundEnabled = enabled
                        prefs.edit().putBoolean("background_enabled", enabled).apply()
                        if (hasMediaPermissions()) ScanWorker.setBackgroundEnabled(this, enabled)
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
                    text = { Text("Hai selezionato ${pendingItems.size} file. Android mostrerà un’ulteriore richiesta di conferma. I file contrassegnati Mantieni sono esclusi.") },
                    confirmButton = {
                        TextButton(onClick = {
                            showDeleteConfirm = false
                            requestSystemDelete(pendingItems)
                        }) { Text("Continua") }
                    },
                    dismissButton = { TextButton(onClick = { showDeleteConfirm = false }) { Text("Annulla") } }
                )
            }
        }
    }

    private fun hasMediaPermissions(): Boolean {
        fun granted(permission: String) = ContextCompat.checkSelfPermission(this, permission) == android.content.pm.PackageManager.PERMISSION_GRANTED
        return if (Build.VERSION.SDK_INT >= 34) granted(Manifest.permission.READ_MEDIA_IMAGES) || granted(Manifest.permission.READ_MEDIA_AUDIO) || granted("android.permission.READ_MEDIA_VISUAL_USER_SELECTED")
        else if (Build.VERSION.SDK_INT >= 33) granted(Manifest.permission.READ_MEDIA_IMAGES) || granted(Manifest.permission.READ_MEDIA_AUDIO)
        else granted(Manifest.permission.READ_EXTERNAL_STORAGE)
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

    private fun requestSystemDelete(files: List<MediaFile>) {
        if (files.isEmpty()) return
        val uris = files.map { Uri.parse(it.uri) }
        pendingDeleteUris = files.map { it.uri }
        try {
            val request = MediaStore.createDeleteRequest(contentResolver, uris)
            deleteLauncher.launch(IntentSenderRequest.Builder(request.intentSender).build())
        } catch (_: SecurityException) {
            pendingDeleteUris = emptyList()
            Toast.makeText(this, "Android non ha autorizzato la richiesta di eliminazione.", Toast.LENGTH_LONG).show()
        } catch (_: Exception) {
            pendingDeleteUris = emptyList()
            Toast.makeText(this, "Non è stato possibile avviare la richiesta Android", Toast.LENGTH_LONG).show()
        }
    }

    override fun onDestroy() {
        player?.release()
        player = null
        super.onDestroy()
    }
}

private data class MediaGroup(val id: String, val kind: String, val label: String, val files: List<MediaFile>)
private enum class MediaFilter { ALL, PHOTOS, AUDIO }

@Composable
private fun PidoScreen(
    media: List<MediaFile>, scanning: Boolean, lastScanText: String, backgroundEnabled: Boolean,
    hasAccess: Boolean, onScan: () -> Unit, onRequestAccess: () -> Unit,
    onBackgroundChange: (Boolean) -> Unit, onKeepChange: (MediaFile, Boolean) -> Unit,
    onPlay: (MediaFile) -> Unit, onDeleteClick: (List<MediaFile>) -> Unit
) {
    var filter by rememberSaveable { mutableStateOf(MediaFilter.ALL) }
    val groups by produceState(initialValue = emptyList<MediaGroup>(), media, filter) {
        value = withContext(Dispatchers.Default) {
            buildGroups(media).filter { filter == MediaFilter.ALL || (filter == MediaFilter.PHOTOS && it.kind == "image") || (filter == MediaFilter.AUDIO && it.kind == "audio") }
        }
    }
    val deleteCandidates = groups.flatMap { group ->
        val suggested = group.files.maxByOrNull { it.sizeBytes }?.uri
        group.files.filter { file -> !(file.keepForNow ?: (file.uri == suggested)) }
    }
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
            modifier = Modifier.fillMaxSize().padding(padding).padding(horizontal = 18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                Column(Modifier.padding(top = 24.dp)) {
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
                            Text(if (scanning) "Scansione in corso" else "Controlla i tuoi media", color = Color.White, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                            Text(if (scanning) "Le impronte vengono calcolate sul dispositivo." else lastScanText, color = Color(0xFFE1E8E1), modifier = Modifier.padding(top = 4.dp))
                            Button(onClick = onScan, modifier = Modifier.padding(top = 14.dp), shape = RoundedCornerShape(13.dp)) {
                                Icon(Icons.Default.Search, contentDescription = null)
                                Text("  Scansiona ora")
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
                            Text(if (hasAccess) "File e impronte restano sul telefono. L’eliminazione richiede il tuo consenso." else "Per trovare i duplicati, consenti l’accesso alle immagini e agli audio.", color = Muted, modifier = Modifier.padding(top = 6.dp))
                            if (!hasAccess) TextButton(onClick = onRequestAccess) { Text("Concedi accesso") }
                        }
                    }
                    Row(Modifier.fillMaxWidth().padding(top = 14.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Scansione in background", fontWeight = FontWeight.SemiBold)
                            Text("Controllo periodico ogni 12 ore, quando la batteria lo consente", color = Muted, style = MaterialTheme.typography.bodySmall)
                        }
                        Switch(checked = backgroundEnabled, onCheckedChange = onBackgroundChange)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 8.dp)) {
                        FilterChip(selected = filter == MediaFilter.ALL, onClick = { filter = MediaFilter.ALL }, label = { Text("Tutti") })
                        FilterChip(selected = filter == MediaFilter.PHOTOS, onClick = { filter = MediaFilter.PHOTOS }, label = { Text("Foto") })
                        FilterChip(selected = filter == MediaFilter.AUDIO, onClick = { filter = MediaFilter.AUDIO }, label = { Text("Audio") })
                    }
                    Text("${groups.size} gruppi simili · ${deleteCandidates.size} candidati", color = Muted, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 7.dp))
                }
            }
            if (groups.isEmpty()) {
                item {
                    Card(colors = CardDefaults.cardColors(containerColor = Color.White), shape = RoundedCornerShape(18.dp)) {
                        Text(if (media.isEmpty()) "Nessun media indicizzato. Avvia una scansione per iniziare." else "Non ci sono gruppi di duplicati in questa categoria.", modifier = Modifier.padding(20.dp), color = Muted)
                    }
                }
            }
            items(groups, key = { it.id }) { group ->
                GroupCard(group = group, onKeepChange = onKeepChange, onPlay = onPlay)
            }
            item { Spacer(Modifier.height(10.dp)) }
        }
    }
}

@Composable
private fun GroupCard(group: MediaGroup, onKeepChange: (MediaFile, Boolean) -> Unit, onPlay: (MediaFile) -> Unit) {
    val suggested = group.files.maxByOrNull { it.sizeBytes }?.uri
    Card(colors = CardDefaults.cardColors(containerColor = Color.White), shape = RoundedCornerShape(20.dp)) {
        Column(Modifier.fillMaxWidth().padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Surface(color = Color(0xFFE8EEE8), shape = CircleShape, modifier = Modifier.size(34.dp)) {
                    Icon(if (group.kind == "image") Icons.Default.Image else Icons.Default.MusicNote, contentDescription = null, tint = Sage, modifier = Modifier.padding(8.dp))
                }
                Column(Modifier.weight(1f).padding(start = 10.dp)) {
                    Text(group.label, fontWeight = FontWeight.Bold)
                    Text("${group.files.size} elementi · ${formatSize(group.files.sumOf { it.sizeBytes })}", color = Muted, style = MaterialTheme.typography.bodySmall)
                }
            }
            group.files.forEachIndexed { index, file ->
                if (index > 0) HorizontalDivider(color = Color(0xFFEDEDE8), modifier = Modifier.padding(vertical = 8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (group.kind == "image") {
                        AsyncImage(model = Uri.parse(file.uri), contentDescription = file.displayName, modifier = Modifier.size(62.dp).background(Color(0xFFE9E7E0), RoundedCornerShape(10.dp)))
                    } else {
                        Surface(color = Color(0xFFF1F0EA), shape = RoundedCornerShape(10.dp), modifier = Modifier.size(62.dp)) {
                            Icon(Icons.Default.PlayArrow, contentDescription = "Ascolta ${file.displayName}", tint = Sage, modifier = Modifier.padding(15.dp))
                        }
                    }
                    Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                        Text(file.displayName, maxLines = 2, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Medium)
                        Text("${formatSize(file.sizeBytes)}${if (file.durationMs > 0) " · ${formatDuration(file.durationMs)}" else ""}", color = Muted, style = MaterialTheme.typography.bodySmall)
                        if (group.kind == "audio") TextButton(onClick = { onPlay(file) }, contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp)) { Text("Ascolta") }
                    }
                    val keep = file.keepForNow ?: (file.uri == suggested)
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Checkbox(checked = keep, onCheckedChange = { onKeepChange(file, it) })
                        Text("Mantieni", style = MaterialTheme.typography.labelSmall, color = Muted)
                    }
                }
            }
        }
    }
}

private fun buildGroups(media: List<MediaFile>): List<MediaGroup> {
    val result = mutableListOf<MediaGroup>()
    val used = mutableSetOf<String>()
    for (kind in listOf("image", "audio")) {
        val items = media.filter { it.kind == kind }
        items.filter { it.sha256.isNotBlank() }.groupBy { it.sha256 }.values.filter { it.size > 1 }.forEach { matches ->
            result += MediaGroup("exact-${kind}-${matches.first().sha256}", kind, "Copie identiche", matches)
            used += matches.map { it.uri }
        }
        val remaining = items.filter { it.uri !in used }
        if (kind == "image") {
            val tree = PerceptualHashTree()
            remaining.forEach { item -> item.perceptualHash?.let { tree.add(it, item) } }
            val clusters = tree.groups()
            clusters.filter { it.size > 1 }.forEachIndexed { index, group ->
                result += MediaGroup("photo-similar-$index-${group.first().uri}", kind, "Foto visivamente simili", group)
                used += group.map { it.uri }
            }
        } else {
            val candidates = remaining.filter { it.audioTitleKey.isNotBlank() && it.durationMs > 0 }.groupBy { it.audioTitleKey }
            candidates.values.forEach { sameTitle ->
                val clusters = mutableListOf<MutableList<MediaFile>>()
                sameTitle.sortedBy { it.durationMs }.forEach { item ->
                    val cluster = clusters.firstOrNull { group ->
                        val base = group.first().durationMs
                        kotlin.math.abs(item.durationMs - base) <= maxOf(1500L, (base * 0.02).toLong())
                    }
                    if (cluster != null) cluster += item else clusters += mutableListOf(item)
                }
                clusters.filter { it.size > 1 }.forEachIndexed { index, group ->
                    result += MediaGroup("audio-similar-${sameTitle.first().audioTitleKey.hashCode()}-$index", kind, "Audio probabilmente simili", group)
                    used += group.map { it.uri }
                }
            }
        }
    }
    return result.sortedWith(compareBy<MediaGroup> { if (it.kind == "image") 0 else 1 }.thenBy { it.label })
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
