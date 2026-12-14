package app.codingsachet.core

import java.io.*
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import kotlinx.serialization.json.*
import kotlin.test.*

/** Script the external app-server only; the engine, RPC and workspace are real. */
class ScriptedProcess : Process() {
    private val stdout = PipedInputStream(4 * 1024 * 1024)
    private val server = PipedOutputStream(stdout)
    val requests = java.util.concurrent.CopyOnWriteArrayList<JsonObject>()
    var nativeMetadata = false
    var reply: ((ScriptedProcess, JsonObject) -> JsonObject?)? = null
    @Volatile var destroyed = false
    var holdTurn = false
    var holdRevert = false
    var resumeError = false
    var initializeError = false
    var holdMethod: String? = null
    var stderrText = ""
    var failAnswers = false
    var closeEntered: CountDownLatch? = null
    var closeRelease: CountDownLatch? = null
    private val stdin = object : ByteArrayOutputStream() {
        override fun flush() {
            if (size() == 0) return
            val obj = Json.parseToJsonElement(toString("UTF-8").trim()).jsonObject; reset()
            if (failAnswers && obj["method"] == null && obj["result"] != null) throw IOException("answer failed")
            requests += obj
            val method = obj["method"]?.jsonPrimitive?.content ?: return
            if (obj["id"] == null || method == holdMethod || (method == "turn/start" && holdTurn) ||
                (method == "thread/revert" && obj["params"]?.jsonObject?.get("beforeTurnId") != null && holdRevert)) return
            reply?.invoke(this@ScriptedProcess, obj)?.let { response ->
                emit(JsonObject(response + ("id" to obj.getValue("id"))).toString()); return
            }
            val result = when (method) {
                "model/list" -> if (nativeMetadata) """{"data":[{"model":"native","supportedReasoningEfforts":[{"reasoningEffort":"high"}],"defaultReasoningEffort":"high"}]}""" else "{}"
                "collaborationMode/list" -> if (nativeMetadata) """{"data":[{"mode":"plan"},{"mode":"default"}]}""" else "{}"
                "thread/start" -> """{"thread":{"id":"thread-1"}}"""
                "turn/start" -> """{"turn":{"id":"turn-1"}}"""
                "thread/turns/list" -> """{"data":[],"nextCursor":null}"""
                else -> "{}"
            }
            if (method == "initialize" && initializeError) emit("""{"id":${obj["id"]},"error":{"message":"initialization failed"}}""")
            else if (method == "thread/resume" && resumeError) emit("""{"id":${obj["id"]},"error":{"message":"no rollout found for thread id"}}""")
            else emit("""{"id":${obj["id"]},"result":$result}""")
        }
    }
    fun emit(line: String) { synchronized(server) { server.write((line + "\n").toByteArray()); server.flush() } }
    fun endOutput() { server.close() }
    override fun getInputStream(): InputStream = stdout
    override fun getErrorStream(): InputStream = ByteArrayInputStream(stderrText.toByteArray())
    override fun getOutputStream(): OutputStream = stdin
    override fun destroy() { closeEntered?.countDown(); check(closeRelease?.await(5, TimeUnit.SECONDS) != false); destroyed = true; server.close(); stdout.close() }
    override fun destroyForcibly(): Process { destroy(); return this }
    override fun waitFor(): Int = 0
    override fun waitFor(timeout: Long, unit: TimeUnit): Boolean = destroyed
    override fun exitValue(): Int = if (destroyed) 0 else throw IllegalThreadStateException()
}

class TestHost : EngineHost {
    var openedAuthorizationUrl: String? = null
    override fun openAuthorizationUrl(url: String) { openedAuthorizationUrl = url }
    var stderrText = ""
    var maintenance: File? = null
    val runtimeLines = java.util.concurrent.CopyOnWriteArrayList<String>()
    override fun diagnosticStderr(line: String) { runtimeLines += line }
    override fun maintenanceDirectory() = maintenance
    var nativeMetadata = false
    var reply: ((ScriptedProcess, JsonObject) -> JsonObject?)? = null
    override var ready = true
    override val availableBytes = Long.MAX_VALUE
    val saved = linkedMapOf<String, ChatSession>()
    val processes = mutableListOf<ScriptedProcess>()
    val launchedProjects = mutableListOf<File>()
    var launchEntered: CountDownLatch? = null
    var launchRelease: CountDownLatch? = null
    var holdTurn = false
    var holdRevert = false
    var failSave = false
    var resumeError = false
    var initializeError = false
    var holdMethod: String? = null
    var store: SessionStore? = null
    var closeEntered: CountDownLatch? = null
    var closeRelease: CountDownLatch? = null
    var saves = 0
    var installCalls = 0
    var installFailure: IOException? = null
    var installGate: CompletableDeferred<Unit>? = null
    var installCancelled = false
    var toolsInstallCalls = 0
    var blockToolsInstall = false
    var failToolsOutput = false
    var toolsProcess: Process? = null
    var toolsTerminationCalls = 0
    var sessionTerminationCalls = 0
    var workspaceAccessCalls = 0
    var recoveryCalls = 0
    var recoveryFailure: IOException? = null
    override suspend fun recoverRuntimeAccess() {
        recoveryCalls++
        recoveryFailure?.let { throw it }
    }
    var workspaceAccessFailure: IOException? = null
    var workspaceAccessObserver: ((String) -> Unit)? = null
    var toolsLaunchEntered: CountDownLatch? = null
    var toolsLaunchRelease: CountDownLatch? = null
    var toolsCommand: List<String>? = null
    var runtimeAccess = RuntimeAccess()
    var runtimeAccessCalls = 0
    var accessAtLaunch: RuntimeAccess? = null
    var accessAfterLaunch: RuntimeAccess? = null
    var saveEntered: CompletableDeferred<Unit>? = null
    var saveRelease: CompletableDeferred<Unit>? = null
    var foreground = false
    val workEvents = mutableListOf<Boolean>()
    val turnEvents = java.util.concurrent.CopyOnWriteArrayList<JsonObject>()
    override fun turnDiagnostic(metadata: JsonObject) { turnEvents += metadata }
    val providerSaves = mutableListOf<Pair<Provider, String>>()
    var providerFailure: IOException? = null
    override suspend fun provider(): Pair<Provider, String> {
        providerSaves.lastOrNull()?.let { return it }
        providerFailure?.let { throw it }
        return Provider(model = "test") to "test-key"
    }
    override suspend fun saveProvider(provider: Provider, key: String) { providerSaves += provider to key }
    var savedIntegrations = IntegrationConfig()
        private set
    override suspend fun integrations() = savedIntegrations
    override suspend fun saveIntegrations(config: IntegrationConfig, searchKey: String?) { savedIntegrations = config }
    override suspend fun models(provider: Provider, key: String) = listOf("test")
    override suspend fun save(session: ChatSession) {
        saveEntered?.complete(Unit); saveRelease?.await()
        if (failSave) throw IOException("disk full")
        store?.save(session)
        require(Json.encodeToString(ChatSession.serializer(), session).toByteArray().size <= 8 * 1024 * 1024)
        saved[session.id] = session; saves++
    }
    override suspend fun history() = saved.values.toList().reversed()
    override suspend fun deleteSession(id: String) { saved.remove(id) }
    override suspend fun snapshotReferences() = saved.values.mapNotNull { it.snapshot }.toSet()
    var health: RuntimeHealth? = RuntimeHealth(true, false, sandboxReason = "Operation not permitted")
    var inspectGate: CompletableDeferred<Unit>? = null
    var inspectEntered = false
    override suspend fun inspectRuntime(): RuntimeHealth? {
        inspectEntered = true
        inspectGate?.await()
        return health
    }
    var installerTerminal: RuntimeSetupProgress? = null
    override suspend fun prepareRuntimeAccess(retryRoot: Boolean): RuntimeAccess {
        runtimeAccessCalls++
        return runtimeAccess
    }
    override fun currentRuntimeAccess(): RuntimeAccess = accessAfterLaunch ?: runtimeAccess
    override suspend fun install(progress: (RuntimeSetupProgress) -> Unit, repair: Boolean) {
        installCalls++
        progress(RuntimeSetupProgress(RuntimeSetupStage.Acquiring, "rootfs.bin", 50, 100))
        installerTerminal?.let(progress)
        try { installGate?.await() }
        catch (e: CancellationException) { installCancelled = true; throw e }
        installFailure?.let { throw it }
        ready = true
    }
    override fun foreground(active: Boolean) { foreground = true; workEvents += active }
    override fun stopService() { foreground = false; workEvents += false }
    override fun launch(project: File, provider: Provider, key: String, command: List<String>): Process {
        accessAtLaunch = runtimeAccess
        accessAfterLaunch?.let { runtimeAccess = it }
        if (command.firstOrNull() == "/bin/sh") {
            toolsInstallCalls++
            toolsCommand = command
            toolsLaunchEntered?.countDown()
            toolsLaunchRelease?.await(5, TimeUnit.SECONDS)
            return if (blockToolsInstall) BlockingToolProcess().also { toolsProcess = it }
            else if (failToolsOutput) FailingToolProcess().also { toolsProcess = it }
            else CompletedProcess().also { toolsProcess = it }
        }
        launchEntered?.countDown(); check(launchRelease?.await(5, TimeUnit.SECONDS) != false)
        launchedProjects += project
        return ScriptedProcess().also { it.stderrText = stderrText; it.reply = reply; it.holdRevert = holdRevert; it.nativeMetadata = nativeMetadata; it.holdTurn = holdTurn; it.resumeError = resumeError; it.initializeError = initializeError; it.holdMethod = holdMethod; it.closeEntered = closeEntered; it.closeRelease = closeRelease; processes += it }
    }
    override fun terminateProcess(process: Process) {
        sessionTerminationCalls++
        if (process === toolsProcess) toolsTerminationCalls++
        process.destroyForcibly()
    }
    override suspend fun prepareWorkspaceAccess(project: String) {
        workspaceAccessCalls++
        workspaceAccessObserver?.invoke(project)
        workspaceAccessFailure?.let { throw it }
    }
}

private class CompletedProcess : Process() {
    override fun getOutputStream(): OutputStream = ByteArrayOutputStream()
    override fun getInputStream(): InputStream = ByteArrayInputStream(byteArrayOf())
    override fun getErrorStream(): InputStream = ByteArrayInputStream(byteArrayOf())
    override fun waitFor(): Int = 0
    override fun waitFor(timeout: Long, unit: TimeUnit): Boolean = true
    override fun exitValue(): Int = 0
    override fun destroy() = Unit
}

