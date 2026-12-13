package app.codingsachet.browser

import android.net.LocalServerSocket
import android.net.LocalSocket
import android.os.Process
import android.system.Os
import android.system.OsConstants
import android.system.StructPollfd
import app.codingsachet.core.browser.BrowserSession
import java.io.ByteArrayOutputStream
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.*
import org.json.JSONObject

internal fun failure(reason: String) = JSONObject().put("error", reason)

/** One request per connection. No filesystem mapping or TCP listener is required in PRoot. */
internal class BrowserBridge(
    val session: BrowserSession,
    private val execute: suspend (BrowserSession, String, JSONObject) -> JSONObject,
) : AutoCloseable {
    private val name = "sachet-${UUID.randomUUID()}"
    private val listener = LocalServerSocket(name)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val peers = ConcurrentHashMap.newKeySet<LocalSocket>()
    val environment = mapOf("SACHET_BROWSER_SOCKET" to name, "SACHET_BROWSER_TOKEN" to session.token)

    init {
        scope.launch {
            while (isActive) {
                val peer = runCatching { listener.accept() }.getOrNull() ?: break
                if (!isActive || peers.size >= 4 || runCatching { peer.peerCredentials.uid }.getOrNull() != Process.myUid()) {
                    runCatching { peer.close() }
                    continue
                }
                peers.add(peer)
                launch { runCatching { serve(peer) } }.invokeOnCompletion {
                    peers.remove(peer)
                    runCatching { peer.close() }
                }
            }
        }
    }

    private suspend fun serve(peer: LocalSocket) = coroutineScope {
        peer.soTimeout = 3000
        val input = peer.inputStream.buffered()
        val bytes = ByteArrayOutputStream()
        while (bytes.size() < 65536) {
            val ch = input.read()
            if (ch == -1) return@coroutineScope
            if (ch == 10) break
            bytes.write(ch)
        }
        if (bytes.size() >= 65536) return@coroutineScope
        val request = JSONObject(bytes.toString("UTF-8"))
        if (!session.accepts(request.optString("token"))) return@coroutineScope
        val command = request.getString("name")
        val args = request.optJSONObject("arguments") ?: JSONObject()
        val timeout = if (command == "browser_wait_for") args.optLong("timeout_ms", 10000).coerceIn(100, 20000) else 12000L
        val work = async(Dispatchers.Main) {
            try {
                withTimeoutOrNull(timeout) { execute(session, command, args) } ?: failure("timeout")
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                failure("renderer_failed")
            }
        }
        // A cancelled MCP request closes its peer. Cancel suspended DOM work as well.
        val poll = StructPollfd().apply { fd = peer.fileDescriptor; events = OsConstants.POLLIN.toShort() }
        while (!work.isCompleted) {
            if (Os.poll(arrayOf(poll), 40) > 0) {
                work.cancel()
                return@coroutineScope
            }
        }
        val response = work.await()
        if (session.accepts(request.optString("token"))) peer.outputStream.write("$response\n".toByteArray())
    }

    override fun close() {
        session.close()
        scope.cancel()
        runCatching { Os.shutdown(listener.fileDescriptor, OsConstants.SHUT_RDWR) }
        runCatching { listener.close() }
        peers.forEach { runCatching { it.close() } }
    }
}
