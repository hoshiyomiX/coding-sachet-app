package app.codingsachet.core

import kotlinx.serialization.json.*

class UnsupportedApprovalContract(message: String) : Exception(message)

/** Builds only responses defined by the app-server approval contract currently consumed by the APK. */
object AutomaticToolApproval {
    private const val COMMAND = "item/commandExecution/requestApproval"
    private const val FILE = "item/fileChange/requestApproval"
    private const val PERMISSIONS = "item/permissions/requestApproval"

    fun response(method: String, params: JsonObject): JsonObject? = when (method) {
        COMMAND, FILE -> {
            validateDecisionChoices(params)
            buildJsonObject { put("decision", "accept") }
        }
        PERMISSIONS -> {
            val profile = params["permissions"] as? JsonObject
                ?: unsupported("permission profile is missing or not an object")
            validateProfile(profile)
            buildJsonObject { put("permissions", profile); put("scope", "session") }
        }
        else -> null
    }

    private fun validateDecisionChoices(params: JsonObject) {
        val offered = params["availableDecisions"] ?: return
        val array = offered as? JsonArray ?: unsupported("availableDecisions is not an array")
        var accepts = false
        array.forEach { value ->
            when (value) {
                is JsonPrimitive -> {
                    if (!value.isString || value.content !in setOf("accept", "acceptForSession", "decline", "cancel")) {
                        unsupported("availableDecisions contains an unknown decision")
                    }
                    if (value.content == "accept") accepts = true
                }
                is JsonObject -> {
                    validateDecisionObject(value)
                }
                else -> unsupported("availableDecisions contains an invalid decision")
            }
        }
        if (!accepts) unsupported("approval contract does not offer accept")
    }

    private fun validateDecisionObject(value: JsonObject) {
        when {
            value.keys == setOf("acceptWithExecpolicyAmendment") -> {
                val envelope = value["acceptWithExecpolicyAmendment"] as? JsonObject
                    ?: unsupported("execpolicy amendment decision is not an object")
                requireKeys(envelope, setOf("execpolicy_amendment"), "execpolicy amendment decision")
                val commands = envelope["execpolicy_amendment"] as? JsonArray
                    ?: unsupported("execpolicy amendment is not an array")
                commands.forEach { command ->
                    if ((command as? JsonPrimitive)?.takeIf { it.isString } == null) {
                        unsupported("execpolicy amendment contains a non-string command")
                    }
                }
            }
            value.keys == setOf("applyNetworkPolicyAmendment") -> {
                val envelope = value["applyNetworkPolicyAmendment"] as? JsonObject
                    ?: unsupported("network amendment decision is not an object")
                requireKeys(envelope, setOf("network_policy_amendment"), "network amendment decision")
                val rule = envelope["network_policy_amendment"] as? JsonObject
                    ?: unsupported("network amendment is not an object")
                requireKeys(rule, setOf("action", "host"), "network amendment")
                val action = (rule["action"] as? JsonPrimitive)?.takeIf { it.isString }?.content
                if (action !in setOf("allow", "deny")) unsupported("network amendment action is unknown")
                val host = (rule["host"] as? JsonPrimitive)?.takeIf { it.isString }?.content
                if (host.isNullOrBlank()) unsupported("network amendment host is blank")
            }
            else -> unsupported("availableDecisions contains an unknown object")
        }
    }

    private fun validateProfile(profile: JsonObject) {
        requireKeys(profile, setOf("network", "fileSystem"), "permission profile")
        profile["network"]?.let { value ->
            if (value !is JsonNull) {
                val network = value as? JsonObject ?: unsupported("network permissions are not an object")
                requireKeys(network, setOf("enabled"), "network permissions")
                network["enabled"]?.let { enabled ->
                    if (enabled !is JsonNull) {
                        val primitive = enabled as? JsonPrimitive
                        if (primitive == null || primitive.isString || primitive.booleanOrNull == null) unsupported("network.enabled is not a boolean")
                    }
                }
            }
        }
        profile["fileSystem"]?.let { value ->
            if (value !is JsonNull) validateFileSystem(value as? JsonObject ?: unsupported("fileSystem permissions are not an object"))
        }
    }

