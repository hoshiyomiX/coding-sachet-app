package app.codingsachet.core

import java.nio.file.Files
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import kotlin.test.*

class SqlHost(private val delegate: TestHost, private val repo: SqlSessionRepository) : EngineHost by delegate {
    override suspend fun save(session: ChatSession) { repo.save(session) }
    override suspend fun commit(session: ChatSession, truncateAt: Int?, tools: List<NativeTool>, preserveToolsFor: NativeToolTurn?): ChatSession =
        repo.save(session, truncateAt, tools, preserveToolsFor)
    override suspend fun history() = repo.history()
    override suspend fun loadSession(id: String, before: Int?) = repo.load(id, before)
    override suspend fun messageAt(id: String, index: Int) = repo.messageAt(id, index)
    override suspend fun deleteSession(id: String) { repo.delete(id) }
    override suspend fun snapshotReferences() = repo.snapshotReferences()
    override suspend fun toolCounts(id: String) = repo.toolCounts(id)
    override suspend fun toolSummary(id: String, thread: String, turn: String) = repo.toolSummary(id, thread, turn)
    override suspend fun toolPage(id: String, thread: String, turn: String, before: Int?) = repo.toolPage(id, thread, turn, before)
    override suspend fun tool(id: String, thread: String, turn: String, item: String) = repo.tool(id, thread, turn, item)
}

class PagedEngineTest {
    private fun fixture(test: suspend CoroutineScope.(EngineController, TestHost, SqlSessionRepository) -> Unit): Unit = runBlocking {
        val root = Files.createTempDirectory("paged-engine").toFile()
        val owner = CoroutineScope(SupervisorJob() + coroutineContext.minusKey(Job))
        PythonSqlite(root.resolve("history.db")).use { db ->
            val repo = SqlSessionRepository(db)
            repo.save(ChatSession("long", "demo", threadId = "native-thread", messages = (0 until 200).map {
                Message(if (it % 2 == 0) "user" else "assistant", "visible-$it", nativeTurnId = "turn-${it / 2}", nativeThreadId = "native-thread", turnCompleted = true)
            }))
            val transport = TestHost()
            transport.reply = { _, request -> when (request["method"]?.jsonPrimitive?.content) {
                "turn/start" -> Json.parseToJsonElement("""{"result":{"turn":{"id":"replacement"}}}""").jsonObject
                "thread/revert" -> Json.parseToJsonElement("""{"result":{"thread":{"id":"native-thread","turns":[]}}}""").jsonObject
                "thread/turns/list" -> buildJsonObject { putJsonObject("result") {
                    putJsonArray("data") { repeat(100) { addJsonObject { put("id", "turn-$it"); put("status", "completed") } } }
                    put("nextCursor", JsonNull)
                } }
                else -> null
            } }
            val workspace = Workspace(root.resolve("projects"), root.resolve("snapshots"))
            workspace.project("demo")
            val engine = EngineController(SqlHost(transport, repo), workspace, owner)
            try { waitForCondition { !engine.state.value.loading }; test(engine, transport, repo) }
            finally { engine.disconnect(); owner.cancel() }
        }
        root.deleteRecursively()
    }
    @Test fun browsingOldWindowsThenSendingPreservesUnseenNewerHistory() = fixture { engine, _, repo ->
        assertEquals(150, engine.state.value.session!!.messageOffset)
        assertTrue(engine.state.value.history.single().messages.isEmpty())
        engine.loadEarlierMessages()
        assertEquals(100, engine.state.value.session!!.messageOffset)
        engine.updateDraft("long", "new prompt"); engine.flushDraft()
        engine.send("new prompt")
        assertTrue(engine.state.value.session!!.messages.size <= 50)
        assertEquals(202, repo.load("long")!!.totalMessages)
        assertEquals("visible-199", repo.messageAt("long", 199)!!.text)
        assertEquals("new prompt", repo.messageAt("long", 200)!!.text)
    }
    @Test fun editUsesStableStoredIdentityRatherThanTheCurrentWindowIndex() = fixture { engine, transport, repo ->
        engine.loadEarlierMessages()
        val target = engine.state.value.session!!.messages[10]
        assertEquals("visible-110", target.text)
        engine.editAndResend(target.localId, "edited", true)
        val request = transport.processes.flatMap { it.requests }.single { it["method"]?.jsonPrimitive?.content == "thread/revert" }
        assertEquals("turn-55", request["params"]!!.jsonObject["beforeTurnId"]!!.jsonPrimitive.content)
        assertEquals(112, repo.load("long")!!.totalMessages)
        assertEquals("visible-109", repo.messageAt("long", 109)!!.text)
        assertEquals("edited", repo.messageAt("long", 110)!!.text)
        assertNull(repo.messageAt("long", 112))
        assertNotNull(repo.load("long")!!.pendingResend)
    }
    @Test fun uncertainRevertRecoversByAbsolutePositionOutsideTheLoadedTail() = fixture { engine, transport, repo ->
        val saved = repo.load("long", 120)!!
        repo.save(saved.copy(draft = "recoverable", pendingRevert = PendingRevert("native-thread", "turn-55", 110, (0 until 100).map { "turn-$it" })))
        engine.select(repo.history().single())
        assertEquals(150, engine.state.value.session!!.messageOffset)
        transport.reply = { _, request -> if (request["method"]?.jsonPrimitive?.content == "thread/turns/list") buildJsonObject {
            putJsonObject("result") { putJsonArray("data") { repeat(55) { addJsonObject { put("id", "turn-$it"); put("status", "completed") } } }; put("nextCursor", JsonNull) }
        } else null }
        engine.recoverRevert()
        val recovered = repo.load("long")!!
        assertEquals(110, recovered.totalMessages)
        assertNull(recovered.pendingRevert)
        assertEquals("recoverable", recovered.draft)
        assertEquals("visible-109", recovered.messages.last().text)
        assertTrue(transport.processes.flatMap { it.requests }.none { it["method"]?.jsonPrimitive?.content in setOf("thread/revert", "turn/start") })
    }
    @Test fun toolBurstSurvivesCompletionAndReloadWithoutTheLiveHundredItemLimit() = fixture { engine, transport, repo ->
        engine.send("tools")
        val process = transport.processes.last()
        repeat(120) { index -> process.emit(buildJsonObject {
            put("method", "item/completed"); putJsonObject("params") {
                put("threadId", "native-thread"); put("turnId", "replacement")
                putJsonObject("item") { put("id", "tool-$index"); put("type", "commandExecution"); put("command", "visible-command"); put("status", "completed") }
            }
        }.toString()) }
        process.emit("""{"method":"turn/completed","params":{"threadId":"native-thread","turn":{"id":"replacement","status":"completed"}}}""")
        waitForCondition(15_000) { !engine.state.value.busy }
        assertEquals(120, repo.toolCounts("long")["replacement"])
        assertTrue(engine.state.value.tools.size <= 100)
        engine.disconnect(); engine.select(repo.history().single())
        assertEquals(120, engine.state.value.toolCounts["replacement"])
        assertEquals(50, engine.toolPage("native-thread", "replacement").items.size)
        assertEquals(120, engine.toolPage("native-thread", "replacement").summary.completed)
    }
}
