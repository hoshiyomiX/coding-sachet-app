package app.codingsachet.runtime

import android.content.Context
import android.system.Os
import app.codingsachet.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import java.io.File
import java.security.MessageDigest
import java.util.zip.GZIPInputStream

class RuntimeInstaller(private val context: Context) {
    val home = File(context.filesDir, "runtime")
    val rootfs = File(home, "rootfs")
    val codexHome = File(context.filesDir, "codex-home").apply { mkdirs() }
    private val runtimeStamp = "rust-v0.174.0:${BuildConfig.RUNTIME_ABI}"
    val ready get() = File(home, "READY").readTextOrNull() == runtimeStamp && File(rootfs, "usr/local/bin/codex").canExecute()
    private fun File.readTextOrNull() = runCatching { readText() }.getOrNull()
    suspend fun install(progress: (String) -> Unit) = withContext(Dispatchers.IO) {
        check(android.os.Build.SUPPORTED_ABIS.contains(BuildConfig.RUNTIME_ABI)) { "Runtime membutuhkan ${BuildConfig.RUNTIME_ABI}" }
        if (ready) return@withContext
        home.mkdirs()
        check(context.filesDir.usableSpace >= 1024L * 1024 * 1024) { "Pemasangan runtime memerlukan setidaknya 1 GiB storage kosong" }
        // A partial install is never considered usable. Retry starts in a fresh staging directory.
        val staging = File(home, "staging").apply { deleteRecursively(); mkdirs() }
        try {
            val manifest = Json.parseToJsonElement(context.assets.open("runtime/manifest.json").bufferedReader().use { it.readText() }).jsonObject
            check(manifest["_abi"]?.jsonPrimitive?.content == BuildConfig.RUNTIME_ABI) { "ABI runtime assets tidak sesuai APK" }
            for (name in listOf("rootfs.tar.gz", "codex.tar.gz")) {
                progress("Memverifikasi $name…")
                val archive = File(staging, name)
                val digest = MessageDigest.getInstance("SHA-256")
                context.assets.open("runtime/$name").use { input -> archive.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) { val n = input.read(buffer); if (n < 0) break; digest.update(buffer, 0, n); output.write(buffer, 0, n) }
                } }
                val actual = digest.digest().joinToString("") { "%02x".format(it) }
                check(actual == manifest[name]?.jsonPrimitive?.content) { "Checksum runtime tidak sesuai" }
            }
            val guest = File(staging, "rootfs").apply { mkdirs() }
            progress("Mengekstrak Linux…")
            extract(File(staging, "rootfs.tar.gz"), guest)
            progress("Memasang Codex…")
            val codexDir = File(staging, "codex").apply { mkdirs() }
            extract(File(staging, "codex.tar.gz"), codexDir)
            val binaryName = manifest["_codexBinary"]!!.jsonPrimitive.content
            val binary = codexDir.walkTopDown().firstOrNull { it.isFile && it.name == binaryName }
                ?: error("Binary Codex tidak ditemukan")
            File(guest, "usr/local/bin").mkdirs()
            binary.copyTo(File(guest, "usr/local/bin/codex"), overwrite = true).setExecutable(true, true)
            listOf("workspace", "codex-home", "tmp", "dev", "proc", "root").forEach { File(guest, it).mkdirs() }
            File(guest, "etc/resolv.conf").apply { delete(); writeText("nameserver 1.1.1.1\nnameserver 8.8.8.8\n") }
            check(context.filesDir.usableSpace > 100L * 1024 * 1024) { "Sisa storage kurang dari 100 MiB" }
            rootfs.deleteRecursively(); check(guest.renameTo(rootfs)) { "Gagal mengaktifkan runtime" }
            File(home, "READY").writeText(runtimeStamp)
            progress("Runtime siap. Tool tambahan dapat dipasang melalui Setup tools.")
        } finally { staging.deleteRecursively() }
    }
    private fun extract(archive: File, dest: File) {
        val base = dest.canonicalFile
        val links = mutableListOf<Pair<File, String>>()
        val hardlinks = mutableListOf<Pair<File, File>>()
        var total = 0L
        TarArchiveInputStream(GZIPInputStream(archive.inputStream().buffered())).use { tar ->
            while (true) {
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
                    file.parentFile!!.mkdirs(); file.outputStream().use { tar.copyTo(it) }
                    file.setExecutable(entry.mode and 73 != 0, false)
                }
            }
        }
        // Create symlinks last so extraction never writes through an archive-controlled link.
        hardlinks.forEach { (file, target) -> file.parentFile!!.mkdirs(); target.copyTo(file, overwrite = true); file.setExecutable(target.canExecute(), false) }
        links.forEach { (file, target) -> file.parentFile!!.mkdirs(); if (!file.exists()) Os.symlink(target, file.path) }
    }
}
