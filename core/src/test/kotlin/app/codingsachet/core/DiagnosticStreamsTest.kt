package app.codingsachet.core

import java.io.ByteArrayInputStream
import kotlin.test.*

class DiagnosticStreamsTest {
    @Test fun probeMarkersAndSandboxReasonSurviveVerboseToolOutput() = kotlinx.coroutines.runBlocking {
        val process = ProcessBuilder("sh", "-c", "i=0; while [ \"\$i\" -lt 1200 ]; do printf '%080d\\n' 0; i=\$((i+1)); done; echo TOOLS_READY; echo FRONTEND_CHECK; echo FRONTEND_READY; echo SANDBOX_CHECK; echo 'bwrap: Operation not permitted'").redirectErrorStream(true).start()
        val health = inspectRuntimeProcess(process, {}, { it.destroyForcibly() })
        assertTrue(health.toolsReady)
        assertTrue(health.frontendReady)
        assertFalse(health.sandboxReady)
        assertTrue(health.sandboxReason.orEmpty().contains("Operation not permitted"))
    }
    @Test fun unicodeChunksKeepEveryCharacterWithinLogcatByteBudget() {
        val text = "错误🙂".repeat(1800)
        val chunks = diagnosticUtf8Chunks(text)
        assertEquals(text, chunks.joinToString(""))
        assertTrue(chunks.all { it.toByteArray(Charsets.UTF_8).size <= 3000 })
        val error = IllegalStateException(text).apply { stackTrace = emptyArray() }
        val lines = diagnosticExceptionLines(error, DiagnosticRedactor())
        assertEquals("java.lang.IllegalStateException: $text", lines.joinToString(""))
        assertTrue(lines.all { it.toByteArray().size <= 3000 })
    }
    @Test fun failedAndTimedOutProbesRetainOutputBeforeReportingFailure() = kotlinx.coroutines.runBlocking {
        for (command in listOf("echo 'proot denied'; exit 7", "echo 'proot blocked'; exec sleep 10")) {
            val lines = java.util.concurrent.CopyOnWriteArrayList<String>()
            val process = ProcessBuilder("sh", "-c", command).redirectErrorStream(true).start()
            assertFailsWith<IllegalStateException> {
                inspectRuntimeProcess(process, lines::add, { it.destroyForcibly() }, 100)
            }
            assertTrue(lines.any { it.startsWith("proot ") }, lines.toString())
        }
    }
    @Test fun stderrIsBoundedWithoutSplittingOversizedSecretIntoExportableChunks() {
        val lines = mutableListOf<String>()
        readDiagnosticLines(ByteArrayInputStream(("sandbox failed\r\n" + "s".repeat(20_000) + "\nlast error").toByteArray()), lines::add)
        assertEquals(listOf("sandbox failed", "[diagnostic line omitted: exceeds 16384 characters]", "last error"), lines)
    }
    @Test fun exceptionCaptureRetainsCausesAndSuppressedErrorsAndRedactsBeforeEmission() {
        val redactor = DiagnosticRedactor().apply { register("private-credential") }
        val cause = IllegalStateException("sandbox unavailable")
        val error = java.io.IOException("failed private-credential", cause).apply { addSuppressed(IllegalArgumentException("bad config")) }
        val lines = diagnosticExceptionLines(error, redactor)
        assertTrue(lines.any { it.contains("IOException: failed [REDACTED]") })
        assertTrue(lines.any { it.contains("Caused by: java.lang.IllegalStateException: sandbox unavailable") })
        assertTrue(lines.any { it.contains("Suppressed: java.lang.IllegalArgumentException: bad config") })
        assertTrue(lines.any { it.contains("DiagnosticStreamsTest.kt:") })
        assertFalse(lines.any { it.contains("private-credential") })
        assertTrue(lines.size <= 256)
    }
}
