package app.codingsachet

import androidx.compose.ui.graphics.luminance
import kotlin.test.Test
import kotlin.test.assertTrue

class ChatColorsTest {
    @Test fun linksMeetTextContrastOnAllChatSurfaces() {
        for (colors in listOf(DarkChatColors, LightChatColors)) {
            for (surface in listOf(colors.page, colors.surface, colors.raised)) {
                val (dark, light) = listOf(surface.luminance(), colors.link.luminance()).sorted()
                assertTrue((light + 0.05f) / (dark + 0.05f) >= 4.5f)
            }
        }
    }
}
