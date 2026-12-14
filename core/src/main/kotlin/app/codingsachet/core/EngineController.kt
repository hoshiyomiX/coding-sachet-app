package app.codingsachet.core
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*
import java.io.File
import java.net.URI
import java.util.UUID

enum class StartupIssue { RuntimeAccess, Settings, ProviderCredentials }

class ProviderKeyUnreadable(val provider: Provider) : java.io.IOException("API key tersimpan tidak dapat dibaca")

data class AppState(
    val loading: Boolean = true, val configured: Boolean = false,
    val provider: Provider = Provider(), val projects: List<String> = emptyList(),
    val session: ChatSession? = null, val history: List<ChatSession> = emptyList(),
    val bridge: LinkState = LinkState.UNKNOWN, val providerLink: LinkState = LinkState.UNKNOWN,
    val serverConnectionFailure: ServerConnectionFailure? = null,
    val busy: Boolean = false, val metadataLoading: Boolean = false, val runtimeReady: Boolean = false,
    val runtimeHealth: RuntimeHealth? = null,
    val runtimeAccess: RuntimeAccess = RuntimeAccess(),
    val activity: List<Activity> = emptyList(), val approvals: List<Approval> = emptyList(),
    val error: String? = null, val info: String = "", val lastEvent: Long? = null,
    val nativeModels: List<NativeModel> = emptyList(), val nativeModes: Set<String> = emptySet(),
    val nativeInfo: String = "Hubungkan bridge untuk memuat kemampuan native.",
    val tools: List<NativeTool> = emptyList(), val userInput: NativeInput? = null,
    val toolCounts: Map<String, Int> = emptyMap(),
    val nativeThreadMethods: Set<String> = emptySet(),
    val searchResults: List<ChatSession> = emptyList(), val searchCursor: String? = null,
    val searchTerm: String = "", val searchArchived: Boolean = false,
    val selectedProject: String? = null,
    val runtimeProgress: String = "", val storageInfo: String = "",
    val runtimeSetup: RuntimeSetupProgress? = null,
    val runtimeSetupActive: Boolean = false,
    val startupIssue: StartupIssue? = null,
    val turnProgress: TurnProgress = TurnProgress(),
    val activeAssistantMessageId: String? = null,
    val integrations: IntegrationConfig = IntegrationConfig(),
    val catalogs: Map<String, IntegrationCatalog> = emptyMap(),
    val integrationMessage: String = "",
)

interface EngineHost {
    val ready: Boolean
    val availableBytes: Long
    suspend fun provider(): Pair<Provider, String>
    suspend fun integrations() = IntegrationConfig()
    suspend fun saveIntegrations(config: IntegrationConfig, searchKey: String?): Unit = error("Tidak didukung")
    suspend fun saveProvider(provider: Provider, key: String)
    suspend fun models(provider: Provider, key: String): List<String>
    suspend fun checkProvider(provider: Provider, key: String, model: String?): ProviderCheck =
        ProviderCheck(models(provider, key), null, "Katalog diterima. Responses belum diuji.")
    suspend fun save(session: ChatSession)
    suspend fun commit(session: ChatSession, truncateAt: Int? = null, tools: List<NativeTool> = emptyList(),
        preserveToolsFor: NativeToolTurn? = null): ChatSession { save(session); return session }
    suspend fun history(): List<ChatSession>
    suspend fun loadSession(id: String, before: Int? = null): ChatSession? = history().find { it.id == id }?.let {
        if (before == null) it else it.copy(messages = it.messages.take(before), totalMessages = it.messages.size)
    }
    suspend fun messageAt(id: String, index: Int): Message? = loadSession(id)?.let { it.messages.getOrNull(index - it.messageOffset) }
    suspend fun toolCounts(id: String): Map<String, Int> = emptyMap()
    suspend fun toolSummary(id: String, thread: String, turn: String): ToolSummary = ToolSummary()
    suspend fun toolPage(id: String, thread: String, turn: String, before: Int? = null): ToolPage = ToolPage()
    suspend fun tool(id: String, thread: String, turn: String, item: String): NativeTool? = null
    suspend fun deleteSession(id: String)
    suspend fun snapshotReferences(): Set<String>
    suspend fun install(progress: (RuntimeSetupProgress) -> Unit, repair: Boolean = false)
    suspend fun inspectRuntime(): RuntimeHealth? = null
    suspend fun recoverRuntimeAccess() {}
    suspend fun prepareRuntimeAccess(retryRoot: Boolean = false): RuntimeAccess = RuntimeAccess()
    fun currentRuntimeAccess(): RuntimeAccess = RuntimeAccess()
    suspend fun prepareWorkspaceAccess(project: String) {}
    fun maintenanceDirectory(): File? = null
    fun launch(project: File, provider: Provider, key: String, command: List<String> = listOf("/usr/local/bin/codex", "app-server")): Process
    suspend fun launchConfigured(project: File, provider: Provider, key: String, integration: IntegrationConfig,
        sessionId: String, command: List<String> = listOf("/usr/local/bin/codex", "app-server")): Process =
        launch(project, provider, key, command)
    fun openAuthorizationUrl(url: String) { error("Autentikasi eksternal tidak didukung") }
    fun closeBrowser() {}
    fun terminateProcess(process: Process) { process.destroyForcibly() }
    fun foreground(active: Boolean)
    fun stopService()
    fun diagnostic(event: String, method: String? = null, code: Int? = null, durationMs: Long? = null) {}
    fun diagnosticError(error: Throwable) {}
    fun diagnosticStderr(line: String) {}
    fun turnDiagnostic(metadata: JsonObject) {}
}

