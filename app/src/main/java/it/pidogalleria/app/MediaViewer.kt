package it.pidogalleria.app

import android.net.Uri
import android.widget.MediaController
import android.widget.VideoView
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material3.TextButton
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import coil.request.ImageRequest

internal fun MediaFile.isVideo(): Boolean = kind == "video" || mimeType.startsWith("video/")
internal fun MediaFile.isPreviewable(): Boolean = kind == "image" || isVideo()

/**
 * Visore a schermo intero per foto e video di un gruppo. Si scorre lateralmente tra gli
 * elementi del gruppo, si ingrandisce con due dita o doppio tocco e si decide subito se mantenere.
 */
@Composable
internal fun MediaViewer(
    files: List<MediaFile>,
    startIndex: Int,
    isKept: (MediaFile) -> Boolean,
    isSuggested: (MediaFile) -> Boolean,
    details: (MediaFile) -> String,
    onKeepChange: (MediaFile, Boolean) -> Unit,
    onDismiss: () -> Unit,
    showKeep: Boolean = true,
    onWhatsApp: ((MediaFile) -> Unit)? = null,
    onShare: ((MediaFile) -> Unit)? = null
) {
    val viewerContext = LocalContext.current
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        val pagerState = rememberPagerState(initialPage = startIndex.coerceIn(0, (files.size - 1).coerceAtLeast(0))) { files.size }
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            HorizontalPager(
                state = pagerState,
                modifier = Modifier.fillMaxSize(),
                key = { files[it].uri }
            ) { page ->
                val file = files[page]
                if (file.isVideo()) {
                    VideoPage(file, active = pagerState.currentPage == page)
                } else {
                    ZoomableImage(file)
                }
            }

            val current = files.getOrNull(pagerState.currentPage)
            Row(
                Modifier.fillMaxWidth().background(Color(0x99000000)).padding(horizontal = 4.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Default.Close, contentDescription = "Chiudi", tint = Color.White)
                }
                Column(Modifier.weight(1f)) {
                    Text(current?.displayName ?: "", color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold)
                    Text("${pagerState.currentPage + 1} di ${files.size}", color = Color(0xFFCCCCCC), style = MaterialTheme.typography.bodySmall)
                }
                // Invio rapido su WhatsApp e condivisione con le altre app.
                if (current != null) {
                    TextButton(onClick = { (onWhatsApp ?: { f -> ShareHelper.shareToWhatsApp(viewerContext, f) })(current) }) {
                        Text("WhatsApp", color = Color(0xFF7BE495), fontWeight = FontWeight.SemiBold)
                    }
                    IconButton(onClick = { (onShare ?: { f -> ShareHelper.share(viewerContext, listOf(f)) })(current) }) {
                        Icon(Icons.Default.Share, contentDescription = "Condividi", tint = Color.White)
                    }
                }
            }

            if (current != null) {
                val keep = isKept(current)
                Column(
                    Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(Color(0xB3000000)).padding(horizontal = 16.dp, vertical = 10.dp)
                ) {
                    Text(details(current), color = Color(0xFFE0E0E0), style = MaterialTheme.typography.bodySmall)
                    if (isSuggested(current)) {
                        Text("Consigliata da tenere", color = Color(0xFF9CD3B5), style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 2.dp))
                    }
                    if (showKeep) Row(
                        Modifier.fillMaxWidth().padding(top = 4.dp).clickable { onKeepChange(current, !keep) },
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(
                            checked = !keep,
                            onCheckedChange = { toDelete -> onKeepChange(current, !toDelete) },
                            colors = CheckboxDefaults.colors(checkedColor = DeleteRed, uncheckedColor = Color(0xFFFF8A80), checkmarkColor = Color.White)
                        )
                        Text(
                            if (keep) "Da tenere (spunta per eliminarla)" else "Da eliminare (togli la spunta per tenerla)",
                            color = if (keep) Color.White else Color(0xFFFF8A80),
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ZoomableImage(file: MediaFile) {
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    val state = rememberTransformableState { zoomChange, panChange, _ ->
        scale = (scale * zoomChange).coerceIn(1f, 6f)
        offset = if (scale > 1f) offset + panChange * scale else Offset.Zero
    }
    val context = LocalContext.current
    AsyncImage(
        model = ImageRequest.Builder(context).data(Uri.parse(file.uri)).size(2560).build(),
        contentDescription = file.displayName,
        contentScale = ContentScale.Fit,
        modifier = Modifier
            .fillMaxSize()
            .pointerInput(Unit) {
                detectTapGestures(onDoubleTap = {
                    if (scale > 1f) {
                        scale = 1f
                        offset = Offset.Zero
                    } else {
                        scale = 2.5f
                    }
                })
            }
            // Con l'immagine non ingrandita lo scorrimento a un dito passa alla pagina successiva.
            .transformable(state = state, canPan = { scale > 1f })
            .graphicsLayer(scaleX = scale, scaleY = scale, translationX = offset.x, translationY = offset.y)
    )
}

@Composable
private fun VideoPage(file: MediaFile, active: Boolean) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        if (active) {
            AndroidView(
                factory = { context ->
                    VideoView(context).apply {
                        val controller = MediaController(context)
                        controller.setAnchorView(this)
                        setMediaController(controller)
                        setOnPreparedListener { player ->
                            player.isLooping = false
                            start()
                            controller.show(2500)
                        }
                        setOnErrorListener { _, _, _ -> true }
                        setVideoURI(Uri.parse(file.uri))
                    }
                },
                onRelease = { it.stopPlayback() },
                modifier = Modifier.wrapContentSize()
            )
        } else {
            AsyncImage(model = Uri.parse(file.uri), contentDescription = file.displayName, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
            Surface(color = Color(0x99000000), shape = CircleShape, modifier = Modifier.size(64.dp)) {
                Icon(Icons.Default.PlayArrow, contentDescription = null, tint = Color.White, modifier = Modifier.padding(14.dp))
            }
        }
    }
}

@Composable
internal fun PlayBadge(modifier: Modifier = Modifier) {
    Surface(color = Color(0x99000000), shape = RoundedCornerShape(50), modifier = modifier.size(26.dp)) {
        Icon(Icons.Default.PlayArrow, contentDescription = "Video", tint = Color.White, modifier = Modifier.padding(4.dp))
    }
}
