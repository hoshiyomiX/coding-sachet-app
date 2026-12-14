package app.codingsachet

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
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

    @Test fun retryRequiresAnOverThresholdPullAndRelease() {
        var retries = 0
        compose.setContent {
            Column(Modifier.fillMaxWidth().height(220.dp).testTag("setup-scroll")
                .runtimeRetryPull(true) { retries++ }.verticalScroll(rememberScrollState())) {
                Spacer(Modifier.height(440.dp))
            }
        }
        val scroll = compose.onNodeWithTag("setup-scroll")
        scroll.performTouchInput {
            down(topCenter + Offset(0f, 16.dp.toPx()))
            moveBy(Offset(0f, 32.dp.toPx()))
            up()
        }
        compose.runOnIdle { assertEquals(0, retries) }
        scroll.performTouchInput {
            down(topCenter + Offset(0f, 16.dp.toPx()))
            moveBy(Offset(0f, 56.dp.toPx()))
            moveBy(Offset(0f, 56.dp.toPx()))
            cancel()
        }
        compose.runOnIdle { assertEquals(0, retries) }
        scroll.performTouchInput {
            down(topCenter + Offset(0f, 16.dp.toPx()))
            moveBy(Offset(0f, 56.dp.toPx()))
            moveBy(Offset(0f, 56.dp.toPx()))
            up()
        }
        compose.runOnIdle { assertEquals(1, retries) }
    }
}
