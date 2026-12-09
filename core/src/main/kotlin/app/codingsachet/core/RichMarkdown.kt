package app.codingsachet.core

import java.net.URI
import org.commonmark.node.*
import org.commonmark.parser.Parser
import org.commonmark.ext.autolink.AutolinkExtension
import org.commonmark.ext.gfm.strikethrough.*
import org.commonmark.ext.gfm.tables.*
import org.commonmark.ext.task.list.items.*

data class MarkdownSpan(val text: String, val bold: Boolean = false, val italic: Boolean = false,
    val strike: Boolean = false, val code: Boolean = false, val link: String? = null)
data class RichBlock(val kind: String, val spans: List<MarkdownSpan> = emptyList(), val text: String = "",
    val children: List<RichBlock> = emptyList(), val level: Int = 0, val language: String = "",
    val marker: String = "", val checked: Boolean? = null,
    val rows: List<List<List<MarkdownSpan>>> = emptyList(), val alignments: List<String> = emptyList())
data class RichMarkdown(val blocks: List<RichBlock>, val visibleText: String, val literal: Boolean = false)
data class MarkdownTextWindow(val text: String, val page: Int, val count: Int)

fun markdownTextWindow(text: String, page: Int): MarkdownTextWindow {
    val count = ((text.length + 15_999) / 16_000).coerceAtLeast(1)
    val selected = page.coerceIn(0, count - 1)
    fun boundary(position: Int): Int = position.coerceIn(0, text.length).let {
        if (it in 1 until text.length && text[it].isLowSurrogate() && text[it - 1].isHighSurrogate()) it - 1 else it
    }
    return MarkdownTextWindow(text.substring(boundary(selected * 16_000), boundary((selected + 1) * 16_000)), selected, count)
}

fun safeMarkdownLink(url: String): String? = url.takeIf {
    it.length <= 4096 && it.none { char -> char.isISOControl() || char.isWhitespace() } && runCatching {
        val uri = URI(it)
        uri.scheme?.lowercase() in setOf("http", "https") && !uri.host.isNullOrBlank() && uri.userInfo == null
    }.getOrDefault(false)
}

private object MarkdownParser {
    val parser: Parser = Parser.builder().extensions(listOf(TablesExtension.create(), StrikethroughExtension.create(),
        TaskListItemsExtension.create(), AutolinkExtension.create())).build()
    val cache = LinkedHashMap<String, RichMarkdown>(8, .75f, true)
    var cacheWeight = 0
}
private class MarkdownBudget : RuntimeException()
private class RichConverter {
    private var nodes = 0
    private fun check(depth: Int) { if (++nodes > 4096 || depth > 24) throw MarkdownBudget() }
    private fun children(node: Node): List<Node> = buildList {
        var child = node.firstChild
        while (child != null) { add(child); child = child.next; if (size > 4096) throw MarkdownBudget() }
    }
    fun blocks(parent: Node, depth: Int = 0): List<RichBlock> = children(parent).mapNotNull { block(it, depth) }
    private fun block(node: Node, depth: Int): RichBlock? {
        check(depth)
        return when (node) {
            is Heading -> RichBlock("heading", spans(node, depth = depth + 1), level = node.level)
            is Paragraph -> RichBlock("paragraph", spans(node, depth = depth + 1))
            is FencedCodeBlock -> RichBlock("code", text = node.literal.removeSuffix("\n"), language = node.info.substringBefore(' ').take(60))
            is IndentedCodeBlock -> RichBlock("code", text = node.literal.removeSuffix("\n"))
            is BlockQuote -> RichBlock("quote", children = blocks(node, depth + 1))
            is ThematicBreak -> RichBlock("rule")
            is HtmlBlock -> RichBlock("literal", text = node.literal.removeSuffix("\n"))
            is BulletList, is OrderedList -> {
                var number = if (node is OrderedList) node.markerStartNumber else 1
                RichBlock("list", children = children(node).filterIsInstance<ListItem>().map { item ->
                    check(depth + 1)
                    val task = children(item).filterIsInstance<TaskListItemMarker>().firstOrNull()
                    RichBlock("listItem", children = blocks(item, depth + 2), marker = if (node is OrderedList) "${number++}." else "•", checked = task?.isChecked)
                })
            }
            is TaskListItemMarker -> null
            is TableBlock -> {
                val tableRows = children(node).flatMap { children(it) }.filterIsInstance<TableRow>()
                if (tableRows.size > 128 || tableRows.any { children(it).size > 32 }) throw MarkdownBudget()
                val align = tableRows.firstOrNull()?.let { children(it).filterIsInstance<TableCell>().map { cell -> cell.alignment?.name?.lowercase() ?: "left" } }.orEmpty()
                RichBlock("table", rows = tableRows.map { row -> children(row).map { spans(it, depth = depth + 1) } }, alignments = align)
            }
            else -> RichBlock("paragraph", spans(node, depth = depth + 1))
        }
    }
    private fun spans(parent: Node, style: MarkdownSpan = MarkdownSpan(""), depth: Int): List<MarkdownSpan> = children(parent).flatMap { node ->
        check(depth)
        when (node) {
            is Text -> listOf(style.copy(text = node.literal))
            is Code -> listOf(style.copy(text = node.literal, code = true))
            is Emphasis -> spans(node, style.copy(italic = true), depth + 1)
            is StrongEmphasis -> spans(node, style.copy(bold = true), depth + 1)
            is Strikethrough -> spans(node, style.copy(strike = true), depth + 1)
            is Link -> spans(node, style.copy(link = safeMarkdownLink(node.destination)), depth + 1)
            is Image -> spans(node, style.copy(link = null), depth + 1)
            is SoftLineBreak, is HardLineBreak -> listOf(style.copy(text = "\n"))
            is HtmlInline -> listOf(style.copy(text = node.literal))
            is TaskListItemMarker -> emptyList()
            else -> spans(node, style, depth + 1)
        }
    }
}

