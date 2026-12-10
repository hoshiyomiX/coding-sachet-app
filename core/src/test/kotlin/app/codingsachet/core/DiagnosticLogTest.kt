package app.codingsachet.core

import java.nio.file.Files
import java.io.File
import kotlin.test.*

class DiagnosticLogTest {
    private fun line(time: String = "1700000001.123456", uid: String = "10123", pid: Int = 321, tag: String = "SachetEvent", body: String) =
        "$time $uid $pid $pid I $tag: $body"
    @Test fun logcatDropsOtherAppsOldEntriesAndUnstructuredConversationPayloads() {
        val policy = LogcatPolicy(10123, 321, 1700000000000, "session-1")
        val event = "{\"session\":\"session-1\",\"event\":\"app_start\"}"
        assertNull(policy.accept(line(uid = "10124", body = event)))
        assertNull(policy.accept(line(pid = 322, body = event)))
        assertNull(policy.accept(line(time = "1699999999.999999", body = event)))
        assertNull(policy.accept(line(tag = "OkHttp", body = "Authorization: Bearer private prompt output")))
        assertNull(policy.accept(line(body = "prompt=secret tool output")))
        assertNull(policy.accept(line(body = "{\"session\":\"old-session\",\"event\":\"app_start\"}")))
        val accepted = policy.accept(line(uid = "u0_a123", body = event))!!
        assertTrue(accepted.contains("app_start"))
    }
    @Test fun structuredEventsCannotSmuggleSecretsAndCrashesRetainFramesWithoutMessages() {
        val policy = LogcatPolicy(10123, 321, 1700000000000, "session-1")
        val event = policy.accept(line(body = "{\"session\":\"session-1\",\"event\":\"rpc_error\",\"method\":\"turn/start\",\"code\":401,\"prompt\":\"private\",\"message\":\"Bearer key\"}"))!!
        assertTrue(event.contains("turn/start")); assertTrue(event.contains("401"))
        assertFalse(event.contains("private")); assertFalse(event.contains("Bearer"))
        assertFalse(policy.accept(line(tag = "AndroidRuntime", body = "java.lang.IllegalStateException: secret prompt"))!!.contains("secret"))
        assertTrue(policy.accept(line(tag = "AndroidRuntime", body = " at app.codingsachet.MainActivity.onCreate(MainActivity.kt:50)"))!!.contains("MainActivity.kt:50"))
        assertNull(policy.accept(line(tag = "AndroidRuntime", body = "prompt and response dump")))
    }
    @Test fun turnTelemetryKeepsTimingAndCountsButDropsPromptAndResponseFields() {
        val policy = LogcatPolicy(10123, 321, 1700000000000, "session-1")
        val line = policy.accept(line(body = """{"session":"session-1","event":"turn_complete","status":"interrupted","elapsedMs":130000,"firstDeltaMs":null,"deltaCount":0,"prompt":"private prompt","response":"private answer"}"""))!!
        assertTrue(line.contains("130000")); assertTrue(line.contains("interrupted")); assertTrue(line.contains("deltaCount"))
        assertFalse(line.contains("private")); assertFalse(line.contains("response"))
    }
    @Test fun fileRotationPreservesStartupAndRecentRecordsWithinByteLimit() {
        val root = Files.createTempDirectory("diagnostics").toFile()
        try {
            repeat(4) { session ->
                val log = DiagnosticLog(root, "session-$session", "startup version=11 session=$session", maxBytes = 2048)
                repeat(90) { log.append("event-$it " + "あ".repeat(40)) }
                log.append("last failure frame"); log.flush()
                val text = log.file.readText()
                assertTrue(log.file.length() <= 2048)
                assertTrue(text.startsWith("startup version=11 session=$session"))
                assertTrue(text.contains("truncated")); assertTrue(text.contains("last failure frame"))
                assertFalse(text.contains('\uFFFD'))
            }
            assertEquals(3, root.listFiles()!!.count { it.extension == "log" })
            assertFalse(File(root, "session-0.log").exists())
        } finally { root.deleteRecursively() }
    }
    @Test fun repeatSummaryRetainsTheNumberWithoutSpammingDisk() {
        val root = Files.createTempDirectory("diagnostics").toFile()
        try {
            val log = DiagnosticLog(root, "session", "startup")
            repeat(1000) { log.append("same warning") }; log.append("next event"); log.flush()
            val text = log.file.readText()
            assertEquals(1, Regex("same warning").findAll(text).count())
            assertTrue(text.contains("repeated=999")); assertTrue(text.contains("next event"))
        } finally { root.deleteRecursively() }
    }
    @Test fun interruptedTemporaryFilesAreRemovedBeforeSessionRetention() {
        val root = Files.createTempDirectory("diagnostic-restart").toFile()
        try {
            repeat(5) { index ->
                File(root, "old-$index.log").apply { writeText("committed startup $index"); setLastModified(index.toLong() + 1) }
                File(root, "old-$index.log.new").writeBytes(ByteArray(2048))
            }
            File(root, "interrupted-without-commit.log.new").writeBytes(ByteArray(2048))
            val log = DiagnosticLog(root, "restart", "new startup", maxBytes = 2048)
            log.append("after restart"); log.flush()
            val artifacts = root.listFiles()!!
            assertTrue(artifacts.none { it.name.endsWith(".new") }, "orphan recorder files must not survive restart")
            assertEquals(3, artifacts.size)
            assertTrue(artifacts.sumOf { it.length() } <= 3 * 2048)
            assertTrue(File(root, "old-4.log").readText().contains("committed startup 4"))
            assertTrue(log.file.readText().contains("after restart"))
        } finally { root.deleteRecursively() }
    }
    @Test fun temporaryWriteSpaceIsIncludedInTheRecorderByteBudget() {
        val root = Files.createTempDirectory("diagnostic-budget").toFile()
        try {
            File(root, "oldest.log").apply { writeBytes(ByteArray(2048)); setLastModified(1) }
            File(root, "recent.log").apply { writeBytes(ByteArray(2048)); setLastModified(2) }
            val log = DiagnosticLog(root, "current", "startup", maxBytes = 2048)
            repeat(20) { log.append("$it " + "x".repeat(100)) }; log.flush()
            log.append("next record"); log.flush()
            assertFalse(File(root, "oldest.log").exists(), "reserve space for the atomic replacement before writing it")
            assertTrue(File(root, "recent.log").exists())
            assertTrue(root.listFiles()!!.sumOf { it.length() } <= 3 * 2048)
            assertTrue(log.file.readText().contains("next record"))
        } finally { root.deleteRecursively() }
    }
    @Test fun repeatedLogcatEventsWithDifferentTimestampsAreSummarized() {
        val root = Files.createTempDirectory("diagnostics").toFile()
        try {
            val policy = LogcatPolicy(10123, 321, 1700000000000, "session-1")
            val log = DiagnosticLog(root, "session", "startup")
            repeat(100) { index ->
                log.append(policy.accept(line(time = "1700000001.${index.toString().padStart(6, '0')}", body = """{"session":"session-1","event":"operation_error","code":401}"""))!!)
            }
            log.flush()
            val text = log.file.readText()
            assertEquals(1, Regex("operation_error").findAll(text).count())
            assertTrue(text.contains("repeated=99"))
        } finally { root.deleteRecursively() }
    }
}
