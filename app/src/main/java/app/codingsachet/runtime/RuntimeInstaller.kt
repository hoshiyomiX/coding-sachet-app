package app.codingsachet.runtime

import android.content.Context
import app.codingsachet.BuildConfig
import app.codingsachet.core.*
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest

class RuntimeInstaller(private val context: Context) {
    val home = File(context.filesDir, "runtime")
    val rootfs = File(home, "rootfs")
    val codexHome = File(context.filesDir, "codex-home").apply { mkdirs() }
    private val manifest by lazy {
        RuntimeManifest.parse(context.assets.open("runtime/manifest.json").bufferedReader().use { it.readText() }, BuildConfig.RUNTIME_ABI)
    }
    private val installation by lazy {
        RuntimeInstallation(home, manifest, RuntimeResourceStore.create(context, manifest), { context.filesDir.usableSpace },
            { guest -> validGuest(guest) && validNative() }, { guest -> RuntimeProbe(context, this).inspect(guest) })
    }
    val ready get() = runCatching { installation.ready }.getOrDefault(false)
    suspend fun install(progress: (RuntimeSetupProgress) -> Unit, repair: Boolean = false) {
        check(android.os.Build.SUPPORTED_ABIS.contains(BuildConfig.RUNTIME_ABI)) { "Runtime membutuhkan ${BuildConfig.RUNTIME_ABI}" }
        installation.install(progress, repair)
    }
    private fun validNative() = manifest.nativeLibraries.all { library ->
        val file = File(context.applicationInfo.nativeLibraryDir, library.name)
        file.isFile && file.canRead() && elf(file) &&
            (library.name !in setOf("libproot.so", "libproot-loader.so") || file.canExecute()) &&
            file.inputStream().use { input ->
                val digest = MessageDigest.getInstance("SHA-256")
                val buffer = ByteArray(64 * 1024)
                while (true) { val count = input.read(buffer); if (count < 0) break; digest.update(buffer, 0, count) }
                digest.digest().joinToString("") { "%02x".format(it) } == library.sha256
            }
    }
    private fun validGuest(guest: File): Boolean = runCatching {
        val base = guest.canonicalPath + "/"
        val executables = manifest.requiredPaths.filter { it.startsWith("usr/bin/") } +
            listOf("bin/sh", "usr/bin/env", "usr/local/bin/codex", "usr/local/bin/codex-code-mode-host")
        (manifest.requiredPaths + executables).all { relative ->
            val file = File(guest, relative)
            file.canonicalPath.startsWith(base) && file.isFile && file.length() > 0 &&
                (relative !in executables || file.canExecute())
        } && listOf("usr/local/bin/codex", "usr/local/bin/codex-code-mode-host", "usr/bin/env").all { elf(File(guest, it)) } &&
            File(guest, "etc/ssl/certs/ca-certificates.crt").readText().contains("-----BEGIN CERTIFICATE-----")
    }.getOrDefault(false)
    private fun elf(file: File): Boolean = file.inputStream().use { input ->
        val header = ByteArray(20)
        input.read(header) == header.size && header.take(6) == listOf<Byte>(127, 69, 76, 70, 2, 1) &&
            (header[18].toInt() and 255 or ((header[19].toInt() and 255) shl 8)) == if (manifest.abi == "arm64-v8a") 183 else 62
    }
}

// Keep the previous tree and stamp together until both new files are activated.
internal fun recoverRuntime(home: File) {
    val previous = File(home, "previous")
    if (!previous.exists()) return
    val savedRoot = File(previous, "rootfs")
    val restoreOldRoot = savedRoot.exists()
    val activationStarted = File(previous, "ACTIVATING").exists()
    if (restoreOldRoot || activationStarted) {
        val activeRoot = File(home, "rootfs")
        if (activeRoot.exists()) check(activeRoot.deleteRecursively())
    }
    if (restoreOldRoot) check(savedRoot.renameTo(File(home, "rootfs"))) { "Gagal memulihkan runtime sebelumnya" }
    val savedStamp = File(previous, "READY")
    if (savedStamp.exists()) check(savedStamp.renameTo(File(home, "READY")))
    else if (restoreOldRoot || activationStarted) check(!File(home, "READY").exists() || File(home, "READY").delete())
    check(previous.deleteRecursively())
}

internal fun activateRuntime(home: File, guest: File, stamp: String) {
    val previous = File(home, "previous")
    check(previous.mkdir())
    val ready = File(home, "READY")
    try {
        if (ready.exists()) check(ready.renameTo(File(previous, "READY"))) { "Gagal menyimpan status runtime sebelumnya" }
        val root = File(home, "rootfs")
        if (root.exists()) check(root.renameTo(File(previous, "rootfs"))) { "Gagal menyimpan runtime sebelumnya" }
        File(previous, "ACTIVATING").writeText("1")
        check(guest.renameTo(root)) { "Gagal mengaktifkan runtime" }
        File(home, "READY.new").apply { writeText(stamp); check(renameTo(ready)) }
    } catch (failure: Throwable) {
        try { recoverRuntime(home) } catch (recovery: Throwable) { failure.addSuppressed(recovery) }
        throw failure
    }
    check(previous.deleteRecursively())
}
