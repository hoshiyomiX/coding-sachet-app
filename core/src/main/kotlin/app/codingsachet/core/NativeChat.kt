package app.codingsachet.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*

data class NativeModel(val model: String, val label: String, val efforts: List<String>, val defaultEffort: String?)
@Serializable data class NativeTool(val id: String, val kind: String, val title: String, val status: String,
    val output: String = "", val exitCode: Int? = null, val durationMs: Long? = null)
data class NativeQuestion(val id: String, val header: String, val question: String, val options: List<String>, val secret: Boolean)
data class NativeInput(val id: JsonElement, val questions: List<NativeQuestion>)

object NativeChat {
    fun models(result: JsonObject): List<NativeModel> = result["data"]?.jsonArray.orEmpty().mapNotNull { value ->
        val m = value.jsonObject
        if (m["hidden"]?.jsonPrimitive?.booleanOrNull == true) return@mapNotNull null
        val name = m["model"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
        NativeModel(name, m["displayName"]?.jsonPrimitive?.contentOrNull ?: name,
            m["supportedReasoningEfforts"]?.jsonArray.orEmpty().mapNotNull { it.jsonObject["reasoningEffort"]?.jsonPrimitive?.contentOrNull },
            m["defaultReasoningEffort"]?.jsonPrimitive?.contentOrNull)
    }
    fun turnSettings(model: NativeModel, effort: String?, mode: String?): JsonObject {
        require(effort == null || effort in model.efforts) { "Effort tidak didukung model native" }
        require(mode == null || mode in setOf("plan", "default"))
        return buildJsonObject {
            put("model", model.model)
            put("effort", effort?.let(::JsonPrimitive) ?: JsonNull)
            mode?.let { putJsonObject("collaborationMode") {
                put("mode", it)
                putJsonObject("settings") {
                    put("model", model.model); put("reasoning_effort", effort?.let(::JsonPrimitive) ?: JsonNull)
                    put("developer_instructions", JsonNull)
                }
            } }
        }
    }
    fun item(previous: List<NativeTool>, item: JsonObject): List<NativeTool> {
        val id = item["id"]?.jsonPrimitive?.contentOrNull ?: return previous
        val kind = item["type"]?.jsonPrimitive?.contentOrNull ?: return previous
        if (kind !in setOf("commandExecution", "fileChange", "mcpToolCall", "dynamicToolCall", "webSearch", "plan")) return previous
        val old = previous.find { it.id == id }
        val output = item["aggregatedOutput"]?.jsonPrimitive?.contentOrNull
            ?: item["changes"]?.toString() ?: item["text"]?.jsonPrimitive?.contentOrNull ?: old?.output.orEmpty()
        val tool = NativeTool(id, kind, (item["command"]?.jsonPrimitive?.contentOrNull ?: item["tool"]?.jsonPrimitive?.contentOrNull ?: kind).take(1000),
            item["status"]?.jsonPrimitive?.contentOrNull ?: old?.status ?: "inProgress", output.takeLast(16000),
            item["exitCode"]?.jsonPrimitive?.intOrNull ?: old?.exitCode, item["durationMs"]?.jsonPrimitive?.longOrNull ?: old?.durationMs)
        return (if (old == null) previous + tool else previous.map { if (it.id == id) tool else it }).takeLast(100)
    }
    fun delta(previous: List<NativeTool>, id: String, text: String) = previous.map {
        if (it.id == id) it.copy(output = (it.output + text).takeLast(16000)) else it
    }
    fun questions(id: JsonElement, params: JsonObject) = NativeInput(id, params["questions"]?.jsonArray.orEmpty().map {
        val q = it.jsonObject
        NativeQuestion(q["id"]!!.jsonPrimitive.content, q["header"]?.jsonPrimitive?.content.orEmpty(), q["question"]!!.jsonPrimitive.content,
            (q["options"] as? JsonArray).orEmpty().map { o -> o.jsonObject["label"]!!.jsonPrimitive.content }, q["isSecret"]?.jsonPrimitive?.booleanOrNull == true)
    })
    fun answers(values: Map<String, String>) = buildJsonObject { putJsonObject("answers") {
        values.forEach { (id, value) -> putJsonObject(id) { putJsonArray("answers") { add(value) } } }
    } }
}
