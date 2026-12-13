package app.codingsachet

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Test

class AgentAccentTest {
    @Test fun paletteFollowsAcceptedModeAndTheme() {
        assertEquals(Color(0xFFC2410C), agentAccent("plan", true))
        assertEquals(Color(0xFFFB923C), agentAccent("plan", false))
        for (mode in listOf(null, "default", "other")) {
            assertEquals(Color(0xFF1762C4), agentAccent(mode, true))
            assertEquals(Color(0xFF60A5FA), agentAccent(mode, false))
        }
    }
}