private class FailingToolProcess : Process() {
    private var destroyed = false
    override fun getOutputStream(): OutputStream = ByteArrayOutputStream()
    override fun getInputStream(): InputStream = object : InputStream() {
        override fun read(): Int = throw IOException("simulated stream failure")
    }
    override fun getErrorStream(): InputStream = ByteArrayInputStream(byteArrayOf())
    override fun waitFor(): Int = if (destroyed) 143 else 0
    override fun waitFor(timeout: Long, unit: TimeUnit): Boolean = destroyed
    override fun exitValue(): Int = if (destroyed) 143 else 0
    override fun destroy() { destroyed = true }
}

private class BlockingToolProcess : Process() {
    private val monitor = Object()
    val started = CountDownLatch(1)
    @Volatile var destroyed = false
        private set
    @Volatile var stoppedWhileReading = false
        private set
    @Volatile private var readFinished = false
    private val output = object : InputStream() {
        override fun read(): Int = synchronized(monitor) {
            started.countDown()
            if (!destroyed) monitor.wait(2_000)
            readFinished = true
            -1
        }
    }
    override fun getOutputStream(): OutputStream = ByteArrayOutputStream()
    override fun getInputStream(): InputStream = output
    override fun getErrorStream(): InputStream = ByteArrayInputStream(byteArrayOf())
    override fun waitFor(): Int = if (destroyed) 143 else 0
    override fun waitFor(timeout: Long, unit: TimeUnit): Boolean = destroyed
    override fun exitValue(): Int = if (destroyed) 143 else throw IllegalThreadStateException()
    override fun destroy() { synchronized(monitor) { if (!readFinished) stoppedWhileReading = true; destroyed = true; monitor.notifyAll() } }
}

suspend fun waitForCondition(timeoutMs: Long = 5_000, test: () -> Boolean) = withTimeout(timeoutMs) { while (!test()) delay(5) }

class EngineTest {
    @Test fun installerReadyWaitsForFinalInspection() = fixture(createProject = false, prepare = {
        it.ready = false
        it.inspectGate = CompletableDeferred()
        it.installerTerminal = RuntimeSetupProgress(RuntimeSetupStage.Ready)
    }) { engine, host, _ ->
        waitForCondition { host.inspectEntered }
        assertEquals(RuntimeSetupStage.CheckingTools, engine.state.value.runtimeSetup?.stage)
        assertTrue(engine.state.value.runtimeSetupActive)
        host.inspectGate!!.complete(Unit)
        waitForCondition { !engine.state.value.runtimeSetupActive }
        assertEquals(RuntimeSetupStage.Ready, engine.state.value.runtimeSetup?.stage)
    }

    @Test fun failedInstallEmitsOnlySanitizedReason() = fixture(createProject = false, prepare = {
        it.ready = false
        it.installGate = CompletableDeferred()
        it.installFailure = IOException("network test-key")
        it.installerTerminal = RuntimeSetupProgress(RuntimeSetupStage.Failed, reason = "network test-key")
    }) { engine, host, _ ->
        waitForCondition { host.installCalls == 1 }
        assertFalse(engine.state.value.runtimeSetup?.reason.orEmpty().contains("test-key"))
        host.installGate!!.complete(Unit)
        waitForCondition { !engine.state.value.runtimeSetupActive }
        assertEquals("network [redacted]", engine.state.value.runtimeSetup?.reason)
        assertNull(engine.state.value.error)
    }

    @Test fun startupRecoveryContinuesMissingInstallOnce() = fixture(createProject = false, prepare = {
        it.ready = false
        it.recoveryFailure = IOException("Root recovery pending")
    }) { engine, host, _ ->
        waitForCondition { !engine.state.value.loading }
        assertEquals(StartupIssue.RuntimeAccess, engine.state.value.startupIssue)
        assertEquals(0, host.installCalls)
        host.recoveryFailure = null
        engine.refreshRuntimeAccess(true)
        engine.refreshRuntimeAccess()
        assertEquals(1, host.installCalls)
        assertNull(engine.state.value.startupIssue)
    }

    @Test fun settingsFailureRetriesWithoutRootPrompt() = fixture(createProject = false, prepare = {
        it.ready = false
        it.providerFailure = IOException("storage unavailable")
    }) { engine, host, _ ->
        waitForCondition { !engine.state.value.loading }
        assertEquals(StartupIssue.Settings, engine.state.value.startupIssue)
        assertEquals(0, host.installCalls)
        host.providerFailure = null
        engine.refreshRuntimeAccess()
        assertEquals(1, host.installCalls)
    }

    @Test fun retryOnlyFromTerminalState() = fixture(createProject = false, prepare = {
        it.ready = false
        it.installFailure = IOException("offline")
    }) { engine, host, _ ->
        waitForCondition { engine.state.value.runtimeSetup?.stage == RuntimeSetupStage.Failed && !engine.state.value.runtimeSetupActive }
        assertEquals(1, host.installCalls)
        host.installFailure = null
        host.installGate = CompletableDeferred()
        val retry = launch { engine.retryRuntimeSetup() }
        waitForCondition { host.installCalls == 2 }
        engine.retryRuntimeSetup()
        host.installGate!!.complete(Unit)
        retry.join()
        engine.retryRuntimeSetup()
        assertEquals(2, host.installCalls)
        assertEquals(RuntimeSetupStage.Ready, engine.state.value.runtimeSetup?.stage)
    }

    @Test fun explicitRootRetryRecoversStartupAndLoadsSettingsWithoutReinstall() = fixture(
        createProject = false, prepare = { it.recoveryFailure = IOException("Root recovery pending") }
    ) { engine, host, _ ->
        waitForCondition { !engine.state.value.loading }
        host.recoveryFailure = null
        engine.refreshRuntimeAccess(true)
        assertTrue(engine.state.value.configured)
        assertNull(engine.state.value.error)
        assertEquals(2, host.recoveryCalls)
        assertEquals(0, host.installCalls)
    }
    @Test fun failedRootRecoveryBlocksStartupReadinessAndAutomaticInstallation() = fixture(
        createProject = false, prepare = { it.ready = false; it.recoveryFailure = IOException("Root recovery pending") }
    ) { engine, host, _ ->
        waitForCondition { !engine.state.value.loading }
        assertEquals(1, host.recoveryCalls)
        assertEquals(0, host.installCalls)
        assertFalse(engine.state.value.runtimeReady)
        assertTrue(engine.state.value.error.orEmpty().contains("Root recovery pending"))
    }

    @Test fun workspaceAccessIsPreparedBeforeSnapshotAndTurnDispatch() {
        val workspaceEvents = mutableListOf<String>()
        fixture(workspace = { dir -> object : Workspace(File(dir, "projects"), File(dir, "snapshots")) {
            override fun snapshot(project: String): String { workspaceEvents += "snapshot"; return super.snapshot(project) }
        } }) { engine, host, _ ->
            host.workspaceAccessObserver = {
                workspaceEvents += "access"
                if ("snapshot" !in workspaceEvents) {
                    assertTrue(host.processes.isEmpty(), "workspace access must precede runtime launch")
                }
            }
            engine.send("hello")
            assertEquals(listOf("access", "snapshot"), workspaceEvents)
            assertEquals(1, host.workspaceAccessCalls)
        }
    }

    @Test fun workspaceAccessFailurePreventsWorkspaceReadsAndRuntimeLaunch() {
        val workspaceEvents = mutableListOf<String>()
        fixture(workspace = { dir -> object : Workspace(File(dir, "projects"), File(dir, "snapshots")) {
            override fun snapshot(project: String): String { workspaceEvents += "snapshot"; return super.snapshot(project) }
        } }) { engine, host, _ ->
            host.workspaceAccessFailure = IOException("ownership sync failed")
            host.workspaceAccessObserver = { workspaceEvents += "access" }
            engine.send("must not run")
            assertEquals(listOf("access"), workspaceEvents)
            assertTrue(host.processes.isEmpty())
            assertTrue(engine.state.value.error.orEmpty().contains("ownership sync failed"))
        }
    }

    @Test fun sessionTransportUsesHostTerminatorForDisconnect() = fixture { engine, host, _ ->
        engine.connect()
        assertEquals(0, host.sessionTerminationCalls)
        engine.disconnect()
        assertEquals(1, host.sessionTerminationCalls)
    }
    @Test fun runtimeAccessReflectsRootOnlyAfterTheLauncherHandshake() = fixture(prepare = {
        it.runtimeAccess = RuntimeAccess(RuntimePrivilege.APP_UID, RootStatus.GRANTED, "grant available")
        it.accessAfterLaunch = RuntimeAccess(RuntimePrivilege.ROOT, RootStatus.GRANTED, "root session verified")
    }) { engine, _, _ ->
        engine.connect()
        assertEquals(RuntimePrivilege.ROOT, engine.state.value.runtimeAccess.privilege)
    }
    @Test fun eachTaskRecordsActualLaunchPrivilegeInsteadOfAvailableGrant() = fixture(prepare = {
        it.runtimeAccess = RuntimeAccess(RuntimePrivilege.APP_UID, RootStatus.GRANTED)
    }) { engine, host, _ ->
        for (privilege in listOf(RuntimePrivilege.APP_UID, RuntimePrivilege.ROOT)) {
            host.accessAfterLaunch = RuntimeAccess(privilege, RootStatus.GRANTED)
            engine.send("run id")
            val process = host.processes.last()
            val activeId = engine.state.value.activeAssistantMessageId
            assertEquals(engine.state.value.session!!.messages.last().localId, activeId)
            assertFalse(activeId.isNullOrBlank())
            process.emit("""{"method":"item/started","params":{"item":{"id":"command","type":"commandExecution","command":"id"}}}""")
            waitForCondition { engine.state.value.tools.any { it.id == "command" } }
            assertEquals(privilege, engine.state.value.tools.single().executionPrivilege)
            host.runtimeAccess = RuntimeAccess(RuntimePrivilege.APP_UID, RootStatus.DENIED)
            process.emit("""{"method":"item/completed","params":{"item":{"id":"command","type":"commandExecution","status":"completed"}}}""")
            waitForCondition { engine.state.value.tools.single().status == "completed" }
            assertEquals(privilege, engine.state.value.tools.single().executionPrivilege)
            process.emit("""{"method":"turn/completed","params":{"turn":{"status":"completed"}}}""")
            waitForCondition { !engine.state.value.busy }
            assertNull(engine.state.value.activeAssistantMessageId)
            engine.disconnect()
        }
    }
    @Test fun runtimeStderrReachesDiagnosticsWithoutLosingFinalUnterminatedLine() = fixture(prepare = {
        it.stderrText = "bwrap: Operation not permitted\nfinal failure"
    }) { engine, host, _ ->
        engine.connect()
        waitForCondition { host.runtimeLines.size == 2 }
        assertEquals(listOf("bwrap: Operation not permitted", "final failure"), host.runtimeLines.toList())
    }
    @Test fun missingRuntimeInstallsWithoutProjectAndNeverStartsPackageManager() = fixture(
        createProject = false,
        prepare = { host ->
            host.ready = false
            host.saved["existing"] = ChatSession("existing", "demo")
        },
    ) { engine, host, _ ->
        waitForCondition { !engine.state.value.loading && !engine.state.value.busy }
        assertEquals(1, host.installCalls)
        assertEquals(0, host.toolsInstallCalls)
        assertTrue(engine.state.value.runtimeReady)
        assertTrue(engine.state.value.runtimeHealth?.toolsReady == true)
        assertFalse(engine.state.value.runtimeHealth!!.sandboxReady)
        assertNull(host.toolsCommand)
    }

