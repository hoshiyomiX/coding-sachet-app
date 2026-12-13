package app.codingsachet.browser

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.view.ViewGroup
import android.webkit.*
import app.codingsachet.core.browser.BrowserSession
import app.codingsachet.core.browser.PreviewDevServer
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import kotlin.coroutines.resume
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.json.JSONObject

class PreviewController(context: Context, private val renderer: (Context) -> WebView = { WebView(it) }) : AutoCloseable {
    private val app = context.applicationContext
    private val cache = app.cacheDir.resolve("browser-preview")
    private val main = Handler(Looper.getMainLooper())
    private val showing = MutableStateFlow(false)
    val visible = showing.asStateFlow()
    private val capture = MutableStateFlow<File?>(null)
    val screenshot = capture.asStateFlow()
    internal val view = MutableStateFlow<WebView?>(null)
    internal var width = 360
        private set
    @Volatile private var bridge: BrowserBridge? = null
    private var tab: Tab? = null
    private val waits = MutableStateFlow(false)
    val waiting = waits.asStateFlow()

    private class Tab(val owner: BrowserSession, val web: WebView) {
        var ready = false
        var document = owner.newDocument()
        var error: String? = null
    }

    init { cache.deleteRecursively() }

    /** Bind once per guest process. Rebinding invalidates all outstanding requests. */
    @Synchronized fun bind(sessionId: String, projectId: String, projectDir: File, devServer: PreviewDevServer? = null,
        devServerFactory: (suspend () -> PreviewDevServer?)? = null): Map<String, String> {
        close()
        if (sessionId.isBlank() || projectId.isBlank() || !projectDir.isDirectory) return emptyMap()
        return runCatching {
            val session = BrowserSession(sessionId, projectId, projectDir, devServer, devServerFactory)
            BrowserBridge(session, ::execute).also { bridge = it }.environment
        }.getOrDefault(emptyMap())
    }

    @Synchronized override fun close() {
        val old = bridge ?: return
        bridge = null
        old.close()
        val cleanup = Runnable { if (tab?.owner === old.session) closeTab() }
        if (Looper.myLooper() == main.looper) cleanup.run() else main.post(cleanup)
    }

    internal fun closeTab(reason: String = "tab_closed") {
        val old = tab
        if (old == null) {
            bridge?.session?.stopDevServer()
            return
        }
        old.error = reason
        tab = null
        view.value = null
        showing.value = false
        capture.value?.delete()
        capture.value = null
        (old.web.parent as? ViewGroup)?.removeView(old.web)
        old.web.destroy()
        old.owner.stopDevServer()
    }

