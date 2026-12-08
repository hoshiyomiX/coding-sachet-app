package app.codingsachet.core

import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import kotlin.test.*

/** Durable server fixture shared by successive real RPC transports. */
private class ThreadServer {
    val turns = mutableListOf<String>()
    var supported = true
    var failure: String? = null
    var earlyCompletion = false
    var onRevert: (() -> Unit)? = null
    var next = 0
    var searchPages = false
    private val loaded = mutableSetOf<ScriptedProcess>()
    fun reply(process: ScriptedProcess, request: JsonObject): JsonObject? {
        val method = request["method"]!!.jsonPrimitive.content
        val params = request["params"] as? JsonObject ?: return null
        fun result(text: String) = buildJsonObject { put("result", Json.parseToJsonElement(text)) }
        fun error(text: String) = buildJsonObject { putJsonObject("error") { put("code", -32600); put("message", text) } }
        if (method in NativeThreads.METHODS && params["threadId"] == null && method != "thread/list")
            return error(if (supported) "Invalid request: missing field `threadId`" else "unknown variant `$method`")
        if (method == failure) return error("fixture rejected $method")
        return when (method) {
            "thread/start", "thread/resume" -> { loaded += process; null }
            "turn/start" -> {
                val id = "turn-${++next}"; turns += id
                if (earlyCompletion) process.emit("""{"method":"turn/completed","params":{"threadId":"thread-1","turn":{"id":"$id","status":"completed"}}}""")
                result("""{"turn":{"id":"$id"}}""")
            }
            "thread/turns/list" -> result(buildJsonObject { putJsonArray("data") { turns.forEach { addJsonObject { put("id", it); put("status", "completed") } } }; put("nextCursor", JsonNull) }.toString())
            "thread/revert" -> {
                if (process !in loaded) return error("thread not found: thread-1")
                val at = turns.indexOf(params["beforeTurnId"]!!.jsonPrimitive.content)
                if (at < 0) error("turn not found") else {
                    turns.subList(at, turns.size).clear(); onRevert?.invoke()
                    result("""{"thread":{"id":"thread-1","turns":[]}}""")
                }
            }
            "thread/list" -> if (!supported) error("unknown variant `thread/list`") else if (searchPages && params["searchTerm"] != null) {
                result(if (params["cursor"] == null) """{"data":[{"id":"thread-1"}],"nextCursor":"page-2"}"""
                    else """{"data":[{"id":"thread-1"},{"id":"thread-2"}],"nextCursor":"page-2"}""")
            } else result("""{"data":[{"id":"thread-1","name":"Native title"},{"id":"foreign","name":"Unrelated"}],"nextCursor":null}""")
            else -> null
        }
    }
}

