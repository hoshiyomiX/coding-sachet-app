package app.codingsachet.core

import kotlinx.serialization.Serializable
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
data class Approval(val id: kotlinx.serialization.json.JsonElement, val method: String, val details: String,
    val decisions: Set<String> = setOf("accept", "decline")) {
    fun decision(accept: Boolean): String = if (accept) {
        decisions.firstOrNull { it == "accept" || it.startsWith("accept") }
            ?: error("Keputusan penerimaan tidak tersedia")
    } else when { "decline" in decisions -> "decline"; "cancel" in decisions -> "cancel"; else -> error("Keputusan penolakan tidak tersedia") }
    fun decision(choice: String): String = requireNotNull(decisions.firstOrNull { it == choice }) { "Keputusan tidak tersedia: $choice" }
    companion object {
        fun from(id: kotlinx.serialization.json.JsonElement, method: String, params: kotlinx.serialization.json.JsonObject): Approval {
            fun text(key: String) = (params[key] as? kotlinx.serialization.json.JsonPrimitive)?.content.orEmpty()
            val offered = params["availableDecisions"] as? kotlinx.serialization.json.JsonArray
            val choices = offered?.mapNotNull { (it as? kotlinx.serialization.json.JsonPrimitive)?.content }?.toSet()
                ?: setOf("accept", "decline", "cancel")
            val detail = buildString {
                if (method == "item/commandExecution/requestApproval") appendLine("Eksekusi command memerlukan izin tambahan; dapat berjalan di luar sandbox.")
                text("reason").takeIf { it.isNotBlank() }?.let { appendLine(it) }
                text("cwd").takeIf { it.isNotBlank() }?.let { appendLine("Direktori: $it") }
                text("command").takeIf { it.isNotBlank() }?.let { appendLine(it) }
                if (method == "item/fileChange/requestApproval") appendLine("Izinkan perubahan file yang diajukan. Periksa Changes sebelum melanjutkan.")
            }
            return Approval(id, method, detail, choices)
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
