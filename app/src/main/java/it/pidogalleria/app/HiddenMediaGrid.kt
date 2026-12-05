package it.pidogalleria.app

import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import kotlinx.coroutines.delay
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import coil.request.ImageRequest

/** Cosa fare di una foto o di un video fuori galleria. */
internal enum class HiddenAction { DELETE, KEEP, MOVE }

internal const val HIDDEN_PER_BATCH = 50

private val GridSage = Color(0xFF386B55)
private val GridPaper = Color(0xFFF4F2EB)
private val GridMuted = Color(0xFF6D746D)

/**
 * Griglia delle foto e dei video fuori galleria, a scaglioni da 50 uno sotto l'altro.
 * Tutti partono spuntati per l'eliminazione.
 * - Un tocco toglie la spunta di eliminazione e mette quella di spostamento in galleria (e viceversa).
 * - Due tocchi: il file resta dov'è, senza eliminarlo né spostarlo.
 * - Tenendo premuto: condividi, apri a schermo intero o elimina.
 * I pulsanti in basso agiscono sullo scaglione visibile sullo schermo.
 */
@Composable
internal fun HiddenMediaGrid(
    title: String,
    files: List<MediaFile>,
    batches: List<Batch<MediaFile>>,
    deleteProgress: DeleteProgress?,
    freedTotal: Long,
    freeSpace: Long,
    actionOf: (MediaFile) -> HiddenAction,
    onTap: (MediaFile) -> Unit,
    onDoubleTap: (MediaFile) -> Unit,
    onMenu: (MediaFile, Int) -> Unit,
    onDelete: (List<MediaFile>, String) -> Unit,
    onMove: (List<MediaFile>, String) -> Unit,
    onDismiss: () -> Unit
) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        val indexOfUri = remember(files) { files.withIndex().associate { (index, file) -> file.uri to index } }
        val gridState = rememberLazyGridState()
        // Scaglione visibile: dedotto dalla chiave del primo elemento sullo schermo ("h-3", "t-3-…").
        val visibleBatch by remember {
            derivedStateOf {
                gridState.layoutInfo.visibleItemsInfo.firstNotNullOfOrNull { info ->
                    (info.key as? String)?.split('-')?.getOrNull(1)?.toIntOrNull()
                }
            }
        }
        val currentBatch = batches.firstOrNull { it.number == visibleBatch } ?: batches.firstOrNull()
        val batchFiles = currentBatch?.items.orEmpty()
        val toDelete = batchFiles.filter { actionOf(it) == HiddenAction.DELETE }
        val toMove = batchFiles.filter { actionOf(it) == HiddenAction.MOVE }
        val allDelete = files.filter { actionOf(it) == HiddenAction.DELETE }
        val allMove = files.filter { actionOf(it) == HiddenAction.MOVE }
        val busy = deleteProgress?.finished == false
        // Dopo "Elimina" o "In galleria" sullo scaglione, lo schermo va all'inizio del successivo.
        var scrollTarget by remember { mutableStateOf<Pair<String, Long>?>(null) }
        LaunchedEffect(files) {
            val (key, since) = scrollTarget ?: return@LaunchedEffect
            if (System.currentTimeMillis() - since > 15 * 60_000L) {
                scrollTarget = null
                return@LaunchedEffect
            }
            delay(300)
            gridState.scrollToKey(key)
            scrollTarget = null
        }
        fun armNext() {
            val numbers = batches.map { it.number }
            val position = numbers.indexOf(currentBatch?.number ?: return)
            scrollTarget = numbers.getOrNull(position + 1)?.let { "h-$it" to System.currentTimeMillis() }
        }
        val scopeLabel = if (batches.size > 1) "Scaglione ${currentBatch?.number} fuori galleria" else "Foto e video fuori galleria"

        Surface(color = GridPaper, modifier = Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize()) {
                Surface(color = Color.White, shadowElevation = 4.dp) {
                    Column(Modifier.fillMaxWidth().padding(start = 4.dp, end = 14.dp, top = 6.dp, bottom = 10.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            IconButton(onClick = onDismiss) { Icon(Icons.Default.Close, contentDescription = "Chiudi") }
                            Column(Modifier.weight(1f)) {
                                Text("${files.size} $title", fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(
                                    "${allDelete.size} da eliminare (${formatSize(allDelete.sumOf { it.sizeBytes })}) · ${allMove.size} da spostare in galleria",
                                    color = GridMuted, style = MaterialTheme.typography.bodySmall
                                )
                            }
                        }
                        Text(
                            "Rosso = elimina. Un tocco: verde = sposta in galleria (un altro tocco torna rosso). Due tocchi: resta dov’è. Tieni premuto: condividi, apri o elimina.",
                            color = GridMuted, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(start = 12.dp, top = 2.dp)
                        )
                    }
                }
                LazyVerticalGrid(
                    columns = GridCells.Fixed(3),
                    state = gridState,
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp)
                ) {
                    if (files.isEmpty()) {
                        item(key = "empty", span = { GridItemSpan(maxLineSpan) }) {
                            Text("Nessun file fuori galleria in questa categoria.", color = GridMuted, modifier = Modifier.padding(20.dp))
                        }
                    }
                    batches.forEachIndexed { position, batch ->
                        val number = batch.number
                        // Lo scaglione a cui si riferiscono i pulsanti in basso è evidenziato; gli altri attenuati.
                        val active = batches.size == 1 || number == currentBatch?.number
                        item(key = "h-$number", span = { GridItemSpan(maxLineSpan) }, contentType = "batch-header") {
                            val marked = batch.items.filter { actionOf(it) == HiddenAction.DELETE }
                            val moving = batch.items.count { actionOf(it) == HiddenAction.MOVE }
                            ActiveBatchCard(
                                number = number,
                                active = active,
                                subtitle = "${batch.items.size} file · ${marked.size} da eliminare (${formatSize(marked.sumOf { it.sizeBytes })}) · $moving in galleria",
                                modifier = Modifier.padding(start = 2.dp, end = 2.dp, top = if (position == 0) 4.dp else 18.dp, bottom = 6.dp)
                            )
                        }
                        items(batch.items, key = { file -> "t-$number-${file.uri}" }, contentType = { "tile" }) { file ->
                            Box(Modifier.alpha(if (active) 1f else INACTIVE_ALPHA)) { HiddenTile(
                                file = file,
                                action = actionOf(file),
                                onTap = { onTap(file) },
                                onDoubleTap = { onDoubleTap(file) },
                                onLongPress = { onMenu(file, indexOfUri[file.uri] ?: 0) }
                            ) }
                        }
                    }
                    item(key = "bottom", span = { GridItemSpan(maxLineSpan) }) { Box(Modifier.height(12.dp)) }
                }
                Surface(color = Color.White, shadowElevation = 12.dp) {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
                        FreedSpaceBar(deleteProgress, freedTotal, freeSpace)
                        if (batches.size > 1) {
                            Text(
                                "Scaglione ${currentBatch?.number}: ${toDelete.size} da eliminare (${formatSize(toDelete.sumOf { it.sizeBytes })}), ${toMove.size} da spostare",
                                color = GridMuted, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 4.dp)
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(top = 6.dp)) {
                            Button(
                                onClick = { armNext(); onDelete(toDelete, scopeLabel) },
                                enabled = toDelete.isNotEmpty() && !busy,
                                colors = ButtonDefaults.buttonColors(containerColor = BatchOrange, contentColor = Color.White),
                                shape = RoundedCornerShape(14.dp),
                                contentPadding = PaddingValues(horizontal = 10.dp),
                                modifier = Modifier.weight(1f).height(48.dp)
                            ) {
                                Icon(Icons.Default.DeleteOutline, contentDescription = null)
                                Text(" Cancella ${toDelete.size}", fontWeight = FontWeight.SemiBold, maxLines = 1)
                            }
                            Button(
                                onClick = { armNext(); onMove(toMove, scopeLabel) },
                                enabled = toMove.isNotEmpty(),
                                colors = ButtonDefaults.buttonColors(containerColor = GridSage, contentColor = Color.White),
                                shape = RoundedCornerShape(14.dp),
                                contentPadding = PaddingValues(horizontal = 10.dp),
                                modifier = Modifier.weight(1f).height(48.dp)
                            ) {
                                Icon(Icons.Default.PhotoLibrary, contentDescription = null)
                                Text(" In galleria ${toMove.size}", fontWeight = FontWeight.SemiBold, maxLines = 1)
                            }
                        }
                        // Tutti gli spuntati della categoria, in tutti gli scaglioni.
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(top = 6.dp)) {
                            OutlinedButton(
                                onClick = { scrollTarget = null; onDelete(allDelete, "Tutti gli spuntati fuori galleria") },
                                enabled = allDelete.isNotEmpty() && !busy,
                                shape = RoundedCornerShape(14.dp),
                                contentPadding = PaddingValues(horizontal = 8.dp),
                                modifier = Modifier.weight(1f).height(44.dp)
                            ) { Text("Cancella tutti: ${allDelete.size}", color = DeleteRed, fontWeight = FontWeight.SemiBold, maxLines = 1) }
                            OutlinedButton(
                                onClick = { scrollTarget = null; onMove(allMove, "Tutti i segnati fuori galleria") },
                                enabled = allMove.isNotEmpty(),
                                shape = RoundedCornerShape(14.dp),
                                contentPadding = PaddingValues(horizontal = 8.dp),
                                modifier = Modifier.weight(1f).height(44.dp)
                            ) { Text("Sposta tutti: ${allMove.size}", color = GridSage, fontWeight = FontWeight.SemiBold, maxLines = 1) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HiddenTile(file: MediaFile, action: HiddenAction, onTap: () -> Unit, onDoubleTap: () -> Unit, onLongPress: () -> Unit) {
    val tap by rememberUpdatedState(onTap)
    val doubleTap by rememberUpdatedState(onDoubleTap)
    val longPress by rememberUpdatedState(onLongPress)
    val context = LocalContext.current
    val shape = RoundedCornerShape(8.dp)
    val borderColor = when (action) {
        HiddenAction.DELETE -> DeleteRed
        HiddenAction.MOVE -> GridSage
        HiddenAction.KEEP -> Color.Transparent
    }
    Box(
        Modifier
            .padding(3.dp)
            .aspectRatio(1f)
            .clip(shape)
            .background(Color(0xFFE9E7E0))
            .border(if (action == HiddenAction.KEEP) 0.dp else 3.dp, borderColor, shape)
            .pointerInput(file.uri) {
                detectTapGestures(
                    onTap = { tap() },
                    onDoubleTap = { doubleTap() },
                    onLongPress = { longPress() }
                )
            }
    ) {
        AsyncImage(
            model = ImageRequest.Builder(context).data(Uri.parse(file.uri)).size(360).crossfade(false).build(),
            contentDescription = file.displayName,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize()
        )
        if (action == HiddenAction.DELETE) Box(Modifier.fillMaxSize().background(Color(0x40C62828)))
        if (file.isVideo()) PlayBadge(Modifier.align(Alignment.Center))
        when (action) {
            HiddenAction.DELETE -> Badge(DeleteRed, Icons.Default.Check, "Da eliminare", Modifier.align(Alignment.TopEnd))
            HiddenAction.MOVE -> Badge(GridSage, Icons.Default.PhotoLibrary, "Da spostare in galleria", Modifier.align(Alignment.TopEnd))
            HiddenAction.KEEP -> Unit
        }
        if (action != HiddenAction.DELETE) {
            Surface(color = if (action == HiddenAction.MOVE) Color(0xCC386B55) else Color(0xCC555555), modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth()) {
                Text(
                    if (action == HiddenAction.MOVE) "In galleria" else "Resta dov’è",
                    color = Color.White, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp), maxLines = 1
                )
            }
        }
    }
}

@Composable
private fun Badge(color: Color, icon: androidx.compose.ui.graphics.vector.ImageVector, description: String, modifier: Modifier) {
    Surface(color = color, shape = CircleShape, modifier = modifier.padding(5.dp).size(24.dp)) {
        Icon(icon, contentDescription = description, tint = Color.White, modifier = Modifier.padding(3.dp))
    }
}
