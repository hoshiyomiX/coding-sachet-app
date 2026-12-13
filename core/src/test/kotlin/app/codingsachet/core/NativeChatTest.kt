package app.codingsachet.core

import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class NativeChatTest {
    @Test fun structuredCredentialsAreRedactedBeforeTruncationEvenWhenJsonEscapesThem() {
        val secret = "quote\"slash\\key"
        val encoded = JsonPrimitive(secret).toString().drop(1).dropLast(1)
        for (kind in listOf("mcpToolCall", "webSearch")) {
            val payload = buildJsonObject { put("value", "x".repeat(17000) + secret) }
            val item = buildJsonObject {
                put("id", "safe"); put("type", kind); put("status", "completed")
                if (kind == "webSearch") put("results", buildJsonArray { add(payload) })
                else putJsonObject("result") { put("structuredContent", payload) }
            }
            val tool = NativeChat.item(emptyList(), item, secret).single()
            assertFalse(tool.output.contains(encoded))
            assertTrue(tool.output.contains("[redacted]"))
            assertEquals(16000, tool.output.length)
        }
    }
    @Test fun placeholdersDistinguishResultEvidence() {
        val tool = NativeTool("id", "webSearch", "search", "completed")
        assertEquals("Menunggu hasil tool…", toolOutputPlaceholder(tool.copy(status = "inProgress")))
        assertEquals("Tool mengembalikan hasil kosong.", toolOutputPlaceholder(tool.copy(outputKind = ToolOutputKind.Empty)))
        assertEquals("Hasil nonteks tersedia; pratinjau belum didukung.", toolOutputPlaceholder(tool.copy(outputKind = ToolOutputKind.NonText)))
        assertEquals("Hasil tidak disertakan dalam event native.", toolOutputPlaceholder(tool.copy(outputKind = ToolOutputKind.NotExposed)))
        assertEquals("Tidak ada output teks native.", toolOutputPlaceholder(tool))
    }
    @Test fun resultProjectionDistinguishesEmptyMediaAndAbsence() {
        assertEquals(ToolOutputKind.Empty, projectToolOutput(obj("""{"type":"webSearch","results":[]}""")).kind)
        assertEquals(ToolOutputKind.NotExposed, projectToolOutput(obj("""{"type":"webSearch","results":null}""")).kind)
        val media = projectToolOutput(obj("""{"type":"dynamicToolCall","contentItems":[{"type":"inputImage","imageUrl":"data:PRIVATE"}]}"""))
        assertEquals(ToolOutputKind.NonText, media.kind)
        assertEquals("", media.text)
        assertTrue(projectToolOutput(obj("""{"result":{"content":[],"structuredContent":{"ok":true}},"error":{"message":"ERROR_MARKER"}}""")).text!!.contains("ERROR_MARKER"))
        assertNull(projectToolOutput(obj("""{"type":"commandExecution","status":"completed"}""")).text)
    }
    @Test fun structuredOutputIsRedactedBoundedAndLegacyCompatible() {
        val item = buildJsonObject { put("id", "m"); put("type", "mcpToolCall"); put("status", "completed")
            putJsonObject("result") { putJsonObject("structuredContent") { put("value", "x".repeat(21000) + "secret-key") } } }
        val tool = NativeChat.item(emptyList(), item, "secret-key").single()
        assertEquals(ToolOutputKind.Structured, tool.outputKind)
        assertEquals(16000, tool.output.length)
        assertTrue(tool.output.contains("[redacted]"))
        assertFalse(tool.output.contains("secret-key"))
        assertEquals(ToolOutputKind.Unknown, Json.decodeFromString(NativeTool.serializer(), """{"id":"old","kind":"plan","title":"plan","status":"completed"}""").outputKind)
        val delta = NativeChat.delta(listOf(tool), "m", "TAIL").single()
        assertEquals(ToolOutputKind.Text, delta.outputKind)
        assertEquals(ToolOutputKind.Text, NativeChat.item(listOf(delta), obj("""{"id":"m","type":"mcpToolCall","status":"completed"}""")).single().outputKind)
    }
    @Test fun structuredResultsSurviveEmptyTextAndExcludeArguments() {
        val web = NativeChat.item(emptyList(), obj("""{"id":"w","type":"webSearch","results":[{"title":"WEB_MARKER"}],"arguments":{"secret":"DO_NOT_COPY"}}""")).single()
        assertTrue(web.output.contains("WEB_MARKER"))
        assertFalse(web.output.contains("DO_NOT_COPY"))
        val mcp = NativeChat.item(emptyList(), obj("""{"id":"m","type":"mcpToolCall","status":"completed","result":{"content":[],"structuredContent":{"value":"MCP_MARKER"}}}""")).single()
        assertTrue(mcp.output.contains("MCP_MARKER"))
    }
    @Test fun activitySourceIsExplicitWithoutPersistingNativeQuery() {
        fun source(item: String): String? {
            val tool = NativeChat.item(emptyList(), obj(item)).single()
            return Json.encodeToJsonElement(NativeTool.serializer(), tool).jsonObject["sourceLabel"]
                ?.jsonPrimitive?.contentOrNull
        }
        assertEquals("Native · belum terverifikasi", source("""{"id":"native","type":"webSearch","query":"PRIVATE_QUERY","results":null}"""))
        assertEquals("Native · belum terverifikasi", source("""{"id":"native-invalid","type":"webSearch","results":"not-an-array"}"""))
        assertEquals("Native", source("""{"id":"native-result","type":"webSearch","results":[{"title":"PUBLIC_RESULT"}]}"""))
        assertEquals("MCP · Brave", source("""{"id":"search","type":"mcpToolCall","server":"sachet_research","tool":"search_web","arguments":{"query":"PRIVATE_QUERY"},"result":{"content":[{"type":"text","text":"{\"source\":\"Brave\"}"}]}}"""))
        assertEquals("HTTPS · MCP", source("""{"id":"read","type":"mcpToolCall","server":"sachet_research","tool":"read_page","result":{"content":[{"type":"text","text":"{\"source\":\"HTTPS\"}"}]}}"""))
        assertEquals("Browser", source("""{"id":"browser","type":"mcpToolCall","server":"sachet_browser","tool":"browser_open","result":{"content":[]}}"""))
        assertFalse(Json.encodeToString(NativeTool.serializer(), NativeChat.item(emptyList(), obj("""{"id":"native","type":"webSearch","query":"PRIVATE_QUERY","results":null}""")).single()).contains("PRIVATE_QUERY"))
        assertEquals("Sumber: Native · belum terverifikasi", toolSourceLine(NativeTool("native", "webSearch", "search", "completed", sourceLabel = "Native · belum terverifikasi")))
    }
    @Test fun terminalCommandUsesRecordedPrivilege() {
        val tool = NativeTool("command", "commandExecution", "id", "inProgress")
        assertEquals("$ id", terminalCommandLine(tool.copy(executionPrivilege = RuntimePrivilege.APP_UID)))
        assertEquals("# id", terminalCommandLine(tool.copy(executionPrivilege = RuntimePrivilege.ROOT)))
        var tools = listOf(tool.copy(executionPrivilege = RuntimePrivilege.ROOT))
        tools = NativeChat.delta(tools, "command", "output")
        tools = NativeChat.item(tools, obj("""{"id":"command","type":"commandExecution","command":"id","status":"completed"}"""))
        assertEquals(RuntimePrivilege.ROOT, tools.single().executionPrivilege)
    }
    @Test fun legacyToolWithoutPrivilegeRemainsUnknown() {
        val tool = Json.decodeFromString(NativeTool.serializer(), """{"id":"old","kind":"commandExecution","title":"id","status":"completed"}""")
        assertNull(tool.executionPrivilege)
        assertEquals("[UID tidak diketahui] id", terminalCommandLine(tool))
    }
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
