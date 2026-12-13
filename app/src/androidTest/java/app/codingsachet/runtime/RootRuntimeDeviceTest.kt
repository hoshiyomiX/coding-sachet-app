package app.codingsachet.runtime

import android.os.Process
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

/** APK-UID su and metadata coverage. This alone is not app-server lifecycle acceptance. */
class RootRuntimeDeviceTest {
    @Test fun apkGrantRestoresRootOwnedRestrictiveFileWithoutChangingContent() = runBlocking {
        val resolution = RootAccessManager().resolve()
        assumeTrue("Requires root-manager grant to the target APK UID", resolution.grant != null)
        val grant = resolution.grant!!
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = File(context.filesDir, "root-device-test-${System.nanoTime()}").apply { mkdirs() }.canonicalFile
        val data = File(directory, "restrictive.txt")
        val helper = File(context.applicationInfo.nativeLibraryDir, "libsachet_ownership.so")
        fun root(command: String): String {
            val process = ProcessBuilder(grant.suPath.path, "-c", command).redirectErrorStream(true).start()
            process.outputStream.close()
            try {
                check(process.waitFor(30, TimeUnit.SECONDS)) { "APK root fixture timed out" }
                val output = process.inputStream.bufferedReader().readText()
                check(process.exitValue() == 0) { "APK root fixture failed: $output" }
                return output.trim()
            } finally {
                if (process.isAlive) process.destroyForcibly()
            }
        }
        try {
            assertEquals("0", root("/system/bin/id -u"))
            val path = RuntimeLaunchSpec.shellQuote(data.path)
            root("printf restrictive-content > $path && /system/bin/chown 0:0 $path && /system/bin/chmod 600 $path")
            assertEquals(0, android.system.Os.stat(data.path).st_uid)
            val command = RuntimeLaunchSpec.shellQuote(helper.path) + " ${Process.myUid()} ${Process.myUid()} " + RuntimeLaunchSpec.shellQuote(directory.path)
            root(command)
            assertEquals(Process.myUid(), android.system.Os.stat(data.path).st_uid)
            assertEquals(384, android.system.Os.stat(data.path).st_mode and 511)
            assertEquals("restrictive-content", data.readText())
        } finally {
            // Metadata repair is confined to this test's fresh directory; no user data is removed.
            runCatching {
                root(RuntimeLaunchSpec.shellQuote(helper.path) + " ${Process.myUid()} ${Process.myUid()} " + RuntimeLaunchSpec.shellQuote(directory.path))
            }
            directory.deleteRecursively()
        }
    }
}