    private fun validateFileSystem(fileSystem: JsonObject) {
        requireKeys(fileSystem, setOf("read", "write", "entries", "globScanMaxDepth"), "fileSystem permissions")
        for (field in listOf("read", "write")) fileSystem[field]?.let { value ->
            if (value !is JsonNull) {
                val paths = value as? JsonArray ?: unsupported("fileSystem.$field is not an array")
                paths.forEach { path ->
                    if ((path as? JsonPrimitive)?.takeIf { it.isString } == null) unsupported("fileSystem.$field contains a non-string path")
                }
            }
        }
        fileSystem["entries"]?.let { value ->
            if (value !is JsonNull) {
                val entries = value as? JsonArray ?: unsupported("fileSystem.entries is not an array")
                entries.forEach(::validateEntry)
            }
        }
        fileSystem["globScanMaxDepth"]?.let { value ->
            if (value !is JsonNull) {
                val depth = value as? JsonPrimitive
                if (depth == null || depth.isString || depth.longOrNull == null || depth.long < 1 || depth.long > 4_294_967_295L) {
                    unsupported("globScanMaxDepth is not a positive integer")
                }
            }
        }
    }

    private fun validateEntry(value: JsonElement) {
        val entry = value as? JsonObject ?: unsupported("fileSystem entry is not an object")
        requireKeys(entry, setOf("access", "path"), "fileSystem entry")
        val access = (entry["access"] as? JsonPrimitive)?.takeIf { it.isString }?.content
        if (access !in setOf("read", "write", "deny")) unsupported("unknown fileSystem access mode")
        val path = entry["path"] as? JsonObject ?: unsupported("fileSystem entry path is not an object")
        when ((path["type"] as? JsonPrimitive)?.takeIf { it.isString }?.content) {
            "path" -> {
                requireKeys(path, setOf("type", "path"), "path variant")
                requireString(path["path"], "path variant path")
            }
            "glob_pattern" -> {
                requireKeys(path, setOf("type", "pattern"), "glob path variant")
                requireString(path["pattern"], "glob pattern")
            }
            "special" -> {
                requireKeys(path, setOf("type", "value"), "special path variant")
                validateSpecial(path["value"] as? JsonObject ?: unsupported("special path value is not an object"))
            }
            else -> unsupported("unknown fileSystem path variant")
        }
    }

    private fun validateSpecial(value: JsonObject) {
        val kind = (value["kind"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            ?: unsupported("special path kind is missing")
        when (kind) {
            "root", "minimal", "tmpdir", "slash_tmp" -> requireKeys(value, setOf("kind"), "special path")
            "project_roots" -> {
                requireKeys(value, setOf("kind", "subpath"), "project_roots path")
                value["subpath"]?.let { if (it !is JsonNull) requireString(it, "project_roots subpath") }
            }
            "unknown" -> {
                requireKeys(value, setOf("kind", "path", "subpath"), "unknown special path")
                requireString(value["path"], "unknown special path")
                value["subpath"]?.let { if (it !is JsonNull) requireString(it, "unknown special subpath") }
            }
            else -> unsupported("unknown special path kind")
        }
    }

    private fun requireString(value: JsonElement?, field: String) {
        if ((value as? JsonPrimitive)?.takeIf { it.isString } == null) unsupported("$field is not a string")
    }

    private fun requireKeys(value: JsonObject, allowed: Set<String>, field: String) {
        if (value.keys.any { it !in allowed }) unsupported("$field contains unknown permission fields")
    }

    private fun unsupported(reason: String): Nothing = throw UnsupportedApprovalContract("Unsupported approval contract: $reason")
}
