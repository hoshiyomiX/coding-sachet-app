package app.codingsachet.core

import kotlinx.serialization.json.*
import kotlin.test.*

class RuntimeApprovalTest {
    @Test fun runtimeProbeRetainsSandboxFailureReasonAlongsideReadinessMarkers() {
        val setup = """
            git() { echo 'git version 2.0'; }
            curl() { echo 'curl version'; }
            python3() { echo 'Python 3'; }
            rg() { echo 'ripgrep version'; }
            patch() { :; }
            bwrap() { if [ "${'$'}1" = '--version' ]; then echo 'bubblewrap 0.9'; return 0; fi; echo 'bwrap: Operation not permitted' >&2; return 1; }
        """.trimIndent()
        val process = ProcessBuilder("sh", "-c", setup + "\n" + RuntimeHealth.command).redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().use { it.readText() }
        assertEquals(0, process.waitFor())
        assertTrue(output.contains("bwrap: Operation not permitted"), output)
        assertTrue(RuntimeHealth.parse(output).toolsReady)
        assertFalse(RuntimeHealth.parse(output).sandboxReady)
        assertTrue(RuntimeHealth.parse(output).sandboxReason.orEmpty().contains("Operation not permitted"))
    }
    @Test fun approvalUsesOfferedCancelAndShowsOnlyRelevantFields() {
        val a = Approval.from(JsonPrimitive(1), "item/commandExecution/requestApproval", Json.parseToJsonElement("""{"command":"git status","cwd":"/workspace","reason":"Periksa repo","threadId":"internal","availableDecisions":["accept","cancel"]}""").jsonObject)
        assertEquals("cancel", a.decision(false))
        assertTrue(a.details.contains("git status"))
        assertFalse(a.details.contains("threadId"))
        assertEquals("accept", a.decision(true))
    }
    @Test fun readinessSeparatesMissingGitFromSandboxFailure() {
        val health = RuntimeHealth.parse("TOOLS_MISSING\nSANDBOX_UNAVAILABLE\n")
        assertFalse(health.toolsReady)
        assertFalse(health.sandboxReady)
        assertFalse(RuntimeHealth.parse("").toolsReady)
        assertNotNull(RuntimeHealth.parse("").toolsReason)
    }
    @Test fun approvalExposesAllOfferedDecisionsWithoutRawProtocolPayload() {
        val a = Approval.from(JsonPrimitive(1), "item/commandExecution/requestApproval", Json.parseToJsonElement("""{"command":"git status","availableDecisions":["accept","acceptForSession","acceptWithExecpolicyAmendment","cancel"]}""").jsonObject)
        assertEquals(listOf("accept", "acceptForSession", "acceptWithExecpolicyAmendment", "cancel"), a.decisions.toList())
        assertEquals("acceptForSession", a.decision("acceptForSession"))
        assertFalse(a.details.contains("availableDecisions"))
    }
}
