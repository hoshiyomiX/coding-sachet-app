package app.codingsachet.runtime

import android.content.Context
import app.codingsachet.core.*
import app.codingsachet.diagnostics.AppDiagnostics
import kotlinx.coroutines.*
import java.io.File
import android.net.ConnectivityManager
import android.os.Process as AndroidProcess
import java.util.UUID
import java.util.WeakHashMap

class ProotRuntime(private val context: Context, val installer: RuntimeInstaller) {
    private val processTokens = WeakHashMap<Process, String>()
    private val rootProcesses = WeakHashMap<Process, Boolean>()
    private val writablePaths = RuntimeWritablePaths(context.filesDir.canonicalFile)
    private val rootSupervisor by lazy {
        RootSessionSupervisor(
            File(context.filesDir, "root-sessions"),
            listOf(File(context.filesDir, "projects").canonicalFile, installer.codexHome.canonicalFile) + writablePaths.roots,
            AndroidProcess.myUid(), AndroidProcess.myUid(),
            File(context.applicationInfo.nativeLibraryDir, "libsachet_ownership.so")
        )
    }
    @Volatile private var resolution = RootResolution(RuntimeAccess(), null)

    fun prepareAccess(value: RootResolution) {
        resolution = value
    }

    fun hasPendingRecovery(): Boolean = rootSupervisor.hasPendingRecovery()

    fun recoverAccess(grant: RootGrant?) {
        if (!hasPendingRecovery()) return
        check(grant != null) { "Pemulihan root tertunda; izin su APK diperlukan. Data tidak dipasang ulang." }
        rootSupervisor.recoverPending(grant)
    }

    fun currentAccess(): RuntimeAccess = synchronized(rootProcesses) {
        if (rootProcesses.isNotEmpty()) rootSupervisor.currentAccess() else resolution.access
    }

    fun prepareWorkspaceAccess(project: String) {
        val active = synchronized(rootProcesses) { rootProcesses.keys.firstOrNull() }
        if (active != null) rootSupervisor.syncOwnership(active)
    }

    fun launch(project: File, provider: Provider, apiKey: String, command: List<String> = listOf("/usr/local/bin/codex", "app-server"), integration: IntegrationConfig = IntegrationConfig(), browserEnvironment: Map<String, String> = emptyMap()): Process {
        AppDiagnostics.registerSecret(apiKey)
        check(synchronized(rootProcesses) { rootProcesses.keys.none { it.isAlive } }) { "Sesi root sebelumnya belum berhenti" }
        check(!hasPendingRecovery()) { "Pemulihan root diperlukan sebelum meluncurkan runtime" }
        check(installer.ready) { "Runtime belum dipasang" }
        writablePaths.prepare()
        val root = resolution.grant?.takeIf { resolution.access.rootStatus == RootStatus.GRANTED }
        val effectiveIntegration = integration.forRuntime(rootPrivilege = root != null)
        val effectiveBrowserEnvironment = if (root == null) browserEnvironment else emptyMap()
        val appSpec = buildLaunchSpec(installer.rootfs, project, provider, apiKey, command, effectiveIntegration, effectiveBrowserEnvironment)
        if (root != null) {
            try {
                val rootSpec = appSpec.copy(
                    argv = RootSessionSupervisor.rootArgv(appSpec.argv, installer.rootfs),
                    privilege = RuntimePrivilege.ROOT
                )
                val process = rootSupervisor.start(rootSpec, root)
                synchronized(rootProcesses) { rootProcesses[process] = true }
                return process
            } catch (failure: Throwable) {
                // Root bootstrap happens before turn/start. It is safe to use the app UID
                // launcher here, but never after a process has received a user turn.
                AppDiagnostics.error(failure, "root_launcher")
                check(RootLaunchFallback.allowed(!hasPendingRecovery(), false)) { "Pembersihan root belum terkonfirmasi; runtime tidak diluncurkan ulang" }
                resolution = RootResolution(RuntimeAccess(RuntimePrivilege.APP_UID, RootStatus.INCOMPATIBLE, "root launcher tidak kompatibel; memakai UID aplikasi"), null)
            }
        }
        return launchAppUid(appSpec)
    }

