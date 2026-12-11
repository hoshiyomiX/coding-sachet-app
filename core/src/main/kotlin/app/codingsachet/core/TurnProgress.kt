package app.codingsachet.core

enum class TurnPhase { Idle, Waiting, Thinking, Working, Answering }

data class TurnProgress(val phase: TurnPhase = TurnPhase.Idle, val reasoningSummary: String = "")

internal fun boundedSummary(text: String): String {
    if (text.toByteArray(Charsets.UTF_8).size <= 16 * 1024) return text
    val marker = "\n[dipotong]"
    val budget = 16 * 1024 - marker.toByteArray().size
    var end = 0; var bytes = 0
    while (end < text.length) {
        val code = text.codePointAt(end)
        val size = String(Character.toChars(code)).toByteArray(Charsets.UTF_8).size
        if (bytes + size > budget) break
        bytes += size; end += Character.charCount(code)
    }
    return text.substring(0, end) + marker
}

/** Only protocol-provided summaries enter this bounded, in-memory accumulator. */
internal class ReasoningSummaries {
    private val items = linkedMapOf<String, java.util.SortedMap<Long, String>>()
    private var bytes = 0
    private var truncated = false
    fun clear() { items.clear(); bytes = 0; truncated = false }
    fun append(item: String, index: Long, delta: String): String {
        if (index < 0 || delta.isEmpty() || truncated) return text()
        val marker = "\n[dipotong]"
        val parts = items.getOrPut(item) { sortedMapOf() }
        val separator = if (index !in parts && items.values.sumOf { it.size } > 0) 2 else 0
        val available = (16 * 1024 - marker.toByteArray().size - bytes - separator).coerceAtLeast(0)
        val kept = StringBuilder()
        var used = 0
        var offset = 0
        while (offset < delta.length) {
            val code = delta.codePointAt(offset)
            val piece = String(Character.toChars(code))
            val length = piece.toByteArray(Charsets.UTF_8).size
            if (used + length > available) break
            kept.append(piece); used += length; offset += Character.charCount(code)
        }
        if (kept.isNotEmpty()) { parts[index] = parts[index].orEmpty() + kept; bytes += used + separator }
        truncated = offset < delta.length
        return text()
    }
    private fun text() = items.values.flatMap { it.values }.joinToString("\n\n") + if (truncated) "\n[dipotong]" else ""
}
