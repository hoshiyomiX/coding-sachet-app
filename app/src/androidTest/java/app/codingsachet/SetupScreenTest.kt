package app.codingsachet

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class SetupScreenTest {
    @get:Rule val compose = createComposeRule()

    @Test fun progressPanelHasRangeAndNoClickActions() {
        val ui = mutableStateOf(SetupPresentation("Menyiapkan berkas", null, .62f, true, false, true))
        compose.setContent { RuntimeSetupPanel(ui.value) }
        compose.onNode(SemanticsMatcher.expectValue(
            SemanticsProperties.ProgressBarRangeInfo, ProgressBarRangeInfo(.62f, 0f..1f),
        )).assertExists()
        compose.onAllNodes(hasClickAction(), useUnmergedTree = true).assertCountEquals(0)
        compose.runOnIdle { ui.value = ui.value.copy(title = "Pemasangan runtime gagal", detail = "Ruang tidak cukup", active = false, retryable = true) }
        compose.onAllNodesWithText("Ruang tidak cukup").assertCountEquals(1)
        compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo)).assertDoesNotExist()
        compose.onAllNodes(hasClickAction(), useUnmergedTree = true).assertCountEquals(0)
    }

    @Test fun retryActionBelongsToSetupPage() {
        var retries = 0
        val ui = SetupPresentation("Pemasangan dibatalkan", null, null, false, true, true)
        compose.setContent {
            Column(Modifier.runtimeRetryPull(ui.retryable) { retries++ }) { RuntimeSetupPanel(ui) }
        }
        val actions = compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.CustomActions))
            .fetchSemanticsNode().config[SemanticsActions.CustomActions]
        compose.runOnIdle {
            actions.single { it.label == "Coba lagi pemasangan" }.action()
            assertEquals(1, retries)
        }
    }
}
