package app.codingsachet.core

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** The single APK-owned source for Codex execution policy across config and RPC boundaries. */
object CodexExecutionPolicy {
    private const val approvalPolicy = "never"
    private const val sandboxMode = "danger-full-access"

    fun configToml(): String = "approval_policy = \"$approvalPolicy\"\nsandbox_mode = \"$sandboxMode\""

    fun threadOverrides(): JsonObject = buildJsonObject {
        put("approvalPolicy", approvalPolicy)
        put("sandbox", sandboxMode)
    }

    fun turnOverrides(): JsonObject = buildJsonObject {
        put("approvalPolicy", approvalPolicy)
        put("sandboxPolicy", buildJsonObject { put("type", "dangerFullAccess") })
    }
}
