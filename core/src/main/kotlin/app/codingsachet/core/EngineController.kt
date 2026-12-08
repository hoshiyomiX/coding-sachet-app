package app.codingsachet.core
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*
import java.io.File
import java.util.UUID

data class AppState(
    val loading: Boolean = true, val configured: Boolean = false,
    val provider: Provider = Provider(), val projects: List<String> = emptyList(),
    val session: ChatSession? = null, val history: List<ChatSession> = emptyList(),
    val bridge: LinkState = LinkState.UNKNOWN, val providerLink: LinkState = LinkState.UNKNOWN,
    val busy: Boolean = false, val runtimeReady: Boolean = false,
    val activity: List<Activity> = emptyList(), val approvals: List<Approval> = emptyList(),
    val error: String? = null, val info: String = "", val lastEvent: Long? = null,
    val nativeModels: List<NativeModel> = emptyList(), val nativeModes: Set<String> = emptySet(),
    val nativeInfo: String = "Hubungkan bridge untuk memuat kemampuan native.",
    val tools: List<NativeTool> = emptyList(), val userInput: NativeInput? = null,
    val nativeThreadMethods: Set<String> = emptySet(),
    val searchResults: List<ChatSession> = emptyList(), val searchCursor: String? = null,
    val searchTerm: String = "", val searchArchived: Boolean = false,
)

interface EngineHost {
    val ready: Boolean
    val availableBytes: Long
    suspend fun provider(): Pair<Provider, String>
    suspend fun saveProvider(provider: Provider, key: String)
    suspend fun models(provider: Provider, key: String): List<String>
    suspend fun save(session: ChatSession)
    suspend fun history(): List<ChatSession>
    suspend fun deleteSession(id: String)
    suspend fun snapshotReferences(): Set<String>
    suspend fun install(progress: (String) -> Unit)
    fun launch(project: File, provider: Provider, key: String, command: List<String> = listOf("/usr/local/bin/codex", "app-server")): Process
    fun foreground(active: Boolean)
    fun stopService()
}

