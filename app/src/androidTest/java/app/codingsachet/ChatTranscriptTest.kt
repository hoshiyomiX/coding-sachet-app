package app.codingsachet

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import app.codingsachet.core.*
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class ChatTranscriptTest {
    @get:Rule val compose = createComposeRule()

    @Test fun tokenAccountingStaysHiddenWhileCompactionRemainsVisible() {
        compose.setContent {
            SessionTranscriptStatus(ChatSession("session", "project", contextUsage = ContextUsage("thread", "turn", 100, 200, 1000),
                compaction = CompactionState("running", true)))
        }
        compose.onNodeWithText("Compact otomatis · running").assertExists()
        for (label in listOf("Request terakhir", "total sesi", "jendela model")) {
            compose.onNodeWithText(label, substring = true, ignoreCase = true).assertDoesNotExist()
        }
    }

    @Test fun progressMovesFromWaitingToActiveAnswerAndDisappearsWhenIdle() {
        var progress by mutableStateOf(TurnProgress(TurnPhase.Waiting))
        var messages by mutableStateOf(emptyList<Message>())
        compose.setContent {
            Column {
                messages.forEach { message ->
                    AssistantResponse(message, "active", progress) { Label(message.text) }
                }
                PendingResponseStatus(messages, "active", progress)
                Label("Composer")
            }
        }
        compose.onAllNodesWithText("Menunggu respons…").assertCountEquals(1)
        compose.runOnIdle { messages = listOf(Message("assistant", "Jawaban", localId = "active")) }
        for ((phase, label) in listOf(TurnPhase.Thinking to "Berpikir…", TurnPhase.Working to "Sedang bekerja…", TurnPhase.Answering to "Menjawab…")) {
            compose.runOnIdle { progress = TurnProgress(phase) }
            compose.onAllNodesWithText(label).assertCountEquals(1)
            val status = compose.onNodeWithText(label).fetchSemanticsNode().boundsInRoot
            val answer = compose.onNodeWithText("Jawaban").fetchSemanticsNode().boundsInRoot
            assertTrue(status.bottom <= answer.top)
        }
        compose.runOnIdle { progress = TurnProgress() }
        compose.onNodeWithText("Menjawab…").assertDoesNotExist()
    }

    @Test fun oldAnswerDoesNotOwnNewProgress() {
        compose.setContent {
            Column {
                AssistantResponse(Message("assistant", "Lama", localId = "old"), "new", TurnProgress(TurnPhase.Working)) { Label("Lama") }
                PendingResponseStatus(emptyList(), "new", TurnProgress(TurnPhase.Working))
            }
        }
        val old = compose.onNodeWithText("Lama").fetchSemanticsNode().boundsInRoot
        val status = compose.onNodeWithText("Sedang bekerja…").fetchSemanticsNode().boundsInRoot
        assertTrue(old.bottom <= status.top)
    }
}
