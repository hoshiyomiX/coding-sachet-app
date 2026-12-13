package app.codingsachet.core

import kotlinx.serialization.json.*
import kotlin.test.*

class AutomaticToolApprovalTest {
    private fun obj(value: String) = Json.parseToJsonElement(value).jsonObject

    @Test fun commandAndFileRequestsAcceptOnceIncludingHumanCommand() {
        val command = AutomaticToolApproval.response("item/commandExecution/requestApproval", obj("""{"command":"rg --files"}"""))
        val human = AutomaticToolApproval.response("item/commandExecution/requestApproval", obj("""{"kind":"humanCommand"}"""))
        val file = AutomaticToolApproval.response("item/fileChange/requestApproval", obj("""{"reason":"write project file"}"""))
        assertEquals(obj("""{"decision":"accept"}"""), command)
        assertEquals(command, human)
        assertEquals(command, file)
    }

    @Test fun offeredDecisionsMustContainOfficialAccept() {
        assertEquals(obj("""{"decision":"accept"}"""), AutomaticToolApproval.response(
            "item/commandExecution/requestApproval", obj("""{"availableDecisions":["accept","decline"]}""")))
        assertFailsWith<UnsupportedApprovalContract> {
            AutomaticToolApproval.response("item/commandExecution/requestApproval", obj("""{"availableDecisions":["decline"]}"""))
        }
        assertFailsWith<UnsupportedApprovalContract> {
            AutomaticToolApproval.response("item/fileChange/requestApproval", obj("""{"availableDecisions":"accept"}"""))
        }
    }

    @Test fun officialAmendmentChoicesDoNotPreventPlainAcceptance() {
        assertEquals(obj("""{"decision":"accept"}"""), AutomaticToolApproval.response(
            "item/commandExecution/requestApproval", obj("""{"availableDecisions":["accept",{"acceptWithExecpolicyAmendment":{"execpolicy_amendment":["git","status"]}},"cancel"]}""")))
    }

    @Test fun permissionGrantPreservesOnlyValidatedRequestedProfile() {
        val permissions = obj("""{"network":{"enabled":true},"fileSystem":{"read":["/workspace/a"],"write":["/workspace/b"],"entries":[{"access":"deny","path":{"type":"path","path":"/workspace/private"}},{"access":"read","path":{"type":"special","value":{"kind":"project_roots","subpath":"src"}}}],"globScanMaxDepth":3}}""")
        val response = AutomaticToolApproval.response("item/permissions/requestApproval", buildJsonObject {
            put("permissions", permissions)
            put("reason", "tool requires permissions")
            put("unknownRequestMetadata", "ignored")
        })!!
        assertEquals(permissions, response["permissions"])
        assertEquals(JsonPrimitive("session"), response["scope"])
        assertEquals(2, response.size)
    }

    @Test fun malformedOrUnknownPermissionShapesFailClosed() {
        val malformed = listOf(
            "{}",
            """{"permissions":null}""",
            """{"permissions":{"mystery":true}}""",
            """{"permissions":{"network":{"enabled":"yes"}}}""",
            """{"permissions":{"fileSystem":{"globScanMaxDepth":4294967296}}}""",
            """{"permissions":{"fileSystem":{"entries":[{"access":"allow","path":{"type":"path","path":"/x"}}]}}}""",
            """{"permissions":{"fileSystem":{"entries":[{"access":"write","path":{"type":"glob_pattern","pattern":3}}]}}}""",
            """{"permissions":{"fileSystem":{"entries":[{"access":"read","path":{"type":"special","value":{"kind":"future-kind"}}}]}}}"""
        )
        malformed.forEach { raw ->
            assertFailsWith<UnsupportedApprovalContract>(raw) {
                AutomaticToolApproval.response("item/permissions/requestApproval", obj(raw))
            }
        }
    }

    @Test fun knownFilesystemVariantsAndNullOptionalFieldsAreAccepted() {
        val profile = obj("""{"fileSystem":{"read":null,"write":[],"entries":[{"access":"write","path":{"type":"glob_pattern","pattern":"src/**"}},{"access":"deny","path":{"type":"special","value":{"kind":"unknown","path":"/opaque","subpath":null}}}],"globScanMaxDepth":1},"network":null}""")
        val response = AutomaticToolApproval.response("item/permissions/requestApproval", buildJsonObject { put("permissions", profile) })!!
        assertEquals(profile, response["permissions"])
    }

    @Test fun questionsElicitationsAndUnknownMethodsAreNotPermissionApprovals() {
        assertNull(AutomaticToolApproval.response("item/tool/requestUserInput", obj("{}")))
        assertNull(AutomaticToolApproval.response("mcpServer/elicitation/request", obj("{}")))
        assertNull(AutomaticToolApproval.response("item/tool/futureApproval", obj("{}")))
    }
}
