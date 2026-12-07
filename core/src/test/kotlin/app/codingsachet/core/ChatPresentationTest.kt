package app.codingsachet.core

import kotlin.test.*

class ChatPresentationTest {
    @Test fun inlineTripleBackticksNeverDisappear() {
        assertEquals("```echo hi```", markdownBlocks("```echo hi```").single().text)
        assertEquals("paragraph", markdownBlocks("```echo hi```").single().kind)
    }
    @Test fun longerClosingFenceReturnsToProse() {
        val blocks = markdownBlocks("```sh\necho hi\n````\nDone")
        assertEquals(listOf("code", "paragraph"), blocks.map { it.kind })
        assertEquals("Done", blocks.last().text)
    }
    @Test fun composerBudgetReservesConversationAndControls() {
        val budget = composerBudget(200f)
        assertTrue(budget.composer <= 140f)
        assertTrue(budget.input <= budget.composer - 78f)
        assertTrue(budget.input >= 0f)
        assertEquals(160f, composerBudget(800f).input)
    }
    @Test fun questionDraftLivesAcrossItemRecreationButNotRequests() {
        val draft = QuestionDraft()
        draft.answer("req1", "q", "secret")
        assertEquals(mapOf("q" to "secret"), draft.answersFor("req1"))
        assertTrue(draft.answersFor("req2").isEmpty())
        draft.answersFor(null)
        assertTrue(draft.answersFor("req1").isEmpty())
    }
    @Test fun toolsPrecedeLatestAssistantResponseOnly() {
        assertEquals(3, toolInsertionIndex(listOf("user", "assistant", "user", "assistant")))
        assertEquals(1, toolInsertionIndex(listOf("user")))
        assertEquals(0, toolInsertionIndex(emptyList()))
    }
    @Test fun proseAndCodeKeepIndependentTypography() {
        val blocks = markdownBlocks("Hello `world`\n\n```kotlin\nval x = 1\n```\n\nDone")
        assertEquals(listOf("paragraph", "code", "paragraph"), blocks.map { it.kind })
        assertEquals("val x = 1", blocks[1].text)
        assertEquals("kotlin", blocks[1].language)
        assertEquals("Hello `world`", blocks[0].text)
    }
    @Test fun unfinishedStreamingFencePreservesCode() {
        assertEquals("  a\n\nb", markdownBlocks("```sh\n  a\n\nb").single().text)
    }
    @Test fun headingsAndListsRetainContent() {
        assertEquals(listOf("heading", "list", "list"), markdownBlocks("## Title\n- one\n2. two").map { it.kind })
        assertEquals("Title", markdownBlocks("## Title").single().text)
    }
    @Test fun scrollingReaderIsNeverDraggedByStreaming() {
        assertTrue(shouldFollowLatest(true, false))
        assertFalse(shouldFollowLatest(false, false))
        assertFalse(shouldFollowLatest(true, true))
    }
}
