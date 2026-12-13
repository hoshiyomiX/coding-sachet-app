package app.codingsachet.runtime

import app.codingsachet.core.RuntimePrivilege

internal object RootLaunchFallback {
    fun allowed(cleanupConfirmed: Boolean, turnSubmitted: Boolean): Boolean = cleanupConfirmed && !turnSubmitted
}

data class RuntimeLaunchSpec(
    val argv: List<String>,
    val environment: Map<String, String>,
    val privilege: RuntimePrivilege,
    val mergeErrorStream: Boolean = false,
) {
    init {
        require(argv.isNotEmpty() && argv.none { it.isEmpty() }) { "Runtime command tidak boleh kosong" }
        require(environment.keys.all { it.matches(Regex("[A-Za-z_][A-Za-z0-9_]*")) }) { "Nama environment tidak valid" }
        require(environment.values.none { it.indexOf('\u0000') >= 0 || it.indexOf('\r') >= 0 || it.indexOf('\n') >= 0 }) {
            "Nilai environment tidak boleh memuat kontrol baris"
        }
    }

    companion object {
        fun shellQuote(value: String): String {
            require(value.indexOf('\u0000') < 0 && value.indexOf('\r') < 0 && value.indexOf('\n') < 0) {
                "Argumen shell tidak boleh memuat kontrol baris"
            }
            return "'${value.replace("'", "'\\''")}'"
        }
    }
}
