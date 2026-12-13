package app.codingsachet.browser

import android.graphics.BitmapFactory
import android.net.LocalSocket
import android.net.LocalSocketAddress
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import app.codingsachet.core.browser.PreviewDevServer
import java.net.InetAddress
import java.net.ServerSocket
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*

class BrowserPreviewTest {
    @get:Rule val compose = createComposeRule()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val project = context.cacheDir.resolve(UUID.randomUUID().toString())
    private val controller = PreviewController(context)
    private lateinit var env: Map<String, String>

    @Before fun setup() {
        project.resolve("dist").mkdirs()
        instrumentation.context.assets.open("browser/dist/index.html").use {
            project.resolve("dist/index.html").writeBytes(it.readBytes())
        }
        env = controller.bind("chat", "project", project)
        compose.setContent { PreviewScreen(controller) }
    }
    @After fun clean() { controller.close(); project.deleteRecursively() }

    private fun call(name: String, vararg args: Pair<String, Any>): JSONObject = LocalSocket().use { socket ->
        socket.connect(LocalSocketAddress(env.getValue("SACHET_BROWSER_SOCKET")))
        socket.soTimeout = 15000
        val request = JSONObject().put("token", env.getValue("SACHET_BROWSER_TOKEN"))
            .put("name", "browser_$name").put("arguments", JSONObject(args.toMap()))
        socket.outputStream.write("$request\n".toByteArray())
        JSONObject(socket.inputStream.bufferedReader().readLine())
    }

    private fun JSONObject.ref(label: String): String {
        val elements = getJSONArray("elements")
        return (0 until elements.length()).map { elements.getJSONObject(it) }
            .first { it.getString("label") == label }.getString("ref")
    }

    @Test fun realDomAndPixelsAtBothWidths() {
        for (width in listOf(360, 412)) {
            assertEquals("Fixture", call("open", "width" to width).getString("title"))
            val page = call("wait_for", "text" to "Increment")
            assertTrue(kotlin.math.abs(width - page.getInt("width")) <= 1)
            assertFalse(page.getBoolean("overflow"))
            val button = page.ref("Increment")
            repeat(2) { call("click", "ref" to button) }
            assertTrue(call("snapshot").getString("text").contains("Count 2"))
            val marker = UUID.randomUUID().toString()
            call("fill", "ref" to page.ref("Message"), "value" to marker)
            call("click", "ref" to page.ref("Submit"))
            assertTrue(call("wait_for", "text" to marker).getString("text").contains(marker))
            assertTrue(call("screenshot").has("image"))
            val file = requireNotNull(controller.screenshot.value)
            val image = BitmapFactory.decodeFile(file.path)
            assertTrue(image.width > 0 && image.height > 0)
            assertNotEquals(image.getPixel(0, 0), image.getPixel(image.width / 2, image.height / 2))
            call("open", "width" to width)
            assertEquals("stale_reference", call("click", "ref" to button).getString("error"))
            assertEquals("timeout", call("wait_for", "text" to marker, "timeout_ms" to 200).getString("error"))
            call("close")
            assertFalse(file.exists())
        }
    }

    @Test fun revokedEndpointCannotDriveNextProject() {
        controller.bind("other", "other", project)
        assertTrue(runCatching { call("open") }.isFailure)
    }

    @Test fun closeWhileWaiting() {
        assertEquals("Fixture", call("open").getString("title"))
        val wait = CompletableFuture.supplyAsync { call("wait_for", "text" to "never") }
        compose.waitUntil(3000) { controller.waiting.value }
        assertTrue(call("close").getBoolean("closed"))
        assertEquals("tab_closed", wait.get(2, TimeUnit.SECONDS).getString("error"))
    }

    @Test fun missingRendererDoesNotKillBridge() {
        val unavailable = PreviewController(context) { throw IllegalStateException() }
        try {
            env = unavailable.bind("chat", "project", project)
            assertEquals("renderer_unavailable", call("open").getString("error"))
            assertEquals("tab_closed", call("snapshot").getString("error"))
        } finally { unavailable.close() }
    }

    @Test fun devServerStartsLazilyAndStopsOnClose() {
        val fixtures = mutableListOf<DevFixture>()
        var starts = 0
        var stops = 0
        env = controller.bind("chat", "project", project, devServerFactory = {
            starts++
            val fixture = DevFixture().also(fixtures::add)
            PreviewDevServer(fixture.port) {
                stops++
                fixture.close()
            }
        })
        try {
            assertEquals(0, starts)
            assertEquals("Dev fixture", call("open", "url" to "dev/").getString("title"))
            assertEquals(1, starts)
            call("close")
            assertEquals(1, stops)
            assertEquals("Dev fixture", call("open", "url" to "dev/").getString("title"))
            assertEquals(2, starts)
            call("close")
            assertEquals(2, stops)
        } finally {
            controller.close()
            fixtures.forEach { it.close() }
        }
    }

    private class DevFixture : AutoCloseable {
        private val listener = ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))
        val port = listener.localPort
        @Volatile private var active = true
        private val body = "<!doctype html><title>Dev fixture</title><main>owned dev</main>".toByteArray()
        private val worker = Thread {
            while (active) {
                val peer = runCatching { listener.accept() }.getOrNull() ?: continue
                peer.use {
                    val reader = it.getInputStream().bufferedReader()
                    while (reader.readLine()?.isNotEmpty() == true) Unit
                    it.getOutputStream().write(
                        "HTTP/1.1 200 OK\r\nContent-Length: ${body.size}\r\nContent-Type: text/html\r\nConnection: close\r\n\r\n".toByteArray() + body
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
}