private fun RichBlock.plainText(): String = when (kind) {
    "quote" -> children.joinToString("\n\n") { it.plainText() }
    "list" -> children.joinToString("\n") { it.plainText() }
    "listItem" -> (checked?.let { if (it) "☑" else "☐" } ?: marker) + " " + children.joinToString("\n") { it.plainText() }
    "table" -> rows.joinToString("\n") { row -> row.joinToString("\t") { cell -> cell.joinToString("") { it.text } } }
    "rule" -> "───"
    "code", "literal" -> text
    else -> spans.joinToString("") { it.text }
}

private fun RichBlock.checkContainerBudget(): Int {
    val count = 1 + children.sumOf { it.checkContainerBudget() }
    if (kind in setOf("quote", "list", "listItem") && count > 24) throw MarkdownBudget()
    return count
}

/** Each page counts descendants as well as roots, matching the recursive Compose renderer. */
fun markdownBlockPages(blocks: List<RichBlock>): List<List<RichBlock>> = buildList {
    var page = mutableListOf<RichBlock>()
    var used = 0
    blocks.forEach { block ->
        val count = block.checkContainerBudget()
        require(count <= 24) { "Blok Markdown melebihi batas tampilan" }
        if (used + count > 24) {
            add(page.toList())
            page = mutableListOf()
            used = 0
        }
        page += block
        used += count
    }
    if (page.isNotEmpty() || isEmpty()) add(page.toList())
}

/** Formatting work is bounded; oversized/malformed structures remain complete plain text. */
fun richMarkdown(text: String): RichMarkdown {
    fun literal() = RichMarkdown(listOf(RichBlock("literal", text = text)), text, literal = true)
    if (text.length > 128 * 1024) return literal()
    synchronized(MarkdownParser) { MarkdownParser.cache[text]?.let { return it } }
    // Bound nesting before parser extension visitors recurse, including pathological partial streams.
    val tooDeep = text.lineSequence().any { line ->
        val prefix = line.takeWhile { it == ' ' || it == '\t' || it == '>' }
        prefix.count { it == '>' } > 24 || prefix.length > 128
    }
    val result = if (tooDeep) literal() else try {
        val blocks = RichConverter().blocks(MarkdownParser.parser.parse(text))
        blocks.forEach { it.checkContainerBudget() }
        RichMarkdown(blocks, markdownVisibleBlocks(blocks))
    } catch (_: MarkdownBudget) { literal() } catch (_: StackOverflowError) { literal() }
    synchronized(MarkdownParser) {
        MarkdownParser.cache.put(text, result)?.let { MarkdownParser.cacheWeight -= text.length * 4 }
        MarkdownParser.cacheWeight += text.length * 4
        while (MarkdownParser.cache.size > 8 || MarkdownParser.cacheWeight > 1024 * 1024) {
            val oldest = MarkdownParser.cache.keys.first()
            MarkdownParser.cache.remove(oldest); MarkdownParser.cacheWeight -= oldest.length * 4
        }
    }
    return result
}
fun markdownVisibleText(text: String): String = richMarkdown(text).visibleText
fun markdownVisibleBlocks(blocks: List<RichBlock>): String = blocks.joinToString("\n\n") { it.plainText() }
