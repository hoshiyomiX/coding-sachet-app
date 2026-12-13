package app.codingsachet

import android.widget.Toast
import android.content.ClipData
import androidx.compose.runtime.*
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import app.codingsachet.core.clipboardText
import kotlinx.coroutines.launch

/** The caller supplies exactly the sanitized text its control displays. */
@Composable internal fun CopyAction(displayed: String, label: String = "Salin") {
    val clipboard = LocalClipboard.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val payload = remember(displayed) { clipboardText(displayed) }
    QuietControl(if (displayed.isNotEmpty() && payload == null) "$label · batas 128 KiB" else label, payload != null) {
        scope.launch {
            val copied = runCatching { clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("Chat", payload!!))) }.isSuccess
            Toast.makeText(context, if (copied) "Disalin" else "Clipboard tidak tersedia", Toast.LENGTH_SHORT).show()
        }
    }
}