open class EngineController(private val host: EngineHost, val workspace: Workspace,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)) {
    private val mutable = MutableStateFlow(AppState())
    val state = mutable.asStateFlow()
    private var apiKey = ""
    private var rpc: RpcClient? = null
    private var processJob: Job? = null
    private var turnId: String? = null
    private val saveLock = Mutex()
    private var streamChars = 0
    private var watchdog: Job? = null
    private var installing = false
    @Volatile private var toolsProcess: Process? = null
    private val connectionLock = Mutex()
    private val shutdownLock = Mutex()
    private var operation: Job? = null
    private var generation = 0L
    private var shuttingDown = false
    private var checkpoint: Job? = null
    private var persistenceFailed = false
    private var turnStartPending = false
    private var turnCompleted = false
    private var completedTurnId: String? = null
    private var taskMessageIndex: Int? = null
    private var resendPrefix: ChatSession? = null
    private val searchCursors = mutableSetOf<String>()
    private var taskSessionId: String? = null
    private var taskSnapshotId: String? = null
    private var closingOperation: Job? = null
    init {
        scope.launch {
            try {
                val (provider, key) = host.provider(); apiKey = key
                val history = host.history().map { session ->
                    if (session.messages.any { it.partial } || session.interrupted) session.copy(interrupted = true) else session
                }
                mutable.update { it.copy(loading = false, configured = key.isNotEmpty(), provider = provider,
                    projects = workspace.projects(), history = history, session = history.firstOrNull(), runtimeReady = host.ready) }
            } catch (_: Exception) { mutable.update { it.copy(loading = false, error = "Pengaturan tidak dapat didekripsi. Masukkan kembali kredensial.") } }
        }
    }
    fun networkLost() { mutable.update { it.copy(providerLink = LinkState.DISCONNECTED, info = "Jaringan offline. Tidak ada retry task otomatis.") } }
    fun clearError() { mutable.update { it.copy(error = null) } }
    fun visibleText(text: String): String = if (apiKey.isEmpty()) text else text.replace(apiKey, "[redacted]")
    private fun safeError(e: Throwable): String = (e.message ?: "Operasi gagal").replace(apiKey.takeIf { it.isNotEmpty() } ?: "\u0000", "[redacted]").take(800)
    fun run(action: suspend EngineController.() -> Unit) { scope.launch {
        try { action() } catch (e: CancellationException) { throw e }
        catch (e: Exception) { mutable.update { it.copy(error = safeError(e)) } }
    } }
    private suspend fun idleMutation(disconnectFirst: Boolean = true, action: suspend () -> Unit) = coroutineScope {
        check(!state.value.busy && !shuttingDown) { "Satu operasi aktif saja" }
        if (disconnectFirst) disconnect()
        check(!state.value.busy && !shuttingDown) { "Satu operasi aktif saja" }
        val owner = currentCoroutineContext()[Job]; operation = owner
        mutable.update { it.copy(busy = true) }
        try { action() } finally {
            if (operation === owner) { operation = null; mutable.update { it.copy(busy = false) } }
        }
    }
    suspend fun saveProvider(provider: Provider, key: String) = idleMutation {
        check(state.value.session?.pendingRevert == null) { "Pulihkan operasi revert sebelum mengganti konfigurasi" }
        host.saveProvider(provider, key); apiKey = key
        // A thread's endpoint/model is immutable here; changing configuration starts a new thread.
        val current = state.value.session?.copy(threadId = null)
        mutable.update { it.copy(provider = provider.validated(), configured = true, providerLink = LinkState.UNKNOWN, session = current, info = "Tersimpan. Provider belum diverifikasi melalui Responses.") }
        persist()
    }
    suspend fun models(provider: Provider, key: String): List<String> = host.models(provider, key)
    suspend fun savedKey(): String = apiKey
    suspend fun discoverNative() = idleMutation {
        ensureConnected()
        loadNative(rpc ?: return@idleMutation)
    }
    private suspend fun loadNative(client: RpcClient) {
        val models = try { NativeChat.models(client.request("model/list", buildJsonObject { put("limit", 100) }).jsonObject) }
            catch (e: CancellationException) { throw e } catch (_: Exception) { emptyList() }
        val modes = try { client.request("collaborationMode/list").jsonObject["data"]?.jsonArray.orEmpty()
            .mapNotNull { it.jsonObject["mode"]?.jsonPrimitive?.contentOrNull }.filter { it in setOf("plan", "default") }.toSet() }
            catch (e: CancellationException) { throw e } catch (_: Exception) { emptySet() }
        if (rpc === client) mutable.update { it.copy(nativeModels = models, nativeModes = modes,
            nativeInfo = if (models.isEmpty()) "Model native tidak tersedia; konfigurasi provider tetap digunakan." else "Metadata Codex; kompatibilitas provider belum diuji live.") }
    }
    suspend fun selectNative(model: String?, effort: String?, mode: String?) {
        check(!state.value.busy) { "Tunggu task selesai" }
        if (model == null) {
            idleMutation { createChat(state.value.session?.project ?: error("Buat proyek dahulu")) }
            return
        }
        val metadata = state.value.nativeModels.find { it.model == model }
        require(model == null || metadata != null)
        require(effort == null || metadata?.efforts?.contains(effort) == true)
        require(mode == null || mode in state.value.nativeModes)
        require(mode == null || metadata != null) { "Pilih model native dahulu" }
        mutable.update { it.copy(session = it.session?.copy(selectedModel = model, effort = effort, mode = mode)) }; persist()
    }
    suspend fun answerNative(values: Map<String, String>) {
        val input = state.value.userInput ?: return
        require(input.questions.all { values[it.id]?.isNotBlank() == true }) { "Jawab semua pertanyaan" }
        rpc?.answer(input.id, NativeChat.answers(values)) ?: error("Bridge terputus")
        mutable.update { it.copy(userInput = null) }
    }
    suspend fun compactNative() = idleMutation {
        check(state.value.session?.pendingRevert == null) { "Pulihkan operasi revert sebelum compact" }
        ensureConnected()
        val thread = state.value.session?.threadId ?: error("Thread belum tersedia")
        rpc!!.request("thread/resume", buildJsonObject { put("threadId", thread); put("cwd", "/workspace") })
        rpc!!.request("thread/compact/start", buildJsonObject { put("threadId", thread) })
        mutable.update { it.copy(info = "Permintaan compact dikirim ke Codex; tidak ada prompt emulasi.") }
    }
    suspend fun install() = idleMutation {
        installing = true
        try { host.foreground(true); host.install { text -> mutable.update { it.copy(info = text) } }; mutable.update { it.copy(runtimeReady = true) } }
        finally { installing = false; host.stopService() }
    }
    suspend fun setupTools() = idleMutation {
        val project = state.value.session?.project ?: error("Buat proyek dahulu")
        mutable.update { it.copy(busy = true, info = "Memasang git, curl, Python, ripgrep dan patch…") }
        try {
            host.foreground(true)
            withContext(Dispatchers.IO) {
                val process = host.launch(workspace.project(project), state.value.provider, "", listOf("/bin/sh", "-lc", "apt-get update && DEBIAN_FRONTEND=noninteractive apt-get install -y --no-install-recommends git curl ca-certificates python3 ripgrep patch bubblewrap"))
                toolsProcess = process
                var deadline: Job? = null
                try {
                    currentCoroutineContext().ensureActive()
                    deadline = scope.launch { delay(10 * 60 * 1000L); withContext(Dispatchers.IO) { process.destroyForcibly() } }
                    process.inputStream.use { input -> val buffer = ByteArray(4096); while(input.read(buffer) >= 0) { /* discard package output */ } }
                    check(process.waitFor() == 0) { "Setup tools gagal. Periksa jaringan/storage dan coba lagi." }
                } finally { deadline?.cancel(); ProcessTransport(process).close(); toolsProcess = null }
            }
            mutable.update { it.copy(info = "Tools siap: git, curl, Python, ripgrep, patch") }
        } finally { host.stopService() }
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
    private suspend fun createChat(project: String) {
        workspace.project(project)
        persistenceFailed = false
        val session = ChatSession(UUID.randomUUID().toString(), project, lastActivityAt = System.currentTimeMillis())
        mutable.update { it.copy(session = session, projects = workspace.projects(), activity = emptyList(), tools = emptyList(), userInput = null) }; persist()
    }
    suspend fun select(session: ChatSession) = idleMutation {
        workspace.project(session.project); persistenceFailed = false
        mutable.update { it.copy(session = session, activity = emptyList(), tools = emptyList(), userInput = null) }
    }
    suspend fun deleteSession(id: String, confirmed: Boolean) {
        require(confirmed) { "Konfirmasi penghapusan chat diperlukan" }
        idleMutation {
            val session = findSession(id)
            check(session.pendingRevert == null) { "Pulihkan revert terlebih dahulu" }
            session.threadId?.let { thread ->
                val client = threadClient(session, "thread/delete")
                client.request("thread/delete", buildJsonObject { put("threadId", thread) })
            }
            saveLock.withLock {
                host.deleteSession(id)
                val history = host.history(); persistenceFailed = false
                mutable.update { it.copy(history = history, session = if (it.session?.id == id) history.firstOrNull() else it.session,
                    activity = emptyList(), tools = emptyList(), searchResults = emptyList(), info = "Chat dihapus. File proyek tetap disimpan.") }
            }
        }
    }
    private fun findSession(id: String): ChatSession = state.value.session?.takeIf { it.id == id }
        ?: state.value.history.find { it.id == id } ?: error("Chat tidak tersedia")
    private suspend fun storeSession(session: ChatSession) = saveLock.withLock {
        SessionCodec.encode(session); host.save(session); persistenceFailed = false
        val history = host.history()
        mutable.update { it.copy(session = if (it.session?.id == session.id) session else it.session, history = history,
            searchResults = it.searchResults.map { old -> if (old.id == session.id) session else old }) }
    }
    private suspend fun threadClient(session: ChatSession, method: String): RpcClient {
        check(session.threadId != null) { "Thread native belum tersedia" }
        ensureConnected(session.project)
        check(method in state.value.nativeThreadMethods) { "Runtime tidak mendukung $method" }
        return rpc ?: error("Bridge terputus")
    }
    suspend fun pinSession(id: String, pinned: Boolean) = idleMutation(disconnectFirst = false) {
        storeSession(findSession(id).copy(pinned = pinned))
    }
    suspend fun renameSession(id: String, title: String) = idleMutation {
        require(title.isNotBlank() && title.trim().length <= 200) { "Judul dibatasi 1–200 karakter" }
        val session = findSession(id); check(session.pendingRevert == null) { "Pulihkan revert terlebih dahulu" }
        threadClient(session, "thread/name/set").request("thread/name/set", buildJsonObject {
            put("threadId", session.threadId); put("name", title.trim())
        })
        storeSession(session.copy(title = title.trim()))
    }
    suspend fun archiveSession(id: String, archived: Boolean) = idleMutation {
        val session = findSession(id); check(session.pendingRevert == null) { "Pulihkan revert terlebih dahulu" }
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
        ensureConnected(); check("thread/list" in state.value.nativeThreadMethods) { "Pencarian native tidak tersedia" }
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
    suspend fun editAndResend(messageIndex: Int, text: String, confirmed: Boolean) {
        require(confirmed) { "Konfirmasi revert diperlukan" }; validatePrompt(text)
        var prefix: ChatSession? = null
        idleMutation {
            val session = state.value.session ?: error("Chat tidak tersedia")
            check(state.value.approvals.isEmpty() && state.value.userInput == null) { "Selesaikan permintaan native dahulu" }
            check(editUnavailableReason(session, messageIndex) == null) { editUnavailableReason(session, messageIndex).orEmpty() }
            val client = threadClient(session, "thread/revert")
            check("thread/turns/list" in state.value.nativeThreadMethods) { "Verifikasi riwayat native tidak tersedia" }
            // Revert requires a loaded thread even though turns/list can read unloaded history.
            client.request("thread/resume", buildJsonObject {
                put("threadId", session.threadId); put("cwd", "/workspace")
                put("sandbox", "workspace-write"); put("approvalPolicy", "on-request")
            })
            val ids = NativeThreads.turnIds(client, session.threadId!!)
            val target = session.messages[messageIndex].nativeTurnId!!
            check(target in ids) { "Turn terpilih tidak ditemukan di native" }
            val pending = session.copy(draft = text, pendingRevert = PendingRevert(session.threadId, target, messageIndex, ids))
            storeSession(pending)
            try {
                val result = client.request("thread/revert", buildJsonObject { put("threadId", session.threadId); put("beforeTurnId", target) }).jsonObject
                check(result["thread"]?.jsonObject?.get("id")?.jsonPrimitive?.contentOrNull == session.threadId) { "Respons revert tidak dapat diverifikasi; pulihkan sebelum mengirim" }
            } catch (e: RpcFailure) {
                // A received rejection is definitive. Timeout/transport loss stays pending for reconciliation.
                if (e.code != null) storeSession(pending.copy(pendingRevert = null))
                throw e
            }
            prefix = pending.copy(messages = session.messages.take(messageIndex), pendingRevert = null, interrupted = false)
            storeSession(prefix!!)
            mutable.update { it.copy(tools = emptyList(), activity = emptyList(), info = "Riwayat di-revert. File workspace tetap pada kondisi sekarang.") }
        }
        resendPrefix = prefix
        try { send(text) } finally { resendPrefix = null }
    }
    suspend fun recoverRevert() = idleMutation {
        val session = state.value.session ?: error("Chat tidak tersedia")
        val pending = session.pendingRevert ?: return@idleMutation
        check(session.threadId == pending.threadId) { "Thread berubah; pemulihan diblokir" }
        val client = threadClient(session, "thread/turns/list")
        val native = NativeThreads.turnIds(client, pending.threadId)
        val cut = pending.originalTurnIds.indexOf(pending.beforeTurnId)
        check(cut >= 0) { "Penanda revert tidak lengkap" }
        val reverted = native == pending.originalTurnIds.take(cut)
        check(reverted || native == pending.originalTurnIds) { "Riwayat native berubah; pemulihan tidak dapat diverifikasi" }
        check(session.messages.getOrNull(pending.messageIndex)?.nativeTurnId == pending.beforeTurnId) { "Pesan revert tidak cocok" }
        storeSession(session.copy(messages = if (reverted) session.messages.take(pending.messageIndex) else session.messages,
            pendingRevert = null, interrupted = false))
        mutable.update { it.copy(info = "Riwayat diselaraskan. Draft tersedia; kirim ulang secara manual.", tools = emptyList(), activity = emptyList()) }
    }
    suspend fun cleanupSnapshots(confirmed: Boolean) {
        require(confirmed) { "Konfirmasi cleanup snapshot diperlukan" }
        idleMutation {
            val removed = saveLock.withLock { val referenced = host.snapshotReferences(); withContext(Dispatchers.IO) { workspace.cleanupSnapshots(referenced) } }
            mutable.update { it.copy(info = "$removed snapshot tak terpakai dihapus. Snapshot dalam riwayat tetap disimpan.") }
        }
    }
    private suspend fun persist(refreshHistory: Boolean = true) = saveLock.withLock {
        if (persistenceFailed) return@withLock
        try { state.value.session?.let { SessionCodec.encode(it); host.save(it) } }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { persistenceFailed = true; throw e }
        if (refreshHistory) {
            val history = host.history()
            mutable.update { it.copy(history = history) }
        }
    }
    private fun connectionFailure(client: RpcClient, error: Throwable) {
        scope.launch {
            if (rpc !== client) return@launch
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
        check(!state.value.busy && !shuttingDown) { "Satu operasi aktif saja" }
        val job = currentCoroutineContext()[Job]; operation = job
        mutable.update { it.copy(busy = true) }
        try { ensureConnected() }
        catch (e: CancellationException) { if (operation === job && !shuttingDown) disconnect(); throw e }
        catch (e: Exception) { disconnect(); throw e }
        finally { if (operation === job && !shuttingDown) { operation = null; mutable.update { it.copy(busy = false) }; if (rpc != null) host.foreground(false) } }
    }
    private suspend fun ensureConnected(projectOverride: String? = null) = connectionLock.withLock {
        if (rpc != null && state.value.bridge == LinkState.CONNECTED) return@withLock
        check(host.ready) { "Pasang runtime terlebih dahulu" }
        val project = projectOverride ?: state.value.session?.project ?: error("Buat proyek dahulu")
        val provider = state.value.provider; provider.config()
        host.foreground(true)
        mutable.update { it.copy(bridge = LinkState.CHECKING, providerLink = LinkState.UNKNOWN) }
        val epoch = generation
        var launched: Process? = null
        val process = try {
            withContext(Dispatchers.IO) { host.launch(workspace.project(project), provider, apiKey).also { launched = it } }
                .also { check(epoch == generation && !shuttingDown) { "Koneksi dibatalkan" } }
        } catch (e: Exception) {
            launched?.let { ProcessTransport(it).close() }
            throw e
        }
        val client = RpcClient(ProcessTransport(process)); rpc = client
        processJob = scope.launch {
            val events = launch(start = CoroutineStart.UNDISPATCHED) {
                try { client.events.collect { onEvent(client, it) } }
                catch (e: CancellationException) { throw e }
                catch (e: Exception) { connectionFailure(client, e) }
            }
            val stderr = launch(Dispatchers.IO) {
                // Drain stderr, but never persist raw lines: subprocess errors may contain request data.
                try { process.errorStream.use { input -> val buffer = ByteArray(4096); while (input.read(buffer) >= 0) { /* drain */ } } }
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
        client.initialize(); mutable.update { it.copy(bridge = LinkState.CONNECTED, lastEvent = System.currentTimeMillis()) }
        val methods = NativeThreads.capabilities(client)
        if (rpc === client) mutable.update { it.copy(nativeThreadMethods = methods) }
        if (state.value.session?.selectedModel != null) loadNative(client)
    }
    suspend fun disconnect() {
        val caller = currentCoroutineContext()[Job]
        // A reader-owned shutdown may already be joining this operation. Let
        // the operation unwind instead of waiting for the shutdown that joins it.
        if (shuttingDown && caller === closingOperation) return
        withContext(NonCancellable) { shutdownLock.withLock {
            shuttingDown = true; generation++
            val active = operation; closingOperation = active; operation = null
            val old = rpc; rpc = null
            val readers = processJob; processJob = null
            watchdog?.cancel(); checkpoint?.cancelAndJoin(); checkpoint = null; turnId = null
            if (active != caller) active?.cancel()
            try {
                old?.close()
                readers?.cancelAndJoin()
                if (active != caller) active?.join()
                disconnectedTask()
            } catch (e: Exception) {
                mutable.update { it.copy(error = safeError(e)) }
            } finally {
                mutable.update { it.copy(busy = false, bridge = LinkState.DISCONNECTED, providerLink = LinkState.UNKNOWN, approvals = emptyList(), tools = emptyList(), userInput = null, nativeModels = emptyList(), nativeModes = emptySet(), nativeThreadMethods = emptySet()) }
                taskSessionId = null; taskSnapshotId = null; closingOperation = null; host.stopService(); shuttingDown = false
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
        check(state.value.session?.pendingRevert == null) { "Pulihkan operasi revert sebelum mengirim" }
        check(state.value.session?.archived != true) { "Pulihkan chat dari arsip sebelum mengirim" }
        check(state.value.session?.messages.orEmpty().sumOf { it.text.length } < 5_000_000) { "Riwayat sesi penuh. Buat chat baru." }
        check(host.availableBytes > 150L * 1024 * 1024) { "Storage tidak cukup untuk memulai task" }
        operation = currentCoroutineContext()[Job]
        persistenceFailed = false
        turnStartPending = true; turnCompleted = false; completedTurnId = null; turnId = null; taskMessageIndex = null
        taskSessionId = state.value.session?.id
        taskSnapshotId = null
        mutable.update { it.copy(busy = true, error = null, activity = emptyList(), tools = emptyList(), userInput = null, providerLink = LinkState.CHECKING) }
        try {
            ensureConnected(); val client = rpc ?: error("Bridge belum siap")
            state.value.session?.selectedModel?.let { selected ->
                val metadata = state.value.nativeModels.find { it.model == selected }
                    ?: error("Metadata native tidak tersedia. Muat ulang atau buat chat konfigurasi provider.")
                require(state.value.session?.mode == null || state.value.session?.mode in state.value.nativeModes) { "Mode native belum tersedia" }
                NativeChat.turnSettings(metadata, state.value.session?.effort, state.value.session?.mode)
            }
            host.foreground(true)
            var session = state.value.session ?: error("Buat proyek dahulu")
            taskMessageIndex = session.messages.size
            val snap = withContext(Dispatchers.IO) { workspace.snapshot(session.project) }
            session = session.copy(snapshot = snap, afterHashes = null, baselineStored = false, interrupted = true,
                lastActivityAt = System.currentTimeMillis(), draft = if (resendPrefix != null) text else session.draft,
                messages = session.messages + Message("user", text) + Message("assistant", "", partial = true))
            check(SessionCodec.fitsStream(session)) { "Sesi hampir penuh; buat chat baru" }
            mutable.update { it.copy(session = session) }; taskSnapshotId = snap; persist(); streamChars = 0
            val thread = if (session.threadId == null) {
                client.request("thread/start", buildJsonObject {
                    put("model", state.value.provider.model); put("cwd", "/workspace")
                    put("approvalPolicy", "on-request"); put("sandbox", if (verification) "read-only" else "workspace-write")
                }).jsonObject["thread"]!!.jsonObject["id"]!!.jsonPrimitive.content
            } else {
                try {
                    client.request("thread/resume", buildJsonObject {
                        put("threadId", session.threadId!!); put("cwd", "/workspace")
                        put("sandbox", if (verification) "read-only" else "workspace-write")
                        put("approvalPolicy", "on-request")
                    })
                } catch (e: RpcFailure) {
                    if (e.message.orEmpty().let { it.contains("no rollout found", ignoreCase = true) || it.contains("thread not found", ignoreCase = true) }) {
                        mutable.update { it.copy(session = it.session?.copy(threadId = null)) }; persist()
                    }
                    throw e
                }
                session.threadId!!
            }
            val result = client.request("turn/start", buildJsonObject {
                put("threadId", thread)
                session.selectedModel?.let { selected ->
                    val metadata = state.value.nativeModels.find { it.model == selected }
                        ?: error("Muat ulang kemampuan native sebelum mengirim pilihan tersimpan")
                    require(session.mode == null || session.mode in state.value.nativeModes) { "Mode native belum tersedia" }
                    NativeChat.turnSettings(metadata, session.effort, session.mode).forEach { (key, value) -> put(key, value) }
                }
                putJsonArray("input") { addJsonObject { put("type", "text"); put("text", text); putJsonArray("text_elements") {} } }
            })
            if (rpc !== client || state.value.session?.id != session.id) return@coroutineScope
            mutable.update { it.copy(session = it.session?.copy(threadId = thread)) }
            turnId = result.jsonObject["turn"]!!.jsonObject["id"]!!.jsonPrimitive.content
            associateTurn(thread, turnId!!, completedTurnId == turnId)
            mutable.update { it.copy(session = it.session?.copy(draft = if (resendPrefix != null && completedTurnId != turnId) text else "")) }; persist()
            turnStartPending = false
            if (turnCompleted) { operation = null; taskSessionId = null; taskSnapshotId = null; mutable.update { it.copy(busy = false) }; host.foreground(false); return@coroutineScope }
            if (!state.value.busy) return@coroutineScope
            watchdog?.cancel(); watchdog = scope.launch {
                delay(15 * 60 * 1000L)
                if (state.value.busy) { mutable.update { it.copy(error = "Batas task 15 menit tercapai; bridge ditutup. Periksa Changes.") }; disconnect() }
            }
        } catch (e: CancellationException) {
            if (operation === currentCoroutineContext()[Job] && !shuttingDown) disconnect()
            throw e
        } catch (e: Exception) {
            if (resendPrefix != null && turnId == null && e is RpcFailure && e.code != null) {
                mutable.update { it.copy(session = resendPrefix!!.copy(draft = text)) }
                persist()
            }
            mutable.update { it.copy(error = safeError(e), providerLink = LinkState.DISCONNECTED) }
            disconnect()
        }
    }
    suspend fun stop() {
        if (installing) { mutable.update { it.copy(info = "Pemasangan runtime sedang menyelesaikan ekstraksi atomik; tunggu hingga selesai.") }; return }
        toolsProcess?.let { withContext(Dispatchers.IO) { it.destroy() }; return }
        val client = rpc; val thread = state.value.session?.threadId; val turn = turnId
        if (client != null && thread != null && turn != null) {
            try {
                client.request("turn/interrupt", buildJsonObject { put("threadId", thread); put("turnId", turn) })
                watchdog?.cancel(); watchdog = scope.launch { delay(10_000); if (state.value.busy) disconnect() }
            }
            catch (_: Exception) { disconnect() }
        } else disconnect()
    }
    suspend fun approve(approval: Approval, accept: Boolean) {
        rpc?.answer(approval.id, buildJsonObject { put("decision", if (accept) "accept" else "decline") })
        mutable.update { it.copy(approvals = it.approvals.filterNot { a -> a.id == approval.id }) }
    }
    private suspend fun finishSnapshot() {
        val session = state.value.session ?: return
        val snapshot = taskSnapshotId ?: return
        if (session.id != taskSessionId || session.snapshot != snapshot || session.baselineStored) return
        withContext(Dispatchers.IO) { workspace.saveBaseline(session.project, snapshot, workspace.hashes(session.project)) }
        mutable.update { it.copy(session = it.session?.copy(afterHashes = null, baselineStored = true)) }
    }
    suspend fun restore() = idleMutation {
        val session = state.value.session ?: error("Buat proyek dahulu")
        check(session.pendingRevert == null) { "Pulihkan operasi revert sebelum restore workspace" }
        withContext(Dispatchers.IO) {
            val snapshot = session.snapshot ?: error("Snapshot tidak ada")
            val baseline = session.afterHashes ?: if (session.baselineStored) workspace.loadBaseline(session.project, snapshot)
                else error("Task terputus; baseline akhir tidak diketahui. Restore otomatis dinonaktifkan.")
            workspace.restore(session.project, snapshot, baseline)
        }
        mutable.update { it.copy(info = "Snapshot dipulihkan", session = session.copy(threadId = null, snapshot = null, afterHashes = null, baselineStored = false)) }; persist()
    }
    private fun associateTurn(thread: String, turn: String, completed: Boolean) {
        val index = taskMessageIndex ?: return
        mutable.update { state ->
            val session = state.session ?: return@update state
            if (session.id != taskSessionId || session.threadId != thread) return@update state
            state.copy(session = session.copy(messages = session.messages.mapIndexed { at, message ->
                if (at == index || at == index + 1) message.copy(nativeThreadId = thread, nativeTurnId = turn,
                    turnCompleted = completed || message.turnCompleted) else message
            }))
        }
    }
    private suspend fun onEvent(client: RpcClient, event: JsonObject) {
        if (rpc !== client) return
        val method = event["method"]?.jsonPrimitive?.content ?: return
        val params = event["params"] as? JsonObject ?: buildJsonObject {}
        if (method.startsWith("item/") || method.startsWith("turn/")) {
            val session = state.value.session
            val eventThread = params["threadId"]?.jsonPrimitive?.contentOrNull
            val eventTurn = params["turnId"]?.jsonPrimitive?.contentOrNull
                ?: (params["turn"] as? JsonObject)?.get("id")?.jsonPrimitive?.contentOrNull
            val previousTurn = eventTurn != null && session?.messages.orEmpty().take(taskMessageIndex ?: 0)
                .any { it.nativeThreadId == session?.threadId && it.nativeTurnId == eventTurn }
            if (taskSessionId == null || taskSessionId != session?.id || !state.value.busy ||
                (eventThread != null && session?.threadId != null && eventThread != session.threadId) ||
                previousTurn || (eventTurn != null && turnId != null && eventTurn != turnId)) {
                event["id"]?.let { client.reject(it) }; return
            }
        }
        mutable.update { it.copy(lastEvent = System.currentTimeMillis()) }
        if (event["id"] != null) {
            if (method == "item/tool/requestUserInput") {
                mutable.update { it.copy(userInput = NativeChat.questions(event["id"]!!, params)) }; return
            }
            if (method in setOf("item/commandExecution/requestApproval", "item/fileChange/requestApproval")) {
                val detail = params.toString().let { if(apiKey.isEmpty()) it else it.replace(apiKey, "[redacted]") }.take(6000)
                mutable.update { it.copy(approvals = it.approvals + Approval(event["id"]!!, method, detail)) }
            } else client.reject(event["id"]!!)
            return
        }
        when (method) {
            "turn/started" -> {
                val id = (params["turn"] as? JsonObject)?.get("id")?.jsonPrimitive?.contentOrNull ?: return
                turnId = id
                state.value.session?.threadId?.let { associateTurn(it, id, false) }; persist(refreshHistory = false)
            }
            "item/commandExecution/outputDelta", "item/fileChange/outputDelta", "item/plan/delta" -> {
                val id = params["itemId"]?.jsonPrimitive?.content ?: return
                val delta = params["delta"]?.jsonPrimitive?.content.orEmpty().let { if (apiKey.isEmpty()) it else it.replace(apiKey, "[redacted]") }
                mutable.update { it.copy(tools = NativeChat.delta(it.tools, id, delta).map { tool -> tool.copy(output = if (apiKey.isEmpty()) tool.output else tool.output.replace(apiKey, "[redacted]")) }) }
            }
            "item/agentMessage/delta" -> {
                val delta = params["delta"]?.jsonPrimitive?.content.orEmpty()
                streamChars += delta.length
                if (streamChars > 2_000_000) { mutable.update { it.copy(error = "Output melampaui 2 juta karakter; task dihentikan") }; scope.launch { if (rpc === client) disconnect() }; return }
                val previous = state.value.session ?: return
                val messages = previous.messages.toMutableList()
                if (messages.lastOrNull()?.role == "assistant") messages[messages.lastIndex] = messages.last().copy(
                    text = (messages.last().text + delta).let { if (apiKey.isEmpty()) it else it.replace(apiKey, "[redacted]") })
                val candidate = previous.copy(messages = messages)
                if (!SessionCodec.fitsStream(candidate)) { connectionFailure(client, IllegalStateException("Sesi hampir penuh; buat chat baru")); return }
                mutable.update { s ->
                    s.copy(providerLink = LinkState.STREAMING, session = candidate)
                }; checkpoint(client)
            }
            "item/started", "item/completed" -> {
                val item = params["item"] as? JsonObject
                if (item != null) {
                    val sanitized = if (apiKey.isEmpty()) item else Json.parseToJsonElement(item.toString().replace(apiKey, "[redacted]")).jsonObject
                    mutable.update { it.copy(tools = NativeChat.item(it.tools, sanitized)) }
                }
                val kind = item?.get("type")?.jsonPrimitive?.content ?: "activity"
                val status = item?.get("status")?.jsonPrimitive?.content
                // Do not log raw command arguments or output to disk/logcat.
                mutable.update { it.copy(activity = (it.activity + Activity(kind, "$method${status?.let { value -> " · $value" }.orEmpty()}")).takeLast(100),
                    error = if (status == "failed" || status == "declined") "Tool $kind $status. Periksa dukungan sandbox/runtime sebelum melanjutkan." else it.error) }
            }
            "turn/completed" -> {
                watchdog?.cancel(); finishSnapshot()
                val turn = params["turn"] as? JsonObject
                val status = turn?.get("status")?.jsonPrimitive?.content ?: "unknown"
                val id = turn?.get("id")?.jsonPrimitive?.contentOrNull
                completedTurnId = id?.takeIf { status == "completed" }
                if (id != null) state.value.session?.threadId?.let { associateTurn(it, id, status == "completed") }
                turnId = null
                val failed = status == "failed"
                checkpoint?.cancelAndJoin(); checkpoint = null
                mutable.update { s -> s.copy(approvals = emptyList(),
                    providerLink = if (s.providerLink == LinkState.STREAMING) LinkState.CONNECTED else if (failed) LinkState.DISCONNECTED else s.providerLink,
                    session = s.session?.copy(interrupted = status != "completed", draft = if (status == "completed") "" else s.session.draft,
                        messages = s.session.messages.map { it.copy(partial = false) }),
                    error = if (failed) "Task gagal. ${turn?.get("error")?.toString()?.let { raw -> if(apiKey.isEmpty()) raw else raw.replace(apiKey, "[redacted]") }?.take(600).orEmpty()}" else s.error,
                    info = "Task $status. Stop tidak membatalkan perubahan file.") }; persist()
                turnCompleted = true
                if (!turnStartPending) { operation = null; taskSessionId = null; taskSnapshotId = null; mutable.update { it.copy(busy = false) }; host.foreground(false) }
            }
            "error" -> mutable.update { it.copy(info = "Engine melaporkan error; menunggu status akhir task") }
        }
    }
}
