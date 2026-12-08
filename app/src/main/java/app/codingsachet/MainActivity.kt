package app.codingsachet

import android.app.Application
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.codingsachet.core.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

class SachetViewModel(app: Application) : AndroidViewModel(app) { val engine = Engine.get(app) }
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = android.graphics.Color.rgb(22, 22, 22)
        window.navigationBarColor = android.graphics.Color.rgb(22, 22, 22)
        setContent { val vm: SachetViewModel = viewModel(); SachetApp(vm.engine) }
    }
}

@Composable internal fun Label(text: String, modifier: Modifier = Modifier, color: Color = Ink, mono: Boolean = false, size: Int = 14) {
    BasicText(text, modifier, style = TextStyle(color = color, fontSize = size.sp, lineHeight = (size * 1.5).sp,
        fontFamily = if (mono) FontFamily.Monospace else FontFamily.SansSerif))
}
@Composable internal fun Action(text: String, enabled: Boolean = true, accent: Boolean = false, onClick: () -> Unit) {
    Box(Modifier.defaultMinSize(minHeight = 48.dp).alpha(if(enabled) 1f else .4f)
        .background(if(accent) Accent else Elevated, RoundedCornerShape(12.dp))
        .clickable(enabled = enabled, role = Role.Button, onClick = onClick).padding(horizontal = 14.dp, vertical = 12.dp), contentAlignment = Alignment.Center) {
        Label(text)
    }
}
@Composable internal fun Field(label: String, value: String, onValueChange: (String) -> Unit, secret: Boolean = false, enabled: Boolean = true, multiline: Boolean = false) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Label(label, color = Muted, size = 12)
        BasicTextField(value, onValueChange, enabled = enabled, singleLine = !multiline,
            textStyle = TextStyle(color = Ink, fontSize = 14.sp), cursorBrush = SolidColor(Accent),
            visualTransformation = if(secret) PasswordVisualTransformation() else VisualTransformation.None,
            modifier = Modifier.fillMaxWidth().background(Panel, RoundedCornerShape(12.dp)).border(1.dp, Border, RoundedCornerShape(12.dp)).padding(14.dp)
                .heightIn(min = 24.dp, max = if(multiline) 180.dp else 52.dp))
    }
}
@Composable internal fun Card(content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().background(Panel, RoundedCornerShape(14.dp)).border(1.dp, Border, RoundedCornerShape(14.dp)).padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp), content = content)
}

@Composable fun SachetApp(engine: Engine) {
    var dark by remember { mutableStateOf(true) }
    CompositionLocalProvider(LocalChatColors provides if (dark) DarkChatColors else LightChatColors) {
        SachetShell(engine, dark) { dark = !dark }
    }
}

