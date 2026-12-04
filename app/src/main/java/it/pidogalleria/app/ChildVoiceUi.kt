package it.pidogalleria.app

import android.net.Uri
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

private val ChildSage = Color(0xFF386B55)
private val ChildMuted = Color(0xFF6D746D)
private val ChildAccent = Color(0xFF8A4FB5)
private val ChildDelete = Color(0xFFC62828)

/** Etichetta mostrata sugli audio con voci di bambini. */
internal const val CHILD_VOICE_LABEL = "👶 Voci di bambini"

/** Audio per scaglione: numero di audio per scaglione nelle sezioni audio. */
internal const val AUDIO_PER_BATCH = 50

/**
 * Sezione audio ("Audio con bambini" o "Audio di WhatsApp"): stato dell'ascolto in background e
 * audio a scaglioni da 50 uno sotto l'altro, ognuno con "Ascolta" e la spunta facoltativa per
 * spostarlo in "Audio salvati".
 */
internal fun LazyListScope.audioSectionItems(
    keyPrefix: String,
    title: String,
    description: String,
    emptyText: String,
    status: SensitiveStatus,
    batches: List<Batch<Pair<MediaFile, Float>>>?,
    totalFiles: Int,
    pendingText: String?,
    showScore: Boolean,
    isSaveChecked: (MediaFile) -> Boolean,
    canSave: (MediaFile) -> Boolean,
    onSaveChange: (MediaFile, Boolean) -> Unit,
    onPlay: (MediaFile) -> Unit,
    onAnalyze: () -> Unit,
    isDeleteChecked: (MediaFile) -> Boolean,
    onDeleteChange: (MediaFile, Boolean) -> Unit,
    onMenu: (MediaFile) -> Unit
) {
    item(key = "$keyPrefix-status") {
        Card(colors = CardDefaults.cardColors(containerColor = Color.White), shape = RoundedCornerShape(18.dp)) {
            Column(Modifier.fillMaxWidth().padding(16.dp)) {
                Text(title, fontWeight = FontWeight.SemiBold)
                Text(description, color = ChildMuted, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 4.dp))
                if (status.running && status.total > 0) {
                    LinearProgressIndicator(progress = { status.done.toFloat() / status.total }, modifier = Modifier.fillMaxWidth().padding(top = 10.dp), color = ChildAccent)
                } else if (status.running) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth().padding(top = 10.dp), color = ChildAccent)
                }
                if (status.status.isNotEmpty()) Text(status.status, color = ChildMuted, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 6.dp))
                if (pendingText != null) Text(pendingText, color = ChildMuted, style = MaterialTheme.typography.bodySmall)
                if (status.running) Text("L’ascolto prosegue anche ad app chiusa; al termine arriva una notifica.", color = ChildMuted, style = MaterialTheme.typography.bodySmall)
                else OutlinedButton(onClick = onAnalyze, modifier = Modifier.padding(top = 8.dp)) { Text("Ascolta gli audio nuovi") }
            }
        }
    }
    when {
        batches == null -> item(key = "$keyPrefix-loading") { Text("Caricamento…", color = ChildMuted, modifier = Modifier.padding(20.dp)) }
        batches.isEmpty() -> item(key = "$keyPrefix-empty") { Text(emptyText, color = ChildMuted, modifier = Modifier.padding(20.dp)) }
        else -> {
            item(key = "$keyPrefix-count") {
                Text(
                    "$totalFiles audio in ${batches.size} ${if (batches.size == 1) "scaglione" else "scaglioni"}",
                    fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 16.dp)
                )
            }
            batches.forEach { batch ->
                item(key = "$keyPrefix-h-${batch.number}") {
                    val savable = batch.items.map { it.first }.filter(canSave)
                    val allChecked = savable.isNotEmpty() && savable.all(isSaveChecked)
                    Card(
                        colors = CardDefaults.cardColors(containerColor = Color(0xFFE8EEE8)),
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier.fillMaxWidth().padding(top = 14.dp, bottom = 8.dp)
                    ) {
                        Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text("Scaglione ${batch.number}", fontWeight = FontWeight.Bold)
                                Text(
                                    "${batch.items.size} audio · ${savable.count(isSaveChecked)} da spostare in “${GalleryHelper.AUDIO_ALBUM}”",
                                    color = ChildMuted, style = MaterialTheme.typography.bodySmall
                                )
                            }
                            Column(horizontalAlignment = Alignment.End) {
                                if (savable.isNotEmpty()) {
                                    TextButton(onClick = { savable.forEach { onSaveChange(it, !allChecked) } }, contentPadding = PaddingValues(horizontal = 8.dp)) {
                                        Text(if (allChecked) "Togli “salva”" else "Salva tutte", color = ChildSage, style = MaterialTheme.typography.labelMedium)
                                    }
                                }
                                val allDelete = batch.items.all { isDeleteChecked(it.first) }
                                TextButton(onClick = { batch.items.forEach { onDeleteChange(it.first, !allDelete) } }, contentPadding = PaddingValues(horizontal = 8.dp)) {
                                    Text(if (allDelete) "Togli “elimina”" else "Elimina tutte", color = ChildDelete, style = MaterialTheme.typography.labelMedium)
                                }
                            }
                        }
                    }
                }
                items(batch.items, key = { "$keyPrefix-${batch.number}-${it.first.uri}" }) { (file, score) ->
                    AudioRow(
                        file, score, showScore, isSaveChecked(file), canSave(file), { onSaveChange(file, it) }, { onPlay(file) },
                        deleteChecked = isDeleteChecked(file), onDeleteChange = { onDeleteChange(file, it) }, onMenu = { onMenu(file) }
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun AudioRow(
    file: MediaFile, score: Float, showScore: Boolean, saveChecked: Boolean, canSave: Boolean,
    onSaveChange: (Boolean) -> Unit, onPlay: () -> Unit,
    deleteChecked: Boolean, onDeleteChange: (Boolean) -> Unit, onMenu: () -> Unit
) {
    Surface(color = if (deleteChecked) Color(0xFFFDF0F0) else Color.White, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 14.dp)) {
            HorizontalDivider(color = Color(0xFFEDEDE8))
            // Tenendo premuto: condividi, ascolta o elimina.
            Column(Modifier.fillMaxWidth().combinedClickable(onClick = onPlay, onLongClick = onMenu).padding(vertical = 8.dp)) {
                Text(file.displayName, maxLines = 2, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Medium)
                val folder = Uri.parse(file.uri).path?.substringBeforeLast('/')?.substringAfterLast('/').orEmpty()
                val date = java.text.SimpleDateFormat("d MMM yyyy", java.util.Locale.ITALY).format(java.util.Date(file.dateAdded))
                Text(
                    "$folder · $date · ${formatDuration(file.durationMs)} · ${formatSize(file.sizeBytes)}" + if (showScore) " · sicurezza ${(score * 100).toInt()}%" else "",
                    color = ChildMuted, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis
                )
                if (showScore) Text(CHILD_VOICE_LABEL, color = ChildAccent, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = onPlay, contentPadding = PaddingValues(0.dp)) { Text("Ascolta") }
                    if (canSave) {
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 12.dp).clickable { onSaveChange(!saveChecked) }) {
                            Checkbox(
                                checked = saveChecked,
                                onCheckedChange = onSaveChange,
                                colors = CheckboxDefaults.colors(checkedColor = ChildSage, uncheckedColor = ChildSage, checkmarkColor = Color.White)
                            )
                            Text("Sposta in “${GalleryHelper.AUDIO_ALBUM}”", style = MaterialTheme.typography.labelSmall, color = ChildSage)
                        }
                    } else {
                        Text("  già in “${GalleryHelper.AUDIO_ALBUM}”", style = MaterialTheme.typography.labelSmall, color = ChildMuted)
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.clickable { onDeleteChange(!deleteChecked) }) {
                    Checkbox(
                        checked = deleteChecked,
                        onCheckedChange = onDeleteChange,
                        colors = CheckboxDefaults.colors(checkedColor = ChildDelete, uncheckedColor = ChildDelete, checkmarkColor = Color.White)
                    )
                    Text("Elimina", style = MaterialTheme.typography.labelSmall, color = ChildDelete)
                }
            }
        }
    }
}

private fun formatDuration(ms: Long?): String {
    if (ms == null || ms <= 0) return "durata ?"
    val seconds = ms / 1000
    return if (seconds >= 3600) "%d:%02d:%02d".format(seconds / 3600, seconds / 60 % 60, seconds % 60) else "%d:%02d".format(seconds / 60, seconds % 60)
}
