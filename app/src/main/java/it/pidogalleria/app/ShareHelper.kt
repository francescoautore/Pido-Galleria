package it.pidogalleria.app

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.webkit.MimeTypeMap
import android.widget.Toast
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.core.content.FileProvider
import java.io.File
import java.util.Locale

/** Condivisione di foto, video, audio e file con le altre app (WhatsApp, Instagram, Telegram, …). */
internal object ShareHelper {
    fun mimeOf(file: MediaFile): String {
        val extension = file.displayName.substringAfterLast('.', "").lowercase(Locale.ROOT)
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension) ?: when (file.kind) {
            "image" -> "image/*"
            "video" -> "video/*"
            "audio" -> "audio/*"
            else -> "*/*"
        }
    }

    /** Invia direttamente su WhatsApp (o WhatsApp Business); se non c'è, apre la scelta delle app. */
    fun shareToWhatsApp(context: Context, file: MediaFile) {
        val installed = listOf("com.whatsapp", "com.whatsapp.w4b").firstOrNull { pkg ->
            runCatching { context.packageManager.getPackageInfo(pkg, 0) }.isSuccess
        }
        share(context, listOf(file), installed)
    }

    fun share(context: Context, files: List<MediaFile>, targetPackage: String? = null) {
        val uris = files.mapNotNull { file ->
            val path = Uri.parse(file.uri).path ?: return@mapNotNull null
            runCatching { FileProvider.getUriForFile(context, "${context.packageName}.files", File(path)) }.getOrNull()
        }
        if (uris.isEmpty()) {
            Toast.makeText(context, "Impossibile condividere questo file", Toast.LENGTH_SHORT).show()
            return
        }
        val types = files.map { mimeOf(it) }.distinct()
        val type = when {
            types.size == 1 -> types.first()
            types.all { it.substringBefore('/') == types.first().substringBefore('/') } -> types.first().substringBefore('/') + "/*"
            else -> "*/*"
        }
        val intent = if (uris.size == 1) {
            Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris.first())
        } else {
            Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
        }.apply {
            this.type = type
            clipData = ClipData.newRawUri("", uris.first()).apply { uris.drop(1).forEach { addItem(ClipData.Item(it)) } }
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        if (targetPackage != null) {
            intent.setPackage(targetPackage)
            if (runCatching { context.startActivity(intent) }.isSuccess) return
            intent.setPackage(null)
        }
        runCatching { context.startActivity(Intent.createChooser(intent, "Condividi con…").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)) }
            .onFailure { Toast.makeText(context, "Nessuna app per condividere", Toast.LENGTH_SHORT).show() }
    }
}

/** Menu che si apre tenendo premuto un'immagine, un audio o un file. */
@Composable
internal fun FileActionsDialog(
    file: MediaFile,
    onShare: () -> Unit,
    onOpen: (() -> Unit)?,
    onDelete: () -> Unit,
    onDismiss: () -> Unit,
    onRename: (() -> Unit)? = null
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(file.displayName, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        text = {
            Column {
                TextButton(onClick = { onDismiss(); ShareHelper.shareToWhatsApp(context, file) }) { Text("Invia su WhatsApp", fontWeight = FontWeight.SemiBold, color = Color(0xFF1E8E4E)) }
                TextButton(onClick = { onDismiss(); onShare() }) { Text("Condividi (Instagram, Telegram, Facebook…)", fontWeight = FontWeight.SemiBold) }
                if (onOpen != null) TextButton(onClick = { onDismiss(); onOpen() }) { Text(if (file.kind == "audio") "Ascolta" else "Apri") }
                if (onRename != null) TextButton(onClick = { onDismiss(); onRename() }) { Text("Rinomina") }
                TextButton(onClick = { onDismiss(); onDelete() }) { Text("Elimina", color = Color(0xFFC62828)) }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Chiudi") } }
    )
}
