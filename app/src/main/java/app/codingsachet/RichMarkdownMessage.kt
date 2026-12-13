package app.codingsachet

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.*
import app.codingsachet.core.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

@Composable fun RichMarkdownMessage(text: String, partial: Boolean, following: Boolean = true, showMessageCopy: Boolean = true, onFollowChange: (Boolean) -> Unit = {}) {
    val parsed by produceState<Pair<String, RichMarkdown>?>(null, text, partial) {
        if (partial) delay(80)
        value = text to withContext(Dispatchers.Default) { richMarkdown(text) }
    }
    val document = parsed?.takeIf { it.first == text }?.second
    var paging by remember { mutableStateOf(ReplyPaging(streaming = partial)) }
    var codeSelections by remember { mutableStateOf(CodePageSelections()) }
    val selectCode: (String, Int?) -> Unit = { path, page ->
        codeSelections = if (page == null) codeSelections.resume() else codeSelections.select(path, page)
        onFollowChange(page == null)
    }
    LaunchedEffect(following) { if (following) { paging = paging.resume(); codeSelections = codeSelections.resume() } }
    // Plain-text fallback and long replies use a small viewport without discarding received text.
    val literal = document == null || document.literal
    val richPages = remember(document) { document?.takeUnless { it.literal }?.let { markdownBlockPages(it.blocks) }.orEmpty() }
    val pages = if (literal) ((text.length + 15_999) / 16_000).coerceAtLeast(1)
        else richPages.size.coerceAtLeast(1)
    val shownPage = if (literal && !following && codeSelections.fallbackPage != null)
        codeSelections.fallbackPage!!.coerceIn(0, pages - 1) else paging.resolve(pages, following)
    val shownBlocks = richPages.getOrNull(shownPage).orEmpty()
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        val copyText: String
        if (literal) {
            val shown = markdownTextWindow(text, shownPage).text
            SelectionContainer { Label(shown, size = 15) }
            copyText = shown
        } else {
            shownBlocks.forEachIndexed { index, block ->
                RichBlockView(block, paging.streaming && index == shownBlocks.lastIndex, following, onFollowChange,
                    "$shownPage/$index", codeSelections, selectCode)
            }
            copyText = markdownVisibleBlocks(shownBlocks)
        }
        if (pages > 1) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            QuietControl("Sebelumnya", shownPage > 0) { codeSelections = codeSelections.resume(); paging = paging.select(shownPage - 1); onFollowChange(false) }
            Label("Bagian ${shownPage + 1}/$pages", color = Muted, size = 12)
            QuietControl("Berikutnya", shownPage + 1 < pages) { codeSelections = codeSelections.resume(); paging = paging.select(shownPage + 1); onFollowChange(false) }
            if (paging.selected != null) QuietControl("Ke pesan terbaru") { paging = paging.resume(); onFollowChange(true) }
        }
        if (showMessageCopy && (literal || shownBlocks.none { it.hasPagedCode() })) CopyAction(copyText)
    }
}

private fun RichBlock.hasPagedCode(): Boolean = (kind == "code" && text.length > 16_000) || children.any { it.hasPagedCode() }