class ChatManagementTest {
    private fun fixture(test: suspend CoroutineScope.(EngineController, TestHost, ThreadServer, File) -> Unit) = runBlocking {
        val dir = Files.createTempDirectory("chat-actions").toFile()
        val owner = CoroutineScope(SupervisorJob() + coroutineContext.minusKey(Job))
        val host = TestHost(); val server = ThreadServer(); host.reply = server::reply
        val engine = EngineController(host, Workspace(File(dir, "projects"), File(dir, "snapshots")), owner)
        try { yield(); engine.newProject("demo"); test(engine, host, server, dir) }
        finally { host.failSave = false; engine.disconnect(); owner.cancel(); dir.deleteRecursively() }
    }
    private suspend fun complete(engine: EngineController, host: TestHost, server: ThreadServer, text: String) {
        engine.send(text)
        host.processes.last().emit("""{"method":"turn/completed","params":{"threadId":"thread-1","turn":{"id":"${server.turns.last()}","status":"completed"}}}""")
        waitForCondition { !engine.state.value.busy }
    }
    @Test fun verifiedIdsPersistEvenWhenCompletionPrecedesStartResponse() = fixture { engine, host, server, _ ->
        server.earlyCompletion = true; engine.send("first")
        waitForCondition { !engine.state.value.busy }
        val session = host.saved.getValue(engine.state.value.session!!.id)
        assertEquals("thread-1", session.threadId)
        assertEquals("turn-1", session.messages.first().nativeTurnId)
        assertTrue(session.messages.first().turnCompleted)
        assertNull(editUnavailableReason(session, 0))
    }
    @Test fun unsupportedMethodsAndNativeFailuresCannotChangeLocalMetadata() = fixture { engine, host, server, _ ->
        complete(engine, host, server, "first"); val session = engine.state.value.session!!
        server.supported = false
        assertFails { engine.renameSession(session.id, "wrong") }
        assertEquals(session.title, engine.state.value.session!!.title)
        server.supported = true; server.failure = "thread/archive"
        assertFails { engine.archiveSession(session.id, true) }
        assertFalse(engine.state.value.session!!.archived)
        engine.pinSession(session.id, true)
        assertTrue(host.saved.getValue(session.id).pinned)
    }
    @Test fun lifecycleMutatesNativeFirstAndSearchNeverImportsForeignThreads() = fixture { engine, host, server, _ ->
        complete(engine, host, server, "first"); val id = engine.state.value.session!!.id
        engine.renameSession(id, "Renamed"); assertEquals("Renamed", host.saved.getValue(id).title)
        engine.searchThreads("Native", false)
        assertEquals(listOf(id), engine.state.value.searchResults.map { it.id })
        engine.archiveSession(id, true); assertTrue(host.saved.getValue(id).archived)
        engine.archiveSession(id, false); assertFalse(host.saved.getValue(id).archived)
        assertFails { engine.deleteSession(id, false) }
        server.failure = "thread/delete"; assertFails { engine.deleteSession(id, true) }; assertTrue(host.saved.containsKey(id))
        server.failure = null; engine.deleteSession(id, true)
        assertFalse(host.saved.containsKey(id)); assertTrue(engine.workspace.project("demo").exists())
        assertTrue(host.processes.flatMap { it.requests }.any { it["method"]?.jsonPrimitive?.content == "thread/delete" && it["params"]?.jsonObject?.get("threadId") != null })
    }
    @Test fun searchPaginationDeduplicatesAndStopsRepeatedCursor() = fixture { engine, host, server, _ ->
        complete(engine, host, server, "first"); val first = engine.state.value.session!!
        val second = first.copy(id = "second-session", threadId = "thread-2")
        host.saved[second.id] = second; engine.pinSession(first.id, true)
        server.searchPages = true
        engine.searchThreads("query")
        assertEquals(listOf(first.id), engine.state.value.searchResults.map { it.id })
        assertEquals("page-2", engine.state.value.searchCursor)
        engine.searchThreads("query", more = true)
        assertEquals(listOf(first.id, second.id), engine.state.value.searchResults.map { it.id })
        assertNull(engine.state.value.searchCursor)
        engine.searchThreads("different", archived = true)
        assertEquals("different", engine.state.value.searchTerm)
        assertTrue(engine.state.value.searchArchived)
        assertEquals(listOf(first.id), engine.state.value.searchResults.map { it.id })
    }
    @Test fun revertResendsSameThreadAfterDurablePrefixAndLeavesWorkspaceUntouched() = fixture { engine, host, server, _ ->
        complete(engine, host, server, "first"); complete(engine, host, server, "second")
        val file = File(engine.workspace.project("demo"), "file").apply { writeText("current workspace") }
        val old = engine.state.value.session!!
        server.onRevert = { assertNotNull(host.saved.getValue(old.id).pendingRevert) }
        engine.editAndResend(2, "edited second", true)
        val session = engine.state.value.session!!
        assertEquals(old.id, session.id); assertEquals(old.threadId, session.threadId)
        assertEquals(listOf("first", "", "edited second", ""), session.messages.map { it.text })
        assertEquals(listOf("turn-1", "turn-3"), server.turns)
        assertEquals("current workspace", file.readText())
        assertTrue(host.processes.flatMap { it.requests }.none { it["method"]?.jsonPrimitive?.content == "thread/fork" })
    }
    @Test fun revertResumesUnloadedThreadBeforeRemovingHistory() = fixture { engine, host, server, _ ->
        complete(engine, host, server, "first"); engine.disconnect()
        engine.editAndResend(0, "replacement", true)
        assertEquals(listOf("turn-2"), server.turns)
        val methods = host.processes.last().requests.filter { it["params"]?.jsonObject?.get("threadId") != null }
            .map { it["method"]!!.jsonPrimitive.content }
        assertTrue(methods.indexOf("thread/resume") in 0 until methods.indexOf("thread/revert"))
        assertEquals("thread-1", engine.state.value.session!!.threadId)
    }
    @Test fun rejectedRevertKeepsTranscriptAndFailedResendKeepsEditedDraft() = fixture { engine, host, server, _ ->
        complete(engine, host, server, "first"); val old = engine.state.value.session!!
        assertFails { engine.editAndResend(0, "edit", false) }
        server.failure = "thread/revert"; assertFails { engine.editAndResend(0, "edit", true) }
        assertEquals(old.messages, engine.state.value.session!!.messages)
        server.failure = "turn/start"; engine.editAndResend(0, "edit", true)
        val session = engine.state.value.session!!
        assertTrue(session.messages.isEmpty(), "a rejected resend must retain only the reverted prefix")
        assertEquals("edit", session.draft); assertNull(session.pendingRevert)
    }
    @Test fun acceptedResendKeepsDraftUntilNativeTurnSucceeds() = fixture { engine, host, server, _ ->
        complete(engine, host, server, "first"); complete(engine, host, server, "second")
        engine.editAndResend(2, "edited", true)
        assertEquals("edited", host.saved.getValue(engine.state.value.session!!.id).draft)
        host.processes.last().emit("""{"method":"turn/completed","params":{"threadId":"thread-1","turn":{"id":"turn-3","status":"failed"}}}""")
        waitForCondition { !engine.state.value.busy }
        val failed = host.saved.getValue(engine.state.value.session!!.id)
        assertEquals("edited", failed.draft)
        assertEquals(listOf("first", "edited"), failed.messages.filter { it.role == "user" }.map { it.text })
        complete(engine, host, server, "manual retry")
        assertEquals("", engine.state.value.session!!.draft)
    }
    @Test fun failedLocalWriteAfterRevertBlocksSendAndRecoveryDoesNotRepeatRevert() = fixture { engine, host, server, _ ->
        complete(engine, host, server, "first"); val id = engine.state.value.session!!.id
        server.onRevert = { host.failSave = true }
        assertFails { engine.editAndResend(0, "recover me", true) }
        assertNotNull(engine.state.value.session!!.pendingRevert)
        assertFails { engine.send("must block") }
        assertEquals(1, host.processes.flatMap { it.requests }.count { it["method"]?.jsonPrimitive?.content == "turn/start" })
        host.failSave = false
        // Reload exactly the on-disk operation marker, as after process death.
        engine.select(host.saved.getValue(id)); engine.recoverRevert()
        assertTrue(host.saved.getValue(id).messages.isEmpty())
        assertEquals("recover me", host.saved.getValue(id).draft)
        assertNull(host.saved.getValue(id).pendingRevert)
        assertEquals(1, host.processes.flatMap { it.requests }.count { it["method"]?.jsonPrimitive?.content == "thread/revert" && it["params"]?.jsonObject?.get("threadId") != null })
    }
    @Test fun pendingRevertAndLegacyOrBusyTurnsCannotBeResent() = fixture { engine, host, server, _ ->
        engine.send("busy")
        assertFails { engine.editAndResend(0, "wrong", true) }
        host.processes.last().emit("""{"method":"turn/completed","params":{"threadId":"thread-1","turn":{"id":"turn-1","status":"completed"}}}""")
        waitForCondition { !engine.state.value.busy }
        val legacy = engine.state.value.session!!.copy(messages = listOf(Message("user", "old")))
        engine.select(legacy); assertFails { engine.editAndResend(0, "wrong", true) }
    }
    @Test fun lateEventsFromRemovedTurnsCannotModifyReplacement() = fixture { engine, host, server, _ ->
        complete(engine, host, server, "first"); engine.editAndResend(0, "replacement", true)
        val process = host.processes.last()
        process.emit("""{"method":"item/agentMessage/delta","params":{"threadId":"thread-1","turnId":"turn-1","delta":"stale"}}""")
        process.emit("""{"method":"turn/completed","params":{"threadId":"thread-1","turn":{"id":"turn-1","status":"completed"}}}""")
        delay(80)
        assertEquals("", engine.state.value.session!!.messages.last().text)
        assertTrue(engine.state.value.busy)
    }
    @Test fun cancelledRevertRequiresReconciliationWithoutBlindResend() = fixture { engine, host, server, _ ->
        complete(engine, host, server, "first")
        host.holdRevert = true
        val job = launch { engine.editAndResend(0, "uncertain", true) }
        waitForCondition { host.processes.last().requests.any { it["method"]?.jsonPrimitive?.content == "thread/revert" && it["params"]?.jsonObject?.get("threadId") != null } }
        engine.disconnect(); job.join()
        assertNotNull(engine.state.value.session!!.pendingRevert)
        assertFails { engine.send("must block") }
        host.holdRevert = false; engine.recoverRevert()
        assertEquals("first", engine.state.value.session!!.messages.first().text)
        assertEquals("uncertain", engine.state.value.session!!.draft)
        assertNull(engine.state.value.session!!.pendingRevert)
        assertEquals(1, server.turns.size)
    }
    @Test fun recoveryBlocksContextChangesAndArchivedChatsCannotSend() = fixture { engine, host, server, _ ->
        complete(engine, host, server, "first")
        val session = engine.state.value.session!!
        engine.select(session.copy(archived = true)); assertFails { engine.send("blocked") }
        engine.select(session.copy(pendingRevert = PendingRevert("thread-1", "turn-1", 0, listOf("turn-1"))))
        assertFails { engine.compactNative() }
        assertFails { engine.saveProvider(Provider(model = "changed"), "new-key") }
        assertFails { engine.restore() }
        assertEquals("thread-1", engine.state.value.session!!.threadId)
    }
    @Test fun savedDraftCannotOverwriteConcurrentSend() = fixture { engine, host, _, _ ->
        host.saveEntered = CompletableDeferred(); host.saveRelease = CompletableDeferred()
        val save = launch { engine.saveDraft("draft") }
        host.saveEntered!!.await()
        try {
            assertTrue(engine.state.value.busy)
            assertFails { engine.send("must wait") }
        } finally { host.saveRelease!!.complete(Unit); save.join() }
        assertEquals("draft", engine.state.value.session!!.draft)
    }
    @Test fun displayedContentExcludesKnownProviderKey() = fixture { engine, _, _, _ ->
        assertEquals("copy [redacted] safely", engine.visibleText("copy test-key safely"))
    }
}
