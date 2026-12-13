package app.codingsachet.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*

@Serializable enum class ToolOutputKind { Unknown, Text, Structured, NonText, Empty, NotExposed }
data class ToolOutputProjection(val text: String?, val kind: ToolOutputKind)

fun toolOutputPlaceholder(tool: NativeTool): String = when {
    tool.status == "inProgress" -> "Menunggu hasil tool…"
    tool.outputKind == ToolOutputKind.Empty -> "Tool mengembalikan hasil kosong."
    tool.outputKind == ToolOutputKind.NonText -> "Hasil nonteks tersedia; pratinjau belum didukung."
    tool.outputKind == ToolOutputKind.NotExposed -> "Hasil tidak disertakan dalam event native."
    else -> "Tidak ada output teks native."
}

/** Result fields only: never serialize arguments, media payloads or transport metadata. */
fun projectToolOutput(item: JsonObject): ToolOutputProjection {
    val texts = mutableListOf<String>()
    val structured = mutableListOf<String>()
    var explicit = false
    var media = false
    fun text(value: JsonElement?) {
        val s = (value as? JsonPrimitive)?.takeUnless { it is JsonNull }?.contentOrNull ?: return
        explicit = true
        if (s.isNotEmpty()) texts += s
    }
    fun parts(value: JsonElement?) {
        val array = value as? JsonArray ?: return
        explicit = true
        array.forEach { part ->
            val obj = part as? JsonObject ?: return@forEach
            when ((obj["type"] as? JsonPrimitive)?.contentOrNull) {
                "text", "inputText", "outputText" -> text(obj["text"])
                else -> media = true
            }
        }
    }
    fun json(value: JsonElement?) {
        if (value == null || value is JsonNull) return
        explicit = true
        if (value !is JsonArray || value.isNotEmpty()) structured += value.toString()
    }
    text(item["aggregatedOutput"])
    text(item["text"])
    val result = item["result"] as? JsonObject
    parts(result?.get("content"))
    parts(item["contentItems"])
    json(result?.get("structuredContent"))
    if ((item["type"] as? JsonPrimitive)?.contentOrNull == "webSearch") json(item["results"])
    text((item["error"] as? JsonObject)?.get("message"))
    (item["changes"] as? JsonArray)?.let { changes ->
        explicit = true
        changes.forEach { value -> (value as? JsonObject)?.let { change ->
            text(change["path"]); text(change["diff"])
        } }
    }
    val output = (texts + structured).joinToString("\n\n")
    return when {
        structured.isNotEmpty() -> ToolOutputProjection(output, ToolOutputKind.Structured)
        texts.isNotEmpty() -> ToolOutputProjection(output, ToolOutputKind.Text)
        media -> ToolOutputProjection("", ToolOutputKind.NonText)
        explicit -> ToolOutputProjection("", ToolOutputKind.Empty)
        else -> ToolOutputProjection(null, ToolOutputKind.NotExposed)
    }
}
