package app.codingsachet.core

data class RuntimeHealth(val toolsReady: Boolean, val sandboxReady: Boolean) {
    companion object {
        val command = """
            if git --version 2>&1 && curl --version 2>&1 && python3 --version 2>&1 && rg --version 2>&1 && command -v patch 2>&1; then echo TOOLS_READY; else echo TOOLS_MISSING; fi
            if command -v bwrap 2>&1 && bwrap --ro-bind / / --proc /proc --dev /dev /bin/true 2>&1; then echo SANDBOX_READY; else echo SANDBOX_UNAVAILABLE; fi
        """.trimIndent()
        fun parse(output: String) = RuntimeHealth("TOOLS_READY" in output.lines(), "SANDBOX_READY" in output.lines())
    }
}
