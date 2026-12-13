package app.codingsachet.core

import kotlinx.serialization.json.*

/** IDs remain ephemeral; emitted records contain only bounded metadata. */
class ToolDiagnostics(private val emit: (JsonObject) -> Unit) {
    private var turn = 0L
    private var active = false
    private val items = linkedMapOf<String, Int>()
    private val seen = mutableSetOf<JsonObject>()
    private var limited = false
    fun start() { turn++; active = true; items.clear(); seen.clear(); limited = false }
    fun finish() { active = false; items.clear(); seen.clear() }
    fun item(nativeId: String, kind: String, lifecycle: String, status: String,
             projection: ToolOutputProjection, visibleChars: Int, truncated: Boolean) {
        if (!active) return
        if ((nativeId !in items && items.size >= 256) || seen.size >= 512) {
            if (!limited) { limited = true; emit(buildJsonObject { put("event", "tool_trace_limit"); put("turnSequence", turn) }) }
            return
        }
        val sequence = items.getOrPut(nativeId) { items.size + 1 }
        val record = buildJsonObject {
            put("event", "tool_item"); put("turnSequence", turn); put("itemSequence", sequence)
            put("kind", kind.takeIf { it in TOOL_FAILURE_KINDS } ?: "unknown")
            put("lifecycle", lifecycle.takeIf { it in setOf("started", "completed") } ?: "unknown")
            put("status", status.takeIf { it in LogcatPolicy.TURN_STATUSES || it == "inProgress" } ?: "unknown")
            put("outputKind", projection.kind.name); put("visibleChars", visibleChars.coerceIn(0, 16000)); put("truncated", truncated)
        }
        if (seen.add(record)) emit(record)
    }
}
