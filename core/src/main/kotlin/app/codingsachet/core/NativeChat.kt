package app.codingsachet.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import kotlinx.serialization.json.*

data class NativeModel(val model: String, val label: String, val efforts: List<String>, val defaultEffort: String?)
@Serializable data class NativeTool(val id: String, val kind: String, val title: String, val status: String,
    val output: String = "", val exitCode: Int? = null, val durationMs: Long? = null,
    val threadId: String = "", val turnId: String = "", val messagePosition: Int = -1,
    val outputTruncated: Boolean = false, val totalOutputChars: Long = 0,
    @Transient val pendingOutput: String = "")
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
    fun item(previous: List<NativeTool>, item: JsonObject, secret: String = ""): List<NativeTool> {
        val id = item["id"]?.jsonPrimitive?.contentOrNull ?: return previous
        val kind = item["type"]?.jsonPrimitive?.contentOrNull ?: return previous
        if (kind !in setOf("commandExecution", "fileChange", "mcpToolCall", "dynamicToolCall", "webSearch", "plan")) return previous
        val old = previous.find { it.id == id }
        fun textParts(value: JsonElement?): String? = (value as? JsonArray)?.mapNotNull { part ->
            val obj = part as? JsonObject ?: return@mapNotNull null
            if (obj["type"]?.jsonPrimitive?.contentOrNull in setOf("text", "inputText", "outputText")) obj["text"]?.jsonPrimitive?.contentOrNull else null
        }?.joinToString("\n")
        val result = item["result"] as? JsonObject
        val output = item["aggregatedOutput"]?.jsonPrimitive?.contentOrNull ?: item["text"]?.jsonPrimitive?.contentOrNull
            ?: textParts(result?.get("content")) ?: textParts(item["contentItems"])
            ?: (item["error"] as? JsonObject)?.get("message")?.jsonPrimitive?.contentOrNull
            ?: (item["changes"] as? JsonArray)?.joinToString("\n") { value ->
                val change = value.jsonObject
                listOfNotNull(change["path"]?.jsonPrimitive?.contentOrNull, change["diff"]?.jsonPrimitive?.contentOrNull).joinToString("\n")
            }
        val status = item["status"]?.jsonPrimitive?.contentOrNull ?: old?.status ?: "inProgress"
        val title = item["command"]?.jsonPrimitive?.contentOrNull ?: item["tool"]?.jsonPrimitive?.contentOrNull ?: kind
        val tool = boundedOutput((old ?: NativeTool(id, kind, title, status)).copy(title = sanitize(title, secret).take(1000), status = status,
            exitCode = item["exitCode"]?.jsonPrimitive?.intOrNull ?: old?.exitCode,
            durationMs = item["durationMs"]?.jsonPrimitive?.longOrNull ?: old?.durationMs),
            output ?: old?.let { it.output + it.pendingOutput }.orEmpty(), secret, status != "inProgress", output != null)
        return (if (old == null) previous + tool else previous.map { if (it.id == id) tool else it }).takeLast(100)
    }
    private fun sanitize(text: String, secret: String) = if (secret.isEmpty()) text else text.replace(secret, "[redacted]")
    private fun boundedOutput(tool: NativeTool, raw: String, secret: String, terminal: Boolean, snapshot: Boolean): NativeTool {
        val clean = sanitize(raw, secret)
        val pending = if (!terminal && secret.isNotEmpty()) (1..minOf(secret.length - 1, clean.length)).lastOrNull { clean.endsWith(secret.take(it)) } ?: 0 else 0
        val visible = clean.dropLast(pending)
        return tool.copy(output = visible.takeLast(16000), pendingOutput = clean.takeLast(pending),
            totalOutputChars = if (snapshot) raw.length.toLong() else maxOf(tool.totalOutputChars, raw.length.toLong()),
            outputTruncated = tool.outputTruncated || visible.length > 16000)
    }
    fun delta(previous: List<NativeTool>, id: String, text: String, secret: String = "") = previous.map {
        if (it.id == id) boundedOutput(it.copy(totalOutputChars = it.totalOutputChars + text.length), it.output + it.pendingOutput + text, secret, false, false) else it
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
