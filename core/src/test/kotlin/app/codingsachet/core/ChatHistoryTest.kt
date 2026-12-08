package app.codingsachet.core

import java.nio.file.Files
import kotlinx.serialization.json.Json
import kotlin.test.*

class ChatHistoryTest {
    @Test fun legacySessionsRemainReadableAndCannotGuessTurnIdentity() {
        val session = Json.decodeFromString<ChatSession>("""{"id":"old","project":"demo","threadId":"t","messages":[{"role":"user","text":"hello"}]}""")
        assertEquals("hello", chatTitle(session))
        assertFalse(session.pinned)
        assertFalse(session.archived)
        assertNotNull(editUnavailableReason(session, 0))
    }

    @Test fun metadataWritesDoNotPromoteOldChatsAboveRecentActivity() {
        val dir = Files.createTempDirectory("chat-history").toFile()
        try {
            val store = SessionStore(dir)
            store.save(ChatSession("old", "demo", lastActivityAt = 10))
            store.save(ChatSession("recent", "demo", lastActivityAt = 20))
            store.save(ChatSession("old", "demo", title = "Renamed", lastActivityAt = 10))
            assertEquals(listOf("recent", "old"), store.history().map { it.id })
            store.save(store.history().last().copy(pinned = true))
            assertEquals(listOf("old", "recent"), orderedHistory(store.history()).map { it.id })
            store.save(store.history().first().copy(archived = true))
            assertEquals(listOf("old"), orderedHistory(store.history(), archived = false).map { it.id })
            assertEquals(listOf("recent"), orderedHistory(store.history(), archived = true).map { it.id })
        } finally { dir.deleteRecursively() }
    }

    @Test fun onlyCompletedUserTurnsBelongingToThisThreadAreEditable() {
        val message = Message("user", "change", nativeTurnId = "turn", nativeThreadId = "thread", turnCompleted = true)
        val session = ChatSession("chat", "demo", threadId = "thread", messages = listOf(message))
        assertNull(editUnavailableReason(session, 0))
        assertNotNull(editUnavailableReason(session.copy(threadId = "other"), 0))
        assertNotNull(editUnavailableReason(session.copy(messages = listOf(message.copy(turnCompleted = false))), 0))
        assertNotNull(editUnavailableReason(session.copy(messages = listOf(message.copy(role = "assistant"))), 0))
        assertNotNull(editUnavailableReason(session.copy(archived = true), 0))
        assertNotNull(editUnavailableReason(session, 99))
    }

    @Test fun clipboardUsesDisplayedTextAndRejectsOversizedUnicodeWithoutPartialCopy() {
        assertEquals("Title\n\nhello world\n\nval x = 1", displayedMessageText("# Title\n\nhello `world`\n\n```kotlin\nval x = 1\n```"))
        assertEquals("😀", clipboardText("😀"))
        assertNull(clipboardText("😀".repeat(40_000)))
        assertNull(clipboardText(""))
    }
}