    @Test fun readyRuntimeStartupDoesNotReacquireResources() = fixture(
        createProject = false,
        prepare = { host ->
            host.ready = true
            host.saved["existing"] = ChatSession("existing", "demo")
        },
    ) { engine, host, _ ->
        waitForCondition { !engine.state.value.loading }
        assertEquals(0, host.installCalls)
        assertEquals(0, host.toolsInstallCalls)
    }

    @Test fun repairCancellationUsesSameResourceInstallationOperation() = fixture(
        createProject = false,
        prepare = { host ->
            host.ready = true
            host.installGate = CompletableDeferred()
        },
    ) { engine, host, _ ->
        waitForCondition { !engine.state.value.loading }
        val repair = launch { engine.setupTools() }
        waitForCondition { host.installCalls == 1 }
        engine.stop()
        repair.join()
        waitForCondition { !engine.state.value.busy }
        assertTrue(host.installCancelled)
        assertEquals(0, host.toolsInstallCalls)
    }

    @Test fun stopCancelsCancellableRuntimeInstallation() = fixture(
        createProject = false,
        prepare = { host ->
            host.ready = false
            host.installGate = CompletableDeferred()
        },
    ) { engine, host, _ ->
        waitForCondition { host.installCalls == 1 && engine.state.value.busy }
        engine.stop()
        waitForCondition { !engine.state.value.busy }
        assertTrue(host.installCancelled)
        assertFalse(engine.state.value.runtimeReady)
        assertNull(engine.state.value.error)
    }

    @Test fun unknownHealthCannotReportSuccessfulSetup() = fixture { engine, host, _ ->
        host.health = null
        assertFailsWith<IllegalStateException> { engine.setupTools() }
        assertEquals(0, host.toolsInstallCalls)
        assertEquals(RuntimeSetupStage.Failed, engine.state.value.runtimeSetup?.stage)
    }

    @Test fun startupInstallFailureIsVisibleAndCanBeRetriedWithoutDuplicateInstall() = fixture(
        createProject = false,
        prepare = { host ->
            host.ready = false
            host.installFailure = IOException("network unavailable")
            host.installGate = CompletableDeferred()
        },
    ) { engine, host, _ ->
        waitForCondition { host.installCalls == 1 && engine.state.value.busy }
        assertFailsWith<IllegalStateException> { engine.install() }
        host.installGate!!.complete(Unit)
        waitForCondition { !engine.state.value.loading && !engine.state.value.busy }
        assertEquals(1, host.installCalls)
        assertFalse(engine.state.value.runtimeReady)
        assertNull(engine.state.value.error, "Setup errors belong in the runtime panel, not the chat transcript")
        assertTrue(engine.state.value.runtimeSetup?.reason.orEmpty().contains("network unavailable"))

        host.installFailure = null
        engine.clearError()
        engine.install()
        assertEquals(2, host.installCalls)
        assertTrue(engine.state.value.runtimeReady)
        assertEquals(RuntimeSetupStage.Ready, engine.state.value.runtimeSetup?.stage)
        assertEquals(0, host.toolsInstallCalls)
    }

