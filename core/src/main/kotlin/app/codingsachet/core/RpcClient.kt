package app.codingsachet.core

import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

interface LineTransport { suspend fun send(line: String); suspend fun close() }
class RpcFailure(message: String, val code: Int? = null, val method: String? = null) : Exception(message)

class RpcClient(private val transport: LineTransport, private val timeoutMs: Long = 30_000,
    private val diagnostic: (String, String, Int?, Long) -> Unit = { _, _, _, _ -> }) {
    private val next = AtomicLong()
    private val pending = ConcurrentHashMap<String, CompletableDeferred<JsonElement>>()
    private val sendLock = Mutex()
    private val incoming = Channel<JsonObject>(256)
    val events = incoming.receiveAsFlow()
    private val json = Json { ignoreUnknownKeys = true }
    private suspend fun write(obj: JsonObject) = sendLock.withLock { transport.send(obj.toString()) }
    suspend fun request(method: String, params: JsonElement = buildJsonObject {}): JsonElement {
        val id = next.incrementAndGet().toString()
        val waiter = CompletableDeferred<JsonElement>()
        pending[id] = waiter
        val started = System.nanoTime()
        diagnostic("rpc_start", method, null, 0)
        try {
            write(buildJsonObject { put("id", id); put("method", method); put("params", params) })
            val result = withTimeoutOrNull(timeoutMs) { waiter.await() }
                ?: throw RpcFailure("RPC $method timeout setelah ${timeoutMs / 1000.0} detik")
            diagnostic("rpc_end", method, null, (System.nanoTime() - started) / 1_000_000)
            return result
        } catch (e: RpcFailure) {
            diagnostic("rpc_error", method, e.code, (System.nanoTime() - started) / 1_000_000)
            throw RpcFailure("${e.message}\nmethod=$method code=${e.code ?: "transport"} stage=native runtime=Codex-0.174.0", e.code, method)
        } finally { pending.remove(id) }
    }
    suspend fun notify(method: String) = write(buildJsonObject { put("method", method) })
    suspend fun answer(id: JsonElement, result: JsonElement) = write(buildJsonObject { put("id", id); put("result", result) })
    suspend fun reject(id: JsonElement) = write(buildJsonObject {
        put("id", id); putJsonObject("error") { put("code", -32601); put("message", "Unsupported client request") }
    })
    suspend fun accept(line: String) {
        val obj = try { json.parseToJsonElement(line).jsonObject } catch (_: Exception) { throw RpcFailure("Frame RPC tidak valid") }
        val id = obj["id"]?.jsonPrimitive?.content
        if (obj["method"] != null) incoming.send(obj)
        else if (id != null) {
            val waiter = pending.remove(id) ?: return
            if (obj["error"] != null) {
                val error = obj["error"] as? JsonObject
                waiter.completeExceptionally(RpcFailure(
                    (error?.get("message") as? JsonPrimitive)?.contentOrNull ?: "RPC gagal",
                    (error?.get("code") as? JsonPrimitive)?.intOrNull))
            }
            else waiter.complete(obj["result"] ?: JsonNull)
        }
    }
    fun disconnected() {
        incoming.close()
        pending.values.forEach { it.completeExceptionally(RpcFailure("Bridge terputus")) }; pending.clear()
    }
    suspend fun close() { disconnected(); transport.close() }
    suspend fun initialize() {
        request("initialize", buildJsonObject {
            putJsonObject("clientInfo") { put("name", "coding_sachet"); put("title", "Coding Sachet"); put("version", "0.1.0") }
            putJsonObject("capabilities") { put("experimentalApi", true) }
        })
        notify("initialized")
    }
}
