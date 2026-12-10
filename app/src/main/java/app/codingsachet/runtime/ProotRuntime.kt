package app.codingsachet.runtime

import android.content.Context
import app.codingsachet.core.*
import app.codingsachet.diagnostics.AppDiagnostics
import kotlinx.coroutines.*
import java.io.File
import android.net.ConnectivityManager
import java.security.KeyStore
import android.util.Base64
import android.os.Process as AndroidProcess
import java.util.UUID
import java.util.WeakHashMap

class ProotRuntime(private val context: Context, val installer: RuntimeInstaller) {
    private val processTokens = WeakHashMap<Process, String>()

    fun launch(project: File, provider: Provider, apiKey: String, command: List<String> = listOf("/usr/local/bin/codex", "app-server")): Process {
        AppDiagnostics.registerSecret(apiKey)
        check(installer.ready) { "Runtime belum dipasang" }
        val native = context.applicationInfo.nativeLibraryDir
        check(File(native, "libproot.so").canExecute()) { "Binary proot tidak dibundel. Jalankan tools/prepare_runtime.py sebelum build CI." }
        // APK extraction only accepts lib*.so names; the ELF dependency uses .so.2.
        val linker = File(installer.home, "linker-libs").apply { mkdirs() }
        File(native, "libtalloc.so").copyTo(File(linker, "libtalloc.so.2"), overwrite = true)
        if (command.first() == "/usr/local/bin/codex") File(installer.codexHome, "config.toml").writeText(provider.config())
        val connectivity = context.getSystemService(ConnectivityManager::class.java)
        val servers = connectivity.activeNetwork?.let { connectivity.getLinkProperties(it)?.dnsServers }.orEmpty()
        if (servers.isNotEmpty()) File(installer.rootfs, "etc/resolv.conf").writeText(servers.joinToString("\n", postfix = "\n") { "nameserver ${it.hostAddress?.substringBefore('%')}" })
        val certificates = File(installer.rootfs, "etc/ssl/certs/ca-certificates.crt")
        if (!certificates.isFile) {
            certificates.parentFile!!.mkdirs()
            val store = KeyStore.getInstance("AndroidCAStore").apply { load(null) }
            certificates.bufferedWriter().use { writer ->
                store.aliases().toList().forEach { alias ->
                    val cert = store.getCertificate(alias) ?: return@forEach
                    writer.appendLine("-----BEGIN CERTIFICATE-----")
                    writer.appendLine(Base64.encodeToString(cert.encoded, Base64.NO_WRAP).chunked(64).joinToString("\n"))
                    writer.appendLine("-----END CERTIFICATE-----")
                }
            }
        }
        val args = listOf("$native/libproot.so", "--link2symlink", "-0", "-r", installer.rootfs.path,
            "-b", "/dev", "-b", "/proc", "-b", "${project.path}:/workspace",
            "-b", "${installer.codexHome.path}:/codex-home", "-w", "/workspace") + command
        val processToken = UUID.randomUUID().toString()
        val process = ProcessBuilder(args).apply {
            redirectErrorStream(command.first() != "/usr/local/bin/codex")
            environment().apply {
                remove("LD_PRELOAD")
                put("LD_LIBRARY_PATH", "${linker.path}:$native")
                put("PROOT_LOADER", "$native/libproot-loader.so")
                put("PROOT_TMP_DIR", context.cacheDir.path)
                put("HOME", "/root"); put("TMPDIR", "/tmp")
                put("PATH", "/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin")
                put("CODEX_HOME", "/codex-home"); put("SACHET_API_KEY", apiKey)
                put("SACHET_PROCESS_TOKEN", processToken)
                put("LANG", "C.UTF-8"); put("TERM", "dumb")
            }
        }.start()
        synchronized(processTokens) { processTokens[process] = processToken }
        return process
    }

    /** Force-stop the tagged PRoot process and guest descendants, which otherwise outlive PRoot. */
    fun terminate(process: Process) {
        val token = synchronized(processTokens) { processTokens.remove(process) }
        if (token != null) {
            repeat(5) {
                val pids = ProcessTokenScanner.findPids(token)
                pids.filter { it != AndroidProcess.myPid() }.forEach { pid ->
                    runCatching { AndroidProcess.killProcess(pid) }
                }
                runCatching { process.destroyForcibly() }
                if (pids.isEmpty()) return
                runCatching { Thread.sleep(25) }
            }
        }
        runCatching { process.destroyForcibly() }
    }
}
