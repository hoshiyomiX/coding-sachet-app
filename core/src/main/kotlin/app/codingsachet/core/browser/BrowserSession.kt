package app.codingsachet.core.browser

import java.io.File
import java.net.URI
import java.nio.file.Files
import java.util.UUID
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class BrowserSession(
    val sessionId: String,
    val projectId: String,
    projectDir: File,
    devServer: PreviewDevServer? = null,
    private val devServerFactory: (suspend () -> PreviewDevServer?)? = null
) {
    val token = UUID.randomUUID().toString()
    val origin = "https://${UUID.randomUUID()}.preview.invalid/"
    val devOrigin = "https://${UUID.randomUUID()}.dev.invalid/"
    private val dist = projectDir.canonicalFile.resolve("dist")
    @Volatile private var active = true
    @Volatile private var document = ""
    @Volatile private var generation = 0L
    @Volatile private var currentDevServer = devServer
    private val devServerLock = Any()
    private val devServerMutex = Mutex()

    val devServer get() = currentDevServer

    fun accepts(candidate: String) = active && candidate == token
    fun newDocument() = UUID.randomUUID().toString().also { document = it }
    fun current(id: String) = active && id.isNotEmpty() && id == document

    suspend fun ensureDevServer(): PreviewDevServer? = devServerMutex.withLock {
        if (!active) return@withLock null
        currentDevServer?.let { return@withLock it }
        val expectedGeneration = generation
        val created = devServerFactory?.invoke() ?: return@withLock null
        synchronized(devServerLock) {
            if (!active || generation != expectedGeneration) {
                created.close()
                null
            } else {
                currentDevServer = created
                created
            }
        }
    }

    fun stopDevServer() {
        val old = synchronized(devServerLock) {
            generation++
            currentDevServer.also { currentDevServer = null }
        }
        old?.close()
    }

    fun close() { active = false; stopDevServer() }

    fun allows(url: String, base: String): Boolean = active && runCatching {
        val target = URI(url)
        val source = URI(base)
        target.scheme == "https" && source.scheme == "https" && target.userInfo == null &&
            target.host != null && target.host.equals(source.host, ignoreCase = true) &&
            target.port == source.port && target.port in listOf(-1, 443)
    }.getOrDefault(false)

    data class Asset(val file: File, val mime: String)

    /** The path has already been decoded once by android.net.Uri. */
    fun asset(path: String, navigation: Boolean): Asset? {
        if (!active || !path.startsWith('/') || path.length > 2048 ||
            path.any { it == '\\' || it == '%' || it.isISOControl() }) return null
        val parts = path.trim('/').split('/').filter(String::isNotEmpty)
        if (parts.any { it.startsWith('.') }) return null
        var file = dist
        if (Files.isSymbolicLink(dist.toPath())) return null
        for (part in parts) {
            file = file.resolve(part)
            if (Files.isSymbolicLink(file.toPath())) return null
        }
        if (file.isDirectory) file = file.resolve("index.html")
        if (!file.exists() && navigation && parts.lastOrNull()?.contains('.') != true) {
            file = dist.resolve("index.html")
        }
        if (!file.isFile || file.canonicalFile != file || file.length() > 16L * 1024 * 1024) return null
        val mime = when (file.extension.lowercase()) {
            "html", "htm" -> "text/html"
            "js", "mjs" -> "text/javascript"
            "css" -> "text/css"
            "json" -> "application/json"
            "wasm" -> "application/wasm"
            "txt" -> "text/plain"
            "jpg", "jpeg" -> "image/jpeg"
            "png", "gif", "webp", "avif" -> "image/${file.extension.lowercase()}"
            "ico" -> "image/x-icon"
            "svg" -> "image/svg+xml"
            "woff", "woff2", "ttf", "otf" -> "font/${file.extension.lowercase()}"
            else -> return null
        }
        return Asset(file, mime)
    }
}
