package app.codingsachet.runtime

import app.codingsachet.core.RootStatus
import app.codingsachet.core.RuntimeAccess
import app.codingsachet.core.RuntimePrivilege
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.File

data class RootGrant(val suPath: File, val hostUid: Int)

data class RootResolution(val access: RuntimeAccess, val grant: RootGrant?)

data class RootCommandResult(val exitCode: Int, val stdout: String, val stderr: String)

fun interface RootCommandRunner {
    suspend operator fun invoke(suPath: File, command: String, timeoutMs: Long): RootCommandResult
}

interface RootLatchStore {
    suspend fun read(): RootStatus?
    suspend fun write(status: RootStatus?)
}

private class NoRootLatchStore : RootLatchStore {
    override suspend fun read(): RootStatus? = null
    override suspend fun write(status: RootStatus?) = Unit
}

class RootAccessManager(
    private val paths: List<File> = defaultSuPaths(),
    private val runner: RootCommandRunner = RootCommandRunner { path, command, timeout -> runRootProbe(path, command, timeout) },
    private val latch: RootLatchStore = NoRootLatchStore(),
    private val probeTimeoutMs: Long = 30_000L,
) {
    private val lock = Mutex()
    private var cached: RootResolution? = null

    init { require(probeTimeoutMs in 1..30_000) { "Root probe timeout must be 1..30 seconds" } }

    suspend fun resolve(retry: Boolean = false): RootResolution = lock.withLock {
        if (retry) {
            cached = null
            latch.write(null)
        } else {
            cached?.let { return@withLock it }
            when (latch.read()) {
                RootStatus.DENIED, RootStatus.TIMED_OUT -> return@withLock appResolution(latch.read()!!, "previous root probe failed")
                else -> Unit
            }
        }
        val path = paths.firstOrNull { it.path.startsWith("/system/") || it.path == "/sbin/su" }
        if (path == null) return@withLock appResolution(RootStatus.UNAVAILABLE, "su unavailable")
        val result = try {
            withContext(Dispatchers.IO) { withTimeout(probeTimeoutMs) { runner(path, "/system/bin/id -u", probeTimeoutMs) } }
        } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
            val resolution = appResolution(RootStatus.TIMED_OUT, "su probe timed out")
            latch.write(RootStatus.TIMED_OUT); cached = resolution; return@withLock resolution
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            val resolution = appResolution(RootStatus.DENIED, "su probe failed")
            latch.write(RootStatus.DENIED); cached = resolution; return@withLock resolution
        }
        val output = result.stdout.trim()
        val resolution = when {
            result.exitCode != 0 -> appResolution(RootStatus.DENIED, "su denied")
            !output.matches(Regex("0|[1-9][0-9]*")) -> appResolution(RootStatus.INCOMPATIBLE, "su returned invalid uid")
            output != "0" -> appResolution(RootStatus.INCOMPATIBLE, "su did not grant host root")
            else -> RootResolution(RuntimeAccess(RuntimePrivilege.APP_UID, RootStatus.GRANTED, "host uid verified"), RootGrant(path, 0))
        }
        if (resolution.access.rootStatus == RootStatus.DENIED) latch.write(RootStatus.DENIED)
        cached = resolution
        resolution
    }

    private fun appResolution(status: RootStatus, detail: String) =
        RootResolution(RuntimeAccess(RuntimePrivilege.APP_UID, status, detail), null)

    companion object {
        fun defaultSuPaths(): List<File> = listOf(File("/system/bin/su"), File("/system/xbin/su"), File("/sbin/su")).filter { it.canExecute() }

        private suspend fun runRootProbe(path: File, command: String, timeoutMs: Long): RootCommandResult = withContext(Dispatchers.IO) {
            val process = ProcessBuilder(path.absolutePath, "-c", command).redirectErrorStream(false).start()
            try {
                process.outputStream.close()
                withTimeout(timeoutMs) {
                    while (!process.waitFor(50, java.util.concurrent.TimeUnit.MILLISECONDS)) {
                        kotlinx.coroutines.yield()
                    }
                }
                val stdout = process.inputStream.takeLimited()
                val stderr = process.errorStream.takeLimited()
                RootCommandResult(process.exitValue(), stdout, stderr)
            } catch (e: Throwable) {
                process.destroy()
                if (e is kotlinx.coroutines.CancellationException || e is InterruptedException) process.destroyForcibly()
                throw e
            } finally {
                process.inputStream.close(); process.errorStream.close(); process.outputStream.close()
            }
        }

        private fun java.io.InputStream.takeLimited(): String {
            val bytes = ByteArray(4097)
            var size = 0
            while (available() > 0 && size < bytes.size) {
                val count = read(bytes, size, minOf(available(), bytes.size - size))
                if (count < 0) break
                size += count
            }
            check(size <= 4096) { "Root probe output exceeds limit" }
            return bytes.copyOf(size).toString(Charsets.UTF_8)
        }
    }
}
