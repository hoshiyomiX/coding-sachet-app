package app.codingsachet.runtime

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import app.codingsachet.core.browser.PreviewDevServer

class PreviewDevProcessTest {
    @Test fun loopbackReadyProcessIsDrainedAndTerminatedWithItsProxy() = runBlocking {
        LoopbackFixture().use { fixture ->
            val process = RecordingProcess()
            val logWritten = CountDownLatch(1)
            val terminated = AtomicInteger()
            val manager = PreviewDevProcess(
                canStart = { true },
                launch = { port ->
                    assertEquals(fixture.port, port)
                    Thread {
                        process.logs.write(ByteArray(256 * 1024))
                        process.logs.close()
                        logWritten.countDown()
                    }.apply { isDaemon = true; start() }
                    process
                },
                terminate = {
                    terminated.incrementAndGet()
                    it.destroyForcibly()
                },
                choosePort = { fixture.port },
                startupTimeoutMs = 1_000,
                pollIntervalMs = 10
            )

            val proxy = assertNotNull(manager.start())
            assertEquals("ok", proxy.fetch("/")?.second?.decodeToString())
            assertTrue(withContext(Dispatchers.IO) { logWritten.await(1, TimeUnit.SECONDS) })
            assertTrue(process.isAlive)

            proxy.close()
            assertEquals(1, terminated.get())
            assertFalse(process.isAlive)
            assertNull(proxy.fetch("/"))
        }
    }

    @Test fun unrelatedLoopbackListenerIsNotAcceptedAsReady() = runBlocking {
        LoopbackFixture(status = 404).use { fixture ->
            val process = RecordingProcess()
            val terminated = AtomicInteger()
            val manager = PreviewDevProcess(
                canStart = { true },
                launch = { process },
                terminate = { terminated.incrementAndGet(); it.destroyForcibly() },
                choosePort = { fixture.port },
                startupTimeoutMs = 100,
                pollIntervalMs = 10
            )
            assertNull(manager.start())
            assertEquals(1, terminated.get())
            assertFalse(process.isAlive)
        }
    }

    @Test fun rootRuntimeNeverLaunchesPreviewProcess() = runBlocking {
        val manager = PreviewDevProcess(
            canStart = { false },
            launch = { error("root must not launch preview") },
            terminate = {},
            choosePort = { 49152 },
            isReady = { false },
            startupTimeoutMs = 50,
            pollIntervalMs = 5
        )
        assertNull(manager.start())
    }

    @Test fun startupTimeoutAndCancellationTerminateTaggedProcess() = runBlocking {
        val timeoutProcess = RecordingProcess()
        val timeoutStops = AtomicInteger()
        val timeoutManager = PreviewDevProcess(
            canStart = { true },
            launch = { timeoutProcess },
            terminate = { timeoutStops.incrementAndGet(); it.destroyForcibly() },
            choosePort = { 49153 },
            isReady = { false },
            startupTimeoutMs = 80,
            pollIntervalMs = 5
        )
        assertNull(timeoutManager.start())
        assertEquals(1, timeoutStops.get())
        assertFalse(timeoutProcess.isAlive)

        val cancelledProcess = RecordingProcess()
        val launched = CompletableDeferred<Unit>()
        val cancellationStops = AtomicInteger()
        val cancellationManager = PreviewDevProcess(
            canStart = { true },
            launch = { launched.complete(Unit); cancelledProcess },
            terminate = { cancellationStops.incrementAndGet(); it.destroyForcibly() },
            choosePort = { 49154 },
            isReady = { false },
            startupTimeoutMs = 30_000,
            pollIntervalMs = 5
        )
        val starting = async { cancellationManager.start() }
        launched.await()
        starting.cancelAndJoin()
        assertEquals(1, cancellationStops.get())
        assertFalse(cancelledProcess.isAlive)
    }

    private fun connects(port: Int): Boolean = runCatching {
        Socket().use { it.connect(java.net.InetSocketAddress("127.0.0.1", port), 100) }
        true
    }.getOrDefault(false)

    private class LoopbackFixture(private val status: Int = 200) : AutoCloseable {
        private val listener = ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))
        val port = listener.localPort
        @Volatile private var active = true
        private val worker = Thread {
            while (active) {
                val peer = runCatching { listener.accept() }.getOrNull() ?: continue
                peer.use {
                    val input = it.getInputStream().bufferedReader()
                    while (input.readLine()?.isNotEmpty() == true) Unit
                    it.getOutputStream().write(
                        "HTTP/1.1 $status Fixture\r\nContent-Length: 2\r\nContent-Type: text/plain\r\nConnection: close\r\n\r\nok".toByteArray()
                    )
                }
            }
        }.apply { isDaemon = true; start() }

        override fun close() {
            active = false
            listener.close()
            worker.join(1_000)
        }
    }

    private class RecordingProcess : Process() {
        private val output = PipedInputStream(1_024)
        val logs = PipedOutputStream(output)
        @Volatile private var alive = true

        override fun getOutputStream() = ByteArrayOutputStream()
        override fun getInputStream() = output
        override fun getErrorStream() = ByteArrayInputStream(byteArrayOf())
        override fun waitFor(): Int = if (alive) throw IllegalThreadStateException() else 0
        override fun exitValue(): Int = if (alive) throw IllegalThreadStateException() else 0
        override fun destroy() {
            alive = false
            runCatching { logs.close() }
            runCatching { output.close() }
        }
        override fun isAlive() = alive
    }
}
