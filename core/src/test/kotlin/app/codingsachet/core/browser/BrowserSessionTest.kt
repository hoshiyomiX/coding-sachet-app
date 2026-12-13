package app.codingsachet.core.browser

import java.nio.file.Files
import java.net.ServerSocket
import java.net.InetAddress
import java.util.concurrent.CompletableFuture
import kotlin.test.*
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking

class BrowserSessionTest {
    private val root = Files.createTempDirectory("browser").toFile()
    private val dist = root.resolve("dist").apply { mkdir() }
    private val session = BrowserSession("chat", "project", root)
    @AfterTest fun clean() { root.deleteRecursively() }

    @Test fun rejectsOldSessionAndDocument() {
        val first = session.newDocument()
        assertTrue(session.current(first))
        session.newDocument()
        assertFalse(session.current(first))
        assertFalse(session.accepts(BrowserSession("chat", "project", root).token))
        assertTrue(session.accepts(session.token))
        session.close()
        assertFalse(session.accepts(session.token))
    }

    @Test fun localRoutesAndMimeAreBounded() {
        dist.resolve("index.html").writeText("index")
        dist.resolve("bundle.js").writeText("app")
        assertEquals("index", session.asset("/settings/profile", true)?.file?.readText())
        assertEquals("text/javascript", session.asset("/bundle.js", false)?.mime)
        assertNull(session.asset("/settings/profile", false))
        assertNull(session.asset("/missing.css", true))
        root.resolve("secret.js").writeText("private")
        Files.createSymbolicLink(dist.resolve("link.js").toPath(), root.resolve("secret.js").toPath())
        for (path in listOf("/../secret.js", "/link.js", "/.env", "/a\\b", "/%2e%2e/x")) {
            assertNull(session.asset(path, true), path)
        }
        dist.deleteRecursively()
        Files.createSymbolicLink(dist.toPath(), root.toPath())
        assertNull(session.asset("/secret.js", false))
    }

    @Test fun restrictsOrigins() {
        assertTrue(session.allows("https://example.org/page", "https://example.org/"))
        for (url in listOf("https://example.org.evil", "https://example.org:8080", "http://example.org",
            "https://user@example.org", "content://example.org", "javascript:void(0)")) {
            assertFalse(session.allows(url, "https://example.org/"))
        }
    }

    @Test fun forwardsOnlyToOwnedLoopbackAndStopsOnClose() {
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
            server.soTimeout = 2000
            val request = CompletableFuture.supplyAsync {
                server.accept().use { peer ->
                    val line = peer.getInputStream().bufferedReader().readLine()
                    peer.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: 2\r\nContent-Type: text/javascript\r\n\r\nok".toByteArray())
                    line
                }
            }
            val dev = PreviewDevServer(server.localPort)
            assertNull(dev.fetch("//other.test/"))
            assertEquals("ok", dev.fetch("/main.js?v=1")?.second?.decodeToString())
            assertEquals("GET /main.js?v=1 HTTP/1.1", request.get())
            dev.close()
            assertNull(dev.fetch("/"))
        }
    }

    @Test fun lazyDevServerIsOwnedBySessionAndClosedWithItsTab() = runBlocking {
        var starts = 0
        var stops = 0
        val lazySession = BrowserSession("lazy", "project", root, devServerFactory = {
            starts++
            delay(20)
            PreviewDevServer(49152) { stops++ }
        })

        assertNull(lazySession.devServer)
        val first = async { lazySession.ensureDevServer() }
        val second = async { lazySession.ensureDevServer() }
        val server = first.await()
        assertSame(server, second.await())
        assertEquals(1, starts)

        lazySession.stopDevServer()
        assertEquals(1, stops)
        assertNull(lazySession.devServer)
        assertNotNull(lazySession.ensureDevServer())
        lazySession.close()
        assertEquals(2, stops)
        assertNull(lazySession.ensureDevServer())
        assertEquals(2, starts)
    }
}
