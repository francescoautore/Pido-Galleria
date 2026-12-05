package it.pidogalleria.app

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

private const val HOLD_TO_RENAME_MS = 3000L

/**
 * Barra dell'audio in ascolto, in alto. Tenendola premuta per 3 secondi si apre la rinomina
 * (una barra mostra quanto manca).
 */
@Composable
internal fun NowPlayingBar(file: MediaFile, playing: Boolean, onTogglePause: () -> Unit, onStop: () -> Unit, onRename: () -> Unit) {
    val rename by rememberUpdatedState(onRename)
    var pressing by remember { mutableStateOf(false) }
    var holdProgress by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(pressing) {
        holdProgress = 0f
        if (!pressing) return@LaunchedEffect
        val start = System.currentTimeMillis()
        while (pressing) {
            holdProgress = ((System.currentTimeMillis() - start).toFloat() / HOLD_TO_RENAME_MS).coerceAtMost(1f)
            delay(30)
        }
    }
    Surface(
        color = Color(0xFF2F5A47),
        shape = RoundedCornerShape(16.dp),
        shadowElevation = 8.dp,
        modifier = Modifier.statusBarsPadding().padding(horizontal = 10.dp, vertical = 6.dp).fillMaxWidth()
            .pointerInput(file.uri) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    pressing = true
                    val released = withTimeoutOrNull(HOLD_TO_RENAME_MS) { waitForUpOrCancellation() }
                    pressing = false
                    if (released == null) {
                        rename()
                        waitForUpOrCancellation()
                    }
                }
            }
    ) {
        Column {
            Row(Modifier.fillMaxWidth().padding(start = 14.dp, end = 4.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(file.displayName, color = Color.White, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        if (pressing) "Continua a tenere premuto per rinominare…" else "In ascolto · tieni premuto 3 secondi per rinominare",
                        color = Color(0xFFD3E3D9), style = MaterialTheme.typography.labelSmall, maxLines = 1
                    )
                }
                IconButton(onClick = onTogglePause) {
                    Icon(if (playing) Icons.Default.Pause else Icons.Default.PlayArrow, contentDescription = if (playing) "Pausa" else "Riprendi", tint = Color.White)
                }
                IconButton(onClick = onStop) { Icon(Icons.Default.Close, contentDescription = "Chiudi", tint = Color.White) }
            }
            if (pressing) {
                LinearProgressIndicator(progress = { holdProgress }, modifier = Modifier.fillMaxWidth(), color = Color.White, trackColor = Color(0xFF4C7A64))
            }
        }
    }
}

/** Finestra per rinominare un file; l'estensione viene mantenuta. */
@Composable
internal fun RenameDialog(file: MediaFile, onConfirm: (String) -> Unit, onDismiss: () -> Unit) {
    val base = file.displayName.substringBeforeLast('.', file.displayName)
    var value by remember(file.uri) { mutableStateOf(TextFieldValue(base, TextRange(0, base.length))) }
    val extension = file.displayName.substringAfterLast('.', "")
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Rinomina") },
        text = {
            Column {
                OutlinedTextField(value = value, onValueChange = { value = it }, singleLine = true, label = { Text("Nuovo nome") })
                if (extension.isNotEmpty()) {
                    Text("L’estensione .$extension resta uguale.", style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 6.dp))
                }
            }
        },
        confirmButton = { TextButton(onClick = { onConfirm(value.text) }, enabled = value.text.isNotBlank()) { Text("Rinomina") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Annulla") } }
    )
}
