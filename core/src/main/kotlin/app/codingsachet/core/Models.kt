package app.codingsachet.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*
import java.net.URI

@Serializable data class Provider(val baseUrl: String = "https://api.xingchiapi.com", val model: String = "") {
    fun validated(): Provider {
        val uri = URI(baseUrl.trim())
        require(uri.scheme == "https" && !uri.host.isNullOrBlank()) { "Base URL harus HTTPS yang valid" }
        require(uri.userInfo == null && uri.query == null && uri.fragment == null) { "URL tidak boleh mengandung kredensial, query, atau fragment" }
        return copy(baseUrl = baseUrl.trim().trimEnd('/'))
    }
    fun withLegacyModel(previousModel: String): Provider = validated().let { valid ->
        if (valid.model.isBlank()) valid.copy(model = previousModel) else valid
    }
    val modelsUrl get() = validated().baseUrl + "/models"
    fun config(): String {
        val p = validated()
        require(model.isEmpty() || model.matches(Regex("[a-zA-Z0-9_./:+-]{1,200}"))) { "Model tidak valid" }
        return (if (model.isNotEmpty()) "model = \"$model\"\n" else "") + """
            model_provider = "sachet"
            approval_policy = "on-request"
            sandbox_mode = "read-only"
            [model_providers.sachet]
            name = "Custom provider"
            base_url = "${p.baseUrl.replace("\\", "\\\\").replace("\"", "\\\"")}"
            env_key = "SACHET_API_KEY"
            wire_api = "responses"
            requires_openai_auth = false
        """.trimIndent()
    }
}
data class ProviderCheck(val models: List<String>, val responsesVerified: Boolean?, val detail: String)
enum class LinkState { UNKNOWN, CHECKING, CONNECTED, STREAMING, DISCONNECTED }
@Serializable data class Message(val role: String, val text: String, val partial: Boolean = false,
    val nativeTurnId: String? = null, val nativeThreadId: String? = null, val turnCompleted: Boolean = false,
    val localId: String = "")
/** Persisted before the native operation, so an interrupted RPC never permits a blind resend. */
@Serializable data class PendingRevert(val threadId: String, val beforeTurnId: String, val messageIndex: Int,
    val originalTurnIds: List<String> = emptyList())
/** Survives an uncertain resend, including process death before turn/start returns its ID. */
@Serializable data class PendingResend(val threadId: String, val prefixTurnIds: List<String>, val messageIndex: Int,
    val prompt: String, val acceptedTurnId: String? = null)