    private suspend fun execute(session: BrowserSession, command: String, args: JSONObject): JSONObject {
        if (bridge?.session !== session) return failure("session_closed")
        if (command == "browser_close") {
            closeTab()
            return JSONObject().put("closed", true)
        }
        val action = command.removePrefix("browser_")
        if (action !in setOf("open", "snapshot", "click", "fill", "wait_for", "screenshot")) return failure("unknown_tool")
        if (action == "open") {
            val target = args.optString("url", "dist/")
            val url = when (target) {
                "dist/" -> session.origin
                "dev/" -> {
                    closeTab()
                    if (withContext(Dispatchers.IO) { session.ensureDevServer() } == null) return failure("dev_unavailable")
                    session.devOrigin
                }
                else -> target
            }
            if (!session.allows(url, url)) return failure("blocked_url")
            if (url == session.origin && withContext(Dispatchers.IO) { session.asset("/", true) } == null) {
                return failure("dist_missing")
            }
            if (bridge?.session !== session) return failure("session_closed")
            if (target != "dev/") closeTab()
            width = args.optInt("width", 360).takeIf { it == 412 } ?: 360
            try {
                val next = Tab(session, renderer(app))
                tab = next
                configure(next, url)
                view.value = next.web
                showing.value = true
                next.web.loadUrl(url)
            } catch (_: Exception) {
                closeTab()
                return failure("renderer_unavailable")
            }
        }
        val page = tab?.takeIf { it.owner === session } ?: return failure("tab_closed")
        if (action == "wait_for" && !waits.compareAndSet(false, true)) return failure("browser_busy")
        try {
            while (true) {
                page.error?.let { return failure(it) }
                if (bridge?.session !== session || page !== tab) return failure("session_closed")
                if (!page.ready || page.web.width == 0 || !page.web.isAttachedToWindow) {
                    delay(40)
                    continue
                }
                val doc = page.document
                if (action in listOf("click", "fill") && !args.optString("ref").startsWith("$doc:")) {
                    return failure("stale_reference")
                }
                val snapshot = evaluate(page, action, args)
                page.error?.let { return failure(it) }
                if (!session.current(doc)) return failure("document_changed")
                if (snapshot.has("error")) return snapshot
                if (snapshot.optBoolean("loading") || (action == "wait_for" && !snapshot.optBoolean("matched"))) {
                    delay(80)
                    continue
                }
                if (action == "screenshot") return screenshot(page, snapshot)
                return snapshot
            }
        } catch (e: CancellationException) {
            if (action == "open" && page === tab) closeTab()
            throw e
        } finally {
            if (action == "wait_for") waits.value = false
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun configure(page: Tab, base: String) = with(page.web) {
        val session = page.owner
        settings.apply {
            javaScriptEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            cacheMode = WebSettings.LOAD_NO_CACHE
            setGeolocationEnabled(false)
            setSupportMultipleWindows(true)
        }
        setDownloadListener { _, _, _, _, _ -> }
        webChromeClient = object : WebChromeClient() {
            override fun onPermissionRequest(request: PermissionRequest) = request.deny()
        }
        webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) =
                !session.allows(request.url.toString(), base)

            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                fun blocked() = WebResourceResponse("text/plain", "UTF-8", 404, "Unavailable", emptyMap(), null)
                if (!session.allows(request.url.toString(), base)) return blocked()
                val dev = session.allows(base, session.devOrigin)
                if (!dev && !session.allows(base, session.origin)) return null
                if (request.method != "GET") return blocked()
                return runCatching {
                    val (mime, stream) = if (dev) {
                        val path = request.url.encodedPath.orEmpty() + (request.url.encodedQuery?.let { "?$it" } ?: "")
                        val response = session.devServer?.fetch(path) ?: return blocked()
                        response.first to response.second.inputStream()
                    } else {
                        val asset = session.asset(request.url.path.orEmpty(), request.isForMainFrame) ?: return blocked()
                        asset.mime to asset.file.inputStream()
                    }
                    WebResourceResponse(mime, null, 200, "OK", mapOf(
                        "Cache-Control" to "no-store", "X-Content-Type-Options" to "nosniff",
                        "Content-Security-Policy" to "default-src 'self' 'unsafe-inline' data: blob:; worker-src 'none'; object-src 'none'; form-action 'self'; base-uri 'self'"
                    ), stream)
                }.getOrElse { blocked() }
            }

            override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                if (page !== tab) return
                if (!session.allows(url, base)) {
                    closeTab("blocked_url")
                    return
                }
                page.ready = false
                page.document = session.newDocument()
            }

            override fun onPageFinished(view: WebView, url: String) {
                if (page === tab && session.allows(url, base) && url == view.url) page.ready = true
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (page === tab && request.isForMainFrame) closeTab("navigation_failed")
            }

