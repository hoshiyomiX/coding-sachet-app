package app.codingsachet.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class RuntimeSetupProgressTest {
    @Test fun fractionOnlyWhenKnown() {
        assertEquals(0.5f, RuntimeSetupProgress(RuntimeSetupStage.Acquiring, bytesDone = 50, totalBytes = 100).acquisitionFraction())
        assertNull(RuntimeSetupProgress(RuntimeSetupStage.Acquiring).acquisitionFraction())
        for (stage in RuntimeSetupStage.entries - RuntimeSetupStage.Acquiring) {
            assertNull(RuntimeSetupProgress(stage, bytesDone = 50, totalBytes = 100).acquisitionFraction())
        }
    }
}
