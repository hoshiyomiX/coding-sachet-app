package app.codingsachet

import app.codingsachet.core.AppState
import app.codingsachet.core.RuntimeSetupProgress
import app.codingsachet.core.RuntimeSetupStage
import app.codingsachet.core.StartupIssue
import kotlin.test.*

class SetupPresentationTest {
    @Test fun onlyAcquisitionHasDeterminateProgress() {
        for (stage in RuntimeSetupStage.entries) {
            val state = AppState(loading = false, runtimeSetup = RuntimeSetupProgress(
                stage, "rootfs.bin", 50, 100, "Ruang kosong kurang"),
                runtimeSetupActive = stage.ordinal < RuntimeSetupStage.Ready.ordinal)
            val ui = setupPresentation(state, minimal = true)
            assertTrue(ui.title.isNotBlank(), stage.name)
            assertEquals(if (stage == RuntimeSetupStage.Acquiring) 0.5f else null, ui.fraction, stage.name)
            assertEquals(state.runtimeSetupActive, ui.active, stage.name)
            assertEquals(stage in setOf(RuntimeSetupStage.Failed, RuntimeSetupStage.Cancelled), ui.retryable, stage.name)
            assertEquals(stage != RuntimeSetupStage.Ready, ui.showInChat, stage.name)
            assertFalse(ui.title.contains("rootfs.bin"), stage.name)
        }
    }

    @Test fun startupBlockDisablesInstallationRetry() {
        val state = AppState(loading = false, startupIssue = StartupIssue.RuntimeAccess,
            runtimeSetup = RuntimeSetupProgress(RuntimeSetupStage.Failed))
        assertFalse(setupPresentation(state, minimal = false).retryable)
    }
}
