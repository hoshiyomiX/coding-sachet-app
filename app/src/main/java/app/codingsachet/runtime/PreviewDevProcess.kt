package app.codingsachet.runtime

import app.codingsachet.core.browser.PreviewDevServer
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Owns one app-UID project dev process and exposes only its loopback HTTP listener. */
internal class PreviewDevProcess(
    private val canStart: () -> Boolean,
    private val launch: (port: Int) -> Process,
    private val terminate: (Process) -> Unit,
    private val choosePort: () -> Int = ::availablePort,
    private val isReady: (Int) -> Boolean = ::httpReady,
    private val startupTimeoutMs: Long = 7_000,
    private val pollIntervalMs: Long = 50
) {
    suspend fun start(): PreviewDevServer? = withContext(Dispatchers.IO) {
        if (!runCatching(canStart).getOrDefault(false)) return@withContext null
        val port = runCatching(choosePort).getOrNull()?.takeIf { it in 1024..65535 }
            ?: return@withContext null
        val process = runCatching { launch(port) }.getOrNull() ?: return@withContext null
        val stopped = AtomicBoolean(false)
        val drain = Thread({
            runCatching {
                process.inputStream.use { input ->
                    val buffer = ByteArray(8_192)
                    while (input.read(buffer) >= 0) Unit
                }
            }
        }, "sachet-preview-output").apply { isDaemon = true }
        val stop = {
            if (stopped.compareAndSet(false, true)) {
                runCatching { terminate(process) }
                runCatching { process.inputStream.close() }
                drain.interrupt()
            }
        }
        val proxy = PreviewDevServer(port, stop)
        var transferred = false
        try {
            drain.start()
            val deadline = System.nanoTime() + startupTimeoutMs * 1_000_000
            var ready = false
            while (!ready && process.isAlive && System.nanoTime() < deadline) {
                currentCoroutineContext().ensureActive()
                ready = runCatching { isReady(port) }.getOrDefault(false)
                if (!ready) delay(pollIntervalMs)
            }
            if (ready && process.isAlive) {
                transferred = true
                proxy
            } else null
        } finally {
            if (!transferred) proxy.close()
        }
    }

    companion object {
        private fun availablePort(): Int = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use {
            it.localPort
        }

        private fun httpReady(port: Int): Boolean = runCatching {
            PreviewDevServer(port).use { it.fetch("/") != null }
        }.getOrDefault(false)
    }
}