            override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: WebResourceResponse) {
                if (page === tab && request.isForMainFrame) closeTab("http_${response.statusCode}")
            }

            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                if (page === tab) closeTab("renderer_gone")
                return true
            }
        }
    }

    private suspend fun evaluate(page: Tab, action: String, args: JSONObject): JSONObject {
        val script = """
          (() => {
            if (!document.body || document.readyState === 'loading') return {loading:true};
            const action = '$action', args = $args, doc = '${page.document}';
            const key = Symbol.for('preview:' + doc);
            const refs = window[key] ||= {ids:new WeakMap(), next:0};
            const visible = el => el.getClientRects().length && getComputedStyle(el).visibility === 'visible'
              && getComputedStyle(el).opacity !== '0' && !el.closest('[hidden],[inert]');
            function controls() {
              const nodes = document.querySelectorAll('a[href],button,input,textarea,select,[role=button]');
              const items = [];
              for (let i=0; i<Math.min(nodes.length,1000) && items.length<100; i++) {
                const el = nodes[i];
                if (!visible(el)) continue;
                if (!refs.ids.has(el)) refs.ids.set(el,doc+':'+ ++refs.next);
                const label = el.getAttribute('aria-label') || el.labels?.[0]?.innerText || el.innerText || el.placeholder || el.name || '';
                items.push({el,ref:refs.ids.get(el),role:el.getAttribute('role') || el.localName,label:label.trim().slice(0,160)});
              }
              return items;
            }
            if (action === 'click' || action === 'fill') {
              const el = controls().find(item => item.ref === args.ref)?.el;
              if (!el) return {error:'stale_reference'};
              if (el.disabled) return {error:'disabled'};
              if (action === 'click') el.click();
              else {
                if (el.readOnly || !['text','textarea','email','search','tel','url','number'].includes(el.type)) return {error:'not_editable'};
                const proto = el.localName === 'input' ? HTMLInputElement.prototype : HTMLTextAreaElement.prototype;
                Object.getOwnPropertyDescriptor(proto,'value').set.call(el,args.value);
                for (const name of ['input','change']) el.dispatchEvent(new Event(name,{bubbles:true}));
              }
            }
            const elements = controls().map(({ref,role,label}) => ({ref,role:role.slice(0,50),label}));
            const text = document.body.innerText.slice(0,16000);
            return {url:location.href.slice(0,2048),title:document.title.slice(0,256),elements,text,action,
              width:innerWidth,overflow:document.documentElement.scrollWidth>innerWidth,
              matched:action==='wait_for' && (text.includes(args.text) || elements.some(e=>e.label.includes(args.text)))};
          })()
        """.trimIndent()
        val raw = suspendCancellableCoroutine<String> { continuation ->
            page.web.evaluateJavascript(script) { continuation.resume(it ?: "null") }
        }
        return if (raw.length > 256 * 1024) failure("dom_limit") else JSONObject(raw)
    }

    private suspend fun screenshot(page: Tab, result: JSONObject): JSONObject {
        val web = page.web
        suspendCancellableCoroutine { continuation ->
            web.postVisualStateCallback(1, object : WebView.VisualStateCallback() {
                override fun onComplete(requestId: Long) = continuation.resume(Unit)
            })
        }
        if (tab !== page) return failure(page.error ?: "tab_closed")
        val scale = minOf(1f, 1080f / web.width, 1600f / web.height)
        val image = Bitmap.createBitmap((web.width * scale).toInt(), (web.height * scale).toInt(), Bitmap.Config.ARGB_8888)
        web.draw(Canvas(image).apply { scale(scale, scale) })
        val file = cache.resolve("${UUID.randomUUID()}.png")
        try {
            val data = withContext(Dispatchers.IO) {
                val buffer = ByteArrayOutputStream()
                if (!image.compress(Bitmap.CompressFormat.PNG, 100, buffer) || buffer.size() > 2 * 1024 * 1024) return@withContext null
                cache.mkdirs()
                file.outputStream().use { buffer.writeTo(it) }
                Base64.encodeToString(buffer.toByteArray(), Base64.NO_WRAP)
            } ?: return failure("image_limit")
            if (tab !== page || bridge?.session !== page.owner) return failure("tab_closed")
            capture.value?.delete()
            capture.value = file
            return result.put("image", data)
        } finally {
            image.recycle()
            if (capture.value != file) file.delete()
        }
    }
}
