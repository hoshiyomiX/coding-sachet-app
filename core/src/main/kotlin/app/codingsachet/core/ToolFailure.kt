package app.codingsachet.core

fun toolFailureNotice(tool: NativeTool): String? =
    if (tool.status == "failed" && toolFailureCategory(tool) in setOf("runtime", "sandbox")) toolFailureMessage(tool) else null

fun toolFailureCategory(tool: NativeTool): String {
    val output = tool.output.lowercase()
    return when {
        tool.status == "declined" -> "declined"
        output.contains("bwrap:") || output.contains("sandbox unavailable") || output.contains("sandbox_unavailable") -> "sandbox"
        output.contains("proot error:") || output.contains("execve failed") -> "runtime"
        output.contains("permission denied") || output.contains("operation not permitted") -> "permission"
        output.contains("command not found") || tool.exitCode == 127 -> "missingExecutable"
        tool.exitCode != null -> "command"
        else -> "unknown"
    }
}

fun toolFailureMessage(tool: NativeTool): String {
    val reason = when (toolFailureCategory(tool)) {
        "declined" -> "ditolak"
        "sandbox" -> "gagal; output melaporkan kendala sandbox"
        "runtime" -> "gagal; output melaporkan kendala runtime"
        "permission" -> "gagal; akses ditolak"
        "missingExecutable" -> "gagal; executable tidak ditemukan"
        else -> "gagal"
    }
    val kind = tool.kind.takeIf { it in TOOL_FAILURE_KINDS } ?: "activity"
    return "Tool $kind $reason${tool.exitCode?.let { " (exit $it)" }.orEmpty()}. Lihat output dan Detail aktivitas."
}

val TOOL_FAILURE_KINDS = setOf("commandExecution", "fileChange", "mcpToolCall", "dynamicToolCall", "webSearch", "plan")
val TOOL_FAILURE_CATEGORIES = setOf("sandbox", "permission", "missingExecutable", "runtime", "command", "unknown", "declined")