@Composable private fun RichBlockView(block: RichBlock, streaming: Boolean = false, following: Boolean = true,
    onFollowChange: (Boolean) -> Unit = {}, path: String = "", selections: CodePageSelections = CodePageSelections(),
    selectCode: (String, Int?) -> Unit = { _, _ -> }) {
    when (block.kind) {
        "code" -> CodeReply(block, streaming, following, path, selections, selectCode)
        "literal" -> SelectionContainer { Label(block.text) }
        "quote" -> Row(Modifier.fillMaxWidth()) {
            Box(Modifier.width(3.dp).heightIn(min = 28.dp).background(Muted))
            Column(Modifier.padding(start = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { block.children.forEachIndexed { index, child ->
                RichBlockView(child, streaming, following, onFollowChange, "$path/$index", selections, selectCode)
            } }
        }
        "list" -> Column(verticalArrangement = Arrangement.spacedBy(6.dp)) { block.children.forEachIndexed { index, child ->
            RichBlockView(child, streaming, following, onFollowChange, "$path/$index", selections, selectCode)
        } }
        "listItem" -> Row(Modifier.fillMaxWidth()) {
            Label(block.checked?.let { if (it) "☑" else "☐" } ?: block.marker, Modifier.widthIn(min = 28.dp), size = 15)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) { block.children.forEachIndexed { index, child ->
                RichBlockView(child, streaming, following, onFollowChange, "$path/$index", selections, selectCode)
            } }
        }
        "table" -> ReplyTable(block)
        "rule" -> Box(Modifier.fillMaxWidth().height(1.dp).background(Border))
        else -> ReplyInline(block.spans, if (block.kind == "heading") block.level else 0)
    }
}

@Composable private fun ReplyInline(spans: List<MarkdownSpan>, headingLevel: Int = 0, alignment: TextAlign = TextAlign.Start) {
    val panel = Panel
    val linkColor = LocalChatColors.current.link
    val annotated = remember(spans, panel, linkColor) { buildAnnotatedString {
        spans.forEach { span ->
            val style = SpanStyle(fontWeight = if (span.bold) FontWeight.Bold else null,
                fontStyle = if (span.italic) FontStyle.Italic else null,
                fontFamily = if (span.code) FontFamily.Monospace else null,
                background = if (span.code) panel else androidx.compose.ui.graphics.Color.Unspecified,
                textDecoration = if (span.strike) TextDecoration.LineThrough else null)
            withStyle(style) {
                val link = span.link
                if (link != null) withLink(LinkAnnotation.Url(link, TextLinkStyles(SpanStyle(color = linkColor, textDecoration = TextDecoration.Underline)))) { append(span.text) }
                else append(span.text)
            }
        }
    } }
    SelectionContainer {
        BasicText(annotated, Modifier.fillMaxWidth().then(if (headingLevel > 0) Modifier.semantics { heading() } else Modifier),
            style = TextStyle(color = Ink, fontFamily = FontFamily.SansSerif,
                fontSize = when (headingLevel) { 1 -> 26.sp; 2 -> 22.sp; 3 -> 20.sp; 4, 5, 6 -> 17.sp; else -> 15.sp },
                lineHeight = if (headingLevel > 0) 30.sp else 25.sp,
                fontWeight = if (headingLevel > 0) FontWeight.SemiBold else FontWeight.Normal, textAlign = alignment))
    }
}

@Composable private fun CodeReply(block: RichBlock, streaming: Boolean, following: Boolean, path: String,
    selections: CodePageSelections, selectCode: (String, Int?) -> Unit) {
    val count = ((block.text.length + 15_999) / 16_000).coerceAtLeast(1)
    val page = selections.resolve(path, count, streaming, following)
    val window = markdownTextWindow(block.text, page)
    val pages = window.count
    val shown = window.text
    Column(Modifier.fillMaxWidth().background(Panel, RoundedCornerShape(12.dp)).border(1.dp, Border, RoundedCornerShape(12.dp))) {
        Row(Modifier.fillMaxWidth().padding(start = 12.dp)) {
            Label(block.language.ifBlank { "code" }, Modifier.weight(1f), color = Muted, size = 12)
            CopyAction(shown, label = "Salin kode")
        }
        SelectionContainer(Modifier.horizontalScroll(rememberScrollState()).padding(12.dp)) { Label(shown, mono = true, size = 13) }
        if (pages > 1) FlowRow {
            QuietControl("Sebelumnya", page > 0) { selectCode(path, page - 1) }
            QuietControl("${page + 1}/$pages · Berikutnya", page + 1 < pages) { selectCode(path, page + 1) }
            if (selections.page(path) != null) QuietControl("Ke pesan terbaru") { selectCode(path, null) }
        }
    }
}

@Composable private fun ReplyTable(block: RichBlock) {
    val width = (block.rows.maxOfOrNull { it.size } ?: 1) * 180
    Box(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
        Column(Modifier.width(width.dp).border(1.dp, Border)) {
            block.rows.firstOrNull()?.let { TableReplyRow(it, block.alignments, header = true) }
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 320.dp)) {
                items(block.rows.drop(1)) { TableReplyRow(it, block.alignments, header = false) }
            }
        }
    }
}
@Composable private fun TableReplyRow(cells: List<List<MarkdownSpan>>, alignments: List<String>, header: Boolean) {
    Row(Modifier.fillMaxWidth().then(if (header) Modifier.background(Elevated) else Modifier)) {
        cells.forEachIndexed { index, spans ->
            Box(Modifier.width(180.dp).border(.5.dp, Border).padding(8.dp)) {
                ReplyInline(if (header) spans.map { it.copy(bold = true) } else spans,
                    alignment = when (alignments.getOrNull(index)) { "right" -> TextAlign.End; "center" -> TextAlign.Center; else -> TextAlign.Start })
            }
        }
    }
}
