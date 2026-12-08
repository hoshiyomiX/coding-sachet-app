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
                put("threadId", threadId); put("limit", 100); put("sortDirection", "asc"); put("itemsView", "notLoaded")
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

    /** Read only the verified replacement turn; never hydrate reasoning or tool output into messages. */
    suspend fun resendMessages(client: RpcClient, pending: PendingResend, turnId: String): List<Message> {
        check(pending.acceptedTurnId == null || pending.acceptedTurnId == turnId) { "ID resend native berubah" }
        val page = client.request("thread/turns/list", buildJsonObject {
            put("threadId", pending.threadId); put("limit", 1); put("sortDirection", "desc"); put("itemsView", "full")
        }).jsonObject
        val turn = (page["data"] as? JsonArray)?.singleOrNull()?.jsonObject ?: error("Turn resend tidak tersedia")
        check(turn["id"]?.jsonPrimitive?.contentOrNull == turnId) { "Riwayat native berubah selama pemulihan" }
        val status = turn["status"]?.jsonPrimitive?.contentOrNull
        check(status in setOf("completed", "failed", "interrupted")) { "Turn native belum selesai" }
        check(turn["itemsView"]?.jsonPrimitive?.contentOrNull == "full") { "Isi turn native tidak lengkap" }
        val items = (turn["items"] as? JsonArray)?.map { it.jsonObject } ?: error("Isi turn native tidak tersedia")
        val user = items.filter { it["type"]?.jsonPrimitive?.contentOrNull == "userMessage" }.singleOrNull()
            ?: error("Prompt resend native tidak dapat diverifikasi")
        val content = user["content"] as? JsonArray ?: error("Prompt native tidak lengkap")
        check(content.isNotEmpty() && content.all { it.jsonObject["type"]?.jsonPrimitive?.contentOrNull == "text" } &&
            content.joinToString("") { it.jsonObject["text"]?.jsonPrimitive?.contentOrNull.orEmpty() } == pending.prompt) {
            "Prompt native berbeda dari draft resend"
        }
        val output = items.filter { it["type"]?.jsonPrimitive?.contentOrNull == "agentMessage" }
            .joinToString("\n\n") { it["text"]?.jsonPrimitive?.contentOrNull.orEmpty() }
        return listOf(Message("user", pending.prompt, nativeTurnId = turnId, nativeThreadId = pending.threadId,
            turnCompleted = status == "completed"),
            Message("assistant", output, nativeTurnId = turnId, nativeThreadId = pending.threadId, turnCompleted = status == "completed"))
    }
}
