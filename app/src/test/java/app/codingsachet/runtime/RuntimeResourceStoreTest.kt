package app.codingsachet.runtime

import app.codingsachet.core.RuntimeResource
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlin.test.*
import kotlinx.coroutines.*
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.*
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate

class RuntimeResourceStoreTest {
    private val bytes = "verified runtime".toByteArray()
    private fun resource(url: String, name: String = "rootfs.bin", content: ByteArray = bytes) = RuntimeResource(
        name, MessageDigest.getInstance("SHA-256").digest(content).joinToString("") { "%02x".format(it) }, content.size.toLong(), 100, url)

    private fun fixture(test: suspend (File, MockWebServer, OkHttpClient) -> Unit) = runBlocking {
        val root = Files.createTempDirectory("runtime-resources-").toFile()
        val certificate = HeldCertificate.Builder().commonName("localhost").addSubjectAlternativeName("localhost").build()
        val server = MockWebServer()
        server.protocols = listOf(okhttp3.Protocol.HTTP_1_1)
        server.useHttps(HandshakeCertificates.Builder().heldCertificate(certificate).build().sslSocketFactory(), false)
        val trust = HandshakeCertificates.Builder().addTrustedCertificate(certificate.certificate).build()
        val client = OkHttpClient.Builder().sslSocketFactory(trust.sslSocketFactory(), trust.trustManager).build()
        server.start()
        try { test(root, server, client) } finally {
            client.connectionPool.evictAll(); client.dispatcher.executorService.shutdown()
            server.shutdown(); root.deleteRecursively()
        }
    }

    @Test fun verifiedCacheSurvivesRetryAndBundleChangesCannotReuseIt() = fixture { root, server, client ->
        val store = DownloadResourceStore(root, "arm64-v8a", "a".repeat(64), client)
        val first = resource(server.url("/rootfs").toString())
        val second = resource(server.url("/codex").toString(), "codex.bin")
        val third = resource(server.url("/helper").toString(), "code-mode-host.bin")
        server.enqueue(MockResponse().setChunkedBody(String(bytes), 3))
        val progress = mutableListOf<Pair<Long, Long>>()
        val file = store.acquire(first) { done, total -> progress += done to total }
        assertContentEquals(bytes, file.readBytes())
        assertEquals(bytes.size.toLong() to bytes.size.toLong(), progress.last())
        server.enqueue(MockResponse().setBody(String(bytes)))
        store.acquire(second)
        server.enqueue(MockResponse().setResponseCode(404))
        assertFailsWith<java.io.IOException> { store.acquire(third) }
        assertEquals(file, store.acquire(first)); store.acquire(second)
        assertEquals(3, server.requestCount)
        server.enqueue(MockResponse().setBody(String(bytes)))
        store.acquire(third)
        assertEquals(4, server.requestCount)
        file.writeText("corrupt")
        File(file.parentFile, "rootfs.bin.part").writeText("stale")
        server.enqueue(MockResponse().setBody(String(bytes)))
        assertContentEquals(bytes, store.acquire(first).readBytes())
        assertFalse(File(file.parentFile, "rootfs.bin.part").exists())
        server.enqueue(MockResponse().setBody(String(bytes)))
        val other = DownloadResourceStore(root, "arm64-v8a", "b".repeat(64), client).acquire(first)
        assertNotEquals(file.canonicalPath, other.canonicalPath)
        assertEquals(6, server.requestCount)
    }

    @Test fun badDownloadsNeverBecomeVerifiedFilesAndAreNotRetried() = fixture { root, server, client ->
        val store = DownloadResourceStore(root, "arm64-v8a", "a".repeat(64), client)
        val descriptor = resource(server.url("/resource").toString())
        val failures = listOf(
            MockResponse().setBody("x".repeat(bytes.size)),
            MockResponse().setBody("short"),
            MockResponse().setChunkedBody(String(bytes) + "oversize", 2),
            MockResponse().setResponseCode(404),
            MockResponse().setBody(String(bytes)).setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY),
            MockResponse().setResponseCode(302).addHeader("Location", "http://localhost:1234/insecure"),
        )
        for ((index, failure) in failures.withIndex()) {
            server.enqueue(failure)
            assertFailsWith<java.io.IOException> { store.acquire(descriptor) }
            assertEquals(index + 1, server.requestCount)
            assertTrue(root.walkTopDown().none { it.isFile })
        }
    }

    @Test fun cancellationClosesActiveDownloadAndRemovesPartial() = fixture { root, server, client ->
        val store = DownloadResourceStore(root, "arm64-v8a", "a".repeat(64), client)
        server.enqueue(MockResponse().setBody(String(bytes)).throttleBody(1, 250, TimeUnit.MILLISECONDS))
        val transfer = CoroutineScope(currentCoroutineContext()).async(Dispatchers.IO) { store.acquire(resource(server.url("/slow").toString())) }
        withContext(Dispatchers.IO) { assertNotNull(server.takeRequest(5, TimeUnit.SECONDS)) }
        withTimeout(3000) { transfer.cancelAndJoin() }
        // A retry waits for the cancelled writer's cleanup before opening its .part.
        server.enqueue(MockResponse().setBody(String(bytes)))
        assertContentEquals(bytes, store.acquire(resource(server.url("/retry").toString())).readBytes())
        assertTrue(root.walkTopDown().none { it.name.endsWith(".part") })
    }

    @Test fun assetSourceVerifiesBytesWithoutNetworkFallback() = fixture { root, server, _ ->
        val names = mutableListOf<String>()
        val store = AssetResourceStore(root, "arm64-v8a", "a".repeat(64)) { name ->
            names += name; bytes.inputStream()
        }
        assertContentEquals(bytes, store.acquire(resource(server.url("/unused").toString())).readBytes())
        assertEquals(listOf("runtime/rootfs.bin"), names)
        assertFailsWith<java.io.IOException> {
            store.acquire(resource(server.url("/unused").toString(), "codex.bin", "wrong".toByteArray()))
        }
        assertEquals(0, server.requestCount)
    }

    @Test fun httpsRedirectsPreserveVerificationWithoutProviderCredentials() = fixture { root, server, client ->
        val providerClient = client.newBuilder().addInterceptor { chain ->
            chain.proceed(chain.request().newBuilder().header("Authorization", "Bearer provider-secret").build())
        }.build()
        val store = DownloadResourceStore(root, "arm64-v8a", "a".repeat(64), providerClient)
        server.enqueue(MockResponse().setResponseCode(302).addHeader("Location", "/release/rootfs.bin"))
        server.enqueue(MockResponse().setBody(String(bytes)))
        assertContentEquals(bytes, store.acquire(resource(server.url("/initial").toString())).readBytes())
        val first = server.takeRequest(2, TimeUnit.SECONDS)!!
        val redirected = server.takeRequest(2, TimeUnit.SECONDS)!!
        assertEquals("/release/rootfs.bin", redirected.path)
        assertNull(first.getHeader("Authorization")); assertNull(redirected.getHeader("Authorization"))
        assertEquals(2, server.requestCount)
    }
}
