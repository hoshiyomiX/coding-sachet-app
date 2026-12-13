package app.codingsachet.runtime

import app.codingsachet.core.RuntimePrivilege
import kotlin.test.*

class RuntimeLaunchSpecTest {
    @Test fun launchSpecRejectsEmptyCommandAndPreservesTypedEnvironment() {
        assertFails { RuntimeLaunchSpec(emptyList(), emptyMap(), RuntimePrivilege.APP_UID) }
        val spec = RuntimeLaunchSpec(listOf("/bin/sh", "-c", "printf '%s' \"x\""), mapOf("HOME" to "/private"), RuntimePrivilege.ROOT)
        assertEquals(RuntimePrivilege.ROOT, spec.privilege)
        assertEquals("/private", spec.environment.getValue("HOME"))
    }

    @Test fun shellQuoteTreatsShellMetacharactersAsData() {
        val values = listOf("space path", "quote'path", "\$HOME", "`id`")
        values.forEach { value ->
            val quoted = RuntimeLaunchSpec.shellQuote(value)
            assertTrue(quoted.startsWith("'") && quoted.endsWith("'"))
            assertFalse(quoted.contains("\n"))
        }
        assertFails { RuntimeLaunchSpec.shellQuote("line\nvalue") }
    }

    @Test fun appUidFallbackRequiresConfirmedRootCleanupBeforeAnyTurn() {
        assertTrue(RootLaunchFallback.allowed(cleanupConfirmed = true, turnSubmitted = false))
        assertFalse(RootLaunchFallback.allowed(cleanupConfirmed = false, turnSubmitted = false))
        assertFalse(RootLaunchFallback.allowed(cleanupConfirmed = true, turnSubmitted = true))
    }

    @Test fun appServerStderrNeverEntersJsonRpcStdout() {
        val spec = RuntimeLaunchSpec(listOf("/proot", "-w", "/workspace", "/usr/local/bin/codex", "app-server"), emptyMap(), RuntimePrivilege.APP_UID)
        assertFalse(spec.mergeErrorStream)
    }
}
