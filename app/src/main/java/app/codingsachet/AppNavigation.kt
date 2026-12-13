package app.codingsachet

import android.app.Activity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.Dialog
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.codingsachet.core.*
import app.codingsachet.data.Stores
import app.codingsachet.browser.PreviewScreen
import app.codingsachet.diagnostics.AppDiagnostics
import kotlinx.coroutines.*

@Composable fun SachetApp(engine: Engine) {
    val context = LocalContext.current
    val stores = remember { Stores(context.applicationContext) }
    val appearance by stores.appearanceFlow.collectAsStateWithLifecycle("system")
    val dark = when (appearance) { "dark" -> true; "light" -> false; else -> isSystemInDarkTheme() }
    val colors = if (dark) DarkChatColors else LightChatColors
    SideEffect {
        (context as? Activity)?.window?.let { window ->
            window.statusBarColor = colors.page.toArgb(); window.navigationBarColor = colors.page.toArgb()
            WindowCompat.getInsetsController(window, window.decorView).apply {
                isAppearanceLightStatusBars = !dark; isAppearanceLightNavigationBars = !dark
            }
        }
    }
    CompositionLocalProvider(LocalChatColors provides colors) { SachetShell(engine, stores, appearance) }
}

@Composable private fun SachetShell(engine: Engine, stores: Stores, appearance: String) {
    val state by engine.state.collectAsStateWithLifecycle()
    val runtimeActive = state.busy && state.runtimeSetup?.stage in setOf(RuntimeSetupStage.Acquiring,
        RuntimeSetupStage.Verifying, RuntimeSetupStage.Extracting, RuntimeSetupStage.CheckingTools)
    val showRuntimeSetup = !state.runtimeReady || runtimeActive || state.runtimeSetup?.stage in setOf(RuntimeSetupStage.Failed, RuntimeSetupStage.Cancelled)
    var destination by rememberSaveable { mutableStateOf("chat") }
    var settings by rememberSaveable { mutableStateOf<String?>(null) }
    var drawer by rememberSaveable { mutableStateOf(false) }
    var archived by rememberSaveable { mutableStateOf(false) }
    var projects by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf<ChatSession?>(null) }
    var rename by remember { mutableStateOf<ChatSession?>(null) }
    var title by remember { mutableStateOf("") }
    var delete by remember { mutableStateOf<ChatSession?>(null) }
    var restore by remember { mutableStateOf(false) }
    var projectName by rememberSaveable { mutableStateOf("") }
    var files by remember { mutableStateOf<List<String>>(emptyList()) }
    var changes by remember { mutableStateOf("") }
    var preview by remember { mutableStateOf<Pair<String, String>?>(null) }
    val context = LocalContext.current
    val keyboard = LocalSoftwareKeyboardController.current
    val scope = rememberCoroutineScope()
    val nav = NavigationState(destination, settings, drawer)
    BackHandler(navigateBack(nav) != null) {
        navigateBack(nav)?.let { destination = it.destination; settings = it.settings; drawer = it.drawer }
    }
    LaunchedEffect(destination, settings, drawer, projects) {
        if (drawer || projects) keyboard?.hide()
        AppDiagnostics.event("navigation", screen = when { drawer -> "drawer"; projects -> "projects"; settings != null -> settings; else -> destination })
    }
    fun openSettings(page: String) { engine.run { flushDraft(); settings = page; drawer = false } }
    fun newChat() { engine.run { newChat(state.selectedProject ?: state.session?.project ?: error("Pilih proyek dahulu")); destination = "chat"; drawer = false } }
    val importZip = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) engine.run {
            importProject(projectName) { context.contentResolver.openInputStream(uri) ?: error("ZIP tidak dapat dibuka") }
            projects = false; drawer = false; destination = "chat"
        }
    }
    LaunchedEffect(destination, state.session?.id, state.busy) {
        if (destination == "files") files = emptyList()
        if (destination == "changes") changes = ""
        val session = state.session ?: return@LaunchedEffect
        if (!state.busy) engine.run {
            prepareWorkspaceAccess(session.project)
            if (destination == "files") files = withContext(Dispatchers.IO) { workspace.files(session.project) }
            if (destination == "changes") changes = withContext(Dispatchers.IO) {
                session.snapshot?.let { workspace.changes(session.project, it).joinToString("\n") { diff -> diff.display() } } ?: "Belum ada snapshot task."
            }
        }
    }
    Box(Modifier.fillMaxSize().background(Page).safeDrawingPadding().imePadding()) {
        SinglePageFade(settings ?: destination, Modifier.fillMaxSize()) {
        when {
            state.loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Label("Memuat Coding Sachet…") }
            !state.configured -> Column(Modifier.fillMaxSize()) {
                SectionTitle("Coding Sachet")
                if (state.error != null) {
                    ErrorNotice(state.error, engine::clearError)
                    Action("Coba lagi akses root", !state.busy) { engine.run { refreshRuntimeAccess(retryRoot = true) } }
                }
                if (showRuntimeSetup) Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Label(state.runtimeProgress.ifBlank { if (state.busy) "Memasang runtime…" else "Runtime belum siap" }, color = Muted, size = 13)
                    ErrorNotice(state.error, engine::clearError)
                    Action("Coba lagi pemasangan runtime", !state.busy, accent = true) { engine.run { if (state.runtimeReady) setupTools() else install() } }
                    if (runtimeActive) Action("Batalkan pemasangan") { engine.run { stop() } }
                }
                ProviderScreen(engine, state, Modifier.weight(1f)) { settings = null }
            }
            settings != null -> SettingsScreen(engine, state, settings!!, stores, appearance,
                onPage = { settings = it }, onBack = { settings = if (settings == "settings") null else "settings" })
            else -> Column(Modifier.fillMaxSize()) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconControl("menu", "Buka navigasi") { drawer = true }
                    Column(Modifier.weight(1f)) {
                        Label(state.session?.let { engine.visibleText(chatTitle(it)) } ?: "Coding Sachet", size = 16, maxLines = 1)
                        Label(state.selectedProject ?: state.session?.project ?: "Pilih proyek", color = Muted, size = 12, maxLines = 1)
                    }
                    StatusBadge(state) { openSettings("diagnostics") }
                    IconControl("more", "Menu percakapan", state.session != null) { menu = state.session }
                }
                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                    listOf("chat" to "Chat", "files" to "Berkas", "changes" to "Perubahan").forEach { (key, label) ->
                        QuietControl(label, selected = destination == key, modifier = Modifier.weight(1f)) { destination = key }
                    }
                }
                Divider()
                if (showRuntimeSetup) Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Label(state.runtimeProgress.ifBlank { if (state.busy) "Memasang runtime…" else "Pasang runtime untuk mulai coding" }, Modifier.weight(1f), color = Muted, size = 12)
                        QuietControl("Runtime") { openSettings("runtime") }
                    }
                    ErrorNotice(state.error, engine::clearError)
                    if (runtimeActive) Action("Batalkan pemasangan") { engine.run { stop() } }
                    else Action("Coba lagi", !state.busy) { engine.run { if (state.runtimeReady) setupTools() else install() } }
                }
                if (state.session == null) Column(Modifier.weight(1f).fillMaxWidth().padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    SectionTitle(if (state.selectedProject == null) "Pilih proyek untuk mulai" else "Belum ada chat di proyek ini")
                    Action(if (state.selectedProject == null) "Pilih atau buat proyek" else "Chat baru", accent = true) {
                        if (state.selectedProject == null) projects = true else newChat()
                    }
                    ErrorNotice(state.error, engine::clearError)
                } else {
                    when (destination) {
                        "chat" -> Chat(engine, state, Modifier.weight(1f))
                        "files" -> LazyColumn(Modifier.weight(1f).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            item { ErrorNotice(state.error, engine::clearError) }
                            item { Label("Berkas proyek", Modifier.padding(top = 16.dp), color = Muted) }
                            if (files.isEmpty()) item { Label(if (state.busy) "Daftar diperbarui setelah task selesai." else "Belum ada berkas.", color = Muted) }
                             items(files) { path -> QuietControl(path, !state.busy, maxLines = 3) { engine.run {
                                 prepareWorkspaceAccess(state.session!!.project)
                                 preview = path to withContext(Dispatchers.IO) { workspace.read(state.session!!.project, path) }
                            } } }
                        }
                        "changes" -> Column(Modifier.weight(1f).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            ErrorNotice(state.error, engine::clearError)
                            Label("Snapshot baru mengecualikan folder node_modules. Jika perlu, pasang ulang dependensi setelah pemulihan.", color = Muted, size = 12)
                            Action("Pulihkan snapshot…", !state.busy && (state.session?.afterHashes != null || state.session?.baselineStored == true)) { restore = true }
                            SelectionContainer(Modifier.weight(1f).verticalScroll(rememberScrollState())) { Label(changes.ifBlank { "Tidak ada perubahan." }, mono = true, size = 12) }
                        }
                    }
                }
            }
        }
        }
        MotionDrawer(drawer, { drawer = false }) {
            Column(Modifier.fillMaxHeight().widthIn(max = 340.dp).fillMaxWidth(.9f).background(Panel).padding(horizontal = 16.dp, vertical = 12.dp).semantics { paneTitle = "Navigasi" }) {
                SectionTitle("Coding Sachet")
                QuietControl("${state.selectedProject ?: "Pilih proyek"}  ▾", !state.busy, modifier = Modifier.fillMaxWidth()) { projects = true }
                Action("＋ Chat baru", !state.busy && state.selectedProject != null, accent = true) { newChat() }
                Spacer(Modifier.height(12.dp)); Divider()
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(vertical = 8.dp)) {
                    ChatHistoryBrowser(engine, state, archived, open = { session -> engine.run { select(session); destination = "chat"; drawer = false } }, menu = { menu = it })
                }
                Divider()
                QuietControl("Arsip", selected = archived, modifier = Modifier.fillMaxWidth()) { archived = !archived }
                QuietControl("Pengaturan", modifier = Modifier.fillMaxWidth()) { openSettings("settings") }
            }
        }
        PreviewScreen(engine.previewController)
    }
    if (projects) AppDialog("Proyek", { projects = false }) {
        navigationProjects(state.projects).forEach { project -> QuietControl(project, !state.busy, selected = project == state.selectedProject, modifier = Modifier.fillMaxWidth()) {
            engine.run { selectProject(project); projects = false; drawer = false; destination = "chat" }
        } }
        Divider(); Field("Nama proyek baru / tujuan impor", projectName, { projectName = it }, enabled = !state.busy)
        Action("Buat proyek", !state.busy && projectName.isNotBlank()) { engine.run { newProject(projectName); projects = false; drawer = false; destination = "chat" } }
        Action("Impor ZIP", !state.busy && projectName.isNotBlank()) { importZip.launch(arrayOf("application/zip", "application/octet-stream")) }
        ErrorNotice(state.error, engine::clearError)
    }
    menu?.let { selected ->
        val session = state.history.find { it.id == selected.id } ?: selected
        AppDialog(engine.visibleText(chatTitle(session)), { menu = null }) {
            Label(session.project, color = Muted, size = 12)
            ChatLifecycleActions(engine, state, session,
                rename = { rename = session; title = engine.visibleText(chatTitle(session)); menu = null },
                delete = { delete = session; menu = null }, close = { menu = null })
            ErrorNotice(state.error, engine::clearError)
        }
    }
    rename?.let { session -> AppDialog("Ubah judul", { rename = null }) {
        Field("Judul chat", title, { title = it.take(200) }, enabled = !state.busy)
        Action("Simpan", !state.busy && title.isNotBlank(), accent = true) { engine.run { renameSession(session.id, title); rename = null } }
        ErrorNotice(state.error, engine::clearError)
    } }
    delete?.let { session -> AppDialog("Hapus chat?", { delete = null }) {
        Label(engine.visibleText(chatTitle(session)))
        Label("Riwayat dihapus permanen. File proyek tetap disimpan.", color = Muted)
        Action("Hapus chat", !state.busy, destructive = true) { engine.run { deleteSession(session.id, true); delete = null } }
        ErrorNotice(state.error, engine::clearError)
    } }
    if (restore) AppDialog("Pulihkan file sebelum task terakhir?", { restore = false }) {
        Label("File baru dari task akan dihapus. Restore ditolak jika proyek berubah setelah task. Riwayat chat tetap tersimpan.")
        Action("Pulihkan file", !state.busy, destructive = true) { engine.run { restore(); restore = false } }
        ErrorNotice(state.error, engine::clearError)
    }
    preview?.let { (path, content) -> AppDialog(path, { preview = null }) {
        SelectionContainer(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()).horizontalScroll(rememberScrollState())) { Label(content, mono = true, size = 12) }
    } }
    ApprovalOverlay(state.approvals, state.userInput, engine::approve, engine::answerNative, engine::visibleText, engine::stop)
}

@Composable internal fun AppDialog(title: String, dismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    Dialog(onDismissRequest = dismiss) {
        Column(Modifier.widthIn(max = 520.dp).fillMaxWidth().heightIn(max = 620.dp).background(Panel, RoundedCornerShape(20.dp)).padding(16.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) { Label(title, Modifier.weight(1f), size = 18, maxLines = 2); IconControl("close", "Tutup dialog", onClick = dismiss) }
            content()
        }
    }
}

@Composable private fun StatusBadge(state: AppState, onClick: () -> Unit) {
    ConnectionIndicator(connectionIndicator(state), onClick)
}
