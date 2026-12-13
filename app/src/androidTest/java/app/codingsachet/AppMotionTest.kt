package app.codingsachet

import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import org.junit.Rule
import org.junit.Test
import org.junit.Assert.*

class AppMotionTest {
    @get:Rule val compose = createComposeRule()
    @Test fun closedDrawerRemovesItsInteractiveContent() {
        var open by mutableStateOf(true)
        compose.setContent { MotionDrawer(open, { open = false }) { Label("Drawer content") } }
        compose.onNodeWithText("Drawer content").assertExists()
        compose.onNodeWithContentDescription("Tutup navigasi").performClick()
        compose.onNodeWithText("Drawer content").assertDoesNotExist()
    }
    @Test fun closingDrawerRetainsVisualContentUntilExitCompletes() {
        var open by mutableStateOf(true)
        var disposed = false
        compose.setContent { MotionDrawer(open, { open = false }) {
            DisposableEffect(Unit) { onDispose { disposed = true } }
            Label("Outgoing drawer")
        } }
        compose.mainClock.autoAdvance = false
        compose.runOnIdle { open = false }
        compose.mainClock.advanceTimeByFrame()
        compose.runOnIdle { assertFalse(disposed) }
        compose.onNodeWithText("Outgoing drawer").assertDoesNotExist()
        compose.mainClock.advanceTimeBy(300)
        compose.runOnIdle { assertTrue(disposed) }
    }
}