@Serializable data class ChatSession(
    val id: String, val project: String, val threadId: String? = null,
    val messages: List<Message> = emptyList(), val interrupted: Boolean = false,
    val snapshot: String? = null, val afterHashes: Map<String, String?>? = null,
    val baselineStored: Boolean = false,
    val selectedModel: String? = null, val effort: String? = null, val mode: String? = null,
    val title: String? = null, val pinned: Boolean = false, val archived: Boolean = false,
    val lastActivityAt: Long = 0, val draft: String = "", val pendingRevert: PendingRevert? = null,
    val pendingResend: PendingResend? = null,
    val pendingCompaction: PendingCompaction? = null,
    val compaction: CompactionState = CompactionState(), val contextUsage: ContextUsage? = null,
    val messageOffset: Int = 0, val totalMessages: Int = 0, val storageRevision: Long = 0,
    val preview: String = "",
)
data class Activity(val kind: String, val detail: String)
data class ApprovalAction(val id: String, val label: String, val payload: JsonElement)
data class Approval(val id: JsonElement, val method: String, val details: String,
    val decisions: Set<String> = setOf("accept", "decline"),
    val actions: List<ApprovalAction> = decisions.map { ApprovalAction(it, it, JsonPrimitive(it)) }) {
    fun decision(accept: Boolean): String = if (accept) {
        decisions.firstOrNull { it == "accept" }
            ?: error("Keputusan penerimaan tidak tersedia")
    } else when { "decline" in decisions -> "decline"; "cancel" in decisions -> "cancel"; else -> error("Keputusan penolakan tidak tersedia") }
    fun decision(choice: String): String = requireNotNull(decisions.firstOrNull { it == choice }) { "Keputusan tidak tersedia: $choice" }
    companion object {
        fun from(id: kotlinx.serialization.json.JsonElement, method: String, params: kotlinx.serialization.json.JsonObject): Approval {
            fun text(key: String) = (params[key] as? kotlinx.serialization.json.JsonPrimitive)?.content.orEmpty()
            val offered = params["availableDecisions"] as? kotlinx.serialization.json.JsonArray
            val command = method == "item/commandExecution/requestApproval"
            val human = text("kind") == "humanCommand"
            val strings = if (human) listOf("accept", "decline", "cancel") else listOf("accept", "acceptForSession", "decline", "cancel")
            fun exec(value: JsonElement) = buildJsonObject { put("acceptWithExecpolicyAmendment", buildJsonObject { put("execpolicy_amendment", value) }) }
            fun network(value: JsonElement) = buildJsonObject { put("applyNetworkPolicyAmendment", buildJsonObject { put("network_policy_amendment", value) }) }
            fun valid(payload: JsonElement): Boolean {
                if (payload is JsonPrimitive) return payload.isString && payload.content in strings
                if (!command || human || payload !is JsonObject || payload.size != 1) return false
                val amendment = payload["acceptWithExecpolicyAmendment"] as? JsonObject
                if (amendment != null) {
                    val args = amendment["execpolicy_amendment"] as? JsonArray ?: return false
                    return amendment.keys == setOf("execpolicy_amendment") && args.all { it is JsonPrimitive && it.isString }
                }
                val envelope = payload["applyNetworkPolicyAmendment"] as? JsonObject ?: return false
                val rule = envelope["network_policy_amendment"] as? JsonObject ?: return false
                return envelope.keys == setOf("network_policy_amendment") && rule.keys == setOf("action", "host") &&
                    (rule["action"] as? JsonPrimitive)?.takeIf { it.isString }?.content in setOf("allow", "deny") &&
                    !(rule["host"] as? JsonPrimitive)?.takeIf { it.isString }?.content.isNullOrBlank()
            }
            val candidates = offered?.toList() ?: buildList {
                addAll(strings.map(::JsonPrimitive))
                if (command && !human) {
                    (params["proposedExecpolicyAmendment"] as? JsonArray)?.let { add(exec(it)) }
                    (params["proposedNetworkPolicyAmendments"] as? JsonArray)?.forEach { add(network(it)) }
                }
            }
            val actions = candidates.filter(::valid).distinct().map { payload ->
                val value = (payload as? JsonPrimitive)?.content
                val label = when (value) {
                    "accept" -> "Izinkan sekali"
                    "acceptForSession" -> if (command) "Izinkan selama sesi ini" else "Izinkan perubahan file ini selama sesi"
                    "decline" -> "Tolak dan lanjutkan"
                    "cancel" -> "Tolak dan hentikan giliran"
                    else -> if ((payload as JsonObject).containsKey("acceptWithExecpolicyAmendment")) {
                        val prefix = payload.getValue("acceptWithExecpolicyAmendment").jsonObject.getValue("execpolicy_amendment").jsonArray
                        "Izinkan dan simpan perubahan kebijakan command: " + prefix.joinToString(" ") { it.jsonPrimitive.content }.ifEmpty { "(prefix kosong)" }
                    }
                        else {
                            val rule = payload.getValue("applyNetworkPolicyAmendment").jsonObject.getValue("network_policy_amendment").jsonObject
                            "Simpan kebijakan jaringan ${rule.getValue("action").jsonPrimitive.content}: ${rule.getValue("host").jsonPrimitive.content}"
                        }
                }
                ApprovalAction(value ?: payload.toString(), label, payload)
            }
            val choices = actions.mapNotNull { (it.payload as? JsonPrimitive)?.content }.toSet()
            val detail = buildString {
                if (command && !human) appendLine("Eksekusi command memerlukan izin tambahan; dapat berjalan di luar sandbox.")
                if (human) appendLine("Keputusan manusia diperlukan sebelum melanjutkan command.")
                text("reason").takeIf { it.isNotBlank() }?.let { appendLine(it) }
                text("cwd").takeIf { it.isNotBlank() }?.let { appendLine("Direktori: $it") }
                text("command").takeIf { it.isNotBlank() }?.let { appendLine(it) }
                if (method == "item/fileChange/requestApproval") appendLine("Izinkan perubahan file yang diajukan. Periksa Changes sebelum melanjutkan.")
            }
            return Approval(id, method, detail, choices, actions)
        }
    }
}
data class FileDelta(val path: String, val before: String?, val after: String?, val beforeExecutable: Boolean? = null, val afterExecutable: Boolean? = null) {
    fun display(): String = buildString {
        appendLine("--- a/$path"); appendLine("+++ b/$path")
        if (beforeExecutable != afterExecutable && beforeExecutable != null && afterExecutable != null) {
            appendLine("old mode ${if (beforeExecutable) "100755" else "100644"}")
            appendLine("new mode ${if (afterExecutable) "100755" else "100644"}")
        }
        // Full-file diff, deliberately preserving every changed line.
        if (before == after) return@buildString
        before?.lines()?.forEach { appendLine("-$it") }
        after?.lines()?.forEach { appendLine("+$it") }
    }
}