    @Test fun discoveryLoadingIsIndependentAndDisconnectCancelsIt() = fixture { engine, host, _ ->
        host.holdMethod = "model/list"
        val discovery = launch { engine.discoverNative() }
        waitForCondition { host.processes.firstOrNull()?.requests?.any { it["method"]?.jsonPrimitive?.content == "model/list" } == true }
        try {
            assertTrue(engine.state.value.metadataLoading)
            assertFalse(engine.state.value.busy)
        } finally { engine.disconnect(); discovery.cancelAndJoin() }
        assertFalse(engine.state.value.metadataLoading)
    }
    @Test fun sendingRemainsAvailableDuringMetadataDiscovery() = fixture { engine, host, _ ->
        host.holdMethod = "model/list"
        val discovery = launch { engine.discoverNative() }
        waitForCondition { host.processes.firstOrNull()?.requests?.any { it["method"]?.jsonPrimitive?.content == "model/list" } == true }
        val sending = async { runCatching { engine.send("send while models load") } }
        try {
            waitForCondition { engine.state.value.busy }
            assertTrue(engine.state.value.metadataLoading)
        } finally {
            engine.disconnect()
            discovery.cancelAndJoin()
            sending.cancelAndJoin()
        }
    }
    @Test fun discoveryFailureClearsMetadataLoading() = fixture { engine, host, _ ->
        host.initializeError = true
        assertFails { engine.discoverNative() }
        waitForCondition { host.processes.singleOrNull()?.destroyed == true }
        assertFalse(engine.state.value.metadataLoading)
        assertFalse(engine.state.value.busy)
    }
    @Test fun nativeSelectionSurvivesReconnectAndReachesTurnPayload() = fixture { engine, host, _ ->
        host.nativeMetadata = true
        engine.discoverNative()
        assertEquals(listOf("high"), engine.state.value.nativeModels.single().efforts)
        engine.selectNative("native", "high", "plan")
        engine.disconnect()
        engine.send("Plan this change")
        val request = host.processes.last().requests.single { it["method"]?.jsonPrimitive?.content == "turn/start" }["params"]!!.jsonObject
        assertEquals("native", request["model"]!!.jsonPrimitive.content)
        assertEquals("high", request["effort"]!!.jsonPrimitive.content)
        assertEquals("plan", request["collaborationMode"]!!.jsonObject["mode"]!!.jsonPrimitive.content)
        assertEquals(JsonNull, request["collaborationMode"]!!.jsonObject["settings"]!!.jsonObject["developer_instructions"])
    }
    @Test fun newAndResumedThreadsUseFullAccess() = fixture { engine, host, _ ->
        engine.send("new thread")
        var process = host.processes.last()
        var start = process.requests.single { it["method"]?.jsonPrimitive?.content == "thread/start" }["params"]!!.jsonObject
        var turn = process.requests.single { it["method"]?.jsonPrimitive?.content == "turn/start" }["params"]!!.jsonObject
        assertEquals("never", start["approvalPolicy"]?.jsonPrimitive?.content)
        assertEquals("danger-full-access", start["sandbox"]?.jsonPrimitive?.content)
        assertEquals("never", turn["approvalPolicy"]?.jsonPrimitive?.content)
        assertEquals("dangerFullAccess", turn["sandboxPolicy"]?.jsonObject?.get("type")?.jsonPrimitive?.content)
        process.emit("""{"method":"turn/completed","params":{"turn":{"status":"completed"}}}""")
        waitForCondition { !engine.state.value.busy }

        val existing = ChatSession("legacy-thread", "demo", threadId = "thread-legacy")
        host.saved[existing.id] = existing
        engine.select(existing)
        engine.send("resume legacy", verification = true)
        process = host.processes.last()
        val resume = process.requests.single { it["method"]?.jsonPrimitive?.content == "thread/resume" }["params"]!!.jsonObject
        turn = process.requests.last { it["method"]?.jsonPrimitive?.content == "turn/start" }["params"]!!.jsonObject
        assertEquals("never", resume["approvalPolicy"]?.jsonPrimitive?.content)
        assertEquals("danger-full-access", resume["sandbox"]?.jsonPrimitive?.content)
        assertEquals("never", turn["approvalPolicy"]?.jsonPrimitive?.content)
        assertEquals("dangerFullAccess", turn["sandboxPolicy"]?.jsonObject?.get("type")?.jsonPrimitive?.content)
    }
    @Test fun editResendUsesFullAccess() = fixture(prepare = { host ->
        host.reply = { _, request -> when (request["method"]?.jsonPrimitive?.content) {
            "thread/turns/list" -> buildJsonObject { put("result", buildJsonObject {
                putJsonArray("data") { addJsonObject { put("id", "turn-0"); put("status", "completed") } }
                put("nextCursor", JsonNull)
            }) }
            "thread/revert" -> buildJsonObject { put("result", buildJsonObject {
                put("thread", buildJsonObject { put("id", "thread-legacy") })
            }) }
            else -> null
        } }
    }) { engine, host, _ ->
        val existing = ChatSession("legacy-thread", "demo", threadId = "thread-legacy", messages = listOf(
            Message("user", "old prompt", nativeTurnId = "turn-0", nativeThreadId = "thread-legacy", turnCompleted = true)
        ))
        host.saved[existing.id] = existing
        engine.select(existing)
        engine.editAndResend(0, "edited prompt", confirmed = true)
        val process = host.processes.last()
        val resumes = process.requests.filter { it["method"]?.jsonPrimitive?.content == "thread/resume" }
        assertEquals(2, resumes.size)
        resumes.forEach { request ->
            val params = request["params"]!!.jsonObject
            assertEquals("never", params["approvalPolicy"]?.jsonPrimitive?.content)
            assertEquals("danger-full-access", params["sandbox"]?.jsonPrimitive?.content)
        }
        val turn = process.requests.single { it["method"]?.jsonPrimitive?.content == "turn/start" }["params"]!!.jsonObject
        assertEquals("never", turn["approvalPolicy"]?.jsonPrimitive?.content)
        assertEquals("dangerFullAccess", turn["sandboxPolicy"]?.jsonObject?.get("type")?.jsonPrimitive?.content)
    }
    @Test fun planAndVerificationTurnsKeepFullAccess() = fixture(prepare = { it.nativeMetadata = true }) { engine, host, _ ->
        engine.discoverNative()
        engine.selectNative("native", "high", "plan")
        engine.send("plan mode", verification = true)
        var process = host.processes.last()
        var turn = process.requests.single { it["method"]?.jsonPrimitive?.content == "turn/start" }["params"]!!.jsonObject
        assertEquals("never", turn["approvalPolicy"]?.jsonPrimitive?.content)
        assertEquals("dangerFullAccess", turn["sandboxPolicy"]?.jsonObject?.get("type")?.jsonPrimitive?.content)
        assertEquals("plan", turn["collaborationMode"]?.jsonObject?.get("mode")?.jsonPrimitive?.content)
        process.emit("""{"method":"turn/completed","params":{"turn":{"status":"completed"}}}""")
        waitForCondition { !engine.state.value.busy }
        engine.send("plan mode without verification", verification = false)
        process = host.processes.last()
        turn = process.requests.last { it["method"]?.jsonPrimitive?.content == "turn/start" }["params"]!!.jsonObject
        assertEquals("never", turn["approvalPolicy"]?.jsonPrimitive?.content)
        assertEquals("dangerFullAccess", turn["sandboxPolicy"]?.jsonObject?.get("type")?.jsonPrimitive?.content)
        assertEquals("plan", turn["collaborationMode"]?.jsonObject?.get("mode")?.jsonPrimitive?.content)
    }
    @Test fun reasoningSummaryRedactsCredentialsSplitAcrossDeltas() = fixture { engine, host, _ ->
        engine.send("hello")
        val process = host.processes.single()
        for (delta in listOf("prefix test-", "key suffix")) {
            process.emit(buildJsonObject { put("method", "item/reasoning/summaryTextDelta"); putJsonObject("params") {
                put("itemId", "r"); put("summaryIndex", 0); put("delta", delta)
            } }.toString())
        }
        process.emit("""{"method":"item/agentMessage/delta","params":{"delta":"barrier"}}""")
        waitForCondition { engine.state.value.turnProgress.phase == TurnPhase.Answering }
        assertEquals("prefix [redacted] suffix", engine.state.value.turnProgress.reasoningSummary)
    }
    @Test fun reasoningSummaryIsTransientBoundedAndIndependentFromAnswer() = fixture { engine, host, _ ->
        engine.send("hello")
        val process = host.processes.single()
        assertEquals(TurnPhase.Waiting, engine.state.value.turnProgress.phase)
        process.emit("""{"method":"item/reasoning/summaryTextDelta","params":{"itemId":"r","summaryIndex":1,"delta":"second"}}""")
        waitForCondition { engine.state.value.turnProgress.reasoningSummary == "second" }
        process.emit("""{"method":"item/reasoning/summaryPartAdded","params":{"itemId":"r","summaryIndex":1}}""")
        process.emit("""{"method":"item/reasoning/summaryTextDelta","params":{"itemId":"r","summaryIndex":0,"delta":"first"}}""")
        process.emit("""{"method":"item/reasoning/textDelta","params":{"itemId":"r","delta":"PRIVATE_REASONING"}}""")
        process.emit("""{"method":"item/agentMessage/delta","params":{"delta":"answer"}}""")
        waitForCondition { engine.state.value.turnProgress.phase == TurnPhase.Answering }
        assertEquals("first\n\nsecond", engine.state.value.turnProgress.reasoningSummary)
        assertFalse(engine.state.value.session!!.messages.any { it.text.contains("first") || it.text.contains("PRIVATE_REASONING") })
        val summaryBefore = engine.state.value.turnProgress.reasoningSummary
        process.emit("""{"method":"item/reasoning/summaryTextDelta","params":{"threadId":"stale","itemId":"r","summaryIndex":0,"delta":"STALE"}}""")
        process.emit("""{"method":"item/started","params":{"item":{"id":"cmd","type":"commandExecution","command":"ls"}}}""")
        waitForCondition { engine.state.value.turnProgress.phase == TurnPhase.Working }
        assertEquals(summaryBefore, engine.state.value.turnProgress.reasoningSummary)
        process.emit("""{"method":"item/started","params":{"item":{"id":"other","type":"commandExecution","command":"pwd"}}}""")
        process.emit("""{"method":"item/completed","params":{"item":{"id":"cmd","type":"commandExecution"}}}""")
        waitForCondition { engine.state.value.tools.any { it.id == "cmd" && it.status == "completed" } }
        assertEquals(TurnPhase.Working, engine.state.value.turnProgress.phase)
        process.emit(buildJsonObject { put("method", "item/reasoning/summaryTextDelta"); putJsonObject("params") {
            put("itemId", "r"); put("summaryIndex", 1); put("delta", "😀".repeat(6000))
        } }.toString())
        waitForCondition { engine.state.value.turnProgress.reasoningSummary.endsWith("[dipotong]") }
        assertTrue(engine.state.value.turnProgress.reasoningSummary.toByteArray(Charsets.UTF_8).size <= 16 * 1024)
        assertFalse(engine.state.value.turnProgress.reasoningSummary.contains('\uFFFD'))
        process.emit("""{"method":"turn/completed","params":{"turn":{"status":"completed"}}}""")
        waitForCondition { !engine.state.value.busy }
        assertEquals(TurnProgress(), engine.state.value.turnProgress)
        process.emit("""{"method":"item/reasoning/summaryTextDelta","params":{"itemId":"r","summaryIndex":0,"delta":"late"}}""")
        engine.disconnect()
        assertEquals(TurnProgress(), engine.state.value.turnProgress)
    }
    @Test fun stoppingOrNativeErrorClearsSummaryBeforeTerminalEvent() = fixture { engine, host, _ ->
        engine.send("hello")
        val process = host.processes.single()
        val event = """{"method":"item/reasoning/summaryTextDelta","params":{"itemId":"r","summaryIndex":0,"delta":"summary"}}"""
        process.emit(event)
        waitForCondition { engine.state.value.turnProgress.phase == TurnPhase.Thinking }
        process.emit("""{"method":"error","params":{"error":{"message":"failed"}}}""")
        waitForCondition { engine.state.value.error != null }
        assertEquals(TurnProgress(), engine.state.value.turnProgress)
        process.emit(event)
        process.emit("""{"method":"item/agentMessage/delta","params":{"delta":"after error"}}""")
        waitForCondition { engine.state.value.session!!.messages.last().text.contains("after error") }
        assertEquals(TurnProgress(), engine.state.value.turnProgress)
        assertFalse(host.saved.values.toString().contains("summary"))
        assertFalse(host.turnEvents.toString().contains("summary"))
        engine.disconnect()
        engine.send("again")
        host.processes.last().emit(event)
        waitForCondition { engine.state.value.turnProgress.phase == TurnPhase.Thinking }
        engine.stop()
        assertEquals(TurnProgress(), engine.state.value.turnProgress)
    }
    @Test fun nativeQuestionsAndToolEventsUseActualRpcEnvelopes() = fixture { engine, host, _ ->
        engine.send("hello")
        val process = host.processes.single()
        process.emit("""{"method":"item/started","params":{"item":{"id":"cmd","type":"commandExecution","command":"ls","status":"inProgress"}}}""")
        process.emit("""{"method":"item/commandExecution/outputDelta","params":{"itemId":"cmd","delta":"files"}}""")
        process.emit("""{"id":"question","method":"item/tool/requestUserInput","params":{"questions":[{"id":"q","header":"Scope","question":"Which?","options":[{"label":"Small","description":"One file"}]}]}}""")
        waitForCondition { engine.state.value.userInput != null }
        assertEquals("files", engine.state.value.tools.single().output)
        val input = engine.state.value.userInput!!
        process.failAnswers = true
        assertFails { engine.answerNative(input, mapOf("q" to "Small")) }
        assertSame(input, engine.state.value.userInput)
        process.failAnswers = false
        engine.answerNative(input, mapOf("q" to "Small"))
        val answer = process.requests.single { it["id"]?.jsonPrimitive?.content == "question" }
        assertEquals(NativeChat.answers(mapOf("q" to "Small")), answer["result"])
        assertNull(engine.state.value.userInput)
        assertFails { engine.answerNative(input, mapOf("q" to "Small")) }
        process.emit("""{"id":"unanswered","method":"item/tool/requestUserInput","params":{"questions":[{"id":"q","question":"Still active?"}]}}""")
        waitForCondition { engine.state.value.userInput != null }
        process.emit("""{"method":"turn/completed","params":{"turn":{"status":"completed"}}}""")
        waitForCondition { !engine.state.value.busy }
        assertNull(engine.state.value.userInput)
    }
    @Test fun legacyApprovalParserRemainsAvailableForUiCompatibility() {
        val policy = Json.parseToJsonElement("""{"acceptWithExecpolicyAmendment":{"execpolicy_amendment":["git","status"]}}""")
        val approval = Approval.from(JsonPrimitive("first"), "item/commandExecution/requestApproval",
            buildJsonObject { put("command", "git status"); put("availableDecisions", buildJsonArray { add(policy); add("cancel") }) })
        assertEquals(listOf(policy, JsonPrimitive("cancel")), approval.actions.map { it.payload })
    }
    @Test fun compatibleToolApprovalsAreAnsweredWithoutOverlayOrTranscript() = fixture { engine, host, _ ->
        engine.send("hello")
        val process = host.processes.single()
        val initialMessages = engine.state.value.session!!.messages
        process.emit("""{"id":"command","method":"item/commandExecution/requestApproval","params":{"threadId":"thread-1","turnId":"turn-1","command":"rg --files"}}""")
        process.emit("""{"id":9,"method":"item/fileChange/requestApproval","params":{"threadId":"thread-1","turnId":"turn-1"}}""")
        process.emit("""{"id":"permission","method":"item/permissions/requestApproval","params":{"threadId":"thread-1","turnId":"turn-1","permissions":{"network":{"enabled":true}}}}""")
        waitForCondition { process.requests.count { it["result"] != null } == 3 }
        assertTrue(engine.state.value.approvals.isEmpty())
        assertEquals(initialMessages, engine.state.value.session!!.messages)
        assertEquals(JsonPrimitive("command"), process.requests.single { it["id"] == JsonPrimitive("command") }["id"])
        assertEquals(JsonPrimitive(9), process.requests.single { it["id"] == JsonPrimitive(9) }["id"])
        assertEquals(buildJsonObject { put("decision", "accept") }, process.requests.single { it["id"] == JsonPrimitive("command") }["result"])
        assertEquals(buildJsonObject { put("decision", "accept") }, process.requests.single { it["id"] == JsonPrimitive(9) }["result"])
        assertEquals(buildJsonObject { put("permissions", buildJsonObject { put("network", buildJsonObject { put("enabled", true) }) }); put("scope", "session") },
            process.requests.single { it["id"] == JsonPrimitive("permission") }["result"])
    }
    @Test fun duplicateApprovalIdsAreAnsweredAtMostOncePerTurnAndCanBeReusedAfterReconnect() = fixture { engine, host, _ ->
        engine.send("hello")
        val first = host.processes.single()
        val request = """{"id":"same","method":"item/fileChange/requestApproval","params":{"threadId":"thread-1","turnId":"turn-1"}}"""
        first.emit(request); first.emit(request)
        waitForCondition { first.requests.count { it["id"] == JsonPrimitive("same") && it["result"] != null } == 1 }
        delay(30)
        assertEquals(1, first.requests.count { it["id"] == JsonPrimitive("same") && it["result"] != null })
        engine.disconnect(); engine.send("again")
        val replacement = host.processes.last()
        replacement.emit(request)
        waitForCondition { replacement.requests.any { it["id"] == JsonPrimitive("same") && it["result"] != null } }
        assertTrue(engine.state.value.approvals.isEmpty())
    }
    @Test fun earlyApprovalsWaitForAcceptedTurnAndStaleIdentityIsRejected() = fixture(prepare = { host ->
        host.reply = { process, request ->
            if (request["method"]?.jsonPrimitive?.content == "turn/start") {
                process.emit("""{"id":"early","method":"item/fileChange/requestApproval","params":{"threadId":"thread-1","turnId":"turn-1"}}""")
                buildJsonObject { put("result", buildJsonObject { put("turn", buildJsonObject { put("id", "turn-1") }) }) }
            } else null
        }
    }) { engine, host, _ ->
        engine.send("hello")
        val process = host.processes.single()
        waitForCondition { process.requests.any { it["id"] == JsonPrimitive("early") && it["result"] != null } }
        process.emit("""{"id":"stale-thread","method":"item/fileChange/requestApproval","params":{"threadId":"other","turnId":"turn-1"}}""")
        process.emit("""{"id":"stale-turn","method":"item/fileChange/requestApproval","params":{"threadId":"thread-1","turnId":"old-turn"}}""")
        waitForCondition { process.requests.count { it["error"] != null } == 2 }
        assertEquals(1, process.requests.count { it["id"] == JsonPrimitive("early") && it["result"] != null })
        assertTrue(process.requests.none { it["id"] == JsonPrimitive("stale-thread") && it["result"] != null })
        assertTrue(process.requests.none { it["id"] == JsonPrimitive("stale-turn") && it["result"] != null })
    }
    @Test fun failedApprovalWriteDisconnectsWithoutManualFallbackOrReplay() = fixture { engine, host, _ ->
        engine.send("hello")
        val process = host.processes.single()
        process.failAnswers = true
        process.emit("""{"id":"uncertain","method":"item/fileChange/requestApproval","params":{"threadId":"thread-1","turnId":"turn-1"}}""")
        waitForCondition { engine.state.value.bridge == LinkState.DISCONNECTED }
        assertTrue(process.requests.none { it["id"] == JsonPrimitive("uncertain") })
        assertTrue(engine.state.value.approvals.isEmpty())
        assertNotNull(engine.state.value.error)
    }
    @Test fun incompatibleApprovalContractIsRejectedAndDisconnects() = fixture { engine, host, _ ->
        engine.send("hello")
        val process = host.processes.single()
        process.emit("""{"id":"unsupported","method":"item/commandExecution/requestApproval","params":{"threadId":"thread-1","turnId":"turn-1","availableDecisions":["decline"]}}""")
        waitForCondition { engine.state.value.bridge == LinkState.DISCONNECTED }
        assertTrue(process.requests.any { it["id"] == JsonPrimitive("unsupported") && it["error"] != null })
        assertTrue(process.requests.none { it["id"] == JsonPrimitive("unsupported") && it["result"] != null })
        assertTrue(engine.state.value.approvals.isEmpty())
        assertTrue(engine.state.value.error.orEmpty().contains("approval", ignoreCase = true))
    }
    @Test fun compactLoadsThreadOnNewProcess() = fixture { engine, host, _ ->
        engine.send("hello")
        host.processes.last().emit("""{"method":"turn/completed","params":{"turn":{"status":"completed"}}}""")
        waitForCondition { !engine.state.value.busy }
        engine.compactNative()
        val methods = host.processes.last().requests.mapNotNull { it["method"]?.jsonPrimitive?.content }
        assertTrue(methods.indexOf("thread/resume") in 0 until methods.indexOf("thread/compact/start"))
    }
    @Test fun splitSecretsAndSessionTransitionsDoNotLeakTools() = fixture { engine, host, _ ->
        engine.send("hello")
        val process = host.processes.last()
        process.emit("""{"method":"item/started","params":{"item":{"id":"c","type":"commandExecution","command":"ls"}}}""")
        process.emit("""{"method":"item/commandExecution/outputDelta","params":{"itemId":"c","delta":"test-"}}""")
        process.emit("""{"method":"item/commandExecution/outputDelta","params":{"itemId":"c","delta":"key"}}""")
        waitForCondition { engine.state.value.tools.firstOrNull()?.output?.isNotEmpty() == true }
        delay(50)
        assertFalse(engine.state.value.tools.single().output.contains("test-key"))
        engine.disconnect(); engine.newChat("other")
        assertTrue(engine.state.value.tools.isEmpty())
    }
    @Test fun unavailableSavedMetadataDoesNotAppendFailedPrompts() = fixture { engine, host, _ ->
        host.nativeMetadata = true; engine.discoverNative(); engine.selectNative("native", "high", "plan")
        engine.disconnect(); host.nativeMetadata = false
        val messages = engine.state.value.session!!.messages
        engine.send("not dispatched")
        assertEquals(messages, engine.state.value.session!!.messages)
        assertTrue(host.processes.last().requests.none { it["method"]?.jsonPrimitive?.content == "turn/start" })
    }
    @Test fun providerResetCreatesHonestFreshNativeContext() = fixture { engine, host, _ ->
        host.nativeMetadata = true; engine.discoverNative(); engine.selectNative("native", "high", "plan")
        engine.send("hello")
        host.processes.last().emit("""{"method":"turn/completed","params":{"turn":{"status":"completed"}}}""")
        waitForCondition { !engine.state.value.busy }
        val previous = engine.state.value.session!!.id
        engine.selectNative(null, null, null)
        assertNotEquals(previous, engine.state.value.session!!.id)
        assertNull(engine.state.value.session!!.threadId)
    }
    @Test fun failedCommandsReportEvidenceWithoutInventingSandboxFailure() = fixture { engine, host, _ ->
        engine.send("hello")
        val process = host.processes.single()
        process.emit("""{"method":"item/completed","params":{"item":{"id":"private-tool","type":"commandExecution","command":"private command","status":"failed","exitCode":1,"aggregatedOutput":"private output"}}}""")
        waitForCondition { host.turnEvents.any { it["event"]?.jsonPrimitive?.content == "tool_failure" } }
        assertNull(engine.state.value.error)
        assertNull(engine.state.value.serverConnectionFailure)
        val event = host.turnEvents.last { it["event"]?.jsonPrimitive?.content == "tool_failure" }
        assertEquals("command", event["category"]?.jsonPrimitive?.content)
        assertFalse(event.toString().contains("private"))
        process.emit("""{"method":"item/completed","params":{"item":{"id":"inferred","type":"commandExecution","error":{"message":"proot error: execve failed test-key"}}}}""")
        waitForCondition { engine.state.value.error?.contains("runtime", true) == true }
        assertTrue(engine.state.value.error!!.contains("runtime", true))
        assertFalse(engine.state.value.tools.last().output.contains("test-key"))
    }
    @Test fun explicitConnectClearsFailureEvenWhenBridgeIsAlreadyConnected() = fixture { engine, host, _ ->
        engine.connect()
        engine.networkLost()
        assertEquals(ServerConnectionFailure.Network, engine.state.value.serverConnectionFailure)
        engine.connect()
        assertNull(engine.state.value.serverConnectionFailure)
        assertEquals(LinkState.UNKNOWN, engine.state.value.providerLink)
        assertEquals(1, host.processes.size)
    }
    @Test fun serverFailureRecoversOnlyFromProviderEvidence() = fixture { engine, host, _ ->
        engine.send("hello")
        val process = host.processes.single()
        engine.networkLost()
        assertEquals(ServerConnectionFailure.Network, engine.state.value.serverConnectionFailure)
        engine.clearError()
        assertEquals(ServerConnectionFailure.Network, engine.state.value.serverConnectionFailure)
        process.emit("""{"method":"item/completed","params":{"item":{"id":"local","type":"commandExecution","status":"completed","exitCode":0}}}""")
        waitForCondition { engine.state.value.tools.any { it.id == "local" } }
        assertEquals(ServerConnectionFailure.Network, engine.state.value.serverConnectionFailure)
        process.emit("""{"method":"item/agentMessage/delta","params":{"delta":"recovered"}}""")
        waitForCondition { engine.state.value.session?.messages?.lastOrNull()?.text == "recovered" }
        assertNull(engine.state.value.serverConnectionFailure)
        process.emit("""{"method":"error","params":{"error":{"message":"server refused","codexErrorInfo":"unauthorized"}}}""")
        waitForCondition { engine.state.value.error?.contains("server refused") == true }
        assertEquals(ServerConnectionFailure.Authentication, engine.state.value.serverConnectionFailure)
    }
    @Test fun toolMetadataMatchesTurnSequenceAndDeduplicates() = fixture { engine, host, _ ->
        repeat(2) { index ->
            engine.send("hello")
            val process = host.processes.last()
            val event = """{"method":"item/completed","params":{"item":{"id":"private-$index","type":"webSearch","results":[{"title":"private-result"}]}}}"""
            process.emit(event); process.emit(event)
            waitForCondition { host.turnEvents.count { it["event"]?.jsonPrimitive?.content == "tool_item" } == index + 1 }
            val metadata = host.turnEvents.last { it["event"]?.jsonPrimitive?.content == "tool_item" }
            val begin = host.turnEvents.last { it["event"]?.jsonPrimitive?.content == "turn_begin" }
            assertEquals(begin["turnSequence"], metadata["turnSequence"])
            assertEquals("Structured", metadata["outputKind"]?.jsonPrimitive?.content)
            assertFalse(metadata.toString().contains("private"))
            process.emit("""{"method":"turn/completed","params":{"turn":{"status":"completed"}}}""")
            waitForCondition { !engine.state.value.busy }
        }
    }
    @Test fun workspacePluginCatalogIsInvalidatedWhenProjectChanges() = fixture(prepare = { host ->
        host.reply = { _, request ->
            if (request["method"]?.jsonPrimitive?.content == "plugin/list") buildJsonObject {
                put("result", Json.parseToJsonElement("""{"marketplaces":[{"name":"fixture","path":"/workspace/plugins","plugins":[{"name":"old-project-plugin","installed":false,"enabled":true}]}]}"""))
            } else null
        }
    }) { engine, _, _ ->
        engine.discoverIntegrations("plugin/list")
        assertEquals("old-project-plugin", engine.state.value.catalogs.getValue("plugin/list").entries.single().name)

        engine.newProject("other")

        assertNull(engine.state.value.catalogs["plugin/list"], "workspace-scoped plugin entries must not survive a project switch")
    }
    @Test fun savedMcpSettingsAreTestedWithoutLoadingTheExistingThread() = fixture(prepare = { host ->
        host.reply = { _, request ->
            if (request["method"]?.jsonPrimitive?.content == "mcpServerStatus/list") {
                assertNull(request["params"]!!.jsonObject["threadId"])
                val endpoint = host.savedIntegrations.servers.single()
                buildJsonObject { put("result", buildJsonObject {
                    putJsonArray("data") { add(buildJsonObject { put("name", endpoint.id) }) }
                }) }
            } else null
        }
    }) { engine, host, _ ->
        engine.send("hello")
        assertNotNull(engine.state.value.session?.threadId)
        host.processes.last().emit("""{"method":"turn/completed","params":{"turn":{"status":"completed"}}}""")
        waitForCondition { !engine.state.value.busy }
        val previousProcess = host.processes.last()
        engine.saveIntegrations(IntegrationConfig(servers = listOf(McpEndpoint("docs", "https://mcp.example.test"))))
        engine.discoverIntegrations("mcpServerStatus/list")
        assertNotSame(previousProcess, host.processes.last())
        val catalog = engine.state.value.catalogs.getValue("mcpServerStatus/list")
        assertNull(catalog.error)
        assertEquals("docs", catalog.entries.single().name)
    }

