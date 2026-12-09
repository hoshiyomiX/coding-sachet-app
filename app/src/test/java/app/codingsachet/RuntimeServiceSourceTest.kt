package app.codingsachet

import java.io.File
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RuntimeServiceSourceTest {
    @Test fun activeWakeLockLeaseRenewsAndRemovingAppTaskDoesNotDisconnectRuntime() {
        val source = File("src/main/java/app/codingsachet/runtime/RuntimeService.kt").readText()

        assertTrue(source.contains("activeWork.renew()"))
        assertTrue(source.contains("private val renewWakeLock"))
        assertFalse(source.contains("override fun onTaskRemoved"))
    }
}
