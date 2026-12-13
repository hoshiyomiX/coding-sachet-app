package app.codingsachet.core

fun terminalTools(stored: List<NativeTool>, live: List<NativeTool>, latest: Boolean): List<NativeTool> {
    if (!latest) return stored
    val storedIds = stored.mapTo(HashSet()) { it.id }
    val overlap = live.indexOfLast { it.id in storedIds }
    // The live cache can include older rows preceding the persisted latest page.
    return (stored + live.drop(overlap + 1).filter { it.id !in storedIds }).takeLast(50)
}

fun canCopyAssistantReply(message: Message, activeAssistantMessageId: String?, busy: Boolean): Boolean =
    message.role == "assistant" && message.text.isNotBlank() && message.turnCompleted && !message.partial &&
        !(busy && message.localId == activeAssistantMessageId)

fun showsAssistantProgress(message: Message, activeAssistantMessageId: String?, progress: TurnProgress): Boolean =
    message.role == "assistant" && activeAssistantMessageId != null &&
        message.localId == activeAssistantMessageId && progress.phase != TurnPhase.Idle

fun terminalCommandLine(tool: NativeTool): String = when (tool.executionPrivilege) {
    RuntimePrivilege.ROOT -> "# "
    RuntimePrivilege.APP_UID -> "$ "
    null -> "[UID tidak diketahui] "
} + tool.title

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
            if (trimmed.takeWhile { it == fence!!.first() }.length >= fence!!.length && trimmed.trimEnd().all { it == fence!!.first() }) { flush("code"); fence = null }
            else pending += line
        } else if (marker != null && !(marker.groupValues[1].startsWith('`') && '`' in marker.groupValues[2])) {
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

data class ReplyPaging(val streaming: Boolean, val selected: Int? = null) {
    private var lastShown = 0
    fun resolve(count: Int, following: Boolean): Int {
        lastShown = (if (streaming && selected == null && following) count - 1 else selected ?: lastShown)
            .coerceIn(0, (count - 1).coerceAtLeast(0))
        return lastShown
    }
    fun select(page: Int) = copy(selected = page)
    fun resume() = copy(selected = null)
}

/** Message-owned selections survive removal of rich blocks during incremental parsing. */
data class CodePageSelections(private val pages: Map<String, Int> = emptyMap(), val fallbackPage: Int? = null,
    private val remembered: MutableMap<String, ReplyPaging> = mutableMapOf()) {
    fun page(path: String): Int? = pages[path]
    fun resolve(path: String, count: Int, streaming: Boolean, following: Boolean): Int =
        (pages[path] ?: remembered.getOrPut(path) { ReplyPaging(streaming) }.resolve(count, following))
            .coerceIn(0, (count - 1).coerceAtLeast(0))
    fun select(path: String, page: Int) = copy(pages = pages + (path to page), fallbackPage = page)
    fun resume() = CodePageSelections()
}

data class ComposerBudget(val composer: Float, val input: Float, val padding: Float)
fun composerBudget(viewport: Float): ComposerBudget {
    val padding = ((viewport - 144f) / 14f).coerceIn(0f, 8f)
    val input = (viewport - 224f).coerceIn(48f, 108f)
    return ComposerBudget(96f + 3f * padding + input, input, padding)
}

/** Request-scoped, memory-only answers, independent of lazy item lifetime. */
class QuestionDraft {
    private var request: String? = null
    private var values = emptyMap<String, String>()
    fun answersFor(id: String?): Map<String, String> {
        if (id != request || id == null) { request = id; values = emptyMap() }
        return values
    }
    fun answer(id: String, question: String, value: String) {
        answersFor(id)
        values = values + (question to value)
    }
}

fun toolInsertionIndex(roles: List<String>): Int = roles.indexOfLast { it == "assistant" }.let { if (it < 0) roles.size else it }