    @Test fun unreadableProviderKeyAllowsReplacement() = fixture(createProject = false, prepare = {
        it.providerFailure = ProviderKeyUnreadable(Provider("https://provider.example.test", "test"))
    }) { engine, host, _ ->
        waitForCondition { !engine.state.value.loading && !engine.state.value.runtimeSetupActive }
        assertEquals(StartupIssue.ProviderCredentials, engine.state.value.startupIssue)
        assertEquals("https://provider.example.test", engine.state.value.provider.baseUrl)
        assertFalse(engine.state.value.configured)
        engine.saveProvider(engine.state.value.provider, "replacement")
        assertEquals("replacement", host.providerSaves.single().second)
        assertTrue(engine.state.value.configured)
        assertNull(engine.state.value.startupIssue)
    }

    @Test fun mcpOauthUsesNativeLoginAndOpensOnlyTheReturnedHttpsUrl() = fixture(prepare = { host ->
        host.reply = { _, request ->
            if (request["method"]?.jsonPrimitive?.content == "mcpServer/oauth/login") buildJsonObject {
                put("result", buildJsonObject { put("authorizationUrl", "https://auth.example.test/authorize") })
            } else null
        }
    }) { engine, host, _ ->
        engine.send("hello")
        host.processes.last().emit("""{"method":"turn/completed","params":{"turn":{"status":"completed"}}}""")
        waitForCondition { !engine.state.value.busy }
        assertNotNull(engine.state.value.session?.threadId)
        engine.authenticateMcp("docs")

        val request = host.processes.flatMap { it.requests }.first { it["method"]?.jsonPrimitive?.content == "mcpServer/oauth/login" }
        val params = request["params"]!!.jsonObject
        assertEquals("docs", params["name"]!!.jsonPrimitive.content)
        assertEquals(setOf("name"), params.keys)
        assertEquals("https://auth.example.test/authorize", host.openedAuthorizationUrl)
    }
    @Test fun mcpOauthDoesNotOpenAnInsecureAuthorizationUrl() = fixture(prepare = { host ->
        host.reply = { _, request ->
            if (request["method"]?.jsonPrimitive?.content == "mcpServer/oauth/login") buildJsonObject {
                put("result", buildJsonObject { put("authorizationUrl", "http://auth.example.test/authorize") })
            } else null
        }
    }) { engine, host, _ ->
        assertFailsWith<IllegalArgumentException> { engine.authenticateMcp("docs") }
        assertNull(host.openedAuthorizationUrl)
    }
    private fun fixture(dispatcher: CoroutineDispatcher? = null,
        workspace: (File) -> Workspace = { Workspace(File(it, "projects"), File(it, "snapshots")) },
        createProject: Boolean = true,
        prepare: (TestHost) -> Unit = {},
        test: suspend CoroutineScope.(EngineController, TestHost, File) -> Unit) = runBlocking {
        val dir = Files.createTempDirectory("engine-test").toFile()
        val uncaught = mutableListOf<Throwable>()
        val owner = CoroutineScope(SupervisorJob() + (dispatcher ?: coroutineContext.minusKey(Job)) + CoroutineExceptionHandler { _, e -> uncaught += e })
        val host = TestHost()
        host.maintenance = File(dir, "maintenance").apply { mkdirs() }
        prepare(host)
        val engine = EngineController(host, workspace(dir), owner)
        try {
            yield()
            if (createProject) {
                waitForCondition { engine.state.value.let { !it.loading && !it.busy && !it.runtimeSetupActive } }
                engine.newProject("demo")
            }
            test(engine, host, dir)
        } finally { host.failSave = false; engine.disconnect(); owner.cancel(); dir.deleteRecursively(); assertTrue(uncaught.isEmpty(), uncaught.toString()) }
    }
    @Test fun stopDuringLaunchCannotStartOrAttachALateProcess() = fixture { engine, host, _ ->
        val entered = CountDownLatch(1); val release = CountDownLatch(1)
        host.launchEntered = entered; host.launchRelease = release
        val send = launch { engine.send("hello") }
        withContext(Dispatchers.IO) { assertTrue(entered.await(3, TimeUnit.SECONDS)) }
        val stop = launch { engine.stop() }; yield()
        release.countDown(); stop.join(); send.join()
        assertFalse(engine.state.value.busy)
        assertTrue(host.processes.all { it.destroyed }, "late process must be closed")
        assertEquals(LinkState.DISCONNECTED, engine.state.value.bridge)
        assertTrue(host.processes.flatMap { it.requests }.none { it["method"]?.jsonPrimitive?.content == "turn/start" })
        engine.newChat("other"); assertEquals("other", engine.state.value.session?.project)
    }
    @Test fun runtimeAccessIsPreparedBeforeLaunchAndCanBeRetriedWhileIdle() = fixture { engine, host, _ ->
        host.runtimeAccess = RuntimeAccess(RuntimePrivilege.APP_UID, RootStatus.GRANTED, "host uid verified")
        engine.connect()
        assertEquals(1, host.runtimeAccessCalls)
        assertEquals(RootStatus.GRANTED, engine.state.value.runtimeAccess.rootStatus)
        assertEquals(RootStatus.GRANTED, host.accessAtLaunch?.rootStatus)
        host.runtimeAccess = RuntimeAccess(RuntimePrivilege.APP_UID, RootStatus.DENIED, "su denied")
        engine.refreshRuntimeAccess(retryRoot = true)
        assertEquals(2, host.runtimeAccessCalls)
        assertEquals(RootStatus.DENIED, engine.state.value.runtimeAccess.rootStatus)
    }
    @Test fun failedNextSnapshotCannotAdoptManualEditsAsThePreviousBaseline() = fixture { engine, host, dir ->
        val file = File(engine.workspace.project("demo"), "tracked").apply { writeText("original") }
        engine.send("first task"); file.writeText("agent result")
        host.processes.single().emit("""{"method":"turn/completed","params":{"turn":{"status":"completed"}}}""")
        waitForCondition { !engine.state.value.busy }
        val previous = engine.state.value.session!!
        file.writeText("manual edit")
        RandomAccessFile(File(dir, "snapshots/quota-fixture"), "rw").use { it.setLength(513L * 1024 * 1024) }
        engine.send("cannot create snapshot")
        assertEquals(previous, engine.state.value.session, "failed preparation must preserve the previous completed task")
        assertFails { engine.restore() }
        assertEquals("manual edit", file.readText())
    }
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun initializeErrorOnImmediateDispatcherCannotDeadlockShutdown() = runBlocking {
        val root = Files.createTempDirectory("immediate-engine").toFile()
        val thread = java.util.concurrent.atomic.AtomicReference<Thread>()
        val executor = java.util.concurrent.Executors.newSingleThreadExecutor { task -> Thread(task, "engine-test-main").also { thread.set(it) } }.asCoroutineDispatcher()
        val dispatcher = object : CoroutineDispatcher() {
            override fun isDispatchNeeded(context: kotlin.coroutines.CoroutineContext) = Thread.currentThread() !== thread.get()
            override fun dispatch(context: kotlin.coroutines.CoroutineContext, block: Runnable) = executor.dispatch(context, block)
        }
        Dispatchers.setMain(dispatcher)
        val errors = mutableListOf<Throwable>()
        val owner = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + CoroutineExceptionHandler { _, e -> errors += e })
        val release = CountDownLatch(1); val entered = CountDownLatch(1)
        val host = TestHost().apply { initializeError = true; closeEntered = entered; closeRelease = release }
        val engine = EngineController(host, Workspace(File(root, "projects"), File(root, "snapshots")), owner)
        try {
            waitForCondition { engine.state.value.let { !it.loading && !it.busy && !it.runtimeSetupActive } }
            withContext(dispatcher) { engine.newProject("demo") }
            val sending = owner.launch { engine.send("hello") }
            withContext(Dispatchers.IO) { assertTrue(entered.await(3, TimeUnit.SECONDS)) }
            withContext(dispatcher) { /* drain the immediate initialization failure handler */ }
            release.countDown()
            withTimeout(3_000) { sending.join() }
            waitForCondition { !engine.state.value.busy }
            assertTrue(host.processes.single().destroyed)
            assertTrue(engine.state.value.error.orEmpty().contains("initialization failed"))
            assertTrue(errors.isEmpty(), errors.toString())
        } finally {
            release.countDown(); host.processes.forEach { it.destroy() }; owner.cancel(); Dispatchers.resetMain(); executor.close(); root.deleteRecursively()
        }
    }
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun unansweredRequestsTimeoutIntoControlledShutdown() {
        for (method in listOf("thread/start", "thread/resume", "turn/start")) {
            val clock = TestCoroutineScheduler(); val dispatcher = UnconfinedTestDispatcher(clock)
            fixture(dispatcher = dispatcher) { engine, host, _ ->
                if (method == "thread/resume") {
                    val existing = ChatSession("existing-thread", "demo", threadId = "thread-1")
                    host.saved[existing.id] = existing; engine.select(existing)
                }
                host.holdMethod = method
                val sending = launch(dispatcher) { engine.send("one prompt") }
                waitForCondition { host.processes.firstOrNull()?.requests?.any { it["method"]?.jsonPrimitive?.content == method } == true }
                // The pipe write runs on real IO; seeing the request can precede
                // installation of the virtual timeout after that write resumes.
                waitForCondition { clock.advanceTimeBy(30_001); clock.runCurrent(); sending.isCompleted }
                assertFalse(engine.state.value.busy, "request timeout must release busy: $method")
                assertTrue(host.processes.single().destroyed, "request timeout must close the process: $method")
                assertNotNull(engine.state.value.error, "request timeout must be visible: $method")
            }
        }
    }
    @Test fun cancellingTheSendOwnerClosesTheProcessAndReleasesBusy() = fixture { engine, host, _ ->
        host.holdTurn = true
        val sending = launch { engine.send("hello") }
        waitForCondition { host.processes.firstOrNull()?.requests?.any { it["method"]?.jsonPrimitive?.content == "turn/start" } == true }
        sending.cancelAndJoin()
        assertFalse(engine.state.value.busy)
        assertTrue(host.processes.single().destroyed)
        assertTrue(engine.state.value.session!!.interrupted)
    }
    @Test fun largeCompletionMetadataDoesNotCrowdOutTheSavedTranscript() = fixture { engine, host, dir ->
        val project = engine.workspace.project("demo")
        repeat(20_000) { File(project, "file-${it.toString().padStart(5, '0')}").writeText("") }
        val store = SessionStore(File(dir, "sessions")); host.store = store
        val text = "漢".repeat(2_400_000)
        val session = ChatSession("large-workspace", "demo", messages = listOf(Message("assistant", text)))
        store.save(session); host.saved[session.id] = session; engine.select(session); engine.send("next")
        host.processes.single().emit("""{"method":"turn/completed","params":{"turn":{"status":"completed"}}}""")
        waitForCondition(60_000) { !engine.state.value.busy }
        val saved = store.history().single()
        assertFalse(saved.interrupted, engine.state.value.error.orEmpty())
        assertFalse(saved.messages.last().partial)
        assertEquals(text, saved.messages.first().text)
        assertNull(engine.state.value.error)
        engine.restore()
        assertEquals(20_000, engine.workspace.files("demo").size)
    }
    @Test fun failedProductionStoreWriteRetainsTheCommittedFile() = fixture { engine, host, dir ->
        val directory = File(dir, "sessions")
        val store = SessionStore(directory); host.store = store
        engine.send("hello")
        val committed = File(directory, "${engine.state.value.session!!.id}.json").readBytes()
        host.store = SessionStore(directory, writeFile = { file, bytes ->
            File(file.path + ".new").writeBytes(bytes.copyOf(100))
            throw IOException("disk full during atomic write")
        })
        host.processes.single().emit("""{"method":"item/agentMessage/delta","params":{"delta":"uncommitted text"}}""")
        waitForCondition { host.processes.single().destroyed && !engine.state.value.busy }
        assertContentEquals(committed, File(directory, "${engine.state.value.session!!.id}.json").readBytes())
        assertEquals("", store.history().single().messages.last().text)
        assertTrue(engine.state.value.error.orEmpty().contains("disk full"))
    }
    @Test fun failedBaselineRenameCannotEnableRestore() = fixture { engine, host, dir ->
        val store = SessionStore(File(dir, "sessions")); host.store = store
        engine.send("hello")
        val session = engine.state.value.session!!
        val file = File(dir, "sessions/${session.id}.json"); val committed = file.readBytes()
        val destination = File(dir, "snapshots/${session.snapshot}/after.json").apply { mkdir() }
        File(destination, "keep").writeText("rename must fail")
        host.processes.single().emit("""{"method":"turn/completed","params":{"turn":{"status":"completed"}}}""")
        waitForCondition { !engine.state.value.busy }
        assertContentEquals(committed, file.readBytes())
        assertFails { engine.restore() }
        assertEquals("rename must fail", File(destination, "keep").readText())
    }
    @Test fun failedCompletionCommitKeepsTheLastPartialSessionRecoverable() = fixture { engine, host, dir ->
        val directory = File(dir, "sessions"); val store = SessionStore(directory); host.store = store
        engine.send("hello")
        host.processes.single().emit("""{"method":"item/agentMessage/delta","params":{"delta":"Nonblank answer"}}""")
        waitForCondition { engine.state.value.session!!.messages.last().text == "Nonblank answer" }
        val session = engine.state.value.session!!
        val file = File(directory, "${session.id}.json"); val committed = file.readBytes()
        assertEquals(session.messages.last().localId, engine.state.value.activeAssistantMessageId)
        host.store = SessionStore(directory, writeFile = { target, bytes ->
            File(target.path + ".new").writeBytes(bytes.copyOf(100)); throw IOException("completion write failed")
        })
        host.processes.single().emit("""{"method":"turn/completed","params":{"threadId":"thread-1","turn":{"id":"turn-1","status":"completed"}}}""")
        waitForCondition { !engine.state.value.busy }
        assertTrue(File(dir, "snapshots/${session.snapshot}/after.json").isFile)
        assertContentEquals(committed, file.readBytes())
        val recovered = store.history().single()
        assertTrue(recovered.interrupted); assertTrue(recovered.messages.last().partial)
        assertFalse(recovered.baselineStored)
        assertTrue(engine.state.value.error.orEmpty().contains("completion write failed"))
        assertNull(engine.state.value.activeAssistantMessageId)
        assertFalse(canCopyAssistantReply(engine.state.value.session!!.messages.last(), engine.state.value.activeAssistantMessageId, engine.state.value.busy))
    }
    @Test fun temporaryThreadIsNotStoredBeforeTurnAcceptance() = fixture { engine, host, _ ->
        host.holdTurn = true
        val sending = launch { engine.send("hello") }
        waitForCondition { host.processes.firstOrNull()?.requests?.any { it["method"]?.jsonPrimitive?.content == "turn/start" } == true }
        assertNull(engine.state.value.session!!.threadId)
        assertNull(host.saved[engine.state.value.session!!.id]!!.threadId)
        engine.stop(); sending.join()
        assertNull(host.saved[engine.state.value.session!!.id]!!.threadId)
    }
    @Test fun unusableResumeClearsThreadWithoutReplayingPrompt() = fixture { engine, host, _ ->
        val old = ChatSession("old-session", "demo", threadId = "unusable")
        host.saved[old.id] = old; engine.select(old); host.resumeError = true
        engine.send("one prompt")
        assertNull(engine.state.value.session!!.threadId)
        assertNull(host.saved["old-session"]!!.threadId)
        assertEquals(1, engine.state.value.session!!.messages.count { it.role == "user" })
        assertFalse(host.processes.single().requests.any { it["method"]?.jsonPrimitive?.content in listOf("thread/start", "turn/start") })
    }
    @Test fun earlyCompletionHoldsOwnershipUntilTurnAcceptanceIsStored() = fixture { engine, host, _ ->
        host.holdTurn = true; val sending = launch { engine.send("hello") }
        waitForCondition { host.processes.firstOrNull()?.requests?.any { it["method"]?.jsonPrimitive?.content == "turn/start" } == true }
        val process = host.processes.single()
        process.emit("""{"method":"turn/completed","params":{"threadId":"thread-1","turn":{"id":"turn-1","status":"completed"}}}""")
        process.emit("""{"method":"error","params":{}}""")
        waitForCondition { engine.state.value.info.startsWith("Engine melaporkan error") }
        assertTrue(engine.state.value.session!!.messages.last().partial, "early completion waits for verified acceptance")
        assertTrue(engine.state.value.busy)
        val request = process.requests.last { it["method"]?.jsonPrimitive?.content == "turn/start" }
        assertEquals(engine.state.value.session!!.messages.last().localId, engine.state.value.activeAssistantMessageId)
        process.emit("""{"id":${request["id"]},"result":{"turn":{"id":"turn-1"}}}""")
        sending.join()
        assertFalse(engine.state.value.busy); assertEquals("thread-1", host.saved[engine.state.value.session!!.id]!!.threadId)
        assertNull(engine.state.value.activeAssistantMessageId)
    }
    @Test fun eachTaskOnAnIdleBridgeReacquiresAndReleasesActiveWork() = fixture { engine, host, _ ->
        engine.connect(); host.workEvents.clear()
        repeat(2) {
            engine.send("hello")
            host.processes.single().emit("""{"method":"turn/completed","params":{"turn":{"status":"completed"}}}""")
            waitForCondition { !engine.state.value.busy }
        }
        assertEquals(listOf(true, false, true, false), host.workEvents)
        assertEquals(1, host.processes.size)
    }
    @Test fun sessionAndSnapshotDeletionRequireIdleAndExplicitConfirmation() = fixture { engine, host, dir ->
        val shared = engine.workspace.snapshot("demo"); val unused = engine.workspace.snapshot("demo")
        val one = ChatSession("one", "demo", snapshot = shared); val two = ChatSession("two", "demo", snapshot = shared)
        host.saved.clear(); host.saved[one.id] = one; host.saved[two.id] = two; engine.select(one)
        assertFails { engine.deleteSession("one", confirmed = false) }
        assertFails { engine.cleanupSnapshots(confirmed = false) }
        engine.deleteSession("one", confirmed = true)
        assertEquals("two", engine.state.value.session!!.id); assertNotNull(host.saved["two"])
        engine.cleanupSnapshots(confirmed = true)
        assertTrue(File(dir, "snapshots/$shared").exists()); assertFalse(File(dir, "snapshots/$unused").exists())
        engine.send("active")
        assertFails { engine.deleteSession("two", confirmed = true) }
        assertFails { engine.cleanupSnapshots(confirmed = true) }
    }
    @Test fun stopDuringImportHoldsBusyUntilTheImporterHasStopped() = fixture { engine, _, _ ->
        val entered = CountDownLatch(1); val release = CountDownLatch(1)
        val importing = launch { engine.importProject("imported") { object : InputStream() {
            override fun read(): Int { entered.countDown(); check(release.await(5, TimeUnit.SECONDS)); return -1 }
        } } }
        withContext(Dispatchers.IO) { check(entered.await(5, TimeUnit.SECONDS)) }
        val stopping = launch { engine.stop() }; delay(50)
        try { assertTrue(engine.state.value.busy); assertFails { engine.send("cannot race importer") } }
        finally { release.countDown(); importing.join(); stopping.join() }
    }
    @Test fun stopDuringTurnStartWaitsForShutdownBeforeReleasingBusy() = fixture { engine, host, _ ->
        host.holdTurn = true
        val send = launch { engine.send("hello") }
        waitForCondition { host.processes.firstOrNull()?.requests?.any { it["method"]?.jsonPrimitive?.content == "turn/start" } == true }
        engine.stop(); send.join()
        assertTrue(host.processes.single().destroyed)
        assertFalse(engine.state.value.busy)
        assertTrue(engine.state.value.session!!.interrupted)
        assertEquals(LinkState.DISCONNECTED, engine.state.value.bridge)
        assertNull(engine.state.value.activeAssistantMessageId)
    }
    @Test fun stopDuringManualConnectClosesLateProcess() = fixture { engine, host, _ ->
        val entered = CountDownLatch(1); val release = CountDownLatch(1)
        host.launchEntered = entered; host.launchRelease = release
        val connect = launch { engine.connect() }
        withContext(Dispatchers.IO) { assertTrue(entered.await(3, TimeUnit.SECONDS)) }
        val stop = launch { engine.stop() }; yield(); release.countDown()
        stop.join(); connect.join()
        assertTrue(host.processes.all { it.destroyed })
        assertEquals(LinkState.DISCONNECTED, engine.state.value.bridge)
    }
    @Test fun collectorOutputLimitClosesProcessWithoutCancellingItsOwnCleanup() = fixture { engine, host, _ ->
        engine.send("hello")
        val process = host.processes.single()
        repeat(21) { process.emit(buildJsonObject {
            put("method", "item/agentMessage/delta"); putJsonObject("params") { put("delta", "x".repeat(100_000)) }
        }.toString()) }
        waitForCondition { process.destroyed && !engine.state.value.busy }
        assertEquals(LinkState.DISCONNECTED, engine.state.value.bridge)
        assertTrue(engine.state.value.error!!.contains("2 juta"))
    }
    @Test fun processCloseRunsWhenCallerIsAlreadyCancelled() = runBlocking {
        val process = ScriptedProcess(); val transport = ProcessTransport(process)
        val job = launch(start = CoroutineStart.UNDISPATCHED) { try { awaitCancellation() } finally { transport.close() } }
        job.cancelAndJoin()
        assertTrue(process.destroyed)
    }
    @Test fun failedStreamingSaveKeepsCommittedDataAndStopsCleanly() = fixture { engine, host, _ ->
        engine.send("hello"); val saved = host.saved.toMap(); host.failSave = true
        host.processes.single().emit("""{"method":"item/agentMessage/delta","params":{"delta":"new text"}}""")
        waitForCondition { host.processes.single().destroyed && !engine.state.value.busy }
        assertEquals(saved, host.saved)
        assertTrue(engine.state.value.error.orEmpty().contains("disk full"))
    }
    @Test fun persistenceCanRecoverIntoANewChatAfterDiskSpaceReturns() = fixture { engine, host, _ ->
        engine.send("hello"); host.failSave = true
        host.processes.single().emit("""{"method":"item/agentMessage/delta","params":{"delta":"new text"}}""")
        waitForCondition { host.processes.single().destroyed && !engine.state.value.busy }
        host.failSave = false; engine.newChat("demo")
        assertNotNull(host.saved[engine.state.value.session!!.id])
    }
    @Test fun malformedFrameDisconnectsWithAControlledError() = fixture { engine, host, _ ->
        engine.send("hello"); host.processes.single().emit("{bad json")
        waitForCondition { host.processes.single().destroyed && !engine.state.value.busy }
        assertNotNull(engine.state.value.error)
    }
    @Test fun oversizedFrameDisconnectsWithoutAnUncaughtCoroutineError() = fixture { engine, host, _ ->
        engine.send("hello"); host.processes.single().emit("x".repeat(1_048_577))
        waitForCondition { host.processes.single().destroyed && !engine.state.value.busy }
        assertTrue(engine.state.value.error.orEmpty().contains("frame"))
    }
    @Test fun eofClosesProcessAndFlushesPartialSession() = fixture { engine, host, _ ->
        engine.send("hello")
        host.processes.single().emit("""{"method":"item/agentMessage/delta","params":{"delta":"partial"}}""")
        host.processes.single().endOutput()
        waitForCondition { host.processes.single().destroyed && !engine.state.value.busy }
        assertEquals("partial", host.saved[engine.state.value.session!!.id]!!.messages.last().text)
        assertTrue(engine.state.value.session!!.interrupted)
    }
    @Test fun turnDiagnosticsCoverStreamingErrorsAndCompletionWithoutConversation() = fixture { engine, host, _ ->
        engine.send("private prompt")
        val process = host.processes.single()
        process.emit("""{"method":"item/agentMessage/delta","params":{"delta":"private answer"}}""")
        process.emit("""{"method":"error","params":{"error":{"code":429,"message":"private error"}}}""")
        process.emit("""{"method":"turn/completed","params":{"turn":{"status":"failed"}}}""")
        waitForCondition { !engine.state.value.busy }
        assertEquals(listOf("turn_begin", "turn_first_delta", "turn_error", "turn_complete"), host.turnEvents.map { it["event"]!!.jsonPrimitive.content })
        assertEquals(429, host.turnEvents[2]["code"]!!.jsonPrimitive.int)
        assertEquals(1, host.turnEvents.last()["deltaCount"]!!.jsonPrimitive.int)
        assertFalse(host.turnEvents.toString().contains("private"))
    }
    @Test fun turnDiagnosticsRecordInterruptAndDisconnectWithoutDelta() = fixture { engine, host, _ ->
        engine.send("private prompt"); engine.stop(); engine.disconnect()
        assertEquals(listOf("turn_begin", "turn_interrupt", "turn_complete"), host.turnEvents.map { it["event"]!!.jsonPrimitive.content })
        assertEquals("disconnected", host.turnEvents.last()["status"]!!.jsonPrimitive.content)
        assertEquals(0, host.turnEvents.last()["deltaCount"]!!.jsonPrimitive.int)
    }
    @Test fun eachObservedDeltaIsPublishedBeforeNextChunkAndCompletionEvenWithPersistenceBlocked() = fixture { engine, host, _ ->
        engine.send("hello")
        val process = host.processes.single()
        val observedAt = mutableListOf<Long>()
        host.saveEntered = CompletableDeferred(); host.saveRelease = CompletableDeferred()
        var expected = ""
        try {
            for (chunk in listOf("first ", "```kotlin\n", "x".repeat(17_000), "\n```\nlast")) {
                expected += chunk
                process.emit(buildJsonObject {
                    put("method", "item/agentMessage/delta"); putJsonObject("params") { put("delta", chunk) }
                }.toString())
                waitForCondition { engine.state.value.session!!.messages.last().text == expected }
                observedAt += System.nanoTime()
                assertTrue(engine.state.value.busy)
                assertTrue(engine.state.value.session!!.messages.last().partial)
                assertFalse(canCopyAssistantReply(engine.state.value.session!!.messages.last(), engine.state.value.activeAssistantMessageId, engine.state.value.busy))
                assertNotEquals(expected, host.saved[engine.state.value.session!!.id]!!.messages.last().text)
            }
            assertTrue(observedAt.zipWithNext().all { (a, b) -> a <= b })
        } finally { host.saveRelease!!.complete(Unit) }
        process.emit("""{"method":"turn/completed","params":{"turn":{"status":"completed"}}}""")
        waitForCondition { !engine.state.value.busy }
        assertEquals(expected, engine.state.value.session!!.messages.last().text)
        assertEquals(expected, host.saved[engine.state.value.session!!.id]!!.messages.last().text)
        assertTrue(canCopyAssistantReply(engine.state.value.session!!.messages.last(), engine.state.value.activeAssistantMessageId, engine.state.value.busy))
    }
    @Test fun streamCheckpointsAreBatchedAndCompletionFlushesFinalText() = fixture { engine, host, _ ->
        engine.send("hello"); val before = host.saves
        repeat(20) { host.processes.single().emit("""{"method":"item/agentMessage/delta","params":{"delta":"x"}}""") }
        waitForCondition { engine.state.value.session!!.messages.last().text.length == 20 }
        assertTrue(host.saves - before <= 1, "delta events must not each rewrite the whole history")
        host.processes.single().emit("""{"method":"turn/completed","params":{"turn":{"status":"completed"}}}""")
        waitForCondition { !engine.state.value.busy }
        assertEquals("x".repeat(20), host.saved[engine.state.value.session!!.id]!!.messages.last().text)
    }
    @Test fun unicodeAndEscapingCanContinueBeyondLegacyStreamingBudget() {
        for ((history, delta) in listOf("\u0000".repeat(1_100_000) to "\u0000".repeat(100_000), "漢".repeat(2_100_000) to "漢".repeat(200_000))) {
            fixture { engine, host, _ ->
                val session = ChatSession("large-session", "demo", messages = listOf(Message("assistant", history)))
                host.saved[session.id] = session; engine.select(session); engine.send("next")
                repeat(2) { host.processes.single().emit(buildJsonObject {
                    put("method", "item/agentMessage/delta"); putJsonObject("params") { put("delta", delta) }
                }.toString()) }
                waitForCondition { engine.state.value.session!!.messages.last().text == delta + delta }
                assertTrue(engine.state.value.busy)
                host.processes.single().emit("""{"method":"turn/completed","params":{"turn":{"status":"completed"}}}""")
                waitForCondition { !engine.state.value.busy }
                assertEquals(delta + delta, host.saved[session.id]!!.messages.last().text)
                assertNull(engine.state.value.error)
            }
        }
    }
    @Test fun stopDuringSnapshotCannotSendATurnOrChangeTheNextSession() {
        val entered = CountDownLatch(1); val release = CountDownLatch(1)
        fixture(workspace = { dir -> object : Workspace(File(dir, "projects"), File(dir, "snapshots")) {
            override fun snapshot(project: String): String {
                entered.countDown(); check(release.await(5, TimeUnit.SECONDS)); return super.snapshot(project)
            }
        } }) { engine, host, _ ->
            val send = launch { engine.send("hello") }
            withContext(Dispatchers.IO) { assertTrue(entered.await(3, TimeUnit.SECONDS)) }
            val stop = launch { engine.stop() }; yield()
            assertTrue(engine.state.value.busy, "shutdown must retain operation ownership")
            release.countDown(); stop.join(); send.join()
            engine.newChat("next")
            assertEquals("next", engine.state.value.session!!.project)
            assertTrue(host.processes.single().destroyed)
            assertTrue(host.processes.single().requests.none { it["method"]?.jsonPrimitive?.content == "turn/start" })
        }
    }
}
