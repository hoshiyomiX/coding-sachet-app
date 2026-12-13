package app.codingsachet.core

import kotlin.test.*

class ChatPresentationTest {
    @Test fun copyRequiresSuccessfulDeliveredAnswerAndKeepsOlderAnswersAvailable() {
        val answer = Message("assistant", "Delivered", turnCompleted = true, localId = "answer")
        assertTrue(canCopyAssistantReply(answer, null, false))
        assertTrue(canCopyAssistantReply(answer, "new", true))
        assertFalse(canCopyAssistantReply(answer, "answer", true))
        for (invalid in listOf(answer.copy(role = "user"), answer.copy(text = " \n"),
            answer.copy(partial = true), answer.copy(turnCompleted = false))) {
            assertFalse(canCopyAssistantReply(invalid, null, false))
        }
    }
    @Test fun progressBelongsOnlyToTheActiveAssistant() {
        val answer = Message("assistant", "answer", localId = "active")
        for (phase in TurnPhase.entries) {
            assertEquals(phase != TurnPhase.Idle, showsAssistantProgress(answer, "active", TurnProgress(phase)))
            assertFalse(showsAssistantProgress(answer, "other", TurnProgress(phase)))
            assertFalse(showsAssistantProgress(answer.copy(role = "user"), "active", TurnProgress(phase)))
        }
        assertFalse(showsAssistantProgress(answer.copy(localId = ""), null, TurnProgress(TurnPhase.Waiting)))
    }
    @Test fun codeSelectionSurvivesFallbackAndRecreatedBlock() {
        val selected = CodePageSelections().select("0/1", 1)
        assertEquals(1, selected.page("0/1"))
        assertEquals(1, selected.fallbackPage)
        // Renderer may drop all rich blocks during parsing; selection belongs to message.
        val recreated = selected.copy()
        assertEquals(1, recreated.page("0/1"))
        assertEquals(null, recreated.page("0/2"))
        assertEquals(null, recreated.resume().fallbackPage)
        assertEquals(null, recreated.resume().page("0/1"))
        val automatic = CodePageSelections()
        assertEquals(2, automatic.resolve("0/1", 3, true, true))
        assertEquals(2, automatic.copy().resolve("0/1", 4, true, false))
    }
    @Test fun streamingPagerFollowsTailAndPreservesManualSelectionThroughFinalParsing() {
        var paging = ReplyPaging(streaming = true)
        val text = "x".repeat(16_000) + "TAIL"
        assertTrue(markdownTextWindow(text, paging.resolve(2, following = true)).text.contains("TAIL"))
        assertEquals(1, paging.resolve(3, following = false), "manual scroll keeps the page already on screen")
        paging = paging.select(0)
        assertEquals(0, paging.resolve(3, following = false))
        assertEquals(0, paging.resolve(4, following = false))
        paging = paging.resume()
        assertEquals(3, paging.resolve(4, following = true))
        assertEquals(1, paging.resolve(2, following = true))
        assertEquals(0, ReplyPaging(streaming = false).resolve(4, following = true))
    }
    @Test fun inlineTripleBackticksNeverDisappear() {
        assertEquals("```echo hi```", markdownBlocks("```echo hi```").single().text)
        assertEquals("paragraph", markdownBlocks("```echo hi```").single().kind)
    }
    @Test fun longerClosingFenceReturnsToProse() {
        val blocks = markdownBlocks("```sh\necho hi\n````\nDone")
        assertEquals(listOf("code", "paragraph"), blocks.map { it.kind })
        assertEquals("Done", blocks.last().text)
    }
    @Test fun composerBudgetKeepsPromptAndControlsMeasurableOnShortViewports() {
        val short = composerBudget(200f)
        assertTrue(short.composer >= 170f)
        assertTrue(short.input >= 40f)
        assertTrue(short.composer >= short.input + 130f)
        assertTrue(composerBudget(0f).input >= 40f)
        assertTrue(composerBudget(800f).composer <= 238f)
    }
    @Test fun metadataLoadingDoesNotImplyCodingTaskBusy() {
        val state = AppState(metadataLoading = true)
        assertTrue(state.metadataLoading)
        assertFalse(state.busy)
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
