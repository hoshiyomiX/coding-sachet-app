package app.codingsachet.runtime

import android.content.Context
import app.codingsachet.core.*
import app.codingsachet.diagnostics.AppDiagnostics
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal class RuntimeProbe(private val context: Context, private val installer: RuntimeInstaller) {
    suspend fun inspect(guest: File = installer.rootfs): RuntimeHealth = withContext(Dispatchers.IO) {
        val directory = File(context.filesDir, "runtime-maintenance").apply { mkdirs() }
        val runtime = ProotRuntime(context, installer)
        val script = """
            set -e
            /usr/local/bin/codex --version
            /usr/local/bin/codex-code-mode-host --help
            probe_dir=${'$'}(mktemp -d /tmp/runtime-probe.XXXXXX)
            trap 'rm -rf "${'$'}probe_dir"' EXIT
            cd "${'$'}probe_dir"
            git init -q
            git status --porcelain
            ${RuntimeHealth.command}
        """.trimIndent()
        val process = runtime.launchGuest(guest, directory, Provider(), "", listOf("/bin/sh", "-lc", script))
        inspectRuntimeProcess(process, AppDiagnostics::runtimeLine, runtime::terminate, timeoutMillis = 90_000)
    }
}
