package app.codingsachet.core

data class MarkdownBlock(val kind: String, val text: String, val language: String = "")

/** Small, streaming-safe Markdown subset. Raw content is never interpreted as HTML. */
fun markdownBlocks(text: String): List<MarkdownBlock> {
    val result = mutableListOf<MarkdownBlock>()
    val pending = mutableListOf<String>()
    var fence: String? = null
    var language = ""
    fun flush(kind: String) {
        if (pending.isNotEmpty()) result += MarkdownBlock(kind, pending.joinToString("\n"), if (kind == "code") language else "")
        pending.clear()
    }
    for (line in text.split('\n')) {
        val trimmed = line.trimStart()
        val marker = Regex("^(`{3,}|~{3,})(.*)$").find(trimmed)
        if (fence != null) {
            if (trimmed.startsWith(fence!!) && trimmed.removePrefix(fence!!).isBlank()) { flush("code"); fence = null }
            else pending += line
        } else if (marker != null) {
            flush("paragraph"); fence = marker.groupValues[1]; language = marker.groupValues[2].trim()
        } else when {
            line.isBlank() -> flush("paragraph")
            Regex("^#{1,6} +.*").matches(trimmed) -> { flush("paragraph"); result += MarkdownBlock("heading", trimmed.substringAfter(' ')) }
            Regex("^(?:[-*+] |[0-9]+[.)] ).*").matches(trimmed) -> { flush("paragraph"); result += MarkdownBlock("list", trimmed) }
            else -> pending += line
        }
    }
    flush(if (fence == null) "paragraph" else "code")
    return result
}

fun shouldFollowLatest(atBottom: Boolean, scrolling: Boolean): Boolean = atBottom && !scrolling