@Composable private fun SachetShell(engine: Engine, dark: Boolean, toggleTheme: () -> Unit) {
    val state by engine.state.collectAsStateWithLifecycle()
    var overflow by remember { mutableStateOf(false) }
    var historyMenu by remember { mutableStateOf<ChatSession?>(null) }
    var settings by remember { mutableStateOf(false) }
    var drawer by remember { mutableStateOf(false) }
    var screen by remember { mutableStateOf("Chat") }
    var detail by remember { mutableStateOf(false) }
    var preview by remember { mutableStateOf<Pair<String, String>?>(null) }
    var projectName by remember { mutableStateOf("") }
    var files by remember { mutableStateOf<List<String>>(emptyList()) }
    var changes by remember { mutableStateOf("") }
    var restoreConfirm by remember { mutableStateOf(false) }
    var deleteConfirm by remember { mutableStateOf<ChatSession?>(null) }
    var renameTarget by remember { mutableStateOf<ChatSession?>(null) }
    var renamedTitle by remember { mutableStateOf("") }
    var cleanupConfirm by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val importZip = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) engine.run {
            val name = projectName
            importProject(name) { context.contentResolver.openInputStream(uri) ?: error("ZIP tidak dapat dibuka") }
            files = withContext(Dispatchers.IO) { workspace.files(name) }; screen = "Files"
        }
    }
    LaunchedEffect(screen, state.session?.id, state.busy) {
        engine.run {
        val session = state.session ?: return@run
        if (!state.busy && screen == "Files") files = withContext(Dispatchers.IO) { engine.workspace.files(session.project) }
        if (!state.busy && screen == "Changes") changes = withContext(Dispatchers.IO) {
            session.snapshot?.let { engine.workspace.changes(session.project, it).joinToString("\n") { d -> d.display() } } ?: "Belum ada snapshot task."
        }
        }
    }
    Box(Modifier.fillMaxSize().background(Page).safeDrawingPadding().imePadding()) {
        when {
            state.loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Label("Memuat Coding Sachet…") }
            !state.configured || settings -> Setup(engine, state, onDone = { settings = false })
            else -> Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconControl("menu", "Buka navigasi") { drawer = true }
                    Column(Modifier.weight(1f)) { Label(state.session?.let { engine.visibleText(chatTitle(it)) } ?: "Coding Sachet", size = 16); Label(state.session?.project ?: "Pilih proyek", color = Muted, size = 11) }
                    StatusDot(state) { detail = true }
                    IconControl("plus", "Chat baru", !state.busy && state.session != null) { engine.run { newChat(state.session!!.project); screen = "Chat" } }
                    IconControl("more", "Menu percakapan") { overflow = true }
                }
                if (screen != "Chat") QuietControl("Kembali ke chat") { screen = "Chat" }
                if (!state.runtimeReady) Card {
                    Label("Runtime Linux + Codex belum dipasang")
                    Label("${BuildConfig.RUNTIME_ABI} · tanpa root · sediakan ≥1 GB. PRoot bukan batas keamanan. Sandbox Codex tetap aktif; ketidakcocokan tidak dilewati otomatis.", color = Muted, size = 12)
                    Action("Pasang runtime", !state.busy) { engine.run { install() } }
                }
                if (state.info.isNotBlank()) Label(state.info, color = Muted, size = 12)
                if (state.error != null) Card { Label(state.error!!, color = Color(0xFFFF8D8D)); Action("Tutup") { engine.clearError() } }
                if (state.session == null) Card {
                    Field("Nama proyek", projectName, { projectName = it })
                    Action("Buat proyek", !state.busy, true) { engine.run { newProject(projectName) } }
                }
                when (screen) {
                    "Chat" -> Chat(engine, state, Modifier.weight(1f))
                    "Files" -> LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        item { Label("/workspace · ketuk file untuk melihat isi", mono = true, color = Muted, size = 12) }
                        items(files) { path -> Action(path, !state.busy) { engine.run { preview = path to withContext(Dispatchers.IO) { workspace.read(state.session!!.project, path) } } } }
                    }
                    "Changes" -> Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Action("Restore snapshot…", !state.busy && (state.session?.afterHashes != null || state.session?.baselineStored == true)) { restoreConfirm = true }
                        SelectionContainer(Modifier.weight(1f).verticalScroll(rememberScrollState())) { Label(changes.ifBlank { "Tidak ada perubahan." }, mono = true, size = 12) }
                    }
                }
            }
        }
        if (drawer) {
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = .6f)).clickable { drawer = false })
            Column(Modifier.fillMaxHeight().widthIn(max = 320.dp).background(Panel).padding(18.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Label("Coding Sachet", size = 20)
                QuietControl("Chat baru", !state.busy && state.session != null) { engine.run { newChat(state.session!!.project); screen = "Chat"; drawer = false } }
                ChatHistoryBrowser(engine, state, open = { session -> engine.run { select(session); screen = "Chat"; drawer = false } }, menu = { historyMenu = it })
                Label("Proyek", color = Muted)
                Field("Proyek baru / nama tujuan impor ZIP", projectName, { projectName = it }, enabled = !state.busy)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Action("Buat", !state.busy) { engine.run { newProject(projectName); drawer = false } }
                    Action("Impor ZIP", !state.busy && projectName.isNotBlank()) { importZip.launch(arrayOf("application/zip", "application/octet-stream")); drawer = false }
                }
                Action("Setup coding tools", state.runtimeReady && !state.busy && state.session != null) { engine.run { setupTools(); drawer = false } }
                Label("Setup tools mengunduh paket Ubuntu (git, curl, Python, ripgrep, patch).", color = Muted, size = 11)
                state.projects.forEach { project -> Action(project, !state.busy) { engine.run { newChat(project); screen = "Chat"; drawer = false } } }
                QuietControl("Pengaturan", !state.busy) { settings = true; drawer = false }
                Action("Bersihkan snapshot tak terpakai…", !state.busy) { cleanupConfirm = true }
                Action("Tutup") { drawer = false }
            }
        }
    }
    if (overflow) Dialog(onDismissRequest = { overflow = false }) { Column(Modifier.heightIn(max = 560.dp).background(Panel, RoundedCornerShape(14.dp)).padding(14.dp).verticalScroll(rememberScrollState())) {
        listOf("Chat", "Files", "Changes").forEach { target -> QuietControl(target, !state.busy || target == "Chat") { screen = target; overflow = false } }
        state.session?.let { session ->
            ChatLifecycleActions(engine, state, session,
                rename = { renameTarget = session; renamedTitle = engine.visibleText(chatTitle(session)); overflow = false },
                delete = { deleteConfirm = session; overflow = false }, close = { overflow = false })
            QuietControl("Compact context", !state.busy && session.threadId != null && session.pendingRevert == null && !session.archived) { engine.run { compactNative(); overflow = false } }
        }
        QuietControl("Koneksi dan aktivitas") { detail = true; overflow = false }
        QuietControl(if (dark) "Tema terang" else "Tema gelap") { toggleTheme(); overflow = false }
    } }
    historyMenu?.let { selected ->
        val session = state.history.find { it.id == selected.id } ?: selected
        Dialog(onDismissRequest = { historyMenu = null }) { Column(Modifier.heightIn(max = 560.dp).background(Panel, RoundedCornerShape(14.dp)).padding(14.dp).verticalScroll(rememberScrollState())) {
        Label(engine.visibleText(chatTitle(session)), size = 18)
        Label(session.project, color = Muted, size = 12)
        ChatLifecycleActions(engine, state, session,
            rename = { renameTarget = session; renamedTitle = engine.visibleText(chatTitle(session)); historyMenu = null },
            delete = { deleteConfirm = session; historyMenu = null }, close = { historyMenu = null })
        QuietControl("Batal") { historyMenu = null }
    } } }
    renameTarget?.let { session -> Dialog(onDismissRequest = { renameTarget = null }) { Card {
        Label("Ubah judul", size = 18)
        Field("Judul chat", renamedTitle, { renamedTitle = it.take(200) }, enabled = !state.busy)
        QuietControl("Simpan", !state.busy && renamedTitle.isNotBlank()) { engine.run { renameSession(session.id, renamedTitle); renameTarget = null } }
        QuietControl("Batal", !state.busy) { renameTarget = null }
    } } }
    if (detail) Dialog(onDismissRequest = { detail = false }) { Card {
        Label("Koneksi", size = 18)
        Label("Engine: Codex CLI 0.174.0\nBridge: ${state.bridge}\nProvider: ${state.providerLink}\nEndpoint: ${state.provider.baseUrl}\nStream: ${if(state.providerLink == LinkState.STREAMING) "aktif" else "idle"}\nEvent terakhir: ${state.lastEvent?.let { DateFormat.getTimeInstance().format(Date(it)) } ?: "belum ada"}", mono = true, size = 12)
        Label("Hijau hanya sesudah delta Responses diterima. Error tool/test tidak otomatis berarti jaringan putus.", color = Muted, size = 12)
        Action("Reconnect", !state.busy) { engine.run { disconnect(); connect() } }
        if (state.busy) Action("Stop") { engine.run { stop() } }
        else Action("Disconnect") { engine.run { disconnect() } }
        state.activity.takeLast(8).forEach { Label("${it.kind}: ${it.detail}", mono = true, size = 11) }
        Action("Tutup") { detail = false }
    } }
    preview?.let { (path, content) -> Dialog(onDismissRequest = { preview = null }) { Card {
        Label(path, mono = true)
        SelectionContainer(Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState()).horizontalScroll(rememberScrollState())) { Label(content, mono = true, size = 12) }
        Action("Tutup") { preview = null }
    } } }
    if (restoreConfirm) Dialog(onDismissRequest = { restoreConfirm = false }) { Card {
        Label("Pulihkan file sebelum task terakhir?")
        Label("File baru dari task akan dihapus. Jika proyek berubah setelah task, restore ditolak. Riwayat chat tetap tersimpan.", color = Muted)
        Action("Restore", accent = true) { restoreConfirm = false; engine.run { restore() } }
        Action("Batal") { restoreConfirm = false }
    } }
    deleteConfirm?.let { session -> Dialog(onDismissRequest = { deleteConfirm = null }) { Card {
        Label("Hapus “${engine.visibleText(chatTitle(session))}”?")
        Label("Riwayat chat ini dihapus permanen. File proyek tetap disimpan. Snapshot dapat dibersihkan secara terpisah.", color = Muted)
        Action("Hapus chat", !state.busy, accent = true) { deleteConfirm = null; engine.run { deleteSession(session.id, confirmed = true) } }
        Action("Batal") { deleteConfirm = null }
    } } }
    if (cleanupConfirm) Dialog(onDismissRequest = { cleanupConfirm = false }) { Card {
        Label("Hapus snapshot tak terpakai?")
        Label("Hanya snapshot tanpa referensi dalam riwayat yang dihapus permanen. Snapshot chat yang tersimpan dan file proyek dipertahankan.", color = Muted)
        Action("Bersihkan", !state.busy, accent = true) { cleanupConfirm = false; engine.run { cleanupSnapshots(confirmed = true) } }
        Action("Batal") { cleanupConfirm = false }
    } }
}

