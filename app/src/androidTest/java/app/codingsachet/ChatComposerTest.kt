package app.codingsachet

import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class ChatComposerTest {
    @get:Rule val compose = createComposeRule()
    @Test fun tabsUseNativeModeValuesAndRespectDisabledState() {
        var mode by mutableStateOf<String?>(null)
        var enabled by mutableStateOf(true)
        compose.setContent { AgentModeTabs(mode, enabled) { mode = it } }
        compose.onNodeWithText("Build").assertIsSelected()
        compose.onNodeWithText("Plan").performClick().assertIsSelected()
        compose.runOnIdle { assertEquals("plan", mode) }
        compose.onNodeWithText("Build").performClick().assertIsSelected()
        compose.runOnIdle { assertEquals("default", mode); enabled = false }
        compose.onNodeWithText("Plan").assertIsNotEnabled()
        compose.onNodeWithText("Build").assertIsNotEnabled().assertIsSelected()
    }
}
