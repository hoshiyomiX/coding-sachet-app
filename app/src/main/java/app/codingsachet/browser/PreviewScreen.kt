package app.codingsachet.browser

import android.graphics.BitmapFactory
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.codingsachet.Label
import app.codingsachet.Muted
import app.codingsachet.Page
import app.codingsachet.QuietControl
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Mount once in the app shell. The WebView stays attached while inspecting a capture. */
@Composable fun PreviewScreen(controller: PreviewController) {
    val web by controller.view.collectAsState()
    val current = web ?: return
    val file by controller.screenshot.collectAsState()
    var inspect by remember(file) { mutableStateOf(false) }
    Dialog(onDismissRequest = { controller.closeTab() }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.fillMaxSize().background(Page).safeDrawingPadding()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Label("Preview · ${controller.width} dp", Modifier.weight(1f), maxLines = 2)
                if (file != null) QuietControl(if (inspect) "Halaman" else "Gambar") { inspect = !inspect }
                QuietControl("Tutup") { controller.closeTab() }
            }
            Label("Penerimaan gambar oleh model belum terverifikasi.", Modifier.padding(horizontal = 12.dp, vertical = 4.dp), color = Muted, size = 13)
            BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                val width = controller.width.dp
                val factor = minOf(1f, maxWidth / width)
                key(current) {
                    AndroidView(factory = { current }, modifier = Modifier.requiredSize(width, maxHeight / factor).scale(factor))
                }
                if (inspect) {
                    val bitmap by produceState<android.graphics.Bitmap?>(null, file) {
                        value = withContext(Dispatchers.IO) { file?.let { BitmapFactory.decodeFile(it.path) } }
                    }
                    bitmap?.let {
                        Image(it.asImageBitmap(), "Tangkapan layar", Modifier.fillMaxSize().background(Color.White).clickable { inspect = false })
                    }
                }
            }
        }
    }
}