@Composable private fun StatusDot(state: AppState, onClick: () -> Unit) {
    val streaming = state.providerLink == LinkState.STREAMING
    val transition = rememberInfiniteTransition(label = "stream")
    val pulse by transition.animateFloat(.3f, 1f, infiniteRepeatable(tween(700), RepeatMode.Reverse), label = "pulse")
    val color = when {
        state.bridge == LinkState.DISCONNECTED || state.providerLink == LinkState.DISCONNECTED -> Color(0xFFFF6464)
        state.bridge == LinkState.CONNECTED && state.providerLink in setOf(LinkState.CONNECTED, LinkState.STREAMING) -> Color(0xFF59D98E)
        else -> Muted
    }
    Row(Modifier.clickable(role = Role.Button, onClick = onClick).padding(12.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(9.dp).alpha(if(streaming) pulse else 1f).background(color, CircleShape))
        Label(if(streaming) "Streaming" else if(color == Muted) "Checking" else if(color == Color(0xFF59D98E)) "Ready" else "Offline", size = 11)
    }
}

@Composable private fun Setup(engine: Engine, state: AppState, onDone: () -> Unit) {
    var url by remember { mutableStateOf(state.provider.baseUrl) }
    var key by remember { mutableStateOf("") }
    var model by remember { mutableStateOf(state.provider.model) }
    var reveal by remember { mutableStateOf(false) }
    var modelOptions by remember { mutableStateOf<List<String>>(emptyList()) }
    var working by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf("") }
    LaunchedEffect(Unit) { key = engine.savedKey() }
    Column(Modifier.fillMaxSize().padding(24.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(18.dp)) {
        Label("Coding Sachet", size = 28)
        Label("Provider pilihanmu. Engine: Codex CLI.", color = Muted)
        Field("Base URL", url, { url = it }, enabled = !working && !state.busy)
        Field("API key", key, { key = it }, secret = !reveal, enabled = !working && !state.busy)
        Action(if(reveal) "Sembunyikan key" else "Tampilkan key") { reveal = !reveal }
        Label("Default Xingchi dipertahankan persis. Jika API membutuhkan /v1, ubah URL secara eksplisit. Key dienkripsi Android Keystore dan tidak masuk backup.", color = Muted, size = 12)
        Field("Model · pilih dari katalog atau isi manual", model, { model = it }, enabled = !working && !state.busy)
        modelOptions.take(12).forEach { name -> Action(name) { model = name } }
        Action("Ambil model", !working && !state.busy) { engine.run {
            working = true
            try { modelOptions = models(Provider(url, model), key); note = "Katalog diterima. Ini belum membuktikan dukungan Responses." }
            finally { working = false }
        } }
        Action("Test connection", !working && !state.busy, true) { engine.run {
            working = true
            try {
                val provider = Provider(url, model).validated(); provider.config()
                saveProvider(provider, key)
                if (!state.runtimeReady) install()
                if (state.session == null) newProject("connection-check")
                send("Reply with exactly OK. Do not use tools or change files.", verification = true)
                note = "Menunggu delta Responses melalui Codex."
            } finally { working = false }
        } }
        Action("Save & continue", !working && !state.busy) { engine.run { saveProvider(Provider(url, model), key); onDone() } }
        if (state.configured) Action("Kembali", !state.busy) { onDone() }
        if (note.isNotBlank()) Label(note, color = Muted)
        if (state.info.isNotBlank()) Label(state.info, color = Muted)
        if (state.error != null) Label(state.error!!, color = Color(0xFFFF8D8D))
        if (state.busy) Action("Stop") { engine.run { stop() } }
        Label("Status provider: ${state.providerLink}. Verifikasi live membutuhkan API key milikmu dan model yang mendukung Responses.", color = Muted, size = 12)
    }
}