open class EngineController(private val host: EngineHost, val workspace: Workspace,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)) {
    private val mutable = MutableStateFlow(AppState())
    private val turnDiagnostics = TurnDiagnostics(host::turnDiagnostic)
    private val toolDiagnostics = ToolDiagnostics(host::turnDiagnostic)
    val state = mutable.asStateFlow()
    private var apiKey = ""
    private var browserRevoked = false
    private var rpc: RpcClient? = null
    private var connectedProject: String? = null
    private var processJob: Job? = null
    private var turnId: String? = null
    private val saveLock = Mutex()
    private var streamChars = 0
    private var watchdog: Job? = null
    private var installing = false
    private val connectionLock = Mutex()
    private val shutdownLock = Mutex()
    private var operation: Job? = null
    private var metadataOperation: Job? = null
    private var generation = 0L
    private var shuttingDown = false
    private var checkpoint: Job? = null
    private var persistenceFailed = false
    private var turnStartPending = false
    private var taskThreadId: String? = null
    private var acceptedTurnId: String? = null
    private val eventLock = Mutex()
    private val pendingTurnEvents = ArrayDeque<JsonObject>()
    private val automaticApprovalIds = mutableSetOf<JsonElement>()
    private var pendingEventChars = 0
    private var turnCompleted = false
    private var completedTurnId: String? = null
    private var taskMessageIndex: Int? = null
    private var resendPrefix: ChatSession? = null
    private val searchCursors = mutableSetOf<String>()
    private var taskSessionId: String? = null
    private var taskExecutionPrivilege: RuntimePrivilege? = null
    private var taskSnapshotId: String? = null
    private var closingOperation: Job? = null
    private var draftJob: Job? = null
    private var draftDirty = false
    private var draftGeneration = 0L
    private val draftFlushLock = Mutex()
    private var compactSessionId: String? = null
    private var compactAcknowledged = false
    private var compactTerminal: String? = null
    private val dirtyTools = linkedMapOf<String, NativeTool>()
    private var startupRecoveryPending = true
    private suspend fun loadRecoveredSettings() {
        var credentialIssue: StartupIssue? = null
        val (provider, key) = try { host.provider() } catch (e: ProviderKeyUnreadable) {
            credentialIssue = StartupIssue.ProviderCredentials
            e.provider to ""
        }
        apiKey = key
        val integrations = host.integrations()
        val history = host.history().map { session ->
            if (session.messages.any { it.partial } || session.interrupted) session.copy(interrupted = true) else session
        }
        val current = history.firstOrNull { it.project != "connection-check" }?.let { host.loadSession(it.id) }
        val counts = current?.let { host.toolCounts(it.id) }.orEmpty()
        val projects = workspace.projects()
        val preparing = RuntimeSetupProgress(RuntimeSetupStage.Preparing)
        mutable.update { it.copy(loading = false, configured = key.isNotEmpty(), provider = provider,
            projects = projects, history = history, session = current, integrations = integrations,
            selectedProject = current?.project, toolCounts = counts, runtimeReady = host.ready, error = null,
            startupIssue = credentialIssue, runtimeSetupActive = true, runtimeSetup = preparing, runtimeProgress = preparing.display()) }
        startupRecoveryPending = false
    }
    private suspend fun recoverStartup(prepare: suspend () -> Unit): Boolean {
        var issue = StartupIssue.RuntimeAccess
        return try {
            prepare()
            host.recoverRuntimeAccess()
            issue = StartupIssue.Settings
            loadRecoveredSettings()
            true
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            host.diagnosticError(e)
            val label = when (issue) {
                StartupIssue.RuntimeAccess -> "Akses runtime gagal"
                else -> "Pemuatan pengaturan/riwayat gagal"
            }
            mutable.update { it.copy(loading = false, startupIssue = issue, error = "$label. ${safeError(e)}") }
            false
        }
    }
    init {
        scope.launch {
            if (recoverStartup {}) ensureRuntimeAfterStartup()
        }
    }
    fun networkLost() { mutable.update { it.copy(providerLink = LinkState.DISCONNECTED, serverConnectionFailure = ServerConnectionFailure.Network, info = "Jaringan offline. Tidak ada retry task otomatis.") } }
    fun clearError() { mutable.update { it.copy(error = null) } }
    fun visibleText(text: String): String = if (apiKey.isEmpty()) text else text.replace(apiKey, "[redacted]")
    private fun safeError(e: Throwable): String = (e.message ?: "Operasi gagal").replace(apiKey.takeIf { it.isNotEmpty() } ?: "\u0000", "[redacted]").take(800)
    fun run(action: suspend EngineController.() -> Unit) { scope.launch {
        try { action() } catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            host.diagnosticError(e)
            if (state.value.runtimeSetup?.let { it.stage == RuntimeSetupStage.Failed && it.reason == safeError(e) } != true)
                mutable.update { it.copy(error = safeError(e)) }
        }
    } }
    private suspend fun idleMutation(disconnectFirst: Boolean = true, runtimeSetup: Boolean = false, action: suspend () -> Unit) = coroutineScope {
        fun available() = state.value.let { !it.busy && !it.metadataLoading && (runtimeSetup || !it.runtimeSetupActive) } && !shuttingDown
        check(available()) { "Satu operasi aktif saja" }
        flushDraft()
        if (disconnectFirst) disconnect()
        check(available()) { "Satu operasi aktif saja" }
        val owner = currentCoroutineContext()[Job]; operation = owner
        mutable.update { it.copy(busy = true) }
        try { action() } finally {
            if (operation === owner) { operation = null; mutable.update { it.copy(busy = false) } }
        }
    }
    suspend fun saveProvider(provider: Provider, key: String) = idleMutation {
        val previous = state.value.provider.validated()
        val valid = provider.withLegacyModel(previous.model)
        val replacingKey = state.value.startupIssue == StartupIssue.ProviderCredentials
        check(state.value.session?.requiresHistoryRecovery != true || (replacingKey && valid == previous)) {
            "Pulihkan riwayat native sebelum mengganti konfigurasi. Gunakan URL provider sebelumnya untuk mengganti API key."
        }
        host.saveProvider(valid, key); apiKey = key
        host.diagnostic("provider_save")
        // A thread's endpoint/model is immutable here; changing configuration starts a new thread.
        val current = state.value.session?.let { if (valid != previous) it.copy(threadId = null, contextUsage = null) else it }
        mutable.update { it.copy(provider = valid, configured = true, providerLink = LinkState.UNKNOWN, serverConnectionFailure = null,
            startupIssue = if (replacingKey) null else it.startupIssue, session = current, info = "Tersimpan. Provider belum diverifikasi melalui Responses.") }
        persist()
    }
    suspend fun models(provider: Provider, key: String): List<String> = host.models(provider, key)
    suspend fun checkProvider(provider: Provider, key: String): ProviderCheck {
        check(!state.value.busy && !state.value.metadataLoading) { "Tunggu operasi selesai" }
        require(key.isNotBlank() && !key.contains('\n') && !key.contains('\r')) { "API key tidak valid" }
        val valid = provider.validated()
        val model = state.value.session?.selectedModel ?: state.value.provider.model.takeIf { it.isNotBlank() }
        val start = System.nanoTime()
        return try { host.checkProvider(valid, key, model).also { host.diagnostic("provider_check", durationMs = (System.nanoTime() - start) / 1_000_000) } }
        catch (e: Exception) { host.diagnosticError(e); throw e }
    }
    suspend fun savedKey(): String = apiKey
    suspend fun saveIntegrations(config: IntegrationConfig, searchKey: String? = null) {
        config.validate()
        idleMutation {
            host.saveIntegrations(config, searchKey)
            val saved = host.integrations()
            mutable.update { it.copy(integrations = saved, catalogs = emptyMap(), integrationMessage = "Tersimpan. Uji koneksi untuk memeriksa konfigurasi efektif.") }
        }
    }
    suspend fun discoverNative() = metadata { loadNative(it) }
    suspend fun discoverIntegrations(source: String? = null, includeMcp: Boolean = true) = metadata { client ->
        val session = state.value.session
        val project = state.value.selectedProject
        val sessionId = session?.id
        val threadId = session?.threadId
        val sources = source?.let { require(it in integrationSources); listOf(it) } ?: integrationSources
        val result = discoverCatalog(null, sources.filter { includeMcp || it != "mcpServerStatus/list" }) { method, params ->
            client.request(method, params).jsonObject
        }
        val active = state.value
        if (rpc === client && active.selectedProject == project && active.session?.id == sessionId && active.session?.threadId == threadId) {
            mutable.update { it.copy(catalogs = it.catalogs + result) }
        }
    }
    suspend fun pluginAction(action: String, plugin: IntegrationEntry) {
        require(action in setOf("read", "install", "uninstall"))
        metadata { client ->
            val response = client.request("plugin/$action", buildJsonObject {
                if (action == "uninstall") put("pluginId", requireNotNull(plugin.id)) else {
                    put("pluginName", plugin.name)
                    put(if (plugin.local) "marketplacePath" else "remoteMarketplaceName", requireNotNull(plugin.source))
                }
            }).jsonObject
            val detail = response["plugin"] as? JsonObject ?: response
            val auth = (detail["appsNeedingAuth"] as? JsonArray)?.size ?: 0
            val summary = (detail["summary"] as? JsonObject) ?: detail
            val policy = listOf("installPolicy", "authPolicy").mapNotNull { (summary[it] as? JsonPrimitive)?.contentOrNull }
            val detailNames = (detail["mcpServers"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.orEmpty()
            val detailText = (detail["description"] as? JsonPrimitive)?.contentOrNull.orEmpty()
            if (rpc === client) mutable.update { it.copy(integrationMessage = listOf(
                plugin.name, policy.joinToString().ifEmpty { plugin.status }, "Aplikasi perlu login $auth",
                detailNames.takeIf { it.isNotEmpty() }?.joinToString(prefix = "MCP: "),
                detailText.takeIf { it.isNotBlank() }
            ).filterNotNull().joinToString(" · ")) }
        }
        if (action != "read") discoverIntegrations(includeMcp = false)
    }
    suspend fun addMarketplace(source: String, refName: String? = null) {
        val params = marketplaceAddParams(source, refName)
        metadata { client ->
            val response = client.request("marketplace/add", params).jsonObject
            val name = response["marketplaceName"]?.jsonPrimitive?.contentOrNull ?: "Marketplace"
            val already = response["alreadyAdded"]?.jsonPrimitive?.booleanOrNull == true
            if (rpc === client) mutable.update { it.copy(integrationMessage = if (already) "$name sudah ditambahkan" else "$name ditambahkan") }
        }
        discoverIntegrations("plugin/list")
        discoverIntegrations("plugin/installed")
    }
    suspend fun authenticateMcp(name: String) {
        require(name.isNotBlank() && name.length <= 200 && name.none(Char::isISOControl)) { "Nama server MCP tidak valid" }
        metadata { client ->
            val params = buildJsonObject {
                put("name", name)
            }
            val response = client.request("mcpServer/oauth/login", params).jsonObject
            val rawUrl = response["authorizationUrl"]?.jsonPrimitive?.contentOrNull
                ?: error("Server MCP tidak memberikan URL autentikasi")
            val uri = try { URI(rawUrl) } catch (e: Exception) {
                throw IllegalArgumentException("URL autentikasi MCP tidak valid", e)
            }
            require(uri.scheme.equals("https", ignoreCase = true) && !uri.host.isNullOrBlank() && uri.userInfo == null) {
                "URL autentikasi MCP harus menggunakan HTTPS"
            }
            host.openAuthorizationUrl(uri.toASCIIString())
            if (rpc === client) mutable.update { it.copy(integrationMessage = "Browser dibuka untuk autentikasi MCP $name.") }
        }
    }
    private suspend fun metadata(block: suspend (RpcClient) -> Unit) = coroutineScope {
        check(!state.value.busy && !state.value.metadataLoading && !shuttingDown) { "Satu operasi aktif saja" }
        disconnectOtherProject()
        val owner = currentCoroutineContext()[Job]
        metadataOperation = owner
        mutable.update { it.copy(metadataLoading = true) }
        try {
            ensureConnected()
            block(rpc ?: error("Bridge terputus"))
        } catch (e: Exception) {
            if (metadataOperation === owner && !state.value.busy && !shuttingDown) disconnect()
            throw e
        } finally {
            if (metadataOperation === owner) {
                metadataOperation = null
                mutable.update { it.copy(metadataLoading = false) }
                if (rpc != null && !state.value.busy) host.foreground(false)
            }
        }
    }
    private suspend fun loadNative(client: RpcClient) {
        val models = NativeChat.models(client.request("model/list", buildJsonObject { put("limit", 100) }).jsonObject)
        val modes = client.request("collaborationMode/list").jsonObject["data"]?.jsonArray.orEmpty()
            .mapNotNull { it.jsonObject["mode"]?.jsonPrimitive?.contentOrNull }.filter { it in setOf("plan", "default") }.toSet()
        if (rpc === client) mutable.update { it.copy(nativeModels = models, nativeModes = modes,
            nativeInfo = if (models.isEmpty()) "Model native tidak tersedia; konfigurasi provider tetap digunakan." else "Metadata Codex; kompatibilitas provider belum diuji live.") }
    }
    suspend fun selectNative(model: String?, effort: String?, mode: String?) {
        check(!state.value.busy && !state.value.metadataLoading) { "Tunggu operasi selesai" }
        check(state.value.session?.requiresHistoryRecovery != true) { "Pulihkan riwayat native sebelum mengganti konfigurasi" }
        if (model == null) {
            idleMutation { createChat(state.value.session?.project ?: error("Buat proyek dahulu")) }
            return
        }
        val metadata = state.value.nativeModels.find { it.model == model }
        require(metadata != null) { "Model native tidak tersedia" }
        require(effort == null || effort in metadata.efforts)
        require(mode == null || mode in state.value.nativeModes)
        mutable.update { it.copy(session = it.session?.copy(selectedModel = model, effort = effort, mode = mode, contextUsage = null)) }; persist()
    }
    suspend fun answerNative(values: Map<String, String>) {
        val input = state.value.userInput ?: return
        answerNative(input, values)
    }
    suspend fun answerNative(input: NativeInput, values: Map<String, String>) = eventLock.withLock {
        check(state.value.userInput === input) { "Pertanyaan sudah tidak aktif" }
        require(input.questions.all { values[it.id]?.isNotBlank() == true }) { "Jawab semua pertanyaan" }
        rpc?.answer(input.id, NativeChat.answers(values)) ?: error("Bridge terputus")
        mutable.update { if (it.userInput === input) it.copy(userInput = null) else it }
    }
    suspend fun compactNative() = coroutineScope {
        check(!state.value.busy && !state.value.metadataLoading && !shuttingDown) { "Tunggu task selesai" }
        check(state.value.session?.requiresHistoryRecovery != true) { "Pulihkan riwayat native sebelum compact" }
        flushDraft(); disconnect()
        val session = state.value.session ?: error("Chat tidak tersedia")
        val thread = session.threadId ?: error("Thread belum tersedia")
        operation = currentCoroutineContext()[Job]
        mutable.update { it.copy(busy = true, error = null) }
        try {
            ensureConnected()
            val client = rpc ?: error("Bridge terputus")
            client.request("thread/resume", buildJsonObject {
                put("threadId", thread); put("cwd", "/workspace")
                CodexExecutionPolicy.threadOverrides().forEach { (key, value) -> put(key, value) }
            })
            val original = NativeThreads.turnIds(client, thread)
            storeSession(session.copy(pendingCompaction = PendingCompaction(thread, original),
                compaction = CompactionState("requested")))
            compactSessionId = session.id; compactAcknowledged = false; compactTerminal = null
            try { client.request("thread/compact/start", buildJsonObject { put("threadId", thread) }) }
            catch (e: RpcFailure) {
                if (e.code != null) storeSession(state.value.session!!.copy(pendingCompaction = null, compaction = CompactionState("failed")))
                throw e
            }
            eventLock.withLock { compactAcknowledged = true; finishCompaction() }
            if (state.value.busy) {
                operation = null
                watchdog = scope.launch { delay(15 * 60 * 1000L); if (compactSessionId == session.id) {
                    mutable.update { it.copy(error = "Compact belum dapat dipastikan selesai; pulihkan status native.") }; disconnect()
                } }
            }
        } catch (e: Exception) {
            disconnect(); throw e
        }
    }
    private suspend fun finishCompaction() {
        val status = compactTerminal ?: return
        if (!compactAcknowledged) return
        val session = state.value.session ?: return
        storeSession(session.copy(pendingCompaction = null, contextUsage = null,
            compaction = session.compaction.copy(phase = if (status == "completed") "completed" else "failed")))
        watchdog?.cancel(); compactSessionId = null; operation = null
        mutable.update { it.copy(busy = false, error = if (status == "completed") it.error else "Compact native $status. Riwayat terlihat tetap disimpan.") }
        host.foreground(false)
    }
    suspend fun recoverCompaction() = idleMutation {
        val session = state.value.session ?: error("Chat tidak tersedia")
        val pending = session.pendingCompaction ?: return@idleMutation
        check(session.threadId == pending.threadId) { "Thread compact berubah" }
        val client = threadClient(session, "thread/turns/list")
        val ids = NativeThreads.turnIds(client, pending.threadId)
        check(ids.take(pending.originalTurnIds.size) == pending.originalTurnIds && ids.size in pending.originalTurnIds.size..pending.originalTurnIds.size + 1) { "Riwayat compact tidak dapat diverifikasi" }
        val phase = if (ids == pending.originalTurnIds) "notStarted" else {
            val result = client.request("thread/turns/list", buildJsonObject {
                put("threadId", pending.threadId); put("limit", 1); put("sortDirection", "desc"); put("itemsView", "full")
            }).jsonObject
            val turn = (result["data"] as? JsonArray)?.map { it.jsonObject }?.singleOrNull { it["id"]?.jsonPrimitive?.contentOrNull == ids.last() }
                ?: error("Turn compact tidak ditemukan")
            check(pending.turnId == null || pending.turnId == ids.last()) { "ID turn compact berubah" }
            check((turn["items"] as? JsonArray).orEmpty().any { it.jsonObject["type"]?.jsonPrimitive?.contentOrNull == "contextCompaction" }) { "Turn native bukan compact yang dapat diverifikasi" }
            val status = turn["status"]?.jsonPrimitive?.contentOrNull
            check(status in setOf("completed", "failed", "interrupted")) { "Compact masih aktif" }
            if (status == "completed") "completed" else "failed"
        }
        storeSession(session.copy(pendingCompaction = null, contextUsage = null, compaction = session.compaction.copy(phase = phase)))
    }
    suspend fun install() = runtimeMaintenance(false)
    suspend fun setupTools() = runtimeMaintenance(true)
    private suspend fun runtimeMaintenance(repair: Boolean) {
        check(claimRuntimeSetup()) { "Satu operasi aktif saja" }
        runtimeSetupOperation { installOperation(repair) }
    }
    suspend fun refreshRuntimeAccess(retryRoot: Boolean = false) {
        var resumeSetup = false
        idleMutation {
            val prepare: suspend () -> Unit = {
                val access = host.prepareRuntimeAccess(retryRoot)
                mutable.update { it.copy(runtimeAccess = access) }
            }
            if (startupRecoveryPending) resumeSetup = recoverStartup(prepare) else prepare()
        }
        if (resumeSetup) ensureRuntimeAfterStartup()
    }
    private fun claimRuntimeSetup(retry: Boolean = false): Boolean {
        val preparing = RuntimeSetupProgress(RuntimeSetupStage.Preparing)
        while (true) {
            val current = state.value
            if (current.busy || current.metadataLoading || current.runtimeSetupActive || current.loading || shuttingDown) return false
            if (retry && (current.startupIssue != null || current.runtimeSetup?.stage !in setOf(RuntimeSetupStage.Failed, RuntimeSetupStage.Cancelled))) return false
            val next = current.copy(runtimeSetupActive = true, runtimeSetup = preparing, runtimeProgress = preparing.display())
            if (mutable.compareAndSet(current, next)) return true
        }
    }
    suspend fun retryRuntimeSetup() {
        if (claimRuntimeSetup(retry = true)) ensureRuntimeAfterStartup(disconnectFirst = true)
    }
    private suspend fun ensureRuntimeAfterStartup(disconnectFirst: Boolean = false) {
        try {
            runtimeSetupOperation(disconnectFirst) {
                if (!host.ready) {
                    installOperation(false)
                } else {
                    setupProgress(RuntimeSetupProgress(RuntimeSetupStage.CheckingTools))
                    val health = host.inspectRuntime()
                    mutable.update { it.copy(runtimeReady = host.ready, runtimeHealth = health) }
                    if (health?.toolsReady == false) installOperation(true) else finishRuntimeSetup(health)
                }
            }
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { host.diagnosticError(e) }
    }
    private suspend fun runtimeSetupOperation(disconnectFirst: Boolean = true, action: suspend () -> Unit) {
        try { idleMutation(disconnectFirst = disconnectFirst, runtimeSetup = true, action = action) }
        catch (e: CancellationException) {
            setupProgress(RuntimeSetupProgress(RuntimeSetupStage.Cancelled))
            throw e
        } catch (e: Exception) {
            setupProgress(RuntimeSetupProgress(RuntimeSetupStage.Failed, reason = safeError(e)))
            throw e
        } finally { mutable.update { it.copy(runtimeSetupActive = false) } }
    }
    suspend fun prepareWorkspaceAccess(project: String) {
        check(!state.value.busy) { "Proyek tidak dapat dibaca sebelum runtime menyelesaikan sinkronisasi" }
        withContext(Dispatchers.IO) { host.prepareWorkspaceAccess(project) }
    }
    private fun setupProgress(progress: RuntimeSetupProgress) {
        mutable.update { it.copy(runtimeSetup = progress, runtimeProgress = progress.display()) }
    }
    private fun finishRuntimeSetup(health: RuntimeHealth?) {
        check(host.ready) { "Runtime belum siap setelah pemasangan" }
        check(health?.toolsReady == true) { health?.toolsReason ?: "Hasil pemeriksaan coding tools tidak tersedia" }
        setupProgress(RuntimeSetupProgress(RuntimeSetupStage.Ready))
    }
    private suspend fun installOperation(repair: Boolean) {
        installing = true
        host.diagnostic("runtime_start")
        try {
            host.foreground(true)
            host.recoverRuntimeAccess()
            host.install({ progress ->
                when (progress.stage) {
                    RuntimeSetupStage.Ready, RuntimeSetupStage.Failed, RuntimeSetupStage.Cancelled -> Unit
                    else -> setupProgress(progress)
                }
            }, repair)
            check(host.ready) { "Runtime belum siap setelah pemasangan" }
            setupProgress(RuntimeSetupProgress(RuntimeSetupStage.CheckingTools))
            val health = host.inspectRuntime()
            mutable.update { it.copy(runtimeReady = host.ready, runtimeHealth = health) }
            finishRuntimeSetup(health)
            host.diagnostic("runtime_end")
        } finally {
            installing = false
            mutable.update { it.copy(runtimeReady = host.ready) }
            host.stopService()
        }
    }
    suspend fun newProject(name: String) = idleMutation {
        withContext(Dispatchers.IO) { workspace.project(name) }
        createChat(name)
    }
    suspend fun importProject(name: String, open: () -> java.io.InputStream) = idleMutation {
        withContext(Dispatchers.IO) { open().use { workspace.importZip(name, it) } }
        createChat(name)
    }
    suspend fun newChat(project: String) = idleMutation { createChat(project) }
    suspend fun selectProject(project: String) = idleMutation {
        check(project in workspace.projects() && project != "connection-check") { "Proyek tidak tersedia" }
        val history = host.history()
        val session = orderedHistory(history).firstOrNull { it.project == project }?.let { host.loadSession(it.id) }
        persistenceFailed = false
        mutable.update { it.copy(session = session, selectedProject = project, catalogs = emptyMap(), activity = emptyList(), tools = emptyList(), userInput = null) }
        updateHistory(history)
        refreshToolCounts()
    }
    private suspend fun createChat(project: String) {
        workspace.project(project)
        persistenceFailed = false
        val session = ChatSession(UUID.randomUUID().toString(), project, lastActivityAt = System.currentTimeMillis())
        mutable.update { it.copy(session = session, selectedProject = project, projects = workspace.projects(), catalogs = emptyMap(), activity = emptyList(), tools = emptyList(), userInput = null) }; persist()
    }
    suspend fun select(session: ChatSession) = idleMutation {
        val history = host.history()
        val latest = host.loadSession(session.id) ?: error("Chat tidak tersedia")
        workspace.project(latest.project); persistenceFailed = false
        mutable.update { it.copy(session = latest, selectedProject = latest.project, catalogs = emptyMap(), activity = emptyList(), tools = emptyList(), userInput = null) }
        updateHistory(history)
        refreshToolCounts()
    }
    suspend fun deleteSession(id: String, confirmed: Boolean) {
        require(confirmed) { "Konfirmasi penghapusan chat diperlukan" }
        idleMutation {
            val session = findSession(id)
            check(!session.requiresHistoryRecovery) { "Pulihkan riwayat native terlebih dahulu" }
            session.threadId?.let { thread ->
                val client = threadClient(session, "thread/delete")
                client.request("thread/delete", buildJsonObject { put("threadId", thread) })
            }
            saveLock.withLock {
                host.deleteSession(id)
                val history = host.history(); persistenceFailed = false
                val visible = orderedHistory(history.filter { it.project != "connection-check" })
                val active = state.value
                val next = if (active.session?.id == id)
                    (visible.firstOrNull { it.project == active.selectedProject } ?: visible.firstOrNull())?.let { host.loadSession(it.id) }
                else active.session
                mutable.update { state ->
                    state.copy(history = history, session = next, catalogs = emptyMap(),
                        selectedProject = next?.project ?: state.selectedProject?.takeUnless { it == "connection-check" },
                        activity = emptyList(), tools = emptyList(), searchResults = emptyList(), info = "Chat dihapus. File proyek tetap disimpan.")
                }
            }
        }
    }
    private fun findSession(id: String): ChatSession = state.value.session?.takeIf { it.id == id }
        ?: state.value.history.find { it.id == id } ?: error("Chat tidak tersedia")
    private suspend fun storeSession(session: ChatSession, truncateAt: Int? = null,
        preserveToolsFor: NativeToolTurn? = null): ChatSession = saveLock.withLock {
        val tools = if (taskSessionId == session.id) dirtyTools.toMap() else emptyMap()
        val saved = host.commit(session, truncateAt, tools.values.toList(), preserveToolsFor); persistenceFailed = false
        tools.forEach { (key, value) -> if (dirtyTools[key] == value) dirtyTools.remove(key) }
        updateHistory(host.history(), saved)
        refreshToolCounts()
        saved
    }
    private suspend fun refreshToolCounts() {
        val id = state.value.session?.id
        val counts = id?.let { host.toolCounts(it) }.orEmpty()
        if (state.value.session?.id == id) mutable.update { it.copy(toolCounts = counts) }
    }
    suspend fun toolPage(thread: String, turn: String, before: Int? = null): ToolPage {
        val id = state.value.session?.id ?: return ToolPage()
        val saved = host.toolPage(id, thread, turn, before)
        if (saved.total > 0) return saved
        val live = state.value.tools.filter { it.threadId == thread && it.turnId == turn }
        return ToolPage(live, toolSummary(live))
    }
    suspend fun toolSummary(thread: String, turn: String): ToolSummary {
        val id = state.value.session?.id ?: return ToolSummary()
        val saved = host.toolSummary(id, thread, turn)
        return if (saved.total > 0) saved else toolSummary(state.value.tools.filter { it.threadId == thread && it.turnId == turn })
    }
    private suspend fun recordTool(tool: NativeTool, client: RpcClient) {
        val key = "${tool.threadId}/${tool.turnId}/${tool.id}"
        dirtyTools[key] = tool
        if (dirtyTools.size >= 50) persist(refreshHistory = false) else checkpoint(client)
    }
    private fun mergeStorage(snapshot: ChatSession, saved: ChatSession) {
        if (saved.storageRevision == 0L) return
        mutable.update { state ->
            val live = state.session ?: return@update state
            if (live.id != saved.id) return@update state
            state.copy(session = boundWindow(live.copy(storageRevision = saved.storageRevision, preview = saved.preview,
                totalMessages = maxOf(saved.totalMessages, live.messageOffset + live.messages.size),
                messages = if (live.messageOffset != snapshot.messageOffset) live.messages else live.messages.mapIndexed { i, m ->
                    if (m.localId.isEmpty()) m.copy(localId = saved.messages.getOrNull(i)?.localId.orEmpty()) else m
                })))
        }
    }
    private fun boundWindow(session: ChatSession): ChatSession {
        if (session.storageRevision == 0L) return session
        val messages = session.messages
        var bytes = messages.sumOf { it.text.toByteArray().size.toLong() + 256 }
        var start = 0
        // Keep the active user/assistant pair until both have verified completion metadata.
        val protected = if (state.value.busy && taskSessionId == session.id) taskMessageIndex ?: Int.MAX_VALUE else Int.MAX_VALUE
        while (start < messages.lastIndex && session.messageOffset + start < protected &&
            (messages.size - start > 50 || bytes > SqlSessionRepository.WINDOW_BYTES)) {
            bytes -= messages[start].text.toByteArray().size + 256; start++
        }
        return if (start == 0) session else session.copy(messages = messages.drop(start), messageOffset = session.messageOffset + start)
    }
    private fun updateHistory(history: List<ChatSession>, saved: ChatSession? = null) {
        val latest = history.associateBy { it.id }
        mutable.update { state -> state.copy(
            session = if (saved != null && state.session?.id == saved.id) saved else state.session,
            history = history,
            searchResults = state.searchResults.mapNotNull { old -> latest[old.id]?.takeIf { it.threadId == old.threadId } },
        ) }
    }
    private suspend fun threadClient(session: ChatSession, method: String): RpcClient {
        check(session.threadId != null) { "Thread native belum tersedia" }
        ensureConnected(session.project)
        return rpc ?: error("Bridge terputus")
    }
    suspend fun pinSession(id: String, pinned: Boolean) = idleMutation(disconnectFirst = false) {
        storeSession(findSession(id).copy(pinned = pinned))
    }
    suspend fun renameSession(id: String, title: String) = idleMutation {
        require(title.isNotBlank() && title.trim().length <= 200) { "Judul dibatasi 1–200 karakter" }
        val session = findSession(id); check(!session.requiresHistoryRecovery) { "Pulihkan riwayat native terlebih dahulu" }
        threadClient(session, "thread/name/set").request("thread/name/set", buildJsonObject {
            put("threadId", session.threadId); put("name", title.trim())
        })
        storeSession(session.copy(title = title.trim()))
    }
    suspend fun archiveSession(id: String, archived: Boolean) = idleMutation {
        val session = findSession(id); check(!session.requiresHistoryRecovery) { "Pulihkan riwayat native terlebih dahulu" }
        val method = if (archived) "thread/archive" else "thread/unarchive"
        threadClient(session, method).request(method, buildJsonObject { put("threadId", session.threadId) })
        storeSession(session.copy(archived = archived))
    }
    suspend fun searchThreads(term: String, archived: Boolean = false, more: Boolean = false) = idleMutation {
        require(term.trim().length in 1..200) { "Isi pencarian 1–200 karakter" }
        val continued = more && term.trim() == state.value.searchTerm && archived == state.value.searchArchived
        val cursor = if (continued) state.value.searchCursor ?: return@idleMutation else null
        if (!continued) {
            searchCursors.clear()
            mutable.update { it.copy(searchTerm = term.trim(), searchArchived = archived, searchResults = emptyList(), searchCursor = null) }
        }
        ensureConnected()
        val result = rpc!!.request("thread/list", buildJsonObject {
            put("searchTerm", term.trim()); put("archived", archived); put("limit", 50)
            put("sortKey", "updated_at"); put("sortDirection", "desc"); cursor?.let { put("cursor", it) }
        }).jsonObject
        val threads = result["data"] as? JsonArray ?: error("Hasil pencarian native tidak valid")
        val local = state.value.history.associateBy { it.threadId }
        // Only known APK sessions have a verified local project mount. Never import arbitrary /workspace threads.
        val matches = threads.mapNotNull { item -> local[item.jsonObject["id"]?.jsonPrimitive?.contentOrNull] }
        val next = result["nextCursor"]?.jsonPrimitive?.contentOrNull?.takeIf { searchCursors.add(it) }
        mutable.update { it.copy(searchResults = ((if (continued) it.searchResults else emptyList()) + matches).distinctBy { s -> s.id }, searchCursor = next) }
    }
    suspend fun saveDraft(text: String) = idleMutation(disconnectFirst = false) {
        require(text.length <= 32_000)
        val session = state.value.session ?: return@idleMutation
        if (session.draft != text) storeSession(session.copy(draft = text))
    }
    suspend fun loadEarlierMessages() = idleMutation(disconnectFirst = false) {
        val session = state.value.session ?: return@idleMutation
        check(!session.requiresHistoryRecovery) { "Pulihkan riwayat native dahulu" }
        if (session.messageOffset > 0) {
            val page = host.loadSession(session.id, session.messageOffset) ?: error("Chat tidak tersedia")
            mutable.update { it.copy(session = page) }
        }
    }
    suspend fun loadLatestMessages() = idleMutation(disconnectFirst = false) {
        val session = state.value.session ?: return@idleMutation
        check(!session.requiresHistoryRecovery) { "Pulihkan riwayat native dahulu" }
        val page = host.loadSession(session.id) ?: error("Chat tidak tersedia")
        mutable.update { it.copy(session = page) }
    }
    fun updateDraft(sessionId: String, text: String) {
        require(text.length <= 32_000)
        val session = state.value.session ?: return
        if (session.id != sessionId || state.value.busy || session.draft == text) return
        mutable.update { it.copy(session = it.session?.copy(draft = text)) }; draftDirty = true; draftGeneration++
        draftJob?.cancel()
        draftJob = scope.launch {
            delay(250)
            try { flushDraft() }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { mutable.update { it.copy(error = safeError(e)) } }
        }
    }
    suspend fun flushDraft() {
        val pending = draftJob; draftJob = null
        if (pending !== currentCoroutineContext()[Job]) pending?.cancelAndJoin()
        draftFlushLock.withLock {
            while (draftDirty) {
                val snapshot = state.value.session ?: return@withLock
                val version = draftGeneration
                saveLock.withLock {
                    val saved = host.commit(snapshot); persistenceFailed = false
                    mergeStorage(snapshot, saved)
                    // The live draft may have advanced while storage was suspended.
                    updateHistory(host.history())
                }
                if (state.value.session?.id == snapshot.id && draftGeneration == version) draftDirty = false
            }
        }
    }
    suspend fun editAndResend(messageId: String, text: String, confirmed: Boolean) {
        val session = state.value.session ?: error("Chat tidak tersedia")
        val index = session.messages.indexOfFirst { it.localId == messageId && messageId.isNotBlank() }
        check(index >= 0) { "Pesan tidak tersedia pada halaman ini" }
        editAndResend(index, text, confirmed)
    }
    suspend fun editAndResend(messageIndex: Int, text: String, confirmed: Boolean) {
        require(confirmed) { "Konfirmasi revert diperlukan" }; validatePrompt(text)
        var prefix: ChatSession? = null
        idleMutation {
            val session = state.value.session ?: error("Chat tidak tersedia")
            check(state.value.approvals.isEmpty() && state.value.userInput == null) { "Selesaikan permintaan native dahulu" }
            check(editUnavailableReason(session, messageIndex) == null) { editUnavailableReason(session, messageIndex).orEmpty() }
            val client = threadClient(session, "thread/revert")
            // Revert requires a loaded thread even though turns/list can read unloaded history.
            client.request("thread/resume", buildJsonObject {
                put("threadId", session.threadId); put("cwd", "/workspace")
                CodexExecutionPolicy.threadOverrides().forEach { (key, value) -> put(key, value) }
            })
            val ids = NativeThreads.turnIds(client, session.threadId!!)
            val target = session.messages[messageIndex].nativeTurnId!!
            check(target in ids) { "Turn terpilih tidak ditemukan di native" }
            val absolute = session.messageOffset + messageIndex
            val pending = storeSession(session.copy(draft = text, pendingRevert = PendingRevert(session.threadId, target, absolute, ids)))
            try {
                val result = client.request("thread/revert", buildJsonObject { put("threadId", session.threadId); put("beforeTurnId", target) }).jsonObject
                check(result["thread"]?.jsonObject?.get("id")?.jsonPrimitive?.contentOrNull == session.threadId) { "Respons revert tidak dapat diverifikasi; pulihkan sebelum mengirim" }
            } catch (e: RpcFailure) {
                // A received rejection is definitive. Timeout/transport loss stays pending for reconciliation.
                if (e.code != null) storeSession(pending.copy(pendingRevert = null))
                throw e
            }
            prefix = storeSession(pending.copy(messages = session.messages.take(messageIndex), pendingRevert = null, interrupted = false,
                contextUsage = null, pendingResend = PendingResend(session.threadId, ids.take(ids.indexOf(target)), absolute, text)), truncateAt = absolute)
            mutable.update { it.copy(tools = emptyList(), activity = emptyList(), info = "Riwayat di-revert. File workspace tetap pada kondisi sekarang.") }
        }
        resendPrefix = prefix
        try { send(text) } finally { resendPrefix = null }
    }
    suspend fun recoverRevert() = idleMutation {
        val session = state.value.session ?: error("Chat tidak tersedia")
        session.pendingResend?.let { pending ->
            check(session.pendingRevert == null && session.threadId == pending.threadId) { "Thread berubah; pemulihan diblokir" }
            check(pending.messageIndex in 0..maxOf(session.totalMessages, session.messageOffset + session.messages.size)) { "Penanda resend tidak lengkap" }
            val client = threadClient(session, "thread/turns/list")
            val ids = NativeThreads.turnIds(client, pending.threadId)
            val prefixIds = pending.prefixTurnIds
            check(ids.take(prefixIds.size) == prefixIds && ids.size in prefixIds.size..prefixIds.size + 1) { "Riwayat native berubah; pemulihan tidak dapat diverifikasi" }
            val recovered = if (ids.size == prefixIds.size) {
                check(pending.acceptedTurnId == null) { "Turn resend yang diterima tidak ditemukan di native" }
                emptyList()
            } else NativeThreads.resendMessages(client, pending, ids.last()).map { it.copy(text = visibleText(it.text)) }
            val prefix = host.loadSession(session.id, pending.messageIndex) ?: error("Chat tidak tersedia")
            val replacement = recovered.firstOrNull()?.let {
                check(it.nativeThreadId == pending.threadId && it.nativeTurnId == ids.last()) { "Identitas turn pemulihan tidak cocok" }
                NativeToolTurn(pending.threadId, it.nativeTurnId!!)
            }
            storeSession(prefix.copy(messages = prefix.messages + recovered, contextUsage = null,
                pendingResend = null, draft = pending.prompt, interrupted = recovered.firstOrNull()?.turnCompleted == false),
                truncateAt = pending.messageIndex, preserveToolsFor = replacement)
            mutable.update { it.copy(info = "Riwayat resend diselaraskan. Draft tersedia; tidak ada pengiriman otomatis.", tools = emptyList(), activity = emptyList()) }
            return@idleMutation
        }
        val pending = session.pendingRevert ?: return@idleMutation
        check(session.threadId == pending.threadId) { "Thread berubah; pemulihan diblokir" }
        val client = threadClient(session, "thread/turns/list")
        val native = NativeThreads.turnIds(client, pending.threadId)
        val cut = pending.originalTurnIds.indexOf(pending.beforeTurnId)
        check(cut >= 0) { "Penanda revert tidak lengkap" }
        val reverted = native == pending.originalTurnIds.take(cut)
        check(reverted || native == pending.originalTurnIds) { "Riwayat native berubah; pemulihan tidak dapat diverifikasi" }
        check(host.messageAt(session.id, pending.messageIndex)?.nativeTurnId == pending.beforeTurnId) { "Pesan revert tidak cocok" }
        val prefix = if (reverted) host.loadSession(session.id, pending.messageIndex) ?: error("Chat tidak tersedia") else session
        storeSession(prefix.copy(pendingRevert = null, interrupted = false, contextUsage = null), truncateAt = if (reverted) pending.messageIndex else null)
        mutable.update { it.copy(info = "Riwayat diselaraskan. Draft tersedia; kirim ulang secara manual.", tools = emptyList(), activity = emptyList()) }
    }
    suspend fun cleanupSnapshots(confirmed: Boolean) {
        require(confirmed) { "Konfirmasi cleanup snapshot diperlukan" }
        idleMutation {
            val removed = saveLock.withLock { val referenced = host.snapshotReferences(); withContext(Dispatchers.IO) { workspace.cleanupSnapshots(referenced) } }
            mutable.update { it.copy(storageInfo = "$removed snapshot tak terpakai dihapus. Snapshot dalam riwayat tetap disimpan.") }
        }
    }
    private suspend fun persist(refreshHistory: Boolean = true) = saveLock.withLock {
        if (persistenceFailed) return@withLock
        try { state.value.session?.let { snapshot ->
            val tools = dirtyTools.toMap()
            mergeStorage(snapshot, host.commit(snapshot, tools = tools.values.toList()))
            tools.forEach { (key, value) -> if (dirtyTools[key] == value) dirtyTools.remove(key) }
        } }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { persistenceFailed = true; throw e }
        if (refreshHistory) {
            updateHistory(host.history())
        }
        refreshToolCounts()
    }
    private fun connectionFailure(client: RpcClient, error: Throwable) {
        scope.launch {
            if (rpc !== client) return@launch
            host.diagnosticError(error)
            mutable.update { it.copy(error = safeError(error)) }
            disconnect()
        }
    }
    private fun checkpoint(client: RpcClient) {
        if (checkpoint?.isActive == true) return
        checkpoint = scope.launch {
            delay(250)
            try { if (rpc === client) persist(refreshHistory = false) }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { connectionFailure(client, e) }
        }
    }
    suspend fun connect() = coroutineScope {
        check(!state.value.busy && !state.value.metadataLoading && !shuttingDown) { "Satu operasi aktif saja" }
        disconnectOtherProject()
        val job = currentCoroutineContext()[Job]; operation = job
        mutable.update { it.copy(busy = true, serverConnectionFailure = null, providerLink = LinkState.UNKNOWN) }
        try { ensureConnected() }
        catch (e: CancellationException) { if (operation === job && !shuttingDown) disconnect(); throw e }
        catch (e: Exception) { disconnect(); throw e }
        finally { if (operation === job && !shuttingDown) { operation = null; mutable.update { it.copy(busy = false) }; if (rpc != null) host.foreground(false) } }
    }
    private suspend fun disconnectOtherProject() {
        if (rpc != null && connectedProject != state.value.session?.project) disconnect()
    }
    private suspend fun ensureConnected(projectOverride: String? = null) = connectionLock.withLock {
        val project = projectOverride ?: state.value.session?.project ?: error("Buat proyek dahulu")
        if (rpc != null && state.value.bridge == LinkState.CONNECTED) {
            check(connectedProject == project) { "Koneksi proyek berbeda; hubungkan ulang sebelum melanjutkan" }
            return@withLock
        }
        check(host.ready) { "Pasang runtime terlebih dahulu" }
        val provider = state.value.provider; provider.config()
        host.foreground(true)
        mutable.update { it.copy(bridge = LinkState.CHECKING, providerLink = LinkState.UNKNOWN, serverConnectionFailure = null) }
        val access = host.prepareRuntimeAccess(false)
        mutable.update { it.copy(runtimeAccess = access) }
        val epoch = generation
        var launched: Process? = null
        val process = try {
            val activeSession = state.value.session?.takeIf { it.project == project }
            val integration = state.value.integrations
            withContext(Dispatchers.IO) {
                host.launchConfigured(workspace.project(project), provider, apiKey,
                    if (activeSession == null) integration.copy(browser = false) else integration,
                    activeSession?.id.orEmpty()).also { launched = it }
            }
                .also { check(epoch == generation && !shuttingDown) { "Koneksi dibatalkan" } }
        } catch (e: Exception) {
            launched?.let { ProcessTransport(it, host::terminateProcess).close() }
            host.closeBrowser()
            throw e
        }
        mutable.update { it.copy(runtimeAccess = host.currentRuntimeAccess()) }
        val client = RpcClient(ProcessTransport(process, host::terminateProcess), diagnostic = { event, method, code, duration -> host.diagnostic(event, method, code, duration) }); rpc = client; connectedProject = project
        processJob = scope.launch {
            val events = launch(start = CoroutineStart.UNDISPATCHED) {
                try { client.events.collect { onEvent(client, it) } }
                catch (e: CancellationException) { throw e }
                catch (e: Exception) { connectionFailure(client, e) }
            }
            val stderr = launch(Dispatchers.IO) {
                // Android host redacts credentials before emitting runtime diagnostics.
                try { readDiagnosticLines(process.errorStream, host::diagnosticStderr) }
                catch (e: Exception) { if (isActive) connectionFailure(client, e) }
            }
            try {
                withContext(Dispatchers.IO) { process.inputStream.bufferedReader().use { reader ->
                    val line = StringBuilder()
                    while (true) {
                        val c = reader.read(); if (c < 0) break
                        if (c == 10) { client.accept(line.toString()); line.setLength(0) }
                        else { check(line.length < 1_048_576) { "RPC frame terlalu besar" }; line.append(c.toChar()) }
                    }
                } }
            } catch (e: CancellationException) { throw e
            } catch (e: Exception) { connectionFailure(client, e)
            } finally {
                client.disconnected(); events.join(); stderr.cancel()
                scope.launch { if (rpc === client) disconnect() }
            }
        }
        // The connecting operation owns initialization failure cleanup. Reader
        // failures may still initiate shutdown, but must not compete with it.
        client.initialize(); browserRevoked = false
        mutable.update { it.copy(bridge = LinkState.CONNECTED, lastEvent = System.currentTimeMillis()) }
    }
    suspend fun disconnect() {
        val caller = currentCoroutineContext()[Job]
        // A reader-owned shutdown may already be joining this operation. Let
        // the operation unwind instead of waiting for the shutdown that joins it.
        if (shuttingDown && caller === closingOperation) return
        withContext(NonCancellable) { shutdownLock.withLock {
            shuttingDown = true; generation++
            host.closeBrowser()
            val active = operation; closingOperation = active; operation = null
            val metadata = metadataOperation; metadataOperation = null
            val old = rpc; rpc = null; connectedProject = null
            turnDiagnostics.finish("disconnected")
            toolDiagnostics.finish()
            val readers = processJob; processJob = null
            watchdog?.cancel(); checkpoint?.cancelAndJoin(); checkpoint = null; turnId = null
            if (active != caller) active?.cancel()
            if (metadata != null && metadata !== caller) metadata.cancel()
            try {
                old?.close()
                readers?.cancelAndJoin()
                if (active != caller) active?.join()
                disconnectedTask()
            } catch (e: Exception) {
                mutable.update { it.copy(error = safeError(e)) }
            } finally {
                reasoningSummaries.clear()
                mutable.update { it.copy(turnProgress = TurnProgress(), activeAssistantMessageId = null, busy = false, metadataLoading = false, bridge = LinkState.DISCONNECTED, providerLink = LinkState.UNKNOWN, approvals = emptyList(), tools = emptyList(), userInput = null, nativeModels = emptyList(), nativeModes = emptySet(), nativeThreadMethods = emptySet()) }
                taskExecutionPrivilege = null
                taskSessionId = null; taskSnapshotId = null; closingOperation = null; host.stopService(); shuttingDown = false
                dirtyTools.clear()
                taskThreadId = null; acceptedTurnId = null; pendingTurnEvents.clear(); pendingEventChars = 0
                automaticApprovalIds.clear()
                compactSessionId = null; compactAcknowledged = false; compactTerminal = null
            }
        } }
    }
    private suspend fun disconnectedTask() {
        if (state.value.busy && taskSessionId != null && taskSessionId == state.value.session?.id &&
            taskSnapshotId != null && taskSnapshotId == state.value.session?.snapshot) {
            mutable.update { s -> s.copy(session = s.session?.copy(interrupted = true), approvals = emptyList(), info = "Task terputus; teks parsial dipertahankan. Kirim ulang secara manual setelah memeriksa Changes.") }
            finishSnapshot(); persist()
        }
    }
    private fun validatePrompt(text: String) {
        require(!text.trimStart().startsWith("/")) { "Slash CLI tidak diteruskan sebagai prompt. Gunakan aksi native yang tersedia." }
        require(text.isNotBlank() && text.length <= 32_000) { "Prompt dibatasi 32.000 karakter" }
    }
    suspend fun send(text: String, verification: Boolean = false) = coroutineScope {
        validatePrompt(text)
        check(!state.value.busy && !shuttingDown) { "Satu task aktif saja" }
        flushDraft()
        if (browserRevoked) disconnect()
        disconnectOtherProject()
        check(state.value.session?.pendingRevert == null) { "Pulihkan operasi revert sebelum mengirim" }
        check(state.value.session?.pendingCompaction == null) { "Pulihkan status compact sebelum mengirim" }
        check(state.value.session?.pendingResend == null || (resendPrefix?.id == state.value.session?.id &&
            resendPrefix?.pendingResend == state.value.session?.pendingResend)) { "Pulihkan riwayat resend sebelum mengirim" }
        check(state.value.session?.archived != true) { "Pulihkan chat dari arsip sebelum mengirim" }
        state.value.session?.let { current ->
            val latest = host.loadSession(current.id) ?: error("Chat tidak tersedia")
            mutable.update { it.copy(session = latest) }
        }
        check(host.availableBytes > 150L * 1024 * 1024) { "Storage tidak cukup untuk memulai task" }
        operation = currentCoroutineContext()[Job]
        persistenceFailed = false
        turnStartPending = true; turnCompleted = false; completedTurnId = null; turnId = null; taskMessageIndex = null
        taskThreadId = null; acceptedTurnId = null; pendingTurnEvents.clear(); pendingEventChars = 0
        automaticApprovalIds.clear()
        taskExecutionPrivilege = null
        taskSessionId = state.value.session?.id
        taskSnapshotId = null
        reasoningSummaries.clear()
        progressStopped = false
        mutable.update { it.copy(turnProgress = TurnProgress(TurnPhase.Waiting), busy = true, error = null, activity = emptyList(), tools = emptyList(), userInput = null, providerLink = LinkState.CHECKING) }
        try {
            val project = state.value.session?.project ?: error("Buat proyek dahulu")
            withContext(Dispatchers.IO) { host.prepareWorkspaceAccess(project) }
            ensureConnected(); val client = rpc ?: error("Bridge belum siap")
            taskExecutionPrivilege = state.value.runtimeAccess.privilege
            state.value.session?.selectedModel?.let { selected ->
                loadNative(client)
                val metadata = state.value.nativeModels.find { it.model == selected }
                    ?: error("Model tersimpan tidak tersedia dalam metadata native")
                require(state.value.session?.mode == null || state.value.session?.mode in state.value.nativeModes) { "Mode native belum tersedia" }
                NativeChat.turnSettings(metadata, state.value.session?.effort, state.value.session?.mode)
            }
            host.foreground(true)
            var session = state.value.session ?: error("Buat proyek dahulu")
            taskMessageIndex = session.messageOffset + session.messages.size
            val snap = withContext(Dispatchers.IO) { workspace.snapshot(session.project) }
            session = session.copy(snapshot = snap, afterHashes = null, baselineStored = false, interrupted = true,
                lastActivityAt = System.currentTimeMillis(), draft = if (resendPrefix != null) text else session.draft,
                messages = session.messages + Message("user", text, localId = UUID.randomUUID().toString()) + Message("assistant", "", partial = true, localId = UUID.randomUUID().toString()))
            mutable.update { it.copy(session = session, activeAssistantMessageId = session.messages.last().localId) }; taskSnapshotId = snap; persist(); streamChars = 0
            val thread = if (session.threadId == null) {
                client.request("thread/start", buildJsonObject {
                    (session.selectedModel ?: state.value.provider.model.takeIf { it.isNotBlank() })?.let { put("model", it) }; put("cwd", "/workspace")
                    CodexExecutionPolicy.threadOverrides().forEach { (key, value) -> put(key, value) }
                }).jsonObject["thread"]!!.jsonObject["id"]!!.jsonPrimitive.content
            } else {
                try {
                    client.request("thread/resume", buildJsonObject {
                        put("threadId", session.threadId!!); put("cwd", "/workspace")
                        CodexExecutionPolicy.threadOverrides().forEach { (key, value) -> put(key, value) }
                    })
                } catch (e: RpcFailure) {
                    if (e.message.orEmpty().let { it.contains("no rollout found", ignoreCase = true) || it.contains("thread not found", ignoreCase = true) }) {
                        mutable.update { it.copy(session = it.session?.copy(threadId = null, contextUsage = null)) }; persist()
                    }
                    throw e
                }
                session.threadId!!
            }
            taskThreadId = thread
            turnDiagnostics.start()
            toolDiagnostics.start()
            val result = client.request("turn/start", buildJsonObject {
                put("threadId", thread)
                session.selectedModel?.let { selected ->
                    val metadata = state.value.nativeModels.find { it.model == selected }
                        ?: error("Muat ulang kemampuan native sebelum mengirim pilihan tersimpan")
                    require(session.mode == null || session.mode in state.value.nativeModes) { "Mode native belum tersedia" }
                    NativeChat.turnSettings(metadata, session.effort, session.mode).forEach { (key, value) -> put(key, value) }
                }
                CodexExecutionPolicy.turnOverrides().forEach { (key, value) -> put(key, value) }
                putJsonArray("input") { addJsonObject { put("type", "text"); put("text", text); putJsonArray("text_elements") {} } }
            })
            if (rpc !== client || state.value.session?.id != session.id) return@coroutineScope
            eventLock.withLock {
                val accepted = result.jsonObject["turn"]?.jsonObject?.get("id")?.jsonPrimitive?.contentOrNull
                    ?.takeIf { it.isNotBlank() } ?: error("Respons turn native tidak valid")
                mutable.update { it.copy(session = it.session?.copy(threadId = thread)) }
                turnId = accepted; acceptedTurnId = accepted
                associateTurn(thread, accepted, false)
                mutable.update { it.copy(session = it.session?.copy(draft = if (resendPrefix != null) text else "",
                    pendingResend = it.session.pendingResend?.copy(acceptedTurnId = accepted))) }; persist()
                turnStartPending = false
                val queued = pendingTurnEvents.toList(); pendingTurnEvents.clear(); pendingEventChars = 0
                queued.forEach { processEvent(client, it) }
            }
            if (turnCompleted) { operation = null; taskSessionId = null; taskSnapshotId = null; taskExecutionPrivilege = null; mutable.update { it.copy(busy = false, activeAssistantMessageId = null) }; host.foreground(false); return@coroutineScope }
            if (!state.value.busy) return@coroutineScope
            watchdog?.cancel(); watchdog = scope.launch {
                delay(15 * 60 * 1000L)
                if (state.value.busy) { mutable.update { it.copy(error = "Batas task 15 menit tercapai; bridge ditutup. Periksa Changes.") }; disconnect() }
            }
        } catch (e: CancellationException) {
            if (operation === currentCoroutineContext()[Job] && !shuttingDown) disconnect()
            throw e
        } catch (e: Exception) {
            mutable.update { it.copy(error = safeError(e), providerLink = LinkState.DISCONNECTED) }
            turnDiagnostics.error((e as? RpcFailure)?.code)
            turnDiagnostics.finish("failed")
            toolDiagnostics.finish()
            try {
                if (resendPrefix != null && turnId == null && e is RpcFailure && e.code != null) {
                    val prefix = resendPrefix!!
                    val cut = prefix.pendingResend!!.messageIndex
                    val latest = host.loadSession(prefix.id, cut) ?: error("Chat tidak tersedia")
                    storeSession(latest.copy(draft = text, pendingResend = null), truncateAt = cut)
                }
            } finally { disconnect() }
        }
    }
    suspend fun stop() {
        browserRevoked = state.value.integrations.browser
        host.closeBrowser()
        eventLock.withLock {
            progressStopped = true
            reasoningSummaries.clear()
            mutable.update { it.copy(turnProgress = TurnProgress()) }
        }
        if (installing) {
            operation?.cancel()
            mutable.update { it.copy(info = "Pembatalan runtime diminta; langkah aktivasi yang aman akan diselesaikan terlebih dahulu.") }
            return
        }
        val client = rpc; val thread = state.value.session?.threadId; val turn = turnId
        if (client != null && thread != null && turn != null) {
            turnDiagnostics.interrupt()
            toolDiagnostics.finish()
            try {
                client.request("turn/interrupt", buildJsonObject { put("threadId", thread); put("turnId", turn) })
                watchdog?.cancel(); watchdog = scope.launch { delay(10_000); if (state.value.busy) disconnect() }
            }
            catch (_: Exception) { disconnect() }
        } else disconnect()
    }
    suspend fun approve(approval: Approval, accept: Boolean) {
        val decision = approval.decision(accept)
        approve(approval, approval.actions.single { it.payload == JsonPrimitive(decision) })
    }
    suspend fun approve(approval: Approval, action: ApprovalAction) = eventLock.withLock {
        check(state.value.approvals.any { it === approval }) { "Permintaan sudah tidak aktif" }
        require(approval.actions.any { it == action }) { "Keputusan tidak ditawarkan" }
        val client = rpc ?: error("Bridge terputus")
        client.answer(approval.id, buildJsonObject { put("decision", action.payload) })
        mutable.update { it.copy(approvals = it.approvals.filterNot { a -> a === approval }) }
    }
    private suspend fun finishSnapshot() {
        val session = state.value.session ?: return
        val snapshot = taskSnapshotId ?: return
        if (session.id != taskSessionId || session.snapshot != snapshot || session.baselineStored) return
        withContext(Dispatchers.IO) { host.prepareWorkspaceAccess(session.project) }
        withContext(Dispatchers.IO) { workspace.saveBaseline(session.project, snapshot, workspace.hashes(session.project)) }
        mutable.update { it.copy(session = it.session?.copy(afterHashes = null, baselineStored = true)) }
    }
    suspend fun restore() = idleMutation {
        val session = state.value.session ?: error("Buat proyek dahulu")
        check(!session.requiresHistoryRecovery) { "Pulihkan riwayat native sebelum restore workspace" }
        withContext(Dispatchers.IO) { host.prepareWorkspaceAccess(session.project) }
        withContext(Dispatchers.IO) {
            val snapshot = session.snapshot ?: error("Snapshot tidak ada")
            val baseline = session.afterHashes ?: if (session.baselineStored) workspace.loadBaseline(session.project, snapshot)
                else error("Task terputus; baseline akhir tidak diketahui. Restore otomatis dinonaktifkan.")
            workspace.restore(session.project, snapshot, baseline)
        }
        mutable.update { it.copy(info = "Snapshot dipulihkan", session = session.copy(threadId = null, contextUsage = null, snapshot = null, afterHashes = null, baselineStored = false)) }; persist()
    }
    private fun associateTurn(thread: String, turn: String, completed: Boolean) {
        val index = taskMessageIndex ?: return
        mutable.update { state ->
            val session = state.session ?: return@update state
            if (session.id != taskSessionId || session.threadId != thread) return@update state
            state.copy(session = session.copy(messages = session.messages.mapIndexed { at, message ->
                if (at + session.messageOffset == index || at + session.messageOffset == index + 1) message.copy(nativeThreadId = thread, nativeTurnId = turn,
                    turnCompleted = completed || message.turnCompleted) else message
            }))
        }
    }
    private suspend fun onEvent(client: RpcClient, event: JsonObject) = eventLock.withLock { processEvent(client, event) }
    private suspend fun manualCompactionEvent(method: String, params: JsonObject): Boolean {
        val session = state.value.session ?: return false
        val pending = session.pendingCompaction ?: return false
        if (compactSessionId != session.id || !state.value.busy) return method.startsWith("item/") || method.startsWith("turn/")
        if (!method.startsWith("item/") && !method.startsWith("turn/")) return false
        if (params["threadId"]?.jsonPrimitive?.contentOrNull != pending.threadId) return true
        val turn = params["turnId"]?.jsonPrimitive?.contentOrNull
            ?: (params["turn"] as? JsonObject)?.get("id")?.jsonPrimitive?.contentOrNull ?: return true
        if (turn in pending.originalTurnIds || (pending.turnId != null && turn != pending.turnId)) return true
        val item = params["item"] as? JsonObject
        if (method in setOf("item/started", "item/completed") && item?.get("type")?.jsonPrimitive?.contentOrNull == "contextCompaction") {
            val id = item["id"]?.jsonPrimitive?.contentOrNull ?: return true
            if (pending.itemId != null && id != pending.itemId) return true
            storeSession(session.copy(pendingCompaction = pending.copy(turnId = turn, itemId = id),
                compaction = CompactionState(if (method == "item/completed") "completed" else "running", false, turn, id)))
        } else if (method == "turn/completed" && pending.turnId == turn) {
            val status = (params["turn"] as? JsonObject)?.get("status")?.jsonPrimitive?.contentOrNull ?: return true
            if (status != "completed" || session.compaction.phase == "completed") {
                compactTerminal = status; finishCompaction()
            }
        }
        return true
    }
    private val reasoningSummaries = ReasoningSummaries()
    private var progressStopped = false

    private suspend fun processEvent(client: RpcClient, event: JsonObject) {
        if (rpc !== client) return
        val method = event["method"]?.jsonPrimitive?.content ?: return
        val params = event["params"] as? JsonObject ?: buildJsonObject {}
        if (manualCompactionEvent(method, params)) { event["id"]?.let { client.reject(it) }; return }
        if (method == "thread/tokenUsage/updated") {
            val usage = contextUsage(params) ?: return
            if (usage.threadId != state.value.session?.threadId || usage.turnId != acceptedTurnId || !state.value.busy) return
            mutable.update { it.copy(session = it.session?.copy(contextUsage = usage)) }; checkpoint(client); return
        }
        if (method.startsWith("item/") || method.startsWith("turn/")) {
            val session = state.value.session
            val eventThread = params["threadId"]?.jsonPrimitive?.contentOrNull
            val eventTurn = params["turnId"]?.jsonPrimitive?.contentOrNull
                ?: (params["turn"] as? JsonObject)?.get("id")?.jsonPrimitive?.contentOrNull
            if (taskSessionId == null || taskSessionId != session?.id || !state.value.busy ||
                taskThreadId == null || (eventThread != null && eventThread != taskThreadId) ||
                (!turnStartPending && eventTurn != null && eventTurn != acceptedTurnId)) {
                event["id"]?.let { client.reject(it) }; return
            }
            if (turnStartPending) {
                // Neither started nor completed events establish identity; only the RPC response does.
                if (eventThread != taskThreadId || eventTurn.isNullOrBlank()) {
                    event["id"]?.let { client.reject(it) }; return
                }
                pendingEventChars += event.toString().length
                check(pendingTurnEvents.size < 256 && pendingEventChars <= 2_000_000) { "Event sebelum penerimaan turn melampaui batas" }
                pendingTurnEvents.addLast(event); return
            }
        }
        mutable.update { it.copy(lastEvent = System.currentTimeMillis()) }
        if (event["id"] != null) {
            if (method == "item/tool/requestUserInput") {
                mutable.update { it.copy(userInput = NativeChat.questions(event["id"]!!, params)) }; return
            }
            if (method in setOf("item/commandExecution/requestApproval", "item/fileChange/requestApproval", "item/permissions/requestApproval")) {
                val id = event.getValue("id")
                if (params["threadId"]?.jsonPrimitive?.contentOrNull != taskThreadId ||
                    params["turnId"]?.jsonPrimitive?.contentOrNull != acceptedTurnId) {
                    client.reject(id); return
                }
                if (!automaticApprovalIds.add(id)) return
                val result = try { AutomaticToolApproval.response(method, params) }
                catch (e: UnsupportedApprovalContract) {
                    client.reject(id)
                    throw e
                }
                if (result == null) { client.reject(id); return }
                client.answer(id, result)
            } else client.reject(event["id"]!!)
            return
        }
        when (method) {
            "item/reasoning/summaryPartAdded", "item/reasoning/summaryTextDelta" -> {
                if (progressStopped) return
                val item = params["itemId"]?.jsonPrimitive?.contentOrNull ?: return
                val index = params["summaryIndex"]?.jsonPrimitive?.longOrNull ?: return
                if (index < 0) return
                val summary = if (method.endsWith("summaryTextDelta")) reasoningSummaries.append(item, index,
                    params["delta"]?.jsonPrimitive?.contentOrNull.orEmpty()) else state.value.turnProgress.reasoningSummary
                mutable.update { it.copy(turnProgress = TurnProgress(TurnPhase.Thinking, boundedSummary(visibleText(summary)))) }
            }
            "turn/started" -> {
                val id = (params["turn"] as? JsonObject)?.get("id")?.jsonPrimitive?.contentOrNull ?: return
                turnId = id
                state.value.session?.threadId?.let { associateTurn(it, id, false) }; persist(refreshHistory = false)
            }
            "item/commandExecution/outputDelta", "item/fileChange/outputDelta", "item/plan/delta" -> {
                val id = params["itemId"]?.jsonPrimitive?.content ?: return
                val session = state.value.session ?: return
                var tools = state.value.tools
                if (tools.none { it.id == id }) host.tool(session.id, taskThreadId.orEmpty(), acceptedTurnId.orEmpty(), id)?.let { tools = (tools + it).takeLast(100) }
                val updated = NativeChat.delta(tools, id, params["delta"]?.jsonPrimitive?.content.orEmpty(), apiKey)
                mutable.update { it.copy(tools = updated) }
                updated.find { it.id == id }?.let { recordTool(it, client) }
            }
            "item/agentMessage/delta" -> {
                val delta = params["delta"]?.jsonPrimitive?.content.orEmpty()
                if (delta.isNotEmpty()) turnDiagnostics.delta()
                streamChars += delta.length
                if (streamChars > 2_000_000) { mutable.update { it.copy(error = "Output melampaui 2 juta karakter; task dihentikan") }; scope.launch { if (rpc === client) disconnect() }; return }
                val previous = state.value.session ?: return
                val messages = previous.messages.toMutableList()
                if (messages.lastOrNull()?.role == "assistant") messages[messages.lastIndex] = messages.last().copy(
                    text = (messages.last().text + delta).let { if (apiKey.isEmpty()) it else it.replace(apiKey, "[redacted]") })
                val candidate = previous.copy(messages = messages)
                mutable.update { s ->
                    s.copy(providerLink = LinkState.STREAMING, serverConnectionFailure = if (delta.isNotEmpty()) null else s.serverConnectionFailure, session = candidate,
                        turnProgress = if (progressStopped) TurnProgress() else s.turnProgress.copy(phase = TurnPhase.Answering))
                }; checkpoint(client)
            }
            "item/started", "item/completed" -> {
                val item = params["item"] as? JsonObject
                val itemType = item?.get("type")?.jsonPrimitive?.contentOrNull
                if (itemType == "reasoning") return
                if (item?.get("type")?.jsonPrimitive?.contentOrNull == "contextCompaction") {
                    mutable.update { it.copy(session = it.session?.copy(contextUsage = null, compaction = CompactionState(
                        if (method == "item/completed") "completed" else "running", true, acceptedTurnId, item["id"]?.jsonPrimitive?.contentOrNull))) }
                    checkpoint(client); return
                }
                if (item != null) {
                    val complete = if (method == "item/completed" && item["status"] == null) JsonObject(item + ("status" to JsonPrimitive(if (item["success"]?.jsonPrimitive?.booleanOrNull == false || item["error"] is JsonObject) "failed" else "completed"))) else item
                    val previous = state.value.tools
                    val updated = NativeChat.item(previous, complete, apiKey).map { tool ->
                        if (tool.id == item["id"]?.jsonPrimitive?.contentOrNull) tool.copy(threadId = taskThreadId.orEmpty(), turnId = acceptedTurnId.orEmpty(), messagePosition = taskMessageIndex ?: -1,
                            executionPrivilege = tool.executionPrivilege ?: taskExecutionPrivilege) else tool
                    }
                    mutable.update { it.copy(tools = updated, turnProgress = if (progressStopped) TurnProgress()
                        else if (itemType in setOf("commandExecution", "fileChange", "mcpToolCall", "dynamicToolCall", "webSearch", "plan"))
                            it.turnProgress.copy(phase = if (updated.any { tool -> tool.status == "inProgress" }) TurnPhase.Working else TurnPhase.Waiting)
                        else it.turnProgress) }
                    updated.find { it.id == item["id"]?.jsonPrimitive?.contentOrNull }?.let { tool ->
                        toolDiagnostics.item(tool.id, tool.kind, if (method == "item/started") "started" else "completed",
                            tool.status, ToolOutputProjection(tool.output, tool.outputKind), tool.output.length, tool.outputTruncated)
                        recordTool(tool, client)
                        if (tool.status in setOf("failed", "declined")) {
                            toolFailureNotice(tool)?.let { notice -> mutable.update { it.copy(error = notice) } }
                            host.turnDiagnostic(buildJsonObject {
                                put("event", "tool_failure")
                                tool.kind.takeIf { it in TOOL_FAILURE_KINDS }?.let { put("kind", it) }
                                put("status", tool.status); put("category", toolFailureCategory(tool))
                                tool.exitCode?.let { put("code", it) }
                            })
                        }
                    }
                }
                val kind = item?.get("type")?.jsonPrimitive?.content ?: "activity"
                val status = item?.get("status")?.jsonPrimitive?.content
                // Do not log raw command arguments or output to disk/logcat.
                mutable.update { it.copy(activity = (it.activity + Activity(kind, "$method${status?.let { value -> " · $value" }.orEmpty()}")).takeLast(100)) }
            }
            "turn/completed" -> {
                progressStopped = true
                reasoningSummaries.clear()
                mutable.update { it.copy(turnProgress = TurnProgress()) }
                watchdog?.cancel(); finishSnapshot()
                val turn = params["turn"] as? JsonObject
                val status = turn?.get("status")?.jsonPrimitive?.content ?: "unknown"
                turnDiagnostics.finish(status)
                toolDiagnostics.finish()
                val id = turn?.get("id")?.jsonPrimitive?.contentOrNull
                completedTurnId = id?.takeIf { status == "completed" }
                if (id != null) state.value.session?.threadId?.let { associateTurn(it, id, false) }
                turnId = null
                val failed = status == "failed"
                checkpoint?.cancelAndJoin(); checkpoint = null
                val previous = state.value.session
                val finished = previous?.copy(interrupted = status != "completed", draft = if (status == "completed") "" else previous.draft,
                    pendingResend = null, messages = previous.messages.mapIndexed { at, message ->
                        val position = at + previous.messageOffset
                        message.copy(partial = false, turnCompleted = message.turnCompleted ||
                            (status == "completed" && taskMessageIndex?.let { position == it || position == it + 1 } == true))
                    })
                // Publish successful delivery and cleared recovery state only after commit.
                try { if (finished != null) storeSession(finished) }
                catch (e: CancellationException) { throw e }
                catch (e: Exception) { persistenceFailed = true; throw e }
                mutable.update { s -> s.copy(approvals = emptyList(), userInput = null,
                    providerLink = if (status == "completed") LinkState.CONNECTED else s.providerLink,
                    serverConnectionFailure = if (status == "completed") null else (turn?.get("error") as? JsonObject)?.let(::nativeServerFailure) ?: s.serverConnectionFailure,
                    error = if (failed) "Task gagal. ${turn?.get("error")?.toString()?.let { raw -> if(apiKey.isEmpty()) raw else raw.replace(apiKey, "[redacted]") }?.take(600).orEmpty()}" else s.error,
                    info = "Task $status. Stop tidak membatalkan perubahan file.") }
                turnCompleted = true
                if (!turnStartPending) { operation = null; taskSessionId = null; taskSnapshotId = null; taskExecutionPrivilege = null; mutable.update { it.copy(busy = false, activeAssistantMessageId = null, session = it.session?.let(::boundWindow)) }; host.foreground(false) }
            }
            "error" -> {
                progressStopped = true
                reasoningSummaries.clear()
                mutable.update { it.copy(turnProgress = TurnProgress()) }
                val failure = params["error"] as? JsonObject
                val code = (failure?.get("code") as? JsonPrimitive)?.intOrNull
                val message = (failure?.get("message") as? JsonPrimitive)?.contentOrNull ?: "Codex melaporkan error"
                host.diagnostic("operation_error", code = code)
                turnDiagnostics.error(code)
                mutable.update { it.copy(serverConnectionFailure = failure?.let(::nativeServerFailure) ?: it.serverConnectionFailure,
                    error = visibleText(message).take(600) + "\nevent=error code=${code ?: "native"} stage=native runtime=Codex-0.174.0",
                    info = "Engine melaporkan error; menunggu status akhir task") }
            }
        }
    }
}
