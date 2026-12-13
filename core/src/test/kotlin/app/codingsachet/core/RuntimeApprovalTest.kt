package app.codingsachet.core

import kotlinx.serialization.json.*
import kotlin.test.*

class RuntimeApprovalTest {
    @Test fun frontendFailureIsIndependentOfSandbox() {
        val health = RuntimeHealth.parse("TOOLS_READY\nFRONTEND_CHECK\nnpm gagal\nFRONTEND_MISSING\nSANDBOX_CHECK\nSANDBOX_READY")
        assertFalse(health.frontendReady)
        assertEquals("npm gagal", health.frontendReason)
        assertTrue(health.sandboxReady)
        assertTrue(RuntimeHealth.parse("FRONTEND_READY\nSANDBOX_UNAVAILABLE").frontendReady)
    }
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
        assertEquals(listOf("accept", "acceptForSession", "cancel"), a.decisions.toList())
        assertEquals("acceptForSession", a.decision("acceptForSession"))
        assertFalse(a.details.contains("availableDecisions"))
    }
    @Test fun approvalActionsPreserveExactPolicyObjectsAndRejectUnknownOrMissingData() {
        val policy = Json.parseToJsonElement("""{"acceptWithExecpolicyAmendment":{"execpolicy_amendment":["git","status"]}}""")
        val network = Json.parseToJsonElement("""{"applyNetworkPolicyAmendment":{"network_policy_amendment":{"action":"deny","host":"example.com"}}}""")
        val params = buildJsonObject { put("availableDecisions", JsonArray(listOf(JsonPrimitive("accept"), JsonPrimitive("acceptForSession"), policy, network, JsonPrimitive("decline"), JsonPrimitive("cancel"), JsonPrimitive("unknown"), JsonPrimitive("acceptWithExecpolicyAmendment")))) }
        val approval = Approval.from(JsonPrimitive(1), "item/commandExecution/requestApproval", params)
        assertEquals(listOf(JsonPrimitive("accept"), JsonPrimitive("acceptForSession"), policy, network, JsonPrimitive("decline"), JsonPrimitive("cancel")), approval.actions.map { it.payload })
        assertTrue(approval.actions[1].label.contains("sesi"))
        assertTrue(approval.actions[2].label.contains("kebijakan"))
        assertTrue(approval.actions[2].label.contains("git status"))
        assertTrue(approval.actions[3].label.contains("deny") && approval.actions[3].label.contains("example.com"))
        val fallback = Approval.from(JsonPrimitive(2), "item/commandExecution/requestApproval", buildJsonObject {
            put("proposedExecpolicyAmendment", buildJsonArray { add("git"); add("status") })
            put("proposedNetworkPolicyAmendments", buildJsonArray { add(buildJsonObject { put("action", "deny"); put("host", "example.com") }) })
        })
        assertTrue(policy in fallback.actions.map { it.payload })
        assertTrue(network in fallback.actions.map { it.payload })
        val human = Approval.from(JsonPrimitive(3), "item/commandExecution/requestApproval", buildJsonObject { put("kind", "humanCommand") })
        assertEquals(listOf("accept", "decline", "cancel"), human.actions.map { it.payload.jsonPrimitive.content })
        assertEquals("accept", human.decision(true))
        val sessionOnly = Approval.from(JsonPrimitive(4), "item/commandExecution/requestApproval", buildJsonObject { put("availableDecisions", buildJsonArray { add("acceptForSession") }) })
        assertFails { sessionOnly.decision(true) }
        val files = Approval.from(JsonPrimitive(5), "item/fileChange/requestApproval", params)
        assertTrue(files.actions.none { it.payload is JsonObject })
        assertTrue(files.actions.single { it.payload == JsonPrimitive("acceptForSession") }.label.contains("file ini"))
    }
}
