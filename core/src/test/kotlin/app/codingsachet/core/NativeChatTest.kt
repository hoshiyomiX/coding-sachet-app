package app.codingsachet.core

import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class NativeChatTest {
    private fun obj(s: String) = Json.parseToJsonElement(s).jsonObject
    @Test fun nativeMetadataDoesNotInventEfforts() {
        val models = NativeChat.models(obj("""{"data":[{"id":"a","model":"native-model","displayName":"Native","supportedReasoningEfforts":[{"reasoningEffort":"high"}],"defaultReasoningEffort":"high"},{"id":"b","model":"custom","supportedReasoningEfforts":[]}]}"""))
        assertEquals(listOf("high"), models.first().efforts)
        assertTrue(models.last().efforts.isEmpty())
    }
    @Test fun modeUsesNativeSettingsAndRejectsUnsupportedEffort() {
        val model = NativeModel("m", "Model", listOf("high"), "high")
        val payload = NativeChat.turnSettings(model, "high", "plan")
        val mode = payload["collaborationMode"]!!.jsonObject
        assertEquals("plan", mode["mode"]!!.jsonPrimitive.content)
        assertEquals(JsonNull, mode["settings"]!!.jsonObject["developer_instructions"])
        assertThrows(IllegalArgumentException::class.java) { NativeChat.turnSettings(model, "invented", "plan") }
    }
    @Test fun toolsMergeByNativeIdAndBoundOutput() {
        var tools = NativeChat.item(emptyList(), obj("""{"id":"one","type":"commandExecution","command":"ls","status":"inProgress"}"""))
        tools = NativeChat.delta(tools, "one", "x".repeat(20000))
        tools = NativeChat.item(tools, obj("""{"id":"one","type":"commandExecution","command":"ls","status":"completed","exitCode":0,"durationMs":12}"""))
        assertEquals(1, tools.size)
        assertEquals(0, tools.single().exitCode)
        assertTrue(tools.single().output.length <= 16000)
        assertEquals("completed", tools.single().status)
        assertEquals(tools, NativeChat.delta(tools, "unknown", "ignored"))
    }
    @Test fun nullableQuestionOptionsAreSupported() {
        assertTrue(NativeChat.questions(JsonPrimitive("q"), obj("""{"questions":[{"id":"q","question":"Why?","options":null}]}""")).questions.single().options.isEmpty())
    }
    @Test fun requestInputAnswersUseNativeEnvelope() {
        assertEquals(obj("""{"answers":{"q":{"answers":["Yes"]}}}"""), NativeChat.answers(mapOf("q" to "Yes")))
    }
}
