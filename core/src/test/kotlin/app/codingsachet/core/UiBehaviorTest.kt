package app.codingsachet.core

import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import kotlin.test.*

class UiBehaviorTest {
    @Test fun savingProviderWithoutModelDoesNotInventADefault() {
        val config = Provider("https://example.com/v1").config()
        assertFalse(config.lineSequence().any { it.trim().startsWith("model =") })
        assertTrue(config.contains("wire_api = \"responses\""))
    }
    @Test fun idleUnknownOrDisconnectedStillShowsReadyButRealErrorsAreRed() {
        for (bridge in LinkState.entries) for (provider in LinkState.entries) {
            assertEquals(AppStatus.READY, appStatus(AppState(loading = false, bridge = bridge, providerLink = provider)))
        }
        assertEquals(AppStatus.ERROR, appStatus(AppState(error = "HTTP 401")))
        assertEquals(AppStatus.CONNECTING, appStatus(AppState(busy = true, bridge = LinkState.CHECKING)))
        assertEquals(AppStatus.STREAMING, appStatus(AppState(busy = true, bridge = LinkState.CONNECTED, providerLink = LinkState.STREAMING)))
        assertEquals(AppStatus.PROCESSING, appStatus(AppState(busy = true, bridge = LinkState.CONNECTED)))
    }
    @Test fun nativeActionsDoNotRequireAnAdvertisedCapabilityCache() = fixture { engine, host ->
        val session = engine.state.value.session!!.copy(threadId = "thread-1")
        host.saved[session.id] = session; engine.select(session)
        assertTrue(engine.state.value.nativeThreadMethods.isEmpty())
        assertNull(nativeActionUnavailableReason(session, "thread/name/set", emptySet(), false))
        engine.renameSession(session.id, "Renamed")
        assertEquals("Renamed", host.saved.getValue(session.id).title)
        val requests = host.processes.last().requests.filter { it["method"]?.jsonPrimitive?.content == "thread/name/set" }
        assertEquals(1, requests.size)
        assertEquals("thread-1", requests.single()["params"]!!.jsonObject["threadId"]!!.jsonPrimitive.content)
    }
    @Test fun failingMetadataDoesNotBlockOtherNativeActions() {
        for (failedMethod in listOf("model/list", "collaborationMode/list")) fixture { engine, host ->
            host.nativeMetadata = true
            val session = engine.state.value.session!!.copy(threadId = "thread-1", selectedModel = "native", effort = "high", mode = "plan")
            host.saved[session.id] = session; engine.select(session)
            host.reply = { _, request ->
                if (request["method"]?.jsonPrimitive?.content == failedMethod) Json.parseToJsonElement(
                    """{"error":{"code":-32601,"message":"Metadata unsupported"}}""").jsonObject else null
            }
            engine.renameSession(session.id, "Still supported")
            engine.archiveSession(session.id, true); engine.archiveSession(session.id, false)
            engine.compactNative()
            val compactProcess = host.processes.last()
            compactProcess.emit("""{"method":"item/completed","params":{"threadId":"thread-1","turnId":"compact-meta","item":{"id":"compacted","type":"contextCompaction"}}}""")
            compactProcess.emit("""{"method":"turn/completed","params":{"threadId":"thread-1","turn":{"id":"compact-meta","status":"completed"}}}""")
            waitForCondition { !engine.state.value.busy }
            assertEquals("Still supported", host.saved.getValue(session.id).title)
            assertFailsWith<RpcFailure> { engine.discoverNative() }
            assertEquals(session.messages, engine.state.value.session!!.messages)
            engine.deleteSession(session.id, true)
            val methods = host.processes.flatMap { it.requests }.mapNotNull { it["method"]?.jsonPrimitive?.content }
            for (method in listOf("thread/name/set", "thread/archive", "thread/unarchive", "thread/compact/start", "thread/delete")) assertTrue(method in methods)
        }
    }
    @Test fun providerCheckUsesUnsavedCredentialsWithoutTouchingCurrentChatOrConfig() = fixture { engine, host ->
        val before = engine.state.value
        val stored = host.saved.toMap()
        val check = engine.checkProvider(Provider("https://unsaved.example/v1"), "unsaved-secret")
        assertEquals(listOf("test"), check.models)
        assertNull(check.responsesVerified)
        assertEquals(before.provider, engine.state.value.provider)
        assertEquals(before.session, engine.state.value.session)
        assertEquals(stored, host.saved)
        assertTrue(host.processes.isEmpty())
        assertEquals(listOf("demo"), engine.workspace.projects())
    }
    @Test fun modelLessProviderSavePreservesLegacyModelAndUnchangedThread() = fixture { engine, host ->
        val provider = engine.state.value.provider
        val session = engine.state.value.session!!.copy(threadId = "thread-1", messages = listOf(
            Message("user", "history", nativeThreadId = "thread-1", nativeTurnId = "turn-1", turnCompleted = true)))
        host.saved[session.id] = session; engine.select(session)
        val other = session.copy(id = "unrelated-chat", project = "other-project", threadId = "other-thread")
        host.saved[other.id] = other
        engine.saveProvider(Provider(provider.baseUrl + "/"), "rotated-key")
        assertEquals(provider, host.providerSaves.last().first)
        assertEquals(provider, engine.state.value.provider)
        assertEquals(session, host.saved.getValue(session.id))
        assertEquals(other, host.saved.getValue(other.id))
        engine.saveProvider(Provider("https://changed.example/v1"), "rotated-key")
        assertEquals(provider.model, host.providerSaves.last().first.model)
        assertNull(engine.state.value.session!!.threadId)
        assertEquals(session.messages, engine.state.value.session!!.messages)
        assertEquals(other, host.saved.getValue(other.id))
    }
    @Test fun delayedDraftForOldChatCannotOverwriteActiveChatAndSwitchFlushesTyping() = fixture { engine, host ->
        val first = engine.state.value.session!!
        engine.updateDraft(first.id, "typed before navigation")
        engine.newChat("demo")
        val second = engine.state.value.session!!
        engine.updateDraft(first.id, "late old callback")
        engine.updateDraft(second.id, "second draft")
        engine.flushDraft()
        assertEquals("typed before navigation", host.saved.getValue(first.id).draft)
        assertEquals("second draft", host.saved.getValue(second.id).draft)
        engine.select(first)
        assertEquals("typed before navigation", engine.state.value.session!!.draft)
    }
    @Test fun typingDuringSuspendedDraftWritePersistsTheLatestText() = fixture { engine, host ->
        val session = engine.state.value.session!!
        host.saveEntered = CompletableDeferred(); host.saveRelease = CompletableDeferred()
        engine.updateDraft(session.id, "older draft")
        val flush = launch { engine.flushDraft() }
        host.saveEntered!!.await()
        try {
            engine.updateDraft(session.id, "latest draft typed during storage")
            assertEquals("latest draft typed during storage", engine.state.value.session!!.draft)
        } finally { host.saveRelease!!.complete(Unit); flush.join() }
        engine.flushDraft()
        assertEquals("latest draft typed during storage", host.saved.getValue(session.id).draft)
        assertEquals("latest draft typed during storage", engine.state.value.session!!.draft)
    }
    @Test fun selectingAProjectReusesItsChatInsteadOfCreatingMoreHistory() = fixture { engine, host ->
        val demo = engine.state.value.session!!
        engine.newProject("other")
        val size = host.saved.size
        repeat(3) { engine.selectProject("demo") }
        assertEquals(demo.id, engine.state.value.session!!.id)
        assertEquals("demo", engine.state.value.selectedProject)
        assertEquals(size, host.saved.size)
    }
    @Test fun deletingActiveChatPrefersItsProjectAndNeverOpensLegacyDiagnostics() = fixture { engine, host ->
        val active = engine.state.value.session!!
        val sameProject = ChatSession("remaining-demo", "demo", lastActivityAt = 1)
        val otherProject = ChatSession("other-chat", "other-project", lastActivityAt = 10)
        val hidden = ChatSession("old-check", "connection-check", lastActivityAt = 20)
        val archived = ChatSession("archived-demo", "demo", archived = true, lastActivityAt = 30)
        for (chat in listOf(sameProject, otherProject, hidden, archived)) {
            engine.workspace.project(chat.project); host.saved[chat.id] = chat
        }
        engine.select(active)
        engine.deleteSession(active.id, true)
        assertEquals(sameProject.id, engine.state.value.session!!.id)
        assertEquals("demo", engine.state.value.selectedProject)
        engine.deleteSession(sameProject.id, true)
        assertEquals(otherProject.id, engine.state.value.session!!.id)
        assertEquals(otherProject.project, engine.state.value.selectedProject)
        engine.deleteSession(otherProject.id, true)
        assertNull(engine.state.value.session)
        assertEquals(otherProject.project, engine.state.value.selectedProject)
        assertEquals(hidden, host.saved.getValue(hidden.id))
        assertEquals(archived, host.saved.getValue(archived.id))
        assertTrue(engine.workspace.project("connection-check").exists())
    }
    @Test fun nativeErrorEventShowsRedDebugWithoutLeakingTheSavedKey() = fixture { engine, host ->
        engine.send("hello")
        host.processes.last().emit("""{"method":"error","params":{"error":{"message":"request rejected test-key","code":401}}}""")
        waitForCondition { engine.state.value.error != null }
        assertEquals(AppStatus.ERROR, appStatus(engine.state.value))
        val debug = engine.state.value.error!!
        assertTrue(debug.contains("401")); assertTrue(debug.contains("stage=native"))
        assertTrue(debug.contains("event=error")); assertFalse(debug.contains("test-key"))
    }
    private fun fixture(test: suspend CoroutineScope.(EngineController, TestHost) -> Unit) = runBlocking {
        val dir = Files.createTempDirectory("ui-policy").toFile()
        val host = TestHost(); val owner = CoroutineScope(SupervisorJob() + coroutineContext.minusKey(Job))
        val engine = EngineController(host, Workspace(File(dir, "projects"), File(dir, "snapshots")), owner)
        try { yield(); engine.newProject("demo"); test(engine, host) }
        finally { engine.disconnect(); owner.cancel(); dir.deleteRecursively() }
    }
}
