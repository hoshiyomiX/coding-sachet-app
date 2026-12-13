package app.codingsachet.core

import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.*
import kotlinx.serialization.json.*
import kotlin.test.*

/** Durable server fixture shared by successive real RPC transports. */
private class ThreadServer {
    val turns = mutableListOf<String>()
    val prompts = mutableMapOf<String, String>()
    val outputs = mutableMapOf<String, String>()
    val statuses = mutableMapOf<String, String>()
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
        if (!supported && method in NativeThreads.METHODS) return buildJsonObject {
            putJsonObject("error") { put("code", -32601); put("message", "Method not found: $method") }
        }
        if (method in NativeThreads.METHODS && params["threadId"] == null && method != "thread/list")
            return error(if (supported) "Invalid request: missing field `threadId`" else "unknown variant `$method`")
        if (method == failure) return error("fixture rejected $method")
        return when (method) {
            "thread/start", "thread/resume" -> { loaded += process; null }
            "turn/start" -> {
                val id = "turn-${++next}"; turns += id
                prompts[id] = params["input"]!!.jsonArray.single().jsonObject["text"]!!.jsonPrimitive.content
                if (earlyCompletion) process.emit("""{"method":"turn/completed","params":{"threadId":"thread-1","turn":{"id":"$id","status":"completed"}}}""")
                result("""{"turn":{"id":"$id"}}""")
            }
            "thread/turns/list" -> result(buildJsonObject {
                val listed = if (params["sortDirection"]?.jsonPrimitive?.content == "desc") turns.asReversed().take(1) else turns
                putJsonArray("data") { listed.forEach { id -> addJsonObject {
                    put("id", id); put("status", statuses[id] ?: "completed")
                    put("itemsView", "full")
                    putJsonArray("items") {
                        prompts[id]?.let { prompt -> addJsonObject {
                            put("type", "userMessage"); put("id", "$id-user")
                            putJsonArray("content") { addJsonObject { put("type", "text"); put("text", prompt) } }
                        } }
                        outputs[id]?.let { output -> addJsonObject { put("type", "agentMessage"); put("id", "$id-agent"); put("text", output) } }
                    }
                } } }; put("nextCursor", JsonNull)
            }.toString())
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
    private fun fixture(dispatcher: CoroutineDispatcher? = null, test: suspend CoroutineScope.(EngineController, TestHost, ThreadServer, File) -> Unit) = runBlocking {
        val dir = Files.createTempDirectory("chat-actions").toFile()
        val owner = CoroutineScope(SupervisorJob() + (dispatcher ?: coroutineContext.minusKey(Job)))
        val host = TestHost(); val server = ThreadServer(); host.reply = server::reply
        val engine = EngineController(host, Workspace(File(dir, "projects"), File(dir, "snapshots")), owner)
        try {
            withTimeout(5_000) { engine.state.first { !it.loading && !it.busy && !it.runtimeSetupActive } }
            engine.newProject("demo")
            test(engine, host, server, dir)
        }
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
    @Test fun inactiveLifecycleReconnectsToActiveProjectBeforeSending() {
        for (action in listOf("rename", "archive", "delete")) fixture { engine, host, _, _ ->
            val active = engine.state.value.session!!
            val other = ChatSession("other-chat", "other-project", threadId = "other-thread")
            engine.workspace.project(other.project); host.saved[other.id] = other
            engine.pinSession(active.id, true)
            when (action) {
                "rename" -> engine.renameSession(other.id, "Renamed")
                "archive" -> engine.archiveSession(other.id, true)
                else -> engine.deleteSession(other.id, true)
            }
            assertEquals(active.id, engine.state.value.session!!.id)
            assertEquals("other-project", host.launchedProjects.last().name)
            engine.send("work in active project")
            assertEquals("demo", host.launchedProjects.last().name, "$action must not leave another project's mount active")
            assertTrue(host.processes[host.processes.lastIndex - 1].destroyed)
        }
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
    @Test fun openingCachedSearchResultCannotOverwriteNewerTranscript() = fixture { engine, host, server, _ ->
        complete(engine, host, server, "first")
        engine.searchThreads("Native")
        val cached = engine.state.value.searchResults.single()
        complete(engine, host, server, "second")
        engine.select(cached); engine.saveDraft("draft after opening search")
        assertEquals(listOf("first", "second"), host.saved.getValue(cached.id).messages.filter { it.role == "user" }.map { it.text })
        assertEquals(4, engine.state.value.searchResults.single().messages.size)
    }
    @Test fun openingCachedSearchCannotRestoreResetThreadIdentity() = fixture { engine, host, server, _ ->
        complete(engine, host, server, "first")
        engine.searchThreads("Native")
        val cached = engine.state.value.searchResults.single()
        engine.saveProvider(Provider(model = "changed"), "changed-key")
        engine.select(cached); engine.saveDraft("draft after reset")
        assertNull(host.saved.getValue(cached.id).threadId)
        assertNotNull(editUnavailableReason(engine.state.value.session!!, 0))
        assertTrue(engine.state.value.searchResults.isEmpty())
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
        host.saved[legacy.id] = legacy; engine.select(legacy); assertFails { engine.editAndResend(0, "wrong", true) }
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
    @Test fun removedTurnEventsBeforeReplacementAcceptanceCannotPoisonNewTurn() = fixture { engine, host, server, _ ->
        complete(engine, host, server, "first")
        host.holdTurn = true
        val sending = launch { engine.editAndResend(0, "replacement", true) }
        waitForCondition { host.processes.size == 2 && host.processes.last().requests.any { it["method"]?.jsonPrimitive?.content == "turn/start" } }
        val process = host.processes.last()
        process.emit("""{"method":"item/agentMessage/delta","params":{"threadId":"thread-1","turnId":"turn-1","delta":"STALE_REMOVED_TURN"}}""")
        process.emit("""{"method":"turn/completed","params":{"threadId":"thread-1","turn":{"id":"turn-1","status":"completed"}}}""")
        process.emit("""{"method":"error","params":{}}""")
        waitForCondition { engine.state.value.info.startsWith("Engine melaporkan error") }
        assertEquals("", engine.state.value.session!!.messages.last().text)
        assertTrue(engine.state.value.busy)
        val request = process.requests.last { it["method"]?.jsonPrimitive?.content == "turn/start" }
        process.emit("""{"id":${request["id"]},"result":{"turn":{"id":"turn-2"}}}""")
        sending.join()
        assertEquals("turn-2", engine.state.value.session!!.messages.first().nativeTurnId)
        assertEquals("", engine.state.value.session!!.messages.last().text)
        assertTrue(engine.state.value.busy, "stale completion cannot finish the replacement")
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
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun acceptedResendTimeoutBlocksUntilVerifiedRecoveryAfterRestart() {
        val clock = TestCoroutineScheduler(); val dispatcher = UnconfinedTestDispatcher(clock)
        fixture(dispatcher) { engine, host, server, dir ->
            val store = SessionStore(File(dir, "sessions")); host.store = store
            complete(engine, host, server, "first"); complete(engine, host, server, "second")
            host.holdTurn = true
            val sending = launch(dispatcher) { engine.editAndResend(2, "edited second", true) }
            waitForCondition { host.processes.size == 2 && host.processes.last().requests.any { it["method"]?.jsonPrimitive?.content == "turn/start" } }
            server.turns += "turn-3"; server.prompts["turn-3"] = "edited second"
            server.outputs["turn-3"] = "Recovered test-key response"
            host.processes.last().emit("""{"method":"turn/started","params":{"threadId":"thread-1","turn":{"id":"turn-3","status":"inProgress"}}}""")
            clock.advanceTimeBy(30_001); clock.runCurrent()
            waitForCondition { sending.isCompleted }
            assertNotNull(sendUnavailableReason(engine.state.value.session, false), "uncertain resend must block sending")
            assertFails { engine.send("must block") }
            val savedId = engine.state.value.session!!.id
            host.saved[savedId] = store.history().single()
            val reloaded = EngineController(host, engine.workspace, this)
            try {
                yield(); assertNotNull(sendUnavailableReason(reloaded.state.value.session, false))
                host.holdTurn = false
                reloaded.recoverRevert()
                val recovered = host.saved.getValue(reloaded.state.value.session!!.id)
                assertEquals(listOf("first", "edited second"), recovered.messages.filter { it.role == "user" }.map { it.text })
                assertEquals("turn-3", recovered.messages[2].nativeTurnId)
                assertTrue(recovered.messages[2].turnCompleted)
                assertEquals("Recovered [redacted] response", recovered.messages.last().text)
                assertEquals("edited second", recovered.draft)
                assertNull(sendUnavailableReason(recovered, false))
                assertEquals(3, host.processes.flatMap { it.requests }.count { it["method"]?.jsonPrimitive?.content == "turn/start" })
                assertEquals(1, host.processes.flatMap { it.requests }.count { it["method"]?.jsonPrimitive?.content == "thread/revert" && it["params"]?.jsonObject?.get("threadId") != null })
            } finally { reloaded.disconnect() }
        }
    }
    @Test fun cancelledUnacceptedResendRecoversPrefixAndDraftWithoutRepeatingRevert() = fixture { engine, host, server, _ ->
        complete(engine, host, server, "first"); complete(engine, host, server, "second")
        host.holdTurn = true
        val sending = launch { engine.editAndResend(2, "replacement", true) }
        waitForCondition { host.processes.size == 2 && host.processes.last().requests.any { it["method"]?.jsonPrimitive?.content == "turn/start" } }
        engine.disconnect(); sending.join()
        assertNotNull(sendUnavailableReason(engine.state.value.session, false))
        host.holdTurn = false; engine.select(host.saved.getValue(engine.state.value.session!!.id)); engine.recoverRevert()
        assertEquals(listOf("first"), engine.state.value.session!!.messages.filter { it.role == "user" }.map { it.text })
        assertEquals("replacement", engine.state.value.session!!.draft)
        assertNull(sendUnavailableReason(engine.state.value.session, false))
        assertEquals(listOf("turn-1"), server.turns)
    }
    @Test fun failedCompletionWriteKeepsResendBlockedUntilRecovery() = fixture { engine, host, server, _ ->
        complete(engine, host, server, "first")
        engine.editAndResend(0, "replacement", true)
        host.failSave = true
        host.processes.last().emit("""{"method":"turn/completed","params":{"threadId":"thread-1","turn":{"id":"turn-2","status":"completed"}}}""")
        waitForCondition { !engine.state.value.busy }
        assertNotNull(sendUnavailableReason(engine.state.value.session, false), "a failed completion write must retain recovery state")
        host.failSave = false; engine.recoverRevert()
        assertEquals(listOf("replacement"), engine.state.value.session!!.messages.filter { it.role == "user" }.map { it.text })
        assertEquals("turn-2", engine.state.value.session!!.messages.first().nativeTurnId)
        assertNull(sendUnavailableReason(engine.state.value.session, false))
    }
    @Test fun resendRecoveryRejectsForeignOrActiveNativeTurnsAndBlocksContextChanges() = fixture { engine, host, server, _ ->
        complete(engine, host, server, "first")
        host.holdTurn = true
        val sending = launch { engine.editAndResend(0, "replacement", true) }
        waitForCondition { host.processes.size == 2 && host.processes.last().requests.any { it["method"]?.jsonPrimitive?.content == "turn/start" } }
        engine.disconnect(); sending.join(); host.holdTurn = false
        val pending = host.saved.getValue(engine.state.value.session!!.id)
        assertNotNull(pending.pendingResend)
        assertNotNull(editUnavailableReason(pending, 0))
        assertNotNull(nativeActionUnavailableReason(pending, "thread/delete", NativeThreads.METHODS, false))
        assertFails { engine.compactNative() }; assertFails { engine.restore() }
        assertFails { engine.saveProvider(Provider(model = "changed"), "other-key") }
        assertFails { engine.selectNative(null, null, null) }
        assertFails { engine.renameSession(pending.id, "must not change") }
        assertFails { engine.archiveSession(pending.id, true) }; assertFails { engine.deleteSession(pending.id, true) }
        server.turns += "turn-2"; server.prompts["turn-2"] = "foreign prompt"
        assertFails { engine.recoverRevert() }
        assertNotNull(engine.state.value.session!!.pendingResend)
        server.prompts["turn-2"] = "replacement"; server.statuses["turn-2"] = "inProgress"
        assertFails { engine.recoverRevert() }
        assertNotNull(engine.state.value.session!!.pendingResend)
        server.statuses["turn-2"] = "completed"; engine.recoverRevert()
        assertEquals("replacement", engine.state.value.session!!.messages.first().text)
        assertNull(sendUnavailableReason(engine.state.value.session, false))
    }
    @Test fun recoveryBlocksContextChangesAndArchivedChatsCannotSend() = fixture { engine, host, server, _ ->
        complete(engine, host, server, "first")
        val session = engine.state.value.session!!
        val archived = session.copy(archived = true); host.saved[session.id] = archived
        engine.select(archived); assertFails { engine.send("blocked") }
        val pending = session.copy(pendingRevert = PendingRevert("thread-1", "turn-1", 0, listOf("turn-1")))
        host.saved[session.id] = pending; engine.select(pending)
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
