package app.codingsachet

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class StreamingReplyTest {
    @get:Rule val compose = createComposeRule()

    @Test fun eachChunkIsVisibleBeforeHarnessReleasesNextChunkOrFinalEvenWhileParseIsDelayed() {
        var text by mutableStateOf("first")
        var partial by mutableStateOf(true)
        val observed = mutableListOf<Long>()
        compose.mainClock.autoAdvance = false
        compose.setContent { RichMarkdownMessage(text, partial) }
        compose.mainClock.advanceTimeByFrame()
        compose.onNodeWithText("first").assertIsDisplayed()
        observed += System.nanoTime()
        compose.runOnIdle { text += " second" }
        compose.mainClock.advanceTimeByFrame()
        compose.onNodeWithText("first second").assertIsDisplayed()
        assertTrue(partial)
        observed += System.nanoTime()
        compose.runOnIdle { repeat(100) { text += "!" } }
        compose.mainClock.advanceTimeByFrame()
        compose.onNodeWithText("first second" + "!".repeat(100)).assertIsDisplayed()
        compose.runOnIdle { partial = false }
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        compose.onNodeWithText("first second" + "!".repeat(100)).assertIsDisplayed()
        compose.onNodeWithText("Salin").assertExists()
        assertTrue(observed[0] <= observed[1])
    }

    @Test fun longUnfinishedCodeFollowsTailAndManualPageSurvivesMoreTextAndFinalParse() {
        var text by mutableStateOf("```kotlin\n" + "x".repeat(17_000) + "TAIL_ONE")
        var partial by mutableStateOf(true)
        var following by mutableStateOf(true)
        compose.setContent { Column(Modifier.fillMaxSize()) { RichMarkdownMessage(text, partial, following) { following = it } } }
        compose.onNodeWithText("TAIL_ONE", substring = true).assertExists()
        compose.onNodeWithText("Sebelumnya").performClick()
        compose.runOnIdle { assertFalse(following); text += "TAIL_TWO" }
        compose.onNodeWithText("TAIL_TWO", substring = true).assertDoesNotExist()
        compose.runOnIdle { partial = false; text += "\n```" }
        compose.waitForIdle()
        compose.onNodeWithText("TAIL_TWO", substring = true).assertDoesNotExist()
        compose.onAllNodesWithText("Berikutnya", substring = true).onFirst().performClick()
        compose.onNodeWithText("TAIL_TWO", substring = true).assertExists()
    }
}
