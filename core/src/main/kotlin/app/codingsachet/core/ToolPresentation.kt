package app.codingsachet.core

data class NativeToolTurn(val threadId: String, val turnId: String) {
    init { require(threadId.isNotBlank() && turnId.isNotBlank()) }
}

data class ToolSummary(val running: Int = 0, val completed: Int = 0, val failed: Int = 0) {
    val total get() = running + completed + failed
    val label get() = listOfNotNull(
        running.takeIf { it > 0 }?.let { "$it berjalan" }, completed.takeIf { it > 0 }?.let { "$it selesai" },
        failed.takeIf { it > 0 }?.let { "$it gagal" }).joinToString(" · ")
}
fun toolSummary(tools: List<NativeTool>) = ToolSummary(
    tools.count { it.status !in setOf("completed", "failed", "declined", "cancelled", "interrupted") },
    tools.count { it.status == "completed" }, tools.count { it.status in setOf("failed", "declined", "cancelled", "interrupted") })
data class ToolPage(val items: List<NativeTool> = emptyList(), val summary: ToolSummary = ToolSummary(), val before: Int? = null) {
    val total get() = summary.total
}
