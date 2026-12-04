package it.pidogalleria.app

import android.net.Uri
import androidx.compose.foundation.clickable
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

private val ChildSage = Color(0xFF386B55)
private val ChildMuted = Color(0xFF6D746D)
private val ChildAccent = Color(0xFF8A4FB5)

/** Etichetta mostrata sugli audio con voci di bambini. */
internal const val CHILD_VOICE_LABEL = "👶 Voci di bambini"

/** Sezione "Voci bambini": tutti gli audio in cui il telefono ha sentito voci di bambini. */
internal fun LazyListScope.childVoiceItems(
    status: SensitiveStatus,
    files: List<Pair<MediaFile, Float>>?,
    isSaveChecked: (MediaFile) -> Boolean,
    canSave: (MediaFile) -> Boolean,
    onSaveChange: (MediaFile, Boolean) -> Unit,
    onPlay: (MediaFile) -> Unit,
    onAnalyze: () -> Unit
) {
    item(key = "child-status") {
        Card(colors = CardDefaults.cardColors(containerColor = Color.White), shape = RoundedCornerShape(18.dp)) {
            Column(Modifier.fillMaxWidth().padding(16.dp)) {
                Text("Audio con voci di bambini", fontWeight = FontWeight.SemiBold)
                Text(
                    "Gli audio vengono ascoltati sul telefono, senza internet, con il riconoscimento dei suoni di Google (YAMNet): parlato e canto di bambini, balbettio, pianto e risate di neonato, bambini che giocano. Funziona meglio con bambini piccoli; i ragazzi più grandi possono non essere riconosciuti.",
                    color = ChildMuted, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 4.dp)
                )
                if (status.running && status.total > 0) {
                    LinearProgressIndicator(progress = { status.done.toFloat() / status.total }, modifier = Modifier.fillMaxWidth().padding(top = 10.dp), color = ChildAccent)
                } else if (status.running) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth().padding(top = 10.dp), color = ChildAccent)
                }
                if (status.status.isNotEmpty()) Text(status.status, color = ChildMuted, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 6.dp))
                if (status.running) Text("Prosegue anche ad app chiusa; al termine arriva una notifica.", color = ChildMuted, style = MaterialTheme.typography.bodySmall)
                else OutlinedButton(onClick = onAnalyze, modifier = Modifier.padding(top = 8.dp)) { Text("Ascolta gli audio nuovi") }
            }
        }
    }
    when {
        files == null -> item(key = "child-loading") { Text("Caricamento…", color = ChildMuted, modifier = Modifier.padding(20.dp)) }
        files.isEmpty() -> item(key = "child-empty") {
            Text(if (status.running) "Nessun audio con voci di bambini finora." else "Nessun audio con voci di bambini trovato.", color = ChildMuted, modifier = Modifier.padding(20.dp))
        }
        else -> {
            item(key = "child-count") {
                Text("${files.size} audio · i più sicuri in alto", fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 16.dp, bottom = 6.dp))
            }
            items(files, key = { "child-${it.first.uri}" }) { (file, score) ->
                Surface(color = Color.White, modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(horizontal = 14.dp)) {
                        HorizontalDivider(color = Color(0xFFEDEDE8))
                        Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(file.displayName, maxLines = 2, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Medium)
                                val folder = Uri.parse(file.uri).path?.substringBeforeLast('/')?.substringAfterLast('/').orEmpty()
                                Text(
                                    "$folder · ${formatDuration(file.durationMs)} · ${formatSize(file.sizeBytes)} · sicurezza ${(score * 100).toInt()}%",
                                    color = ChildMuted, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis
                                )
                                Text(CHILD_VOICE_LABEL, color = ChildAccent, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold)
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    TextButton(onClick = { onPlay(file) }, contentPadding = PaddingValues(0.dp)) { Text("Ascolta") }
                                    if (canSave(file)) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            modifier = Modifier.padding(start = 12.dp).clickable { onSaveChange(file, !isSaveChecked(file)) }
                                        ) {
                                            Checkbox(
                                                checked = isSaveChecked(file),
                                                onCheckedChange = { onSaveChange(file, it) },
                                                colors = CheckboxDefaults.colors(checkedColor = ChildSage, uncheckedColor = ChildSage, checkmarkColor = Color.White)
                                            )
                                            Text("Sposta in “${GalleryHelper.AUDIO_ALBUM}”", style = MaterialTheme.typography.labelSmall, color = ChildSage)
                                        }
                                    } else {
                                        Text("  già in “${GalleryHelper.AUDIO_ALBUM}”", style = MaterialTheme.typography.labelSmall, color = ChildMuted)
                                    }
                                }
                            }
                        }
                    }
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
