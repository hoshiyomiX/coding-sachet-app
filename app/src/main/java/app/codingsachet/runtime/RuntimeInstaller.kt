package app.codingsachet.runtime

import android.content.Context
import android.system.Os
import app.codingsachet.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.zip.GZIPInputStream

class RuntimeInstaller(private val context: Context) {
    val home = File(context.filesDir, "runtime")
    val rootfs = File(home, "rootfs")
    val codexHome = File(context.filesDir, "codex-home").apply { mkdirs() }
    private val manifestText get() = context.assets.open("runtime/manifest.json").bufferedReader().use { it.readText() }
    private fun stamp(text: String) = "rust-v0.174.0:${BuildConfig.RUNTIME_ABI}:${sha256(text.byteInputStream())}"
    val ready get() = runCatching {
        val text = manifestText
        !File(home, "previous").exists() && File(home, "READY").readTextOrNull() == stamp(text) &&
            validGuest(rootfs) && validNative(Json.parseToJsonElement(text).jsonObject)
    }.getOrDefault(false)
    private fun File.readTextOrNull() = runCatching { readText() }.getOrNull()
    suspend fun install(progress: (String) -> Unit) = withContext(Dispatchers.IO) {
      installLock.withLock {
        check(android.os.Build.SUPPORTED_ABIS.contains(BuildConfig.RUNTIME_ABI)) { "Runtime membutuhkan ${BuildConfig.RUNTIME_ABI}" }
        recoverRuntime(home)
        if (ready) return@withContext
        home.mkdirs()
        check(context.filesDir.usableSpace >= 1024L * 1024 * 1024) { "Pemasangan runtime memerlukan setidaknya 1 GiB storage kosong" }
        // A partial install is never considered usable. Retry starts in a fresh staging directory.
        val staging = File(home, "staging").apply { check(deleteRecursively()); check(mkdirs()) }
        try {
            val text = manifestText
            val manifest = Json.parseToJsonElement(text).jsonObject
            check(manifest["_abi"]?.jsonPrimitive?.content == BuildConfig.RUNTIME_ABI) { "ABI runtime assets tidak sesuai APK" }
            check(validNative(manifest)) { "Native runtime tidak lengkap atau checksum tidak sesuai" }
            for (name in listOf("rootfs.bin", "codex.bin", "code-mode-host.bin")) {
                progress("Memverifikasi $name…")
                val archive = File(staging, name)
                val digest = MessageDigest.getInstance("SHA-256")
                context.assets.open("runtime/$name").use { input -> archive.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) { currentCoroutineContext().ensureActive(); val n = input.read(buffer); if (n < 0) break; digest.update(buffer, 0, n); output.write(buffer, 0, n) }
                } }
                val actual = digest.digest().joinToString("") { "%02x".format(it) }
                check(actual == manifest[name]?.jsonPrimitive?.content) { "Checksum runtime tidak sesuai" }
            }
            val guest = File(staging, "rootfs").apply { mkdirs() }
            progress("Mengekstrak Linux…")
            extract(File(staging, "rootfs.bin"), guest)
            progress("Memasang Codex…")
            val codexDir = File(staging, "codex").apply { mkdirs() }
            extract(File(staging, "codex.bin"), codexDir)
            val binaryName = manifest["_codexBinary"]!!.jsonPrimitive.content
            check(binaryName == "codex-${if (BuildConfig.RUNTIME_ABI == "arm64-v8a") "aarch64" else "x86_64"}-unknown-linux-musl") { "Nama binary Codex tidak sesuai ABI" }
            var binary: File? = null
            for (candidate in codexDir.walkTopDown()) {
                currentCoroutineContext().ensureActive()
                if (candidate.isFile && candidate.name == binaryName) { binary = candidate; break }
            }
            val codexBinary = binary ?: error("Binary Codex tidak ditemukan")
            File(guest, "usr/local/bin").mkdirs()
            codexBinary.inputStream().use { input -> File(guest, "usr/local/bin/codex").outputStream().use { copyCancellable(input, it) } }
            check(File(guest, "usr/local/bin/codex").setExecutable(true, true))
            progress("Memasang Code Mode host…")
            val helperDir = File(staging, "code-mode-host").apply { mkdirs() }
            extract(File(staging, "code-mode-host.bin"), helperDir)
            val helperName = "codex-code-mode-host-${if (BuildConfig.RUNTIME_ABI == "arm64-v8a") "aarch64" else "x86_64"}-unknown-linux-musl"
            var helper: File? = null
            for (candidate in helperDir.walkTopDown()) {
                currentCoroutineContext().ensureActive()
                if (candidate.isFile && candidate.name == helperName) { helper = candidate; break }
            }
            val helperBinary = helper ?: error("Binary Code Mode host tidak ditemukan")
            // Codex resolves this helper beside its own executable (install-context v0.174.0).
            val helperTarget = File(guest, "usr/local/bin/codex-code-mode-host")
            helperBinary.inputStream().use { input -> helperTarget.outputStream().use { copyCancellable(input, it) } }
            check(helperTarget.setExecutable(true, true))
            listOf("workspace", "codex-home", "tmp", "dev", "proc", "root").forEach { File(guest, it).mkdirs() }
            File(guest, "etc/resolv.conf").apply { delete(); writeText("nameserver 1.1.1.1\nnameserver 8.8.8.8\n") }
            check(context.filesDir.usableSpace > 100L * 1024 * 1024) { "Sisa storage kurang dari 100 MiB" }
            check(validGuest(guest)) { "Komponen rootfs tidak lengkap" }
            currentCoroutineContext().ensureActive()
            // Finish or roll back the short rename transaction even if Stop arrives now.
            withContext(NonCancellable) { activateRuntime(home, guest, stamp(text)) }
            progress("Runtime siap. Tool tambahan dapat dipasang melalui Setup tools.")
        } finally { staging.deleteRecursively() }
      }
    }
    private fun validNative(manifest: JsonObject): Boolean = manifest["_abi"]?.jsonPrimitive?.content == BuildConfig.RUNTIME_ABI &&
        nativeLibraries.all { name ->
            val file = File(context.applicationInfo.nativeLibraryDir, name)
            file.isFile && file.length() > 0 && file.canRead() &&
                (name !in listOf("libproot.so", "libproot-loader.so") || file.canExecute()) &&
                sha256(file.inputStream()) == manifest[name]?.jsonPrimitive?.content
        }
    private fun validGuest(guest: File): Boolean {
        val arch = if (BuildConfig.RUNTIME_ABI == "arm64-v8a") "aarch64" else "x86_64"
        val loader = if (arch == "aarch64") "ld-linux-aarch64.so.1" else "ld-linux-x86-64.so.2"
        return listOf("bin/sh", "usr/bin/bash", "usr/bin/dash", "usr/bin/env", "usr/local/bin/codex", "usr/local/bin/codex-code-mode-host",
            "usr/lib/$arch-linux-gnu/$loader", "usr/lib/$arch-linux-gnu/libc.so.6").all {
            val file = File(guest, it)
            file.canonicalPath.startsWith(guest.canonicalPath + "/") && file.isFile && file.length() > 0 && file.canExecute()
        } && listOf("workspace", "codex-home", "tmp", "dev", "proc", "root").all { File(guest, it).isDirectory } &&
            File(guest, "etc/resolv.conf").isFile
    }
    private suspend fun extract(archive: File, dest: File) {
        val base = dest.canonicalFile
        val links = mutableListOf<Pair<File, String>>()
        val hardlinks = mutableListOf<Pair<File, File>>()
        var total = 0L
        TarArchiveInputStream(GZIPInputStream(archive.inputStream().buffered())).use { tar ->
            while (true) {
                currentCoroutineContext().ensureActive()
                val entry = tar.nextEntry ?: break
                val name = entry.name.removePrefix("./")
                require(!name.startsWith('/') && !name.contains('\\')) { "Path arsip tidak valid" }
                val file = File(base, name).canonicalFile
                require(file == base || file.path.startsWith(base.path + "/")) { "Arsip keluar direktori" }
                if (entry.isSymbolicLink) { links += file to entry.linkName; continue }
                if (entry.isLink) {
                    val target = File(base, entry.linkName.removePrefix("./").removePrefix("/")).canonicalFile
                    require(target.path.startsWith(base.path + "/")) { "Hardlink keluar direktori" }
                    hardlinks += file to target; continue
                }
                if (entry.isDirectory) file.mkdirs()
                else if (entry.isFile) {
                    total += entry.size; require(total < 2L * 1024 * 1024 * 1024) { "Runtime terlalu besar" }
                    file.parentFile!!.mkdirs(); file.outputStream().use { copyCancellable(tar, it) }
                    file.setExecutable(entry.mode and 73 != 0, false)
                }
            }
        }
        // Create symlinks last so extraction never writes through an archive-controlled link.
        hardlinks.forEach { (file, target) -> currentCoroutineContext().ensureActive(); file.parentFile!!.mkdirs(); target.inputStream().use { input -> file.outputStream().use { copyCancellable(input, it) } }; file.setExecutable(target.canExecute(), false) }
        links.forEach { (file, target) -> currentCoroutineContext().ensureActive(); file.parentFile!!.mkdirs(); if (!file.exists()) Os.symlink(target, file.path) }
    }
    private suspend fun copyCancellable(input: InputStream, output: OutputStream) {
        val buffer = ByteArray(64 * 1024)
        while (true) {
            currentCoroutineContext().ensureActive()
            val count = input.read(buffer)
            if (count < 0) return
            output.write(buffer, 0, count)
        }
    }
    companion object {
        private val installLock = Mutex()
        private val nativeLibraries = listOf("libproot.so", "libproot-loader.so", "libtalloc.so", "libandroid-shmem.so")
        private fun sha256(input: InputStream): String = input.use {
            val digest = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(64 * 1024)
            while (true) { val count = it.read(buffer); if (count < 0) break; digest.update(buffer, 0, count) }
            digest.digest().joinToString("") { byte -> "%02x".format(byte) }
        }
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
    if (restoreOldRoot) {
        check(savedRoot.renameTo(File(home, "rootfs"))) { "Gagal memulihkan runtime sebelumnya" }
    }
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
