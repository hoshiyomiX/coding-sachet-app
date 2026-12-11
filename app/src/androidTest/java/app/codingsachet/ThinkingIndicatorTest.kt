package app.codingsachet

import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import app.codingsachet.core.*
import org.junit.Rule
import org.junit.Test

class ThinkingIndicatorTest {
    @get:Rule val compose = createComposeRule()
    @Test fun summaryIsOptionalSeparateAndClearsOnIdle() {
        var progress by mutableStateOf(TurnProgress(TurnPhase.Waiting))
        compose.setContent { ThinkingIndicator(progress) }
        compose.onNodeWithText("Menunggu respons…").assertExists()
        compose.onNodeWithText("Ringkasan").assertDoesNotExist()
        compose.runOnIdle { progress = TurnProgress(TurnPhase.Thinking, "Provided summary") }
        compose.onNodeWithText("Berpikir…").assertExists()
        compose.onNodeWithText("Provided summary").assertDoesNotExist()
        compose.onNodeWithText("Ringkasan").performClick()
        compose.onNodeWithText("Provided summary").assertExists()
        compose.runOnIdle { progress = progress.copy(phase = TurnPhase.Answering) }
        compose.onNodeWithText("Menjawab…").assertExists()
        compose.onNodeWithText("Provided summary").assertExists()
        compose.runOnIdle { progress = TurnProgress() }
        compose.onNodeWithText("Provided summary").assertDoesNotExist()
        compose.onNodeWithText("Menjawab…").assertDoesNotExist()
        compose.runOnIdle { progress = TurnProgress(TurnPhase.Thinking, "Next turn") }
        compose.onNodeWithText("Next turn").assertDoesNotExist()
    }
}
