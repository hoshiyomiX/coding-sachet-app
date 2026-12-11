package app.codingsachet.runtime

import android.content.Context
import app.codingsachet.BuildConfig
import app.codingsachet.core.RuntimeManifest
import app.codingsachet.core.RuntimeResource
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.OkHttpClient
import okhttp3.Request

interface RuntimeResourceStore {
    suspend fun acquire(resource: RuntimeResource, progress: (Long, Long) -> Unit = { _, _ -> }): File

    companion object {
        fun create(context: Context, manifest: RuntimeManifest): RuntimeResourceStore = when (BuildConfig.RUNTIME_DISTRIBUTION) {
            "standalone" -> AssetResourceStore(context.filesDir, manifest.abi, manifest.bundleId) { context.assets.open(it) }
            "minimal" -> DownloadResourceStore(context.filesDir, manifest.abi, manifest.bundleId)
            else -> error("Distribusi runtime tidak didukung")
        }
    }
}

abstract class VerifiedResourceStore(filesDir: File, abi: String, bundleId: String) : RuntimeResourceStore {
    private val directory: File
    init {
        require(abi in setOf("arm64-v8a", "x86_64") && bundleId.matches(Regex("[0-9a-f]{64}")))
        directory = File(filesDir, "runtime/resources/$abi/$bundleId")
    }

    final override suspend fun acquire(resource: RuntimeResource, progress: (Long, Long) -> Unit): File = withContext(Dispatchers.IO) {
        acquisitionLock.withLock {
            check(directory.mkdirs() || directory.isDirectory)
            val target = File(directory, resource.name)
            val partial = File(directory, resource.name + ".part")
            if (partial.exists() && !partial.delete()) throw IOException("Tidak dapat membersihkan download terputus")
            if (valid(target, resource)) {
                progress(resource.sizeBytes, resource.sizeBytes)
                return@withLock target
            }
            if (target.exists() && !target.delete()) throw IOException("Tidak dapat menghapus cache korup")
            try {
                transfer(resource, partial, progress)
                currentCoroutineContext().ensureActive()
                if (!valid(partial, resource)) throw IOException("Ukuran atau checksum resource tidak sesuai: ${resource.name}")
                if (!partial.renameTo(target)) throw IOException("Tidak dapat mengaktifkan cache resource")
                target
            } finally {
                partial.delete()
            }
        }
    }

    protected abstract suspend fun transfer(resource: RuntimeResource, partial: File, progress: (Long, Long) -> Unit)

    protected suspend fun copy(input: InputStream, partial: File, resource: RuntimeResource, progress: (Long, Long) -> Unit) {
        partial.outputStream().use { output ->
            var count = 0L
            val buffer = ByteArray(64 * 1024)
            progress(0, resource.sizeBytes)
            while (true) {
                currentCoroutineContext().ensureActive()
                val read = input.read(buffer)
                if (read < 0) break
                if (read.toLong() > resource.sizeBytes - count) throw IOException("Resource melebihi ukuran manifest")
                output.write(buffer, 0, read)
                count += read
                progress(count, resource.sizeBytes)
            }
            if (count != resource.sizeBytes) throw IOException("Download resource tidak lengkap")
            output.fd.sync()
        }
    }

    private suspend fun valid(file: File, resource: RuntimeResource): Boolean {
        if (!file.isFile || file.length() != resource.sizeBytes) return false
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                currentCoroutineContext().ensureActive()
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) } == resource.sha256
    }

    companion object { private val acquisitionLock = Mutex() }
}

class AssetResourceStore(filesDir: File, abi: String, bundleId: String, private val openAsset: (String) -> InputStream) :
    VerifiedResourceStore(filesDir, abi, bundleId) {
    override suspend fun transfer(resource: RuntimeResource, partial: File, progress: (Long, Long) -> Unit) {
        openAsset("runtime/${resource.name}").use { copy(it, partial, resource, progress) }
    }
}

class DownloadResourceStore internal constructor(filesDir: File, abi: String, bundleId: String, trustClient: OkHttpClient) :
    VerifiedResourceStore(filesDir, abi, bundleId) {
    constructor(filesDir: File, abi: String, bundleId: String) : this(filesDir, abi, bundleId, OkHttpClient())

    // Only TLS trust configuration is shared by the test fixture. Provider auth,
    // cookies, proxy credentials, interceptors and connection state are never shared.
    private val client = OkHttpClient.Builder()
        .sslSocketFactory(trustClient.sslSocketFactory, trustClient.x509TrustManager!!)
        .connectTimeout(20, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS)
        .callTimeout(15, TimeUnit.MINUTES).retryOnConnectionFailure(false)
        .followRedirects(false).followSslRedirects(false).build()

    override suspend fun transfer(resource: RuntimeResource, partial: File, progress: (Long, Long) -> Unit) = withTimeout(15 * 60 * 1000L) { coroutineScope {
        var url = resource.url
        repeat(6) { redirect ->
            val request = Request.Builder().url(url).header("Accept-Encoding", "identity").build()
            if (!request.url.isHttps) throw IOException("Redirect resource harus HTTPS")
            val call = client.newCall(request)
            val cancellation = launch(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) {
                try { awaitCancellation() } finally { call.cancel() }
            }
            try {
                call.execute().use { response ->
                    if (response.code in setOf(301, 302, 303, 307, 308)) {
                        val destination = response.header("Location")?.let { request.url.resolve(it) }
                            ?: throw IOException("Redirect resource tidak valid")
                        if (!destination.isHttps || destination.username.isNotEmpty() || destination.password.isNotEmpty()) throw IOException("Redirect resource harus HTTPS tanpa kredensial")
                        if (redirect == 5) throw IOException("Terlalu banyak redirect resource")
                        url = destination.toString()
                    } else {
                        if (!response.isSuccessful) throw IOException("Download ${resource.name}: HTTP ${response.code}")
                        val body = response.body ?: throw IOException("Resource kosong")
                        if (body.contentLength() >= 0 && body.contentLength() != resource.sizeBytes) throw IOException("Ukuran respons tidak sesuai manifest")
                        body.byteStream().use { copy(it, partial, resource, progress) }
                        return@coroutineScope
                    }
                }
            } finally { cancellation.cancelAndJoin() }
        }
    } }
}
