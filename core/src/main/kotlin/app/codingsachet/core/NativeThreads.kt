package app.codingsachet.core

import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.*

/** Runtime checks send no thread ID: required-field validation cannot mutate a thread. */
object NativeThreads {
    val METHODS = setOf("thread/name/set", "thread/archive", "thread/unarchive", "thread/delete",
        "thread/revert", "thread/turns/list", "thread/list")
    suspend fun capabilities(client: RpcClient): Set<String> = METHODS.filter { method ->
        try {
            val result = client.request(method, if (method == "thread/list") buildJsonObject { put("limit", 1) } else buildJsonObject {})
            method == "thread/list" && (result as? JsonObject)?.get("data") is JsonArray
        } catch (e: CancellationException) { throw e }
        catch (e: RpcFailure) {
            e.code in setOf(-32600, -32602) && e.message.orEmpty().contains("missing field `threadId`")
        }
    }.toSet()

    suspend fun turnIds(client: RpcClient, threadId: String): List<String> {
        val ids = mutableListOf<String>(); val cursors = mutableSetOf<String>(); var cursor: String? = null
        do {
            val page = client.request("thread/turns/list", buildJsonObject {
                put("threadId", threadId); put("limit", 100); put("sortDirection", "asc")
                cursor?.let { put("cursor", it) }
            }).jsonObject
            val turns = page["data"] as? JsonArray ?: error("Daftar turn native tidak valid")
            for (value in turns) {
                val turn = value.jsonObject
                check(turn["status"]?.jsonPrimitive?.contentOrNull != "inProgress") { "Turn native masih aktif" }
                val id = turn["id"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: error("ID turn native tidak valid")
                check(id !in ids) { "Halaman turn native berulang" }; ids += id
            }
            check(ids.size <= 10_000) { "Riwayat native terlalu besar untuk diverifikasi" }
            cursor = page["nextCursor"]?.jsonPrimitive?.contentOrNull
            check(cursor == null || cursors.add(cursor)) { "Cursor turn native berulang" }
        } while (cursor != null)
        return ids
    }
}
