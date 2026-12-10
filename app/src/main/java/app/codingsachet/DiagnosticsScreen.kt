package app.codingsachet

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.codingsachet.core.*
import app.codingsachet.diagnostics.AppDiagnostics
import java.io.File
import kotlinx.coroutines.*

@Composable internal fun DiagnosticsScreen(engine: Engine, state: AppState, modifier: Modifier = Modifier) {
    val capture by AppDiagnostics.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var files by remember { mutableStateOf(AppDiagnostics.files()) }
    var selected by remember { mutableStateOf<File?>(files.firstOrNull()) }
    var export by remember { mutableStateOf<File?>(null) }
    var content by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(capture.session, capture.recording, capture.error) {
        files = AppDiagnostics.files()
        if (selected == null) selected = files.firstOrNull()
    }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        val file = export
        if (uri != null && file != null) scope.launch {
            try {
                val text = AppDiagnostics.read(file)
                withContext(Dispatchers.IO) { context.contentResolver.openOutputStream(uri)?.use { it.write(text.toByteArray()) } ?: error("File tujuan tidak dapat dibuka") }
            } catch (e: Exception) { error = "Penyimpanan log gagal\nstage=export; type=${e.javaClass.simpleName}"; AppDiagnostics.error(e, "storage") }
        }
    }
    LaunchedEffect(selected) {
        selected?.let { file ->
            try { content = AppDiagnostics.read(file) }
            catch (e: Exception) { error = "Log tidak dapat dibaca\nstage=diagnostics; type=${e.javaClass.simpleName}" }
        }
    }
    Column(modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        SectionTitle("Logcat Coding Sachet")
        Label(capture.label, color = if (capture.error != null) ErrorInk else Ink)
        ErrorNotice(capture.error)
        Label("Sejak APK dibuka · buffer main + system + crash · semua level/tag milik UID Coding Sachet, termasuk proses runtime. Pesan error, stack trace dan stderr runtime disertakan. Maksimal 2 MiB per sesi, tiga sesi. Kredensial yang dikenal disensor; pesan dari library/runtime dapat memuat data sensitif. Periksa sebelum membagikan.", color = Muted, size = 12)
        Label("APK ${BuildConfig.VERSION_NAME} · ${BuildConfig.BUILD_REVISION}\nAndroid ${android.os.Build.VERSION.SDK_INT} · ${BuildConfig.RUNTIME_ABI}\nCodex 0.174.0", mono = true, size = 12)
        ErrorNotice(state.error, engine::clearError)
        if (state.busy) Action("Hentikan task") { engine.run { stop() } }
        QuietControl("Perbarui log") { scope.launch {
            try { AppDiagnostics.flush(); files = AppDiagnostics.files(); if (selected == null) selected = files.firstOrNull(); selected?.let { content = AppDiagnostics.read(it) } }
            catch (e: Exception) { error = "Log tidak dapat diperbarui\nstage=diagnostics; type=${e.javaClass.simpleName}" }
        } }
        Divider(); SectionTitle("Sesi rekaman")
        files.forEach { file -> QuietControl(file.nameWithoutExtension, selected = selected == file, maxLines = 2) { selected = file } }
        selected?.let { file ->
            FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Action("Simpan .log") { export = file; save.launch(file.name) }
                Action("Bagikan .log") { scope.launch {
                    try {
                        val shared = AppDiagnostics.shareFile(file)
                        val uri = FileProvider.getUriForFile(context, "${context.packageName}.diagnostics", shared)
                        context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Bagikan log Coding Sachet"))
                    } catch (e: Exception) { error = "Log tidak dapat dibagikan\nstage=share; type=${e.javaClass.simpleName}"; AppDiagnostics.error(e, "storage") }
                } }
            }
            SelectionContainer(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()).horizontalScroll(rememberScrollState())) { Label(content, mono = true, size = 11) }
        }
        ErrorNotice(error, { error = null })
    }
}
