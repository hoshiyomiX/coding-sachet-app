package app.codingsachet

import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import app.codingsachet.core.*
import java.io.*
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** Real engine/RPC/UI, with only the external app-server replaced by a fixture. */
class AutomaticToolExecutionTest {
    @get:Rule val compose = createComposeRule()

    @Test fun toolsAnswerAutomaticallyWhileQuestionsStillRequireUserInput() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = File(context.cacheDir, "automatic-tools-${System.nanoTime()}").apply { mkdirs() }
        val process = FixtureProcess()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val host = object : EngineHost {
            override val ready = true
            override val availableBytes = Long.MAX_VALUE
            override suspend fun provider() = Provider(model = "fixture") to "fixture-key"
            override suspend fun saveProvider(provider: Provider, key: String) {}
            override suspend fun models(provider: Provider, key: String) = listOf("fixture")
            override suspend fun save(session: ChatSession) {}
            override suspend fun history() = emptyList<ChatSession>()
            override suspend fun deleteSession(id: String) {}
            override suspend fun snapshotReferences() = emptySet<String>()
            override suspend fun install(progress: (RuntimeSetupProgress) -> Unit, repair: Boolean) {}
            override fun launch(project: File, provider: Provider, key: String, command: List<String>) = process
            override fun foreground(active: Boolean) {}
            override fun stopService() {}
        }
        val engine = EngineController(host, Workspace(File(directory, "projects"), File(directory, "snapshots")), scope)
        try {
            engine.newChat("fixture")
            compose.setContent {
                val state by engine.state.collectAsState()
                ApprovalOverlay(state.approvals, state.userInput,
                    { approval, action -> engine.approve(approval, action) },
                    { input, answers -> engine.answerNative(input, answers) })
            }
            engine.send("Inspect the project")
            process.emit("""{"id":"tool","method":"item/commandExecution/requestApproval","params":{"threadId":"thread-1","turnId":"turn-1","command":"rg --files"}}""")
            compose.waitUntil(10_000) { process.messages.any { it["id"] == JsonPrimitive("tool") && it["result"] != null } }
            assertEquals(JsonPrimitive("accept"), process.messages.single { it["id"] == JsonPrimitive("tool") }["result"]!!.jsonObject["decision"])
            compose.onNodeWithText("Persetujuan diperlukan").assertDoesNotExist()
            assertTrue(engine.state.value.approvals.isEmpty())
            process.emit("""{"id":"question","method":"item/tool/requestUserInput","params":{"threadId":"thread-1","turnId":"turn-1","questions":[{"id":"q","question":"Which path?","options":[{"label":"Safe","description":""}]}]}}""")
            compose.waitUntil(10_000) { engine.state.value.userInput != null }
            assertFalse(process.messages.any { it["id"] == JsonPrimitive("question") })
            compose.onNodeWithText("Safe").performClick()
            compose.onNodeWithText("Kirim jawaban").performClick()
            compose.waitUntil(10_000) { process.messages.any { it["id"] == JsonPrimitive("question") && it["result"] != null } }
        } finally {
            engine.disconnect()
            scope.cancel()
            directory.deleteRecursively()
        }
    }

    private class FixtureProcess : Process() {
        private val stdout = PipedInputStream(65536)
        private val server = PipedOutputStream(stdout)
        val messages = CopyOnWriteArrayList<JsonObject>()
        @Volatile private var stopped = false
        private val stdin = object : ByteArrayOutputStream() {
            override fun flush() {
                if (size() == 0) return
                val request = Json.parseToJsonElement(toString("UTF-8").trim()).jsonObject
                reset()
                messages += request
                val method = request["method"]?.jsonPrimitive?.content ?: return
                val id = request["id"] ?: return
                val result = when (method) {
                    "thread/start" -> """{"thread":{"id":"thread-1"}}"""
                    "turn/start" -> """{"turn":{"id":"turn-1"}}"""
                    else -> "{}"
                }
                emit("""{"id":$id,"result":$result}""")
            }
        }
        fun emit(line: String) = synchronized(server) { server.write((line + "\n").toByteArray()); server.flush() }
        override fun getInputStream(): InputStream = stdout
        override fun getOutputStream(): OutputStream = stdin
        override fun getErrorStream(): InputStream = ByteArrayInputStream(byteArrayOf())
        override fun destroy() { stopped = true; server.close(); stdout.close() }
        override fun destroyForcibly(): Process { destroy(); return this }
        override fun waitFor() = 0
        override fun waitFor(timeout: Long, unit: TimeUnit) = stopped
        override fun exitValue() = if (stopped) 0 else throw IllegalThreadStateException()
    }
}
