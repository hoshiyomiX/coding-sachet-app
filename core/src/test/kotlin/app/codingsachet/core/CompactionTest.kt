package app.codingsachet.core

import java.nio.file.Files
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import kotlin.test.*

class CompactionTest {
    private fun fixture(test: suspend CoroutineScope.(EngineController, TestHost, Workspace) -> Unit) = runBlocking {
        val root = Files.createTempDirectory("compaction").toFile()
        val owner = CoroutineScope(SupervisorJob() + coroutineContext.minusKey(Job))
        val host = TestHost()
        host.reply = { _, request ->
            if (request["method"]?.jsonPrimitive?.content == "thread/turns/list")
                Json.parseToJsonElement("""{"result":{"data":[{"id":"turn-1","status":"completed","items":[]}],"nextCursor":null}}""").jsonObject
            else null
        }
        val workspace = Workspace(root.resolve("projects"), root.resolve("snapshots"))
        val engine = EngineController(host, workspace, owner)
        try {
            yield(); engine.newProject("demo"); engine.send("retained prompt")
            host.processes.last().emit("""{"method":"turn/completed","params":{"threadId":"thread-1","turn":{"id":"turn-1","status":"completed"}}}""")
            waitForCondition { !engine.state.value.busy }
            test(engine, host, workspace)
        } finally { engine.disconnect(); owner.cancel(); root.deleteRecursively() }
    }

    private fun ScriptedProcess.compactionEvents(turn: String = "compact-1", thread: String = "thread-1", terminal: Boolean = true) {
        emit("""{"method":"item/started","params":{"threadId":"$thread","turnId":"$turn","item":{"id":"summary-1","type":"contextCompaction"}}}""")
        if (terminal) {
            emit("""{"method":"item/completed","params":{"threadId":"$thread","turnId":"$turn","item":{"id":"summary-1","type":"contextCompaction"}}}""")
            emit("""{"method":"turn/completed","params":{"threadId":"$thread","turn":{"id":"$turn","status":"completed"}}}""")
        }
    }

    @Test fun acknowledgementKeepsOwnershipUntilMatchingCompactionFinishes() = fixture { engine, host, _ ->
        val before = engine.state.value.session!!.messages
        engine.compactNative()
        assertTrue(engine.state.value.busy, "compact acknowledgement is not completion")
        assertNotNull(host.saved.getValue(engine.state.value.session!!.id).pendingCompaction)
        assertFailsWith<IllegalStateException> { engine.send("cannot race compact") }
        val process = host.processes.last()
        process.compactionEvents(thread = "foreign")
        process.compactionEvents(turn = "turn-1")
        delay(30)
        assertTrue(engine.state.value.busy)
        process.compactionEvents()
        waitForCondition { !engine.state.value.busy }
        assertNull(engine.state.value.session!!.pendingCompaction)
        assertEquals("completed", engine.state.value.session!!.compaction.phase)
        assertEquals(before, engine.state.value.session!!.messages)
        assertEquals(1, process.requests.count { it["method"]?.jsonPrimitive?.content == "thread/compact/start" })
    }

    @Test fun completionBeforeAcknowledgementDoesNotReleaseTheRequestOwner() = fixture { engine, host, _ ->
        host.holdMethod = "thread/compact/start"
        val request = launch { engine.compactNative() }
        waitForCondition { host.processes.last().requests.any { it["method"]?.jsonPrimitive?.content == "thread/compact/start" } }
        val process = host.processes.last()
        process.compactionEvents()
        waitForCondition { engine.state.value.session!!.compaction.phase == "completed" }
        assertTrue(engine.state.value.busy)
        val id = process.requests.last { it["method"]?.jsonPrimitive?.content == "thread/compact/start" }["id"]!!
        process.emit("""{"id":$id,"result":{}}""")
        request.join()
        waitForCondition { !engine.state.value.busy }
    }

    @Test fun disconnectAndRestartRequireReconciliationWithoutReplayingCompact() = fixture { engine, host, workspace ->
        engine.compactNative(); engine.disconnect()
        val pending = engine.state.value.session!!.pendingCompaction
        assertNotNull(pending)
        assertNotNull(sendUnavailableReason(engine.state.value.session, false))
        host.reply = { _, request -> if (request["method"]?.jsonPrimitive?.content == "thread/turns/list")
            Json.parseToJsonElement("""{"result":{"data":[{"id":"turn-1","status":"completed","items":[]},{"id":"compact-1","status":"completed","itemsView":"full","items":[{"id":"summary-1","type":"contextCompaction"}]}],"nextCursor":null}}""").jsonObject else null }
        val owner = CoroutineScope(SupervisorJob() + coroutineContext.minusKey(Job))
        val restarted = EngineController(host, workspace, owner)
        try {
            yield(); restarted.recoverCompaction()
            assertNull(restarted.state.value.session!!.pendingCompaction)
            assertEquals("completed", restarted.state.value.session!!.compaction.phase)
            assertEquals(1, host.processes.sumOf { p -> p.requests.count { it["method"]?.jsonPrimitive?.content == "thread/compact/start" } })
            assertEquals(1, host.processes.sumOf { p -> p.requests.count { it["method"]?.jsonPrimitive?.content == "turn/start" } })
        } finally { restarted.disconnect(); owner.cancel() }
    }

    @Test fun automaticCompactionStaysInTheAcceptedTurnAndUsageIsNotCumulativeOccupancy() = fixture { engine, host, _ ->
        engine.send("next prompt")
        val process = host.processes.last()
        process.compactionEvents(turn = "turn-1", terminal = false)
        process.emit("""{"method":"thread/tokenUsage/updated","params":{"threadId":"thread-1","turnId":"turn-1","tokenUsage":{"total":{"totalTokens":900000},"last":{"totalTokens":8000},"modelContextWindow":128000}}}""")
        waitForCondition { engine.state.value.session!!.contextUsage != null }
        val usage = engine.state.value.session!!.contextUsage!!
        assertEquals(8000L, usage.lastTokens)
        assertEquals(900000L, usage.totalTokens)
        assertEquals(128000L, usage.modelWindow)
        assertTrue(engine.state.value.busy)
        process.emit("""{"method":"item/completed","params":{"threadId":"thread-1","turnId":"turn-1","item":{"id":"summary-1","type":"contextCompaction"}}}""")
        waitForCondition { engine.state.value.session!!.compaction.phase == "completed" }
        assertTrue(engine.state.value.busy, "automatic compaction does not finish the user turn")
        assertTrue(process.requests.none { it["method"]?.jsonPrimitive?.content == "thread/compact/start" })
        process.emit("""{"method":"thread/tokenUsage/updated","params":{"threadId":"foreign","turnId":"turn-1","tokenUsage":{"total":{"totalTokens":1},"last":{"totalTokens":1}}}}""")
        delay(30); assertNull(engine.state.value.session!!.contextUsage, "usage preceding compaction is stale")
    }
}
