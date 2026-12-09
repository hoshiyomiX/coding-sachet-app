package app.codingsachet

import java.io.File
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ChatLayoutSourceTest {
    @Test fun composerScrollsOnlyThePromptAndHasNoWeightedScrollablePanel() {
        val source = File("src/main/java/app/codingsachet/ChatScreen.kt").readText()
        val composer = source.substringAfter("@Composable private fun Composer")
            .substringBefore("\n    menu?.let")

        assertFalse(Regex("Column\\([^\\n]*\\.verticalScroll").containsMatchIn(composer))
        assertFalse(Regex("Column\\([^\\n]*\\.weight\\(1f").containsMatchIn(composer))
        assertTrue(composer.contains("val promptScroll = rememberScrollState()"))
        assertTrue(composer.contains(".verticalScroll(promptScroll)"))
    }
}
