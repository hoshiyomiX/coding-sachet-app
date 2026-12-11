package app.codingsachet

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import app.codingsachet.core.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class ApprovalOverlayTest {
    @get:Rule val compose = createComposeRule()

    @Test fun everyDecisionKeepsExactPayloadAndMovesQueueWithoutChangingTranscript() {
        val policy = Json.parseToJsonElement("""{"acceptWithExecpolicyAmendment":{"execpolicy_amendment":["git","status"]}}""")
        val network = Json.parseToJsonElement("""{"applyNetworkPolicyAmendment":{"network_policy_amendment":{"action":"allow","host":"example.org"}}}""")
        val actions = listOf(JsonPrimitive("accept"), JsonPrimitive("acceptForSession"), JsonPrimitive("decline"), JsonPrimitive("cancel"), policy, network)
        val requests = actions.mapIndexed { index, action ->
            Approval.from(JsonPrimitive(index), "item/commandExecution/requestApproval", buildJsonObject {
                put("command", "git status"); put("cwd", "/workspace"); put("reason", "Inspect working tree")
                put("availableDecisions", JsonArray(listOf(action)))
            })!!
        }
        var pending by mutableStateOf(requests)
        val received = mutableListOf<JsonElement>()
        compose.setContent {
            Column { Label("Existing assistant message") }
            ApprovalOverlay(pending, null, { request, action -> received += action.payload; pending = pending.filterNot { it === request } }, { _, _ -> error("unexpected input") })
        }
        requests.forEachIndexed { index, request ->
            compose.onNodeWithText(request.actions.single().label).performClick()
            compose.waitForIdle()
            assertEquals(actions.take(index + 1), received)
        }
        compose.onNodeWithText("Existing assistant message").assertExists()
        compose.onNodeWithText("Persetujuan diperlukan").assertDoesNotExist()
        assertTrue(pending.isEmpty())
    }

    @Test fun backAndSendFailureKeepPendingUntilSuccessfulExplicitAnswer() {
        val request = Approval.from(JsonPrimitive(7), "item/fileChange/requestApproval", buildJsonObject {})!!
        var pending by mutableStateOf(listOf(request))
        var attempts = 0
        compose.setContent {
            ApprovalOverlay(pending, null, { _, _ ->
                attempts++
                if (attempts == 1) error("Send failed")
                pending = emptyList()
            }, { _, _ -> })
        }
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
        compose.waitForIdle()
        assertEquals(0, attempts)
        compose.onNodeWithText("Izinkan sekali").performClick()
        compose.onNodeWithText("Send failed").assertExists()
        assertEquals(listOf(request), pending)
        compose.onNodeWithText("Izinkan sekali").performClick()
        compose.waitForIdle()
        assertEquals(2, attempts)
        assertTrue(pending.isEmpty())
    }

    @Test fun nativeQuestionOptionsAndTypedAnswerRemainOutsideTranscript() {
        val input = NativeChat.questions(JsonPrimitive("question"), Json.parseToJsonElement("""{"questions":[{"id":"q","header":"Plan","question":"Which path?","options":[{"label":"Safe","description":""}]}]}""").jsonObject)
        var current by mutableStateOf<NativeInput?>(input)
        var submitted: Map<String, String>? = null
        compose.setContent { ApprovalOverlay(emptyList(), current, { _, _ -> }, { _, answers -> submitted = answers; current = null }) }
        compose.onNodeWithText("Safe").performClick()
        compose.onNode(hasSetTextAction()).performTextReplacement("Custom answer")
        compose.onNodeWithText("Kirim jawaban").performClick()
        compose.waitForIdle()
        assertEquals(mapOf("q" to "Custom answer"), submitted)
        assertNull(current)
    }

    @Test fun questionDraftSurvivesApprovalArrivingBeforeItsAnswer() {
        val input = NativeChat.questions(JsonPrimitive("draft"), Json.parseToJsonElement("""{"questions":[{"id":"q","question":"Choose?"}]}""").jsonObject)
        val request = Approval.from(JsonPrimitive("approval"), "item/fileChange/requestApproval", buildJsonObject { put("availableDecisions", buildJsonArray { add("cancel") }) })
        var pending by mutableStateOf(emptyList<Approval>())
        compose.setContent { ApprovalOverlay(pending, input, { _, _ -> pending = emptyList() }, { _, _ -> }) }
        compose.onNode(hasSetTextAction()).performTextReplacement("Keep my draft")
        compose.runOnIdle { pending = listOf(request) }
        compose.onNodeWithText(request.actions.single().label).performClick()
        compose.onNode(hasSetTextAction()).assertTextEquals("Keep my draft")
    }
}
