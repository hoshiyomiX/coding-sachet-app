package app.codingsachet

import java.io.File
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ChatLayoutSourceTest {
    @Test fun composerScrollsOnlyThePromptAndHasNoWeightedScrollablePanel() {
        val source = File("src/main/java/app/codingsachet/ChatComposer.kt").readText()
        val composer = source.substringAfter("@Composable internal fun ChatComposer")
            .substringBefore("\n    menu?.let")

        assertFalse(Regex("Column\\([^\\n]*\\.verticalScroll").containsMatchIn(composer))
        assertFalse(Regex("Column\\([^\\n]*\\.weight\\(1f").containsMatchIn(composer))
        assertTrue(composer.contains("val promptScroll = rememberScrollState()"))
        assertTrue(composer.contains(".verticalScroll(promptScroll)"))
    }

    @Test fun noticesLiveInTranscriptSoTheyCannotPushComposerOffscreen() {
        val source = File("src/main/java/app/codingsachet/ChatScreen.kt").readText()
        val composer = source.indexOf("        ChatComposer(engine, state")

        assertTrue(source.indexOf("state.error?.let { error -> item(key = \"error\")") in 0 until composer)
        assertTrue(source.indexOf("item(key = \"recovery\")") in 0 until composer)
        assertTrue(source.indexOf("item(key = \"composer-hint\")") in 0 until composer)
        assertFalse(source.contains("item(key = \"composer-edit\")"))
        assertTrue(source.indexOf("onCancelEdit =") > composer)
        assertFalse(source.contains("if (state.error != null) Box(Modifier.widthIn(max = 712.dp)"))
    }

    @Test fun metadataLoadingDoesNotDisableSendControl() {
        val source = File("src/main/java/app/codingsachet/ChatComposer.kt").readText()
        assertTrue(source.contains("val canStopChat = state.busy && !state.runtimeSetupActive"))
        val sendControl = source.substringAfter("IconControl(if (canStopChat)")
            .substringBefore(") {")

        assertFalse(sendControl.contains("metadataLoading"))
    }
}
