package app.codingsachet.core

import java.io.*
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import kotlin.test.*

/** Script the external app-server only; the engine, RPC and workspace are real. */
class ScriptedProcess : Process() {
    private val stdout = PipedInputStream(4 * 1024 * 1024)
    private val server = PipedOutputStream(stdout)
    val requests = java.util.Collections.synchronizedList(mutableListOf<JsonObject>())
    @Volatile var destroyed = false
    var holdTurn = false
    var resumeError = false
    private val stdin = object : ByteArrayOutputStream() {
        override fun flush() {
            if (size() == 0) return
            val obj = Json.parseToJsonElement(toString("UTF-8").trim()).jsonObject; reset()
            requests += obj
            val method = obj["method"]?.jsonPrimitive?.content ?: return
            if (obj["id"] == null || (method == "turn/start" && holdTurn)) return
            val result = when (method) {
                "thread/start" -> """{"thread":{"id":"thread-1"}}"""
                "turn/start" -> """{"turn":{"id":"turn-1"}}"""
                else -> "{}"
            }
            if (method == "thread/resume" && resumeError) emit("""{"id":${obj["id"]},"error":{"message":"no rollout found for thread id"}}""")
            else emit("""{"id":${obj["id"]},"result":$result}""")
        }
    }
    fun emit(line: String) { synchronized(server) { server.write((line + "\n").toByteArray()); server.flush() } }
    fun endOutput() { server.close() }
    override fun getInputStream(): InputStream = stdout
    override fun getErrorStream(): InputStream = ByteArrayInputStream(byteArrayOf())
    override fun getOutputStream(): OutputStream = stdin
    override fun destroy() { destroyed = true; server.close(); stdout.close() }
    override fun destroyForcibly(): Process { destroy(); return this }
    override fun waitFor(): Int = 0
    override fun waitFor(timeout: Long, unit: TimeUnit): Boolean = destroyed
    override fun exitValue(): Int = if (destroyed) 0 else throw IllegalThreadStateException()
}

class TestHost : EngineHost {
    override val ready = true
    override val availableBytes = Long.MAX_VALUE
    val saved = linkedMapOf<String, ChatSession>()
    val processes = mutableListOf<ScriptedProcess>()
    var launchEntered: CountDownLatch? = null
    var launchRelease: CountDownLatch? = null
    var holdTurn = false
    var failSave = false
    var resumeError = false
    var saves = 0
    var foreground = false
    val workEvents = mutableListOf<Boolean>()
    override suspend fun provider() = Provider(model = "test") to "test-key"
    override suspend fun saveProvider(provider: Provider, key: String) = Unit
    override suspend fun models(provider: Provider, key: String) = listOf("test")
    override suspend fun save(session: ChatSession) {
        if (failSave) throw IOException("disk full")
        require(Json.encodeToString(ChatSession.serializer(), session).toByteArray().size <= 8 * 1024 * 1024)
        saved[session.id] = session; saves++
    }
    override suspend fun history() = saved.values.toList().reversed()
    override suspend fun deleteSession(id: String) { saved.remove(id) }
    override suspend fun snapshotReferences() = saved.values.mapNotNull { it.snapshot }.toSet()
    override suspend fun install(progress: (String) -> Unit) = Unit
    override fun foreground(active: Boolean) { foreground = true; workEvents += active }
    override fun stopService() { foreground = false; workEvents += false }
    override fun launch(project: File, provider: Provider, key: String, command: List<String>): Process {
        launchEntered?.countDown(); check(launchRelease?.await(5, TimeUnit.SECONDS) != false)
        return ScriptedProcess().also { it.holdTurn = holdTurn; it.resumeError = resumeError; processes += it }
    }
}

suspend fun waitForCondition(test: () -> Boolean) = withTimeout(5_000) { while (!test()) delay(5) }

class EngineTest {
    private fun fixture(workspace: (File) -> Workspace = { Workspace(File(it, "projects"), File(it, "snapshots")) },
        test: suspend CoroutineScope.(EngineController, TestHost, File) -> Unit) = runBlocking {
        val dir = Files.createTempDirectory("engine-test").toFile()
        val uncaught = mutableListOf<Throwable>()
        val owner = CoroutineScope(SupervisorJob() + coroutineContext.minusKey(Job) + CoroutineExceptionHandler { _, e -> uncaught += e })
        val host = TestHost()
        val engine = EngineController(host, workspace(dir), owner)
        try {
            yield(); engine.newProject("demo"); test(engine, host, dir)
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
        engine.select(ChatSession("old-session", "demo", threadId = "unusable")); host.resumeError = true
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
        process.emit("""{"method":"turn/completed","params":{"turn":{"status":"completed"}}}""")
        waitForCondition { engine.state.value.session!!.messages.lastOrNull()?.partial == false }
        assertTrue(engine.state.value.busy)
        val request = process.requests.last { it["method"]?.jsonPrimitive?.content == "turn/start" }
        process.emit("""{"id":${request["id"]},"result":{"turn":{"id":"turn-1"}}}""")
        sending.join()
        assertFalse(engine.state.value.busy); assertEquals("thread-1", host.saved[engine.state.value.session!!.id]!!.threadId)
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
    @Test fun streamCheckpointsAreBatchedAndCompletionFlushesFinalText() = fixture { engine, host, _ ->
        engine.send("hello"); val before = host.saves
        repeat(20) { host.processes.single().emit("""{"method":"item/agentMessage/delta","params":{"delta":"x"}}""") }
        waitForCondition { engine.state.value.session!!.messages.last().text.length == 20 }
        assertTrue(host.saves - before <= 1, "delta events must not each rewrite the whole history")
        host.processes.single().emit("""{"method":"turn/completed","params":{"turn":{"status":"completed"}}}""")
        waitForCondition { !engine.state.value.busy }
        assertEquals("x".repeat(20), host.saved[engine.state.value.session!!.id]!!.messages.last().text)
    }
    @Test fun unicodeAndEscapingRespectSerializedByteBudget() {
        for ((history, delta) in listOf("\u0000".repeat(1_100_000) to "\u0000".repeat(100_000), "漢".repeat(2_100_000) to "漢".repeat(200_000))) {
            fixture { engine, host, _ ->
                val session = ChatSession("large-session", "demo", messages = listOf(Message("assistant", history)))
                host.saved[session.id] = session; engine.select(session); engine.send("next")
                repeat(2) { host.processes.single().emit(buildJsonObject {
                    put("method", "item/agentMessage/delta"); putJsonObject("params") { put("delta", delta) }
                }.toString()) }
                waitForCondition { host.processes.single().destroyed && !engine.state.value.busy }
                assertTrue(engine.state.value.error.orEmpty().contains("Sesi"))
                assertTrue(Json.encodeToString(ChatSession.serializer(), host.saved[session.id]!!).toByteArray().size <= 7 * 1024 * 1024)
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
