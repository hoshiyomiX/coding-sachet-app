package app.codingsachet.core

import kotlinx.serialization.json.JsonPrimitive

/** Shared by Logcat capture and app-owned emitters; register keys before using them. */
class DiagnosticRedactor {
    private val secrets = linkedSetOf<String>()
    @Synchronized fun register(secret: String) {
        if (secret.isBlank()) return
        secrets += secret
        secrets += JsonPrimitive(secret).toString().removeSurrounding("\"")
    }
    @Synchronized fun redact(text: String): String {
        var safe = text
        for (secret in secrets.sortedByDescending { it.length }) safe = safe.replace(secret, "[REDACTED]")
        safe = authorization.replace(safe) { "${it.groupValues[1]}[REDACTED]" }
        safe = assignment.replace(safe) { "${it.groupValues[1]}[REDACTED]" }
        safe = urlCredentials.replace(safe, "$1[REDACTED]@")
        safe = bearer.replace(safe, "$1[REDACTED]")
        return token.replace(safe, "[REDACTED]")
    }
    companion object {
        private val authorization = Regex("(?im)((?:proxy-)?authorization[\\\"']?\\s*[:=]\\s*)[^\\r\\n]+")
        private val assignment = Regex("""(?i)((?:[\w-]*(?:api[_-]?key|access[_-]?token|refresh[_-]?token|id[_-]?token|secret|password|passwd|cookie|token))["']?\s*[:=]\s*)(?:\[REDACTED\]|"(?:\\.|[^"\\])*"|'(?:\\.|[^'\\])*'|[^\s,;&}\]]+)""")
        private val urlCredentials = Regex("(?i)(https?://)[^\\s/@]+:[^\\s/@]+@")
        private val bearer = Regex("(?i)(\\bBearer\\s+)[A-Za-z0-9._~+/=-]+")
        private val token = Regex("\\b(?:sk-[A-Za-z0-9_-]{8,}|gh[pousr]_[A-Za-z0-9_]{8,}|github_pat_[A-Za-z0-9_]+|eyJ[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+)")
    }
}
