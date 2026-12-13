package app.codingsachet

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import app.codingsachet.core.ConnectionIndicatorState
import org.junit.Rule
import org.junit.Test

class ConnectionIndicatorTest {
    @get:Rule val compose = createComposeRule()
    @Test fun statusHasOnlyAccessibleLabelAndOpensDiagnostics() {
        var clicks = 0
        compose.setContent { ConnectionIndicator(ConnectionIndicatorState.Connected) { clicks++ } }
        compose.onNodeWithText("Ready").assertDoesNotExist()
        compose.onNodeWithContentDescription("Koneksi server terhubung").assertWidthIsAtLeast(48.dp).performClick()
        compose.runOnIdle { org.junit.Assert.assertEquals(1, clicks) }
    }
}
