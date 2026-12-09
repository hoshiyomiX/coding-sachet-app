package app.codingsachet.core

import kotlin.test.*

class RichMarkdownTest {
    @Test fun commonMarkAndGfmPreserveStructuredRepliesAndSharedCopyText() {
        val source = "# Results\n\n> quoted **bold** and *soft*\n\n| Name | Count |\n| :--- | ---: |\n| `one` | ~~2~~ |"
        val document = richMarkdown(source)
        assertFalse(document.literal)
        assertEquals(listOf("heading", "quote", "table"), document.blocks.map { it.kind })
        val quote = document.blocks[1].children.single()
        assertTrue(quote.spans.any { it.bold && it.text == "bold" })
        assertTrue(quote.spans.any { it.italic && it.text == "soft" })
        val table = document.blocks[2]
        assertEquals(listOf("left", "right"), table.alignments)
        assertTrue(table.rows[1][0].single().code)
        assertTrue(table.rows[1][1].single().strike)
        assertEquals("Results\n\nquoted bold and soft\n\nName\tCount\none\t2", markdownVisibleText(source))
        assertEquals(document.visibleText, displayedMessageText(source))
    }
    @Test fun nestedListsTasksAndRulesRemainSemanticWithoutChangingTheirText() {
        val document = richMarkdown("3. Parent\n   - [x] **done**\n   - [ ] pending\n\n---")
        val list = document.blocks.first()
        assertEquals("list", list.kind)
        assertEquals("3.", list.children.single().marker)
        val nested = list.children.single().children.last()
        assertEquals(listOf(true, false), nested.children.map { it.checked })
        assertEquals("rule", document.blocks.last().kind)
        assertTrue(document.visibleText.contains("☑ done"))
        assertTrue(document.visibleText.contains("☐ pending"))
    }
    @Test fun linksNeedExplicitSafeSchemesAndHtmlImagesStayInert() {
        val document = richMarkdown("[safe](https://example.com/page) [unsafe](javascript:alert) ![alt](https://example.com/private.png) <b>literal</b>")
        val spans = document.blocks.single().spans
        assertEquals(listOf("https://example.com/page"), spans.mapNotNull { it.link })
        assertTrue(document.visibleText.contains("alt"))
        assertTrue(document.visibleText.contains("<b>literal</b>"))
        listOf("javascript:alert(1)", "data:text/html,secret", "file:///private", "https://user:pass@example.com", "https://example.com/\npath", "//example.com").forEach { assertNull(safeMarkdownLink(it)) }
        assertEquals("https://example.com", safeMarkdownLink("https://example.com"))
    }
    @Test fun incompleteStreamingFencesTablesAndEmphasisNeverThrowOrLoseCode() {
        val source = "Before **bold**\n\n| A | B |\n| --- | --- |\n| 1 | 2 |\n\n```kotlin\n  val x = 1\n\n"
        source.indices.forEach { richMarkdown(source.take(it)) }
        val code = richMarkdown(source).blocks.last()
        assertEquals("code", code.kind)
        assertEquals("kotlin", code.language)
        assertEquals("  val x = 1\n", code.text)
        assertTrue(markdownVisibleText("unfinished **literal").contains("**literal"))
    }
    @Test fun oversizedTextAndTablesFallBackLosslesslyWithinFormattingBudgets() {
        val source = "large 😀 " .repeat(20_000)
        val document = richMarkdown(source)
        assertTrue(document.literal)
        assertEquals(source, document.visibleText)
        assertEquals(source, markdownVisibleText(source))
        val hugeTable = "| A | B |\n| --- | --- |\n" + "| one | two |\n".repeat(200)
        assertTrue(richMarkdown(hugeTable).literal)
        assertEquals(hugeTable, markdownVisibleText(hugeTable))
        assertNull(clipboardText(document.visibleText))
    }
    @Test fun largeTextWindowsKeepSurrogatePairsAndCopyExactlyTheVisiblePage() {
        val source = "a".repeat(15_999) + "😀" + "b".repeat(16_000)
        val pages = (0..2).map { markdownTextWindow(source, it) }
        assertEquals(source, pages.joinToString("") { it.text })
        assertTrue(pages.all { it.count == 3 && it.text.none { char -> char == '\uFFFD' } })
        assertTrue(pages.none { it.text.firstOrNull()?.isLowSurrogate() == true || it.text.lastOrNull()?.isHighSurrogate() == true })
        assertEquals(pages.last(), markdownTextWindow(source, 99))
        assertEquals("", markdownTextWindow("", 0).text)
    }
    @Test fun oneHugeNestedContainerFallsBackLosslesslyInsteadOfComposingAnUnboundedColumn() {
        val source = "- bullet\n".repeat(1_000)
        val document = richMarkdown(source)
        assertTrue(document.literal)
        assertEquals(source, document.visibleText)
    }
    @Test fun smallerContainersShareTheSameDescendantBudgetOnEveryDisplayPage() {
        val source = (0 until 30).joinToString("\n\n") { "# Header $it\n\n> quote **$it**" }
        val document = richMarkdown(source)
        assertFalse(document.literal)
        val pages = markdownBlockPages(document.blocks)
        fun count(block: RichBlock): Int = 1 + block.children.sumOf(::count)
        assertTrue(pages.size > 1)
        assertTrue(pages.all { page -> page.sumOf(::count) <= 24 })
        assertEquals(document.blocks, pages.flatten())
        assertEquals(document.visibleText, markdownVisibleBlocks(pages.flatten()))
    }
}
