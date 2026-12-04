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
import androidx.compose.foundation.lazy.grid.itemsIndexed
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
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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

internal const val HIDDEN_PER_BATCH = 30

private val GridSage = Color(0xFF386B55)
private val GridPaper = Color(0xFFF4F2EB)
private val GridMuted = Color(0xFF6D746D)

/**
 * Griglia delle foto e dei video fuori galleria, a scaglioni da 30 uno sotto l'altro.
 * Tutti partono spuntati per l'eliminazione.
 * - Un tocco toglie (o rimette) la spunta di eliminazione.
 * - Due tocchi tolgono la spunta e segnano il file da spostare in galleria.
 * - Tenendo premuto si apre a schermo intero.
 * I pulsanti in basso agiscono sullo scaglione visibile sullo schermo.
 */
@Composable
internal fun HiddenMediaGrid(
    files: List<MediaFile>,
    actionOf: (MediaFile) -> HiddenAction,
    onTap: (MediaFile) -> Unit,
    onDoubleTap: (MediaFile) -> Unit,
    onOpen: (Int) -> Unit,
    onDelete: (List<MediaFile>, String) -> Unit,
    onMove: (List<MediaFile>, String) -> Unit,
    onDismiss: () -> Unit
) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        val batches = remember(files) { files.chunked(HIDDEN_PER_BATCH) }
        val gridState = rememberLazyGridState()
        // Scaglione visibile: dedotto dalla chiave del primo elemento sullo schermo ("h-3", "t-3-…").
        val visibleBatch by remember {
            derivedStateOf {
                gridState.layoutInfo.visibleItemsInfo.firstNotNullOfOrNull { info ->
                    (info.key as? String)?.split('-')?.getOrNull(1)?.toIntOrNull()
                } ?: 0
            }
        }
        val currentBatch = visibleBatch.coerceIn(0, (batches.size - 1).coerceAtLeast(0))
        val batchFiles = batches.getOrNull(currentBatch).orEmpty()
        val toDelete = batchFiles.filter { actionOf(it) == HiddenAction.DELETE }
        val toMove = batchFiles.filter { actionOf(it) == HiddenAction.MOVE }
        val totalDelete = files.count { actionOf(it) == HiddenAction.DELETE }
        val totalMove = files.count { actionOf(it) == HiddenAction.MOVE }
        val scopeLabel = if (batches.size > 1) "Scaglione ${currentBatch + 1} fuori galleria" else "Foto e video fuori galleria"

        Surface(color = GridPaper, modifier = Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize()) {
                Surface(color = Color.White, shadowElevation = 4.dp) {
                    Column(Modifier.fillMaxWidth().padding(start = 4.dp, end = 14.dp, top = 6.dp, bottom = 10.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            IconButton(onClick = onDismiss) { Icon(Icons.Default.Close, contentDescription = "Chiudi") }
                            Column(Modifier.weight(1f)) {
                                Text("${files.size} foto e video fuori galleria", fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text("$totalDelete da eliminare · $totalMove da spostare in galleria", color = GridMuted, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                        Text(
                            "Tocca per togliere o rimettere la spunta rossa. Doppio tocco: sposta in galleria. Tieni premuto per vedere a schermo intero.",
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
                            Text("Nessuna foto o video fuori galleria.", color = GridMuted, modifier = Modifier.padding(20.dp))
                        }
                    }
                    batches.forEachIndexed { batchIndex, batch ->
                        item(key = "h-$batchIndex", span = { GridItemSpan(maxLineSpan) }, contentType = "batch-header") {
                            val from = batchIndex * HIDDEN_PER_BATCH + 1
                            val marked = batch.count { actionOf(it) == HiddenAction.DELETE }
                            val moving = batch.count { actionOf(it) == HiddenAction.MOVE }
                            Column(Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp, top = if (batchIndex == 0) 4.dp else 22.dp, bottom = 6.dp)) {
                                Text("Scaglione ${batchIndex + 1} di ${batches.size}", fontWeight = FontWeight.Bold)
                                Text(
                                    "File $from–${from + batch.size - 1} · $marked da eliminare · $moving in galleria",
                                    color = GridMuted, style = MaterialTheme.typography.bodySmall
                                )
                            }
                        }
                        itemsIndexed(batch, key = { _, file -> "t-$batchIndex-${file.uri}" }, contentType = { _, _ -> "tile" }) { index, file ->
                            HiddenTile(
                                file = file,
                                action = actionOf(file),
                                onTap = { onTap(file) },
                                onDoubleTap = { onDoubleTap(file) },
                                onLongPress = { onOpen(batchIndex * HIDDEN_PER_BATCH + index) }
                            )
                        }
                    }
                    item(key = "bottom", span = { GridItemSpan(maxLineSpan) }) { Box(Modifier.height(12.dp)) }
                }
                Surface(color = Color.White, shadowElevation = 12.dp) {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
                        if (batches.size > 1) {
                            Text(
                                "Scaglione ${currentBatch + 1} di ${batches.size}: ${toDelete.size} da eliminare, ${toMove.size} da spostare",
                                color = GridMuted, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(bottom = 6.dp)
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Button(
                                onClick = { onDelete(toDelete, scopeLabel) },
                                enabled = toDelete.isNotEmpty(),
                                colors = ButtonDefaults.buttonColors(containerColor = DeleteRed, contentColor = Color.White),
                                shape = RoundedCornerShape(14.dp),
                                contentPadding = PaddingValues(horizontal = 10.dp),
                                modifier = Modifier.weight(1f).height(50.dp)
                            ) {
                                Icon(Icons.Default.DeleteOutline, contentDescription = null)
                                Text(" Elimina ${toDelete.size}", fontWeight = FontWeight.SemiBold, maxLines = 1)
                            }
                            Button(
                                onClick = { onMove(toMove, scopeLabel) },
                                enabled = toMove.isNotEmpty(),
                                colors = ButtonDefaults.buttonColors(containerColor = GridSage, contentColor = Color.White),
                                shape = RoundedCornerShape(14.dp),
                                contentPadding = PaddingValues(horizontal = 10.dp),
                                modifier = Modifier.weight(1f).height(50.dp)
                            ) {
                                Icon(Icons.Default.PhotoLibrary, contentDescription = null)
                                Text(" In galleria ${toMove.size}", fontWeight = FontWeight.SemiBold, maxLines = 1)
                            }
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
        if (action == HiddenAction.MOVE) {
            Surface(color = Color(0xCC386B55), modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth()) {
                Text("In galleria", color = Color.White, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(vertical = 2.dp), maxLines = 1)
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
