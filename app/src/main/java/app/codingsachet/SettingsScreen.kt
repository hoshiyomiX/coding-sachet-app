package app.codingsachet

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalContext
import app.codingsachet.core.*
import app.codingsachet.data.Stores
import app.codingsachet.diagnostics.AppDiagnostics
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.*

private val settingsNames = mapOf("settings" to "Pengaturan", "provider" to "Provider", "integrations" to "Integrasi", "runtime" to "Runtime & coding tools", "appearance" to "Tampilan", "storage" to "Penyimpanan", "diagnostics" to "Diagnostik")
@Composable internal fun SettingsScreen(engine: Engine, state: AppState, page: String, stores: Stores, appearance: String,
    onPage: (String) -> Unit, onBack: () -> Unit) {
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            QuietControl("‹ Kembali", onClick = onBack)
            Label(settingsNames[page] ?: "Pengaturan", Modifier.weight(1f), size = 18)
        }
        Divider()
        when (page) {
            "provider" -> ProviderScreen(engine, state, Modifier.weight(1f)) { onPage("settings") }
            "diagnostics" -> DiagnosticsScreen(engine, state, Modifier.weight(1f))
            else -> Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                when (page) {
                    "settings" -> listOf(
                        "provider" to "Endpoint, API key dan model tersedia",
                        "integrations" to "Plugin, MCP dan riset web",
                        "runtime" to "Instalasi dan coding tools",
                        "appearance" to "Tema sistem, terang atau gelap",
                        "storage" to "Pemakaian ruang dan snapshot",
                        "diagnostics" to "Logcat APK, error dan versi"
                    ).forEach { (target, description) ->
                        Column(Modifier.fillMaxWidth().clickable { onPage(target) }.padding(vertical = 10.dp)) {
                            Label(settingsNames.getValue(target), size = 17); Label(description, color = Muted, size = 13)
                        }
                        Divider()
                    }
                    "runtime" -> {
                        SectionTitle(if (state.runtimeReady) "Runtime terpasang" else "Runtime belum dipasang")
                        Label("Codex 0.174.0 · ${BuildConfig.RUNTIME_ABI}", color = Muted)
                        if (!state.runtimeReady) Action("Pasang runtime", !state.busy, accent = true) { engine.run { install() } }
                        Action("Periksa / perbaiki runtime", !state.busy && state.runtimeReady) { engine.run { setupTools() } }
                        Label(state.runtimeHealth?.let { if (it.toolsReady) "Coding tools terverifikasi" else "Coding tools belum lengkap" } ?: "Coding tools belum diperiksa", color = Muted, size = 13)
                        Label(when (state.runtimeAccess.privilege to state.runtimeAccess.rootStatus) {
                            RuntimePrivilege.ROOT to RootStatus.GRANTED -> "Tool otomatis · root Android aktif"
                            RuntimePrivilege.APP_UID to RootStatus.GRANTED -> "Tool otomatis · izin root tersedia; memakai akses aplikasi sampai sesi root terverifikasi"
                            else -> "Tool otomatis · akses aplikasi Android"
                        }, color = Muted, size = 13)
                        if (state.runtimeAccess.privilege != RuntimePrivilege.ROOT) {
                            Action("Coba akses root lagi", !state.busy) { engine.run { refreshRuntimeAccess(true) } }
                        }
                        state.runtimeAccess.detail?.let { Label(it, color = Muted, size = 13) }
                        Label(state.runtimeHealth?.let { if (it.sandboxReady) "Sandbox mount terverifikasi" else "Sandbox Codex tidak digunakan oleh mode full access pada perangkat ini." } ?: "Sandbox belum diperiksa", color = Muted, size = 13)
                        state.runtimeHealth?.toolsReason?.let { Label(it, color = Muted, size = 13) }
                        state.runtimeHealth?.sandboxReason?.let { Label(it, color = Muted, size = 13) }
                        Label(if (BuildConfig.RUNTIME_DISTRIBUTION == "minimal") "Resource diunduh saat setup awal dan disimpan untuk perbaikan offline." else "Resource tersedia di aplikasi; pemasangan dapat dilakukan offline.", color = Muted, size = 13)
                        if (state.busy) Action("Hentikan operasi") { engine.run { stop() } }
                        if (state.runtimeProgress.isNotBlank()) Label(state.runtimeProgress, color = Muted, size = 13)
                        ErrorNotice(state.error, engine::clearError)
                    }
                    "appearance" -> {
                        SectionTitle("Tema")
                        val scope = rememberCoroutineScope()
                        listOf("system" to "Ikuti sistem", "light" to "Terang", "dark" to "Gelap").forEach { (value, label) ->
                            QuietControl(if (value == appearance) "✓ $label" else label, selected = value == appearance, modifier = Modifier.fillMaxWidth()) {
                                scope.launch { runCatching { stores.saveAppearance(value) }.onFailure { AppDiagnostics.error(it, "storage") } }
                            }
                        }
                    }
                    "integrations" -> IntegrationScreen(engine, state)
                    "storage" -> StorageSettings(engine, state)
                }
            }
        }
    }
}

@Composable private fun StorageSettings(engine: Engine, state: AppState) {
    val context = LocalContext.current
    var sizes by remember { mutableStateOf<List<Pair<String, Long>>>(emptyList()) }
    var confirm by remember { mutableStateOf(false) }
    LaunchedEffect(state.busy) {
        if (!state.busy) sizes = withContext(Dispatchers.IO) {
            listOf("projects" to "Proyek", "sessions" to "Riwayat", "snapshots" to "Snapshot", "diagnostics" to "Logcat").map { (path, name) ->
                name to File(context.filesDir, path).walkTopDown().onEnter { !Files.isSymbolicLink(it.toPath()) }
                    .filter { it.isFile && !Files.isSymbolicLink(it.toPath()) }.sumOf { it.length() }
            }
        }
    }
    SectionTitle("Ruang di perangkat")
    sizes.forEach { (label, size) -> Label("$label · ${android.text.format.Formatter.formatFileSize(context, size)}") }
    Divider()
    Action("Bersihkan snapshot tak terpakai…", !state.busy) { confirm = true }
    Label("Snapshot dalam riwayat dan file proyek tetap disimpan.", color = Muted, size = 13)
    if (state.storageInfo.isNotBlank()) Label(state.storageInfo, color = Muted)
    ErrorNotice(state.error, engine::clearError)
    if (confirm) AppDialog("Bersihkan snapshot?", { confirm = false }) {
        Label("Hanya snapshot tanpa referensi dalam riwayat yang dihapus permanen.")
        Action("Bersihkan", !state.busy, destructive = true) { engine.run { cleanupSnapshots(true); confirm = false } }
        ErrorNotice(state.error, engine::clearError)
    }
}
