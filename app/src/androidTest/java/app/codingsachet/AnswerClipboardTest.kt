package app.codingsachet

import android.content.ClipboardManager
import android.content.Context
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class AnswerClipboardTest {
    @get:Rule val compose = createComposeRule()

    @Test fun answerCopyIncludesTheWholeTextAcrossDisplayPages() {
        val answer = "First page\n" + "x".repeat(20_000) + "\nLast page"
        compose.setContent { CopyAction(answer, label = "Salin jawaban") }
        compose.onNodeWithText("Salin jawaban").performClick()
        compose.waitForIdle()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        compose.runOnIdle {
            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            assertEquals(answer, clipboard.primaryClip!!.getItemAt(0).text.toString())
        }
    }

    @Test fun oversizedAnswerCopyIsDisabled() {
        compose.setContent { CopyAction("x".repeat(128 * 1024 + 1), label = "Salin jawaban") }
        compose.onNodeWithText("Salin jawaban · batas 128 KiB").assertIsNotEnabled()
    }
}
