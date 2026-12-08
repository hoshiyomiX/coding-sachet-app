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
    @Test fun selectingAProjectReusesItsChatInsteadOfCreatingMoreHistory() = fixture { engine, host ->
        val demo = engine.state.value.session!!
        engine.newProject("other")
        val size = host.saved.size
        repeat(3) { engine.selectProject("demo") }
        assertEquals(demo.id, engine.state.value.session!!.id)
        assertEquals("demo", engine.state.value.selectedProject)
        assertEquals(size, host.saved.size)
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
