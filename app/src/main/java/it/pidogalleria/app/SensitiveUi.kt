package it.pidogalleria.app

import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.ExperimentalFoundationApi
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import coil.request.ImageRequest

/** Stato dell'analisi delle immagini sensibili, letto dalle preferenze. */
internal data class SensitiveStatus(val running: Boolean, val done: Int, val total: Int, val status: String, val stamp: Long)

private val SensSage = Color(0xFF386B55)
private val SensMuted = Color(0xFF6D746D)
private val SensWarn = Color(0xFF8A5A00)

/**
 * Sezione "Sensibili": immagini con password, account, documenti o carte, già spostate
 * nell'album "Controllare", e gli accessi letti dalle immagini.
 */
internal fun LazyListScope.sensitiveItems(
    status: SensitiveStatus,
    findings: List<Pair<SensitiveStore.Finding, MediaFile>>?,
    showPasswords: Boolean,
    onTogglePasswords: () -> Unit,
    onAnalyze: () -> Unit,
    onCreateNote: () -> Unit,
    onCopy: () -> Unit,
    onOpen: (MediaFile) -> Unit,
    onDismiss: (SensitiveStore.Finding, MediaFile) -> Unit,
    isDeleteChecked: (MediaFile) -> Boolean,
    onDeleteChange: (MediaFile, Boolean) -> Unit,
    onMenu: (MediaFile) -> Unit
) {
    item(key = "sens-status") {
        Card(colors = CardDefaults.cardColors(containerColor = Color.White), shape = RoundedCornerShape(18.dp)) {
            Column(Modifier.fillMaxWidth().padding(16.dp)) {
                Text("Immagini sensibili", fontWeight = FontWeight.SemiBold)
                Text(
                    "Foto, screenshot e immagini delle note vengono lette sul telefono. Quelle con password, dati di account, documenti o carte finiscono nell’album “${GalleryHelper.CHECK_ALBUM}” della galleria.",
                    color = SensMuted, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 4.dp)
                )
                if (status.running && status.total > 0) {
                    LinearProgressIndicator(
                        progress = { status.done.toFloat() / status.total },
                        modifier = Modifier.fillMaxWidth().padding(top = 10.dp), color = SensSage
                    )
                } else if (status.running) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth().padding(top = 10.dp), color = SensSage)
                }
                if (status.status.isNotEmpty()) {
                    Text(status.status, color = SensMuted, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 6.dp))
                }
                if (status.running) {
                    Text("Prosegue anche ad app chiusa; al termine arriva una notifica.", color = SensMuted, style = MaterialTheme.typography.bodySmall)
                } else {
                    OutlinedButton(onClick = onAnalyze, modifier = Modifier.padding(top = 8.dp)) { Text("Analizza le immagini nuove") }
                }
            }
        }
    }
    if (findings == null) {
        item(key = "sens-loading") {
            Row(Modifier.fillMaxWidth().padding(20.dp), verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.dp, color = SensSage)
                Text("  Caricamento…", color = SensMuted)
            }
        }
        return
    }
    val credentials = findings.flatMap { (finding, _) -> finding.credentials.map { it to finding } }
        .filter { (c, _) -> c.password.isNotEmpty() || c.user.isNotEmpty() }
        .distinctBy { (c, _) -> Triple(c.service.lowercase(), c.user, c.password) }
    item(key = "sens-accounts") {
        Card(colors = CardDefaults.cardColors(containerColor = Color.White), shape = RoundedCornerShape(18.dp), modifier = Modifier.padding(top = 12.dp)) {
            Column(Modifier.fillMaxWidth().padding(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Account trovati: ${credentials.size}", fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                    if (credentials.any { it.first.password.isNotEmpty() }) {
                        TextButton(onClick = onTogglePasswords) { Text(if (showPasswords) "Nascondi" else "Mostra password") }
                    }
                }
                if (credentials.isEmpty()) {
                    Text("Nessun nome utente o password letto finora.", color = SensMuted, style = MaterialTheme.typography.bodySmall)
                }
                credentials.sortedBy { it.first.service.lowercase() }.forEach { (c, finding) ->
                    Column(Modifier.fillMaxWidth().padding(top = 10.dp)) {
                        Text(c.service, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (c.user.isNotEmpty()) Text("Utente: ${c.user}", style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
                        if (c.password.isNotEmpty()) {
                            Text(
                                "Password: ${if (showPasswords) c.password else "•".repeat(minOf(c.password.length, 10))}",
                                style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace
                            )
                        }
                        Text("da ${finding.name}", color = SensMuted, style = MaterialTheme.typography.labelSmall)
                    }
                }
                if (credentials.isNotEmpty()) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 12.dp)) {
                        Button(onClick = onCreateNote) { Text("Crea nota") }
                        OutlinedButton(onClick = onCopy) { Text("Copia") }
                    }
                    Text(
                        "Letti automaticamente dalle immagini: controlla che siano giusti.",
                        color = SensWarn, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(top = 6.dp)
                    )
                }
            }
        }
    }
    SensitiveDetector.Category.entries.forEach { category ->
        val inCategory = findings.filter { it.first.category == category }
        if (inCategory.isEmpty()) return@forEach
        item(key = "sens-h-${category.name}") {
            val allChecked = inCategory.all { isDeleteChecked(it.second) }
            Row(Modifier.fillMaxWidth().padding(top = 14.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("${category.label} · ${inCategory.size}", fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                TextButton(onClick = { inCategory.forEach { onDeleteChange(it.second, !allChecked) } }) {
                    Text(if (allChecked) "Togli spunte" else "Spunta tutte da eliminare", color = Color(0xFFC62828), style = MaterialTheme.typography.labelMedium)
                }
            }
        }
        items(inCategory.chunked(3), key = { row -> "sens-r-${category.name}-${row.first().first.uri}" }) { row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                row.forEach { (finding, file) ->
                    SensitiveTile(
                        finding, file, Modifier.weight(1f), onOpen = { onOpen(file) }, onDismiss = { onDismiss(finding, file) },
                        deleteChecked = isDeleteChecked(file), onDeleteChange = { onDeleteChange(file, it) }, onMenu = { onMenu(file) }
                    )
                }
                repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
    if (findings.isEmpty() && !status.running) {
        item(key = "sens-empty") {
            Text("Nessuna immagine sensibile trovata.", color = SensMuted, modifier = Modifier.padding(20.dp))
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SensitiveTile(
    finding: SensitiveStore.Finding, file: MediaFile, modifier: Modifier, onOpen: () -> Unit, onDismiss: () -> Unit,
    deleteChecked: Boolean, onDeleteChange: (Boolean) -> Unit, onMenu: () -> Unit
) {
    val context = LocalContext.current
    Column(modifier.padding(bottom = 8.dp)) {
        Box(
            Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(8.dp)).background(Color(0xFFE9E7E0))
                .border(if (deleteChecked) 3.dp else 0.dp, if (deleteChecked) Color(0xFFC62828) else Color.Transparent, RoundedCornerShape(8.dp))
                .combinedClickable(onClick = onOpen, onLongClick = onMenu)
        ) {
            AsyncImage(
                model = ImageRequest.Builder(context).data(Uri.parse(file.uri)).size(360).build(),
                contentDescription = file.displayName,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
            // Spunta per eliminare (in alto a destra).
            Surface(color = Color(0xCCFFFFFF), shape = RoundedCornerShape(6.dp), modifier = Modifier.align(Alignment.TopEnd).padding(3.dp)) {
                Checkbox(
                    checked = deleteChecked,
                    onCheckedChange = onDeleteChange,
                    modifier = Modifier.size(32.dp),
                    colors = CheckboxDefaults.colors(checkedColor = Color(0xFFC62828), uncheckedColor = Color(0xFFC62828), checkmarkColor = Color.White)
                )
            }
            Surface(color = Color(0xCC000000), modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth()) {
                Text(
                    finding.reasons.firstOrNull() ?: finding.category.label,
                    color = Color.White, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp)
                )
            }
        }
        TextButton(onClick = onDismiss, modifier = Modifier.fillMaxWidth()) {
            Text("Non è sensibile", style = MaterialTheme.typography.labelSmall, maxLines = 1)
        }
    }
}
