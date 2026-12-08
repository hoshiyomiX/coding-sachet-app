package app.codingsachet.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*

@Serializable data class PendingCompaction(val threadId: String, val originalTurnIds: List<String>,
    val turnId: String? = null, val itemId: String? = null)
@Serializable data class CompactionState(val phase: String = "idle", val automatic: Boolean = false,
    val turnId: String? = null, val itemId: String? = null)
/** Last request and cumulative accounting are not an exact current-context occupancy gauge. */
@Serializable data class ContextUsage(val threadId: String, val turnId: String, val lastTokens: Long,
    val totalTokens: Long, val modelWindow: Long? = null)

fun contextUsage(params: JsonObject): ContextUsage? {
    val thread = params["threadId"]?.jsonPrimitive?.contentOrNull ?: return null
    val turn = params["turnId"]?.jsonPrimitive?.contentOrNull ?: return null
    val usage = params["tokenUsage"] as? JsonObject ?: return null
    val last = (usage["last"] as? JsonObject)?.get("totalTokens")?.jsonPrimitive?.longOrNull ?: return null
    val total = (usage["total"] as? JsonObject)?.get("totalTokens")?.jsonPrimitive?.longOrNull ?: return null
    if (last < 0 || total < 0) return null
    return ContextUsage(thread, turn, last, total, usage["modelContextWindow"]?.jsonPrimitive?.longOrNull?.takeIf { it > 0 })
}
