package app.codingsachet.core

import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.*

data class IntegrationEntry(val name: String, val tools: List<String> = emptyList(), val status: String = "",
    val id: String? = null, val source: String? = null, val local: Boolean = false, val installed: Boolean = false,
    val remoteSource: Boolean = false)
data class IntegrationCatalog(val entries: List<IntegrationEntry>, val error: String? = null)
val integrationSources = listOf("config/read", "plugin/list", "plugin/installed", "app/list", "mcpServerStatus/list")
private fun JsonObject.field(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull
fun marketplaceAddParams(source: String, refName: String? = null): JsonObject {
    require(source.isNotBlank() && source.length <= 2048 && source.none { it.isISOControl() }) { "Sumber marketplace tidak valid" }
    require(refName == null || refName.isNotBlank() && refName.length <= 128 && refName.none { it.isISOControl() }) { "Ref marketplace tidak valid" }
    return buildJsonObject {
        put("source", source.trim())
        refName?.let { put("refName", it.trim()) }
    }
}

suspend fun discoverCatalog(thread: String?, sources: List<String> = integrationSources,
    request: suspend (String, JsonObject) -> JsonObject): Map<String, IntegrationCatalog> = sources.associateWith { method ->
    val rows = mutableListOf<IntegrationEntry>()
    val cursors = mutableSetOf<String>()
    var cursor: String? = null
    var error: String? = null
    try {
        do {
            val result = request(method, buildJsonObject {
                when {
                    method.startsWith("plugin/") -> {
                        putJsonArray("cwds") { add("/workspace") }
                        if (method == "plugin/list") put("forceRefetch", true)
                    }
                    method == "config/read" -> { put("cwd", "/workspace"); put("includeLayers", true) }
                    else -> {
                        put("limit", 50)
                        thread?.let { put("threadId", it) }
                        cursor?.let { put("cursor", it) }
                    }
                }
            })
            when {
                method == "config/read" -> {
                    val config = result.getValue("config").jsonObject
                    val mode = config.field("web_search") ?: "Default"
                    val origin = result["origins"]?.jsonObject?.get("web_search")?.jsonObject
                        ?.get("name")?.jsonObject?.field("type") ?: "Asal tidak diketahui"
                    rows += IntegrationEntry("Web efektif", status = "$mode · $origin")
                }
                method.startsWith("plugin/") -> {
                    if ((result["marketplaceLoadErrors"] as? JsonArray)?.isNotEmpty() == true) error = "Sebagian marketplace gagal dimuat"
                    for (market in result.getValue("marketplaces").jsonArray.map { it.jsonObject }) {
                        for (plugin in market.getValue("plugins").jsonArray.map { it.jsonObject }) {
                            val installed = plugin.field("installed") == "true"
                            rows += IntegrationEntry(plugin.getValue("name").jsonPrimitive.content, status = listOfNotNull(
                                if (installed) "Terpasang" else "Belum dipasang", if (plugin.field("enabled") == "true") "Aktif" else "Nonaktif",
                                plugin.field("availability"), plugin.field("disabledReason"), plugin.field("installPolicy"), plugin.field("authPolicy")
                            ).joinToString(" · "), id = plugin.field("id"), source = market.field("path") ?: market.field("name"),
                                local = market.field("path") != null, installed = installed,
                                remoteSource = market.field("name") != null && market.field("path") == null)
                        }
                    }
                }
                else -> for (entry in result.getValue("data").jsonArray.map { it.jsonObject }) {
                    val tools = (entry["tools"] as? JsonObject)?.keys.orEmpty().sorted()
                    val runtime = entry.field("runtimeStatus")
                    val status = when {
                        entry.field("authStatus") == "notLoggedIn" || runtime == "authenticationRequired" || entry.field("isAccessible") == "false" -> "Perlu login"
                        entry["toolsError"]?.let { it != JsonNull } == true -> "Gagal dimuat"
                        runtime == "failed" || runtime == "cancelled" -> "Gagal dimuat"
                        runtime == "disabled" -> "Nonaktif"
                        tools.isNotEmpty() -> "Siap diuji"
                        runtime == "connected" -> "Terhubung · tanpa tool"
                        else -> "Terdeteksi"
                    }
                    rows += IntegrationEntry(entry.getValue("name").jsonPrimitive.content, tools, status)
                }
            }
            cursor = result.field("nextCursor")?.takeIf { it.isNotEmpty() }
            if (cursor != null && !cursors.add(cursor)) error = "Cursor berulang"
            if (cursors.size >= 50) error = "Batas halaman tercapai"
        } while (cursor != null && error == null)
    } catch (e: CancellationException) { throw e }
    catch (e: Exception) { error = if ((e as? RpcFailure)?.code == -32601) "Tidak didukung" else "Gagal dimuat" }
    IntegrationCatalog(rows, error)
}
