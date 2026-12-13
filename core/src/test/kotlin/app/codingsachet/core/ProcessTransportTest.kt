package app.codingsachet.core

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit
import kotlin.test.*
import kotlinx.coroutines.runBlocking

class ProcessTransportTest {
    private class FakeProcess : Process() {
        var destroyed = false
        var outputClosed = false
        override fun getOutputStream() = object : ByteArrayOutputStream() { override fun close() { outputClosed = true } }
        override fun getInputStream() = ByteArrayInputStream(ByteArray(0))
        override fun getErrorStream() = ByteArrayInputStream(ByteArray(0))
        override fun waitFor() = 0
        override fun waitFor(timeout: Long, unit: TimeUnit) = destroyed
        override fun exitValue() = if (destroyed) 0 else throw IllegalThreadStateException()
        override fun destroy() { destroyed = true }
        override fun destroyForcibly(): Process = this
    }

    @Test fun closeUsesInjectedRuntimeTerminatorBeforeWriterClose() = runBlocking {
        val process = FakeProcess()
        var calls = 0
        ProcessTransport(process) { calls++; assertFalse(process.outputClosed); it.destroy() }.close()
        assertEquals(1, calls)
        assertTrue(process.destroyed, "injected runtime terminator owns process shutdown")
        assertTrue(process.outputClosed)
    }

    @Test fun failedTerminatorDoesNotClosePotentiallyBlockedWriter() = runBlocking {
        val process = FakeProcess()
        assertFailsWith<IllegalStateException> {
            ProcessTransport(process) { throw IllegalStateException("supervisor unavailable") }.close()
        }
        assertFalse(process.outputClosed)
    }

    @Test fun processThatSurvivesTerminationDoesNotClosePotentiallyBlockedWriter() = runBlocking {
        val process = FakeProcess()
        assertFailsWith<IllegalStateException> { ProcessTransport(process) {}.close() }
        assertFalse(process.outputClosed)
    }
}
