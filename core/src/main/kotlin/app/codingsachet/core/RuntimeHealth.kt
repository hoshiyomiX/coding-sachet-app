package app.codingsachet.core

data class RuntimeHealth(val toolsReady: Boolean, val sandboxReady: Boolean,
    val toolsReason: String? = null, val sandboxReason: String? = null) {
    companion object {
        val command = """
            if git --version 2>&1 && curl --version 2>&1 && python3 -c 'import ssl,sqlite3,json; assert ssl.create_default_context().get_ca_certs()' 2>&1 && rg --version 2>&1 && patch --version 2>&1 && bwrap --version 2>&1; then echo TOOLS_READY; else echo TOOLS_MISSING; fi
            echo SANDBOX_CHECK
            if command -v bwrap 2>&1 && bwrap --ro-bind / / --proc /proc --dev /dev /bin/true 2>&1; then echo SANDBOX_READY; else echo SANDBOX_UNAVAILABLE; fi
        """.trimIndent()
        fun parse(output: String): RuntimeHealth {
            val lines = output.lines()
            val tools = "TOOLS_READY" in lines
            val sandbox = "SANDBOX_READY" in lines
            val boundary = lines.indexOf("SANDBOX_CHECK").let { if (it < 0) lines.size else it }
            fun reason(part: List<String>, fallback: String) = part.filter { it.isNotBlank() && it !in setOf("TOOLS_MISSING", "SANDBOX_UNAVAILABLE", "SANDBOX_CHECK") }.joinToString("\n").take(2000).ifBlank { fallback }
            return RuntimeHealth(tools, sandbox,
                if (tools) null else reason(lines.take(boundary), "Coding tools belum terverifikasi"),
                if (sandbox) null else reason(lines.drop(boundary), "Sandbox belum terverifikasi"))
        }
    }
}
