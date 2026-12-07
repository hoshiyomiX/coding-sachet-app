package app.codingsachet.core

import kotlin.test.*

class ChatPresentationTest {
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
