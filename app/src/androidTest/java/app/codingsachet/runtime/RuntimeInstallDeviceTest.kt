package app.codingsachet.runtime

import android.app.Activity
import android.app.Instrumentation
import android.content.ContextWrapper
import android.os.Bundle
import app.codingsachet.core.RuntimeSetupStage
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking

/** Runs the packaged source and real staged PRoot probe in an isolated app directory. */
class RuntimeInstallDeviceTest : Instrumentation() {
    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        start()
    }

    override fun onStart() {
        val result = Bundle()
        val directory = File(targetContext.cacheDir, "runtime-device-test-${System.nanoTime()}").apply { mkdirs() }
        try {
            val isolated = object : ContextWrapper(targetContext) {
                override fun getFilesDir() = File(directory, "files").apply { mkdirs() }
                override fun getCacheDir() = File(directory, "cache").apply { mkdirs() }
            }
            // Android filesystem link behavior, including guest-absolute normalization.
            val target = File(directory, "link-target").apply { writeText("inside") }
            val link = File(directory, "link")
            Files.createSymbolicLink(link.toPath(), target.toPath().fileName)
            check(link.canonicalFile == target.canonicalFile && link.readText() == "inside")
            val installer = RuntimeInstaller(isolated)
            var checkedStaging = false
            runBlocking {
                installer.install({ progress ->
                    if (progress.stage == RuntimeSetupStage.CheckingTools) {
                        check(!File(installer.home, "READY").exists())
                        check(File(installer.home, "staging/rootfs/bin/sh").canExecute())
                        checkedStaging = true
                    }
                })
                check(checkedStaging && installer.ready)
                val health = RuntimeProbe(isolated, installer).inspect()
                check(health.toolsReady) { health.toolsReason.orEmpty() }
                check(health.sandboxReady || !health.sandboxReason.isNullOrBlank())
                val stamp = File(installer.home, "READY").readText()
                installer.install({ check(it.stage == RuntimeSetupStage.Ready) })
                check(File(installer.home, "READY").readText() == stamp)
                result.putString("stream", "Runtime installation, Android links, staged tools and repeat setup passed\n")
            }
            finish(Activity.RESULT_OK, result)
        } catch (failure: Throwable) {
            result.putString("stream", failure.stackTraceToString())
            finish(Activity.RESULT_CANCELED, result)
        } finally {
            directory.deleteRecursively()
        }
    }
}
