package app.codingsachet.runtime

import app.codingsachet.core.*
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Transaction boundaries are independent of Android and of the resource source. */
internal class RuntimeInstallation(
    private val home: File,
    private val manifest: RuntimeManifest,
    private val store: RuntimeResourceStore,
    private val availableBytes: () -> Long,
    private val validGuest: (File) -> Boolean,
    private val probe: suspend (File) -> RuntimeHealth,
) {
    private val stamp = "${manifest.schemaVersion}:${manifest.abi}:${manifest.bundleId}"
    val ready get() = runCatching {
        !File(home, "previous").exists() && File(home, "READY").readText() == stamp && validGuest(File(home, "rootfs"))
    }.getOrDefault(false)

    suspend fun install(progress: (RuntimeSetupProgress) -> Unit, repair: Boolean = false) = withContext(Dispatchers.IO) {
        lock.withLock {
            var staging: File? = null
            try {
                home.mkdirs(); recoverRuntime(home)
                if (ready && !repair) { progress(RuntimeSetupProgress(RuntimeSetupStage.Ready)); return@withLock }
                val expanded = manifest.resources.fold(0L) { sum, r -> Math.addExact(sum, r.expandedBytes) }
                val missing = manifest.resources.fold(0L) { sum, r ->
                    val cached = File(home, "resources/${manifest.abi}/${manifest.bundleId}/${r.name}")
                    Math.addExact(sum, if (verified(cached, r)) 0 else r.sizeBytes)
                }
                val required = Math.addExact(Math.addExact(expanded, missing), 100L * 1024 * 1024)
                check(availableBytes() >= required) { "Storage tidak cukup: perlu $required byte untuk staging dan cadangan 100 MiB" }
                staging = File(home, "staging").apply { check(deleteRecursively()); check(mkdirs()) }
                val totalBytes = manifest.resources.fold(0L) { sum, resource -> Math.addExact(sum, resource.sizeBytes) }
                var verifiedBytes = 0L
                val archives = manifest.resources.associate { resource ->
                    val file = store.acquire(resource) { done, _ ->
                        val acquiredBytes = verifiedBytes + done.coerceIn(0L, resource.sizeBytes)
                        progress(RuntimeSetupProgress(RuntimeSetupStage.Acquiring, resource.name, acquiredBytes, totalBytes))
                    }
                    progress(RuntimeSetupProgress(RuntimeSetupStage.Verifying, resource.name))
                    check(verified(file, resource)) { "Checksum resource tidak sesuai: ${resource.name}" }
                    verifiedBytes += resource.sizeBytes
                    resource.name to file
                }
                val guest = File(staging, "rootfs")
                for (resource in manifest.resources.sortedBy { if (it.name == "rootfs.bin") 0 else 1 }) {
                    progress(RuntimeSetupProgress(RuntimeSetupStage.Extracting, resource.name))
                    val destination = if (resource.name == "rootfs.bin") guest else File(staging, resource.name + "-unpacked")
                    SafeRuntimeArchive.extract(archives.getValue(resource.name), destination, resource.expandedBytes)
                    if (resource.name != "rootfs.bin") {
                        val helper = resource.name == "code-mode-host.bin"
                        val binary = if (helper) manifest.codexBinary.replaceFirst("codex-", "codex-code-mode-host-") else manifest.codexBinary
                        val source = File(destination, binary)
                        check(source.isFile && !java.nio.file.Files.isSymbolicLink(source.toPath())) { "Binary $binary tidak ditemukan" }
                        val target = File(guest, "usr/local/bin/" + if (helper) "codex-code-mode-host" else "codex")
                        check(target.parentFile!!.canonicalPath.startsWith(guest.canonicalPath + "/"))
                        target.parentFile!!.mkdirs()
                        check(!java.nio.file.Files.isSymbolicLink(target.toPath()))
                        check(source.renameTo(target)) { "Gagal memasang binary $binary" }
                        check(target.setExecutable(true, false))
                    }
                }
                listOf("workspace", "codex-home", "tmp", "dev", "proc", "root").forEach {
                    val dir = File(guest, it)
                    check(dir.canonicalPath.startsWith(guest.canonicalPath + "/")); check(dir.mkdirs() || dir.isDirectory)
                }
                val resolver = File(guest, "etc/resolv.conf")
                check(resolver.parentFile!!.canonicalPath.startsWith(guest.canonicalPath + "/"))
                resolver.delete(); resolver.writeText("nameserver 1.1.1.1\nnameserver 8.8.8.8\n")
                check(validGuest(guest)) { "Komponen runtime/ABI/native tidak lengkap" }
                progress(RuntimeSetupProgress(RuntimeSetupStage.CheckingTools))
                val health = probe(guest)
                check(health.toolsReady) { health.toolsReason ?: "Verifikasi coding tools gagal" }
                check(health.frontendReady) { health.frontendReason ?: "Verifikasi Node.js dan MCP gagal" }
                check(availableBytes() >= 100L * 1024 * 1024) { "Sisa storage kurang dari 100 MiB" }
                currentCoroutineContext().ensureActive()
                withContext(NonCancellable) { activateRuntime(home, guest, stamp) }
                // Retain current verified cache for offline repair; obsolete bundles only after commit.
                File(home, "resources/${manifest.abi}").listFiles()?.filter { it.name != manifest.bundleId }?.forEach { it.deleteRecursively() }
                progress(RuntimeSetupProgress(RuntimeSetupStage.Ready))
            } catch (e: CancellationException) {
                progress(RuntimeSetupProgress(RuntimeSetupStage.Cancelled)); throw e
            } catch (e: Exception) {
                progress(RuntimeSetupProgress(RuntimeSetupStage.Failed, reason = e.message)); throw e
            } finally { staging?.deleteRecursively() }
        }
    }
    private suspend fun verified(file: File, resource: RuntimeResource): Boolean {
        if (!file.isFile || file.length() != resource.sizeBytes) return false
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                currentCoroutineContext().ensureActive()
                val count = input.read(buffer); if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) } == resource.sha256
    }
    companion object { private val lock = Mutex() }
}
