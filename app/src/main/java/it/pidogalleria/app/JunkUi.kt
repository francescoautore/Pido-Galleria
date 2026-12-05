package it.pidogalleria.app

import android.net.Uri
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import coil.request.ImageRequest

private val JunkRed = Color(0xFFC62828)
private val JunkMuted = Color(0xFF6D746D)

internal const val JUNK_PER_BATCH = 50

/**
 * Griglia a scaglioni da 50 (uno sotto l'altro) di immagini o video da buttare, già spuntati
 * per l'eliminazione. Tocco sulla miniatura: anteprima (con invio su WhatsApp). Tocco sul
 * cerchio in alto a destra: toglie o rimette la spunta. Tenendo premuto: condividi, apri, elimina.
 */
internal fun LazyListScope.junkGridItems(
    keyPrefix: String,
    title: String,
    description: String,
    status: SensitiveStatus,
    batches: List<Batch<Pair<MediaFile, JunkStore.Entry>>>?,
    totalFiles: Int,
    reasons: List<Pair<String, Int>>,
    selectedReason: String?,
    onReasonChange: (String?) -> Unit,
    isMarked: (MediaFile) -> Boolean,
    onMarkChange: (MediaFile, Boolean) -> Unit,
    onOpen: (MediaFile) -> Unit,
    onMenu: (MediaFile) -> Unit,
    onAnalyze: () -> Unit
) {
    item(key = "$keyPrefix-status") {
        Card(colors = CardDefaults.cardColors(containerColor = Color.White), shape = RoundedCornerShape(18.dp)) {
            Column(Modifier.fillMaxWidth().padding(16.dp)) {
                Text(title, fontWeight = FontWeight.SemiBold)
                Text(description, color = JunkMuted, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 4.dp))
                if (status.running && status.total > 0) {
                    LinearProgressIndicator(progress = { status.done.toFloat() / status.total }, modifier = Modifier.fillMaxWidth().padding(top = 10.dp), color = JunkRed)
                } else if (status.running) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth().padding(top = 10.dp), color = JunkRed)
                }
                if (status.status.isNotEmpty()) Text(status.status, color = JunkMuted, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 6.dp))
                if (status.running) Text("L’analisi prosegue anche ad app chiusa; al termine arriva una notifica.", color = JunkMuted, style = MaterialTheme.typography.bodySmall)
                else OutlinedButton(onClick = onAnalyze, modifier = Modifier.padding(top = 8.dp)) { Text("Analizza i file nuovi") }
                Text(
                    "Tocca una miniatura per l’anteprima (e inviarla su WhatsApp). Tocca il cerchio rosso per togliere la spunta. Tieni premuto per condividere.",
                    color = JunkMuted, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(top = 8.dp)
                )
            }
        }
    }
    if (reasons.size > 1) {
        item(key = "$keyPrefix-reasons") {
            // Filtro per motivo (GIF, sfocate, meme, …).
            Row(Modifier.fillMaxWidth().padding(top = 10.dp).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                ReasonChip("Tutti", selectedReason == null) { onReasonChange(null) }
                reasons.forEach { (reason, count) -> ReasonChip("$reason · $count", selectedReason == reason) { onReasonChange(reason) } }
            }
        }
    }
    when {
        batches == null -> item(key = "$keyPrefix-loading") { Text("Caricamento…", color = JunkMuted, modifier = Modifier.padding(20.dp)) }
        batches.isEmpty() -> item(key = "$keyPrefix-empty") {
            Text(if (status.running) "Niente da buttare finora." else "Niente da buttare trovato.", color = JunkMuted, modifier = Modifier.padding(20.dp))
        }
        else -> {
            item(key = "$keyPrefix-count") {
                Text("$totalFiles file in ${batches.size} ${if (batches.size == 1) "scaglione" else "scaglioni"}", fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 14.dp))
            }
            batches.forEach { batch ->
                val number = batch.number
                item(key = "$keyPrefix-$number-h") {
                    val marked = batch.items.filter { isMarked(it.first) }
                    val allMarked = marked.size == batch.items.size
                    Card(
                        colors = CardDefaults.cardColors(containerColor = Color(0xFFE8EEE8)),
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier.fillMaxWidth().padding(top = 14.dp, bottom = 8.dp)
                    ) {
                        Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text("Scaglione $number", fontWeight = FontWeight.Bold)
                                Text(
                                    "${batch.items.size} file · ${marked.size} da eliminare (${formatSize(marked.sumOf { it.first.sizeBytes })})",
                                    color = JunkMuted, style = MaterialTheme.typography.bodySmall
                                )
                            }
                            TextButton(onClick = { batch.items.forEach { onMarkChange(it.first, !allMarked) } }) {
                                Text(if (allMarked) "Togli tutte" else "Spunta tutte", color = JunkRed)
                            }
                        }
                    }
                }
                items(batch.items.chunked(3), key = { row -> "$keyPrefix-$number-r-${row.first().first.uri}" }) { row ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        row.forEach { (file, entry) ->
                            JunkTile(file, entry, isMarked(file), Modifier.weight(1f), { onMarkChange(file, !isMarked(file)) }, { onOpen(file) }, { onMenu(file) })
                        }
                        repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }
        }
    }
}

@Composable
private fun ReasonChip(label: String, selected: Boolean, onClick: () -> Unit) {
    Surface(
        color = if (selected) Color(0xFFE7DEF5) else Color.White,
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier.border(1.dp, Color(0xFFBDBDB5), RoundedCornerShape(10.dp)).clickable(onClick = onClick)
    ) {
        Text(label, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp), maxLines = 1)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun JunkTile(
    file: MediaFile, entry: JunkStore.Entry, marked: Boolean, modifier: Modifier,
    onToggle: () -> Unit, onOpen: () -> Unit, onMenu: () -> Unit
) {
    val context = LocalContext.current
    val shape = RoundedCornerShape(8.dp)
    Box(
        modifier.padding(bottom = 6.dp).aspectRatio(1f).clip(shape).background(Color(0xFFE9E7E0))
            .border(if (marked) 3.dp else 0.dp, if (marked) JunkRed else Color.Transparent, shape)
            .combinedClickable(onClick = onOpen, onLongClick = onMenu)
    ) {
        AsyncImage(
            model = ImageRequest.Builder(context).data(Uri.parse(file.uri)).size(360).build(),
            contentDescription = file.displayName,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize()
        )
        if (marked) Box(Modifier.fillMaxSize().background(Color(0x33C62828)))
        if (file.isVideo()) PlayBadge(Modifier.align(Alignment.Center))
        // Cerchio della spunta: area di tocco ampia in alto a destra.
        Box(Modifier.align(Alignment.TopEnd).size(44.dp).clickable(onClick = onToggle), contentAlignment = Alignment.Center) {
            Surface(
                color = if (marked) JunkRed else Color(0xCCFFFFFF),
                shape = CircleShape,
                modifier = Modifier.size(26.dp).border(2.dp, JunkRed, CircleShape)
            ) {
                if (marked) Icon(Icons.Default.Check, contentDescription = "Da eliminare", tint = Color.White, modifier = Modifier.padding(3.dp))
            }
        }
        Surface(color = Color(0xCC000000), modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth()) {
            Text(
                entry.reasons.joinToString(" · "),
                color = Color.White, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp)
            )
        }
    }
}
