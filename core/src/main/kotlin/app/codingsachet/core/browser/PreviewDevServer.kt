package app.codingsachet.core.browser

import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import java.util.concurrent.ConcurrentHashMap

/** Supplied only by the runtime owning the child. GET only, no redirects, cookies or upgrades. */
class PreviewDevServer(private val port: Int, private val stop: () -> Unit = {}) : AutoCloseable {
    private val sockets = ConcurrentHashMap.newKeySet<Socket>()
    @Volatile private var closed = false

    init { require(port in 1024..65535) }

    fun fetch(path: String): Pair<String, ByteArray>? = runCatching {
        if (closed || path.length > 4096 || !path.startsWith('/') || path.startsWith("//") ||
            URI(path).rawFragment != null || path.any { it.code !in 33..126 }) return null
        Socket().use { socket ->
            sockets.add(socket)
            try {
                if (closed) return null
                socket.soTimeout = 2500
                socket.connect(InetSocketAddress("127.0.0.1", port), 1000)
                val request = "GET $path HTTP/1.1\r\nHost: 127.0.0.1:$port\r\nConnection: close\r\n\r\n"
                socket.getOutputStream().write(request.toByteArray())
                val input = socket.getInputStream().buffered()
                val header = ByteArrayOutputStream()
                var tail = 0
                while (tail != 0x0d0a0d0a) {
                    val ch = input.read()
                    if (ch < 0 || header.size() >= 16384) return null
                    header.write(ch)
                    tail = (tail shl 8) or ch
                }
                val lines = header.toString("US-ASCII").lines()
                if (lines.first().split(' ').getOrNull(1) != "200") return null
                val fields = lines.drop(1).associate { it.substringBefore(':').lowercase() to it.substringAfter(':').trim() }
                if ("transfer-encoding" in fields || "content-encoding" in fields) return null
                val length = fields["content-length"]?.toIntOrNull() ?: return null
                if (length !in 0..8_388_608) return null
                val mime = fields["content-type"]?.substringBefore(';') ?: return null
                val data = ByteArray(length)
                java.io.DataInputStream(input).readFully(data)
                if (closed) null else mime to data
            } finally { sockets.remove(socket) }
        }
    }.getOrNull()

    @Synchronized override fun close() {
        if (closed) return
        closed = true
        sockets.forEach { runCatching { it.close() } }
        runCatching(stop)
    }
}
