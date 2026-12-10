package app.codingsachet.core

import kotlin.test.Test
import kotlin.test.assertTrue
import java.util.UUID
import java.util.concurrent.TimeUnit

class ProcessTokenScannerTest {
    @Test fun findsTaggedLauncherAndItsGuestChildProcesses() {
        val token = UUID.randomUUID().toString()
        val process = ProcessBuilder("sh", "-c", "sleep 30 & wait").apply {
            environment()["SACHET_PROCESS_TOKEN"] = token
        }.start()
        try {
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3)
            var tagged = emptySet<Int>()
            while (System.nanoTime() < deadline && tagged.size < 2) {
                tagged = ProcessTokenScanner.findPids(token)
                if (tagged.size < 2) Thread.sleep(10)
            }
            assertTrue(tagged.size >= 2, "expected tagged launcher and child, got $tagged")
        } finally {
            ProcessTokenScanner.findPids(token).forEach { pid ->
                ProcessHandle.of(pid.toLong()).ifPresent { it.destroyForcibly() }
            }
            process.destroyForcibly()
            process.waitFor(2, TimeUnit.SECONDS)
        }
    }
}
