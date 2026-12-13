package app.codingsachet

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import app.codingsachet.core.*
import app.codingsachet.data.*
import app.codingsachet.runtime.*
import app.codingsachet.diagnostics.AppDiagnostics
import app.codingsachet.browser.PreviewController
import app.codingsachet.core.browser.PreviewDevServer
import java.io.File

private class AndroidEngineHost(private val context: Context) : EngineHost {
    private val stores = Stores(context)
    private val installer = RuntimeInstaller(context)
    private val runtime = ProotRuntime(context, installer)
    val previewController = PreviewController(context)
    private val rootAccess = RootAccessManager(latch = stores)
    @Volatile private var access = RuntimeAccess()
    override val ready get() = installer.ready
    override val availableBytes get() = context.filesDir.usableSpace
    override suspend fun provider() = stores.provider().also { AppDiagnostics.registerSecret(it.second) }
    override suspend fun integrations() = stores.integrations()
    override suspend fun saveIntegrations(config: IntegrationConfig, searchKey: String?) = stores.saveIntegrations(config, searchKey)
    override suspend fun saveProvider(provider: Provider, key: String) { AppDiagnostics.registerSecret(key); stores.saveProvider(provider, key) }
    override suspend fun models(provider: Provider, key: String): List<String> { AppDiagnostics.registerSecret(key); return ProviderApi().models(provider, key) }
    override suspend fun checkProvider(provider: Provider, key: String, model: String?): ProviderCheck { AppDiagnostics.registerSecret(key); return ProviderApi().check(provider, key, model) }
    override suspend fun save(session: ChatSession) = stores.save(session)
    override suspend fun commit(session: ChatSession, truncateAt: Int?, tools: List<NativeTool>, preserveToolsFor: NativeToolTurn?) =
        stores.commit(session, truncateAt, tools, preserveToolsFor)
    override suspend fun loadSession(id: String, before: Int?) = stores.loadSession(id, before)
    override suspend fun messageAt(id: String, index: Int) = stores.messageAt(id, index)
    override suspend fun toolCounts(id: String) = stores.toolCounts(id)
    override suspend fun toolSummary(id: String, thread: String, turn: String) = stores.toolSummary(id, thread, turn)
    override suspend fun toolPage(id: String, thread: String, turn: String, before: Int?) = stores.toolPage(id, thread, turn, before)
    override suspend fun tool(id: String, thread: String, turn: String, item: String) = stores.tool(id, thread, turn, item)
    override suspend fun history() = stores.history()
    override suspend fun deleteSession(id: String) = stores.deleteSession(id)
    override suspend fun snapshotReferences() = stores.snapshotReferences()
    override suspend fun install(progress: (RuntimeSetupProgress) -> Unit, repair: Boolean) = installer.install(progress, repair)
    override fun maintenanceDirectory() = File(context.filesDir, "runtime-maintenance").apply { mkdirs() }
    override suspend fun inspectRuntime(): RuntimeHealth = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        check(installer.ready) { "Runtime belum siap" }
        RuntimeProbe(context, installer).inspect()
    }
    override suspend fun prepareRuntimeAccess(retryRoot: Boolean): RuntimeAccess {
        val resolution = rootAccess.resolve(retryRoot)
        runtime.prepareAccess(resolution)
        return resolution.access.also { access = it }
    }
    override suspend fun recoverRuntimeAccess() {
        if (!runtime.hasPendingRecovery()) return
        val resolution = rootAccess.resolve(false)
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { runtime.recoverAccess(resolution.grant) }
    }
    override fun currentRuntimeAccess(): RuntimeAccess = runtime.currentAccess()
    override suspend fun prepareWorkspaceAccess(project: String) {
        runtime.prepareWorkspaceAccess(project)
    }
    override fun launch(project: File, provider: Provider, key: String, command: List<String>) =
        runtime.launch(project, provider, key, command)
    override suspend fun launchConfigured(project: File, provider: Provider, key: String, integration: IntegrationConfig,
        sessionId: String, command: List<String>): Process {
        AppDiagnostics.registerSecret(key)
        val searchKey = stores.integrationSearchKey()?.also(AppDiagnostics::registerSecret)
        val effective = integration.copy(hasSearchKey = !searchKey.isNullOrBlank())
            .forRuntime(rootPrivilege = runtime.currentAccess().privilege == RuntimePrivilege.ROOT)
        val browserEnvironment = if (effective.browser) previewController.bind(
            sessionId, project.name, project,
            devServerFactory = {
                PreviewDevProcess(
                    canStart = { runtime.currentAccess().privilege == RuntimePrivilege.APP_UID },
                    launch = { port ->
                        runtime.launchGuest(installer.rootfs, project, Provider(), "", listOf(
                            "/usr/bin/npm", "run", "dev", "--", "--host", "127.0.0.1", "--port", port.toString(), "--strictPort"
                        ))
                    },
                    terminate = runtime::terminate
                ).start()
            }
        )
            else emptyMap<String, String>().also { previewController.close() }
        return runtime.launch(project, provider, key, command, effective,
            effective.launchEnvironment(searchKey, browserEnvironment))
    }
    override fun closeBrowser() = previewController.close()
    override fun openAuthorizationUrl(url: String) {
        context.startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
    override fun terminateProcess(process: Process) = runtime.terminate(process)
    override fun foreground(active: Boolean) { context.startForegroundService(Intent(context, RuntimeService::class.java).setAction(if (active) "ACTIVE" else "IDLE")) }
    override fun stopService() { context.stopService(Intent(context, RuntimeService::class.java)) }
    override fun diagnostic(event: String, method: String?, code: Int?, durationMs: Long?) = AppDiagnostics.event(event, method = method, code = code, durationMs = durationMs)
    override fun diagnosticError(error: Throwable) = AppDiagnostics.error(error)
    override fun diagnosticStderr(line: String) = AppDiagnostics.runtimeLine(line)
    override fun turnDiagnostic(metadata: kotlinx.serialization.json.JsonObject) = AppDiagnostics.turnEvent(metadata)
}

class Engine private constructor(private val androidHost: AndroidEngineHost, context: Context) : EngineController(androidHost,
    Workspace(File(context.filesDir, "projects"), File(context.filesDir, "snapshots"))) {
    val previewController get() = androidHost.previewController
    private constructor(context: Context) : this(AndroidEngineHost(context.applicationContext), context.applicationContext)
    companion object {
        @Volatile private var instance: Engine? = null
        fun get(context: Context): Engine = instance ?: synchronized(this) {
            instance ?: Engine(context.applicationContext).also { instance = it }
        }
    }
    init {
        val connectivity = context.getSystemService(ConnectivityManager::class.java)
        connectivity.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            override fun onLost(network: Network) {
                val active = connectivity.activeNetwork
                if (active == null || connectivity.getNetworkCapabilities(active)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) != true) networkLost()
            }
        })
    }
}