    internal fun launchGuest(guest: File, project: File, provider: Provider, apiKey: String, command: List<String>, integration: IntegrationConfig = IntegrationConfig(), browserEnvironment: Map<String, String> = emptyMap()): Process {
        writablePaths.prepare()
        return launchAppUid(buildLaunchSpec(guest, project, provider, apiKey, command, integration, browserEnvironment))
    }

    private fun buildLaunchSpec(guest: File, project: File, provider: Provider, apiKey: String, command: List<String>, integration: IntegrationConfig, browserEnvironment: Map<String, String>): RuntimeLaunchSpec {
        val native = context.applicationInfo.nativeLibraryDir
        check(File(native, "libproot.so").canExecute()) { "Binary proot tidak dibundel. Jalankan tools/prepare_runtime.py sebelum build CI." }
        // APK extraction only accepts lib*.so names; the ELF dependency uses .so.2.
        val linker = File(installer.home, "linker-libs").apply { mkdirs() }
        File(native, "libtalloc.so").copyTo(File(linker, "libtalloc.so.2"), overwrite = true)
        if (command.first() == "/usr/local/bin/codex") integration.write(File(installer.codexHome, "config.toml"), provider)
        val connectivity = context.getSystemService(ConnectivityManager::class.java)
        val servers = connectivity.activeNetwork?.let { connectivity.getLinkProperties(it)?.dnsServers }.orEmpty()
        if (servers.isNotEmpty()) File(guest, "etc/resolv.conf").writeText(servers.joinToString("\n", postfix = "\n") { "nameserver ${it.hostAddress?.substringBefore('%')}" })
        val args = listOf("$native/libproot.so", "--link2symlink", "-0", "-r", guest.path,
            "-b", "/dev", "-b", "/proc", "-b", "${project.path}:/workspace",
            "-b", "${installer.codexHome.path}:/codex-home") + writablePaths.bindArguments + listOf("-w", "/workspace") + command
        val processToken = UUID.randomUUID().toString()
        val environment = mapOf(
            "LD_LIBRARY_PATH" to "${linker.path}:$native",
            "PROOT_LOADER" to "$native/libproot-loader.so",
            "PROOT_TMP_DIR" to writablePaths.proot.path,
            "HOME" to "/root", "TMPDIR" to "/tmp",
            "PATH" to "/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin",
            "CODEX_HOME" to "/codex-home", "SACHET_API_KEY" to apiKey,
            "SACHET_PROCESS_TOKEN" to processToken,
            "LANG" to "C.UTF-8", "TERM" to "dumb"
        ) + browserEnvironment.filterKeys {
            it == "SACHET_BROWSER_SOCKET" || it == "SACHET_BROWSER_TOKEN" || it == "BRAVE_API_KEY"
        }
        return RuntimeLaunchSpec(args, environment, RuntimePrivilege.APP_UID,
            mergeErrorStream = command.firstOrNull() != "/usr/local/bin/codex")
    }

    private fun launchAppUid(spec: RuntimeLaunchSpec): Process {
        val process = ProcessBuilder(spec.argv).apply {
            redirectErrorStream(spec.mergeErrorStream)
            environment().apply {
                clear()
                putAll(spec.environment)
                remove("LD_PRELOAD")
            }
        }.start()
        val processToken = spec.environment["SACHET_PROCESS_TOKEN"] ?: error("process token missing")
        synchronized(processTokens) { processTokens[process] = processToken }
        return process
    }

    /** Force-stop the tagged PRoot process and guest descendants, which otherwise outlive PRoot. */
    fun terminate(process: Process) {
        val isRoot = synchronized(rootProcesses) { rootProcesses.containsKey(process) }
        if (isRoot) {
            try { rootSupervisor.terminate(process) }
            catch (failure: Throwable) {
                AppDiagnostics.error(failure, "root_termination")
                throw failure
            } finally {
                if (!process.isAlive) synchronized(rootProcesses) { rootProcesses.remove(process) }
            }
            return
        }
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
