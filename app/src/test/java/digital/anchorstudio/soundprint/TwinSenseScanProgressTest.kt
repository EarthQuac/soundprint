package digital.anchorstudio.soundprint

import org.junit.Assert.assertEquals
import org.junit.Test

class TwinSenseScanProgressTest {
    @Test fun signatureProgressUsesTheWholeLibraryAndNeverExceedsItsStage() {
        assertEquals(0, twinSenseScanPercent(0.0, 800, 0, 75))
        assertEquals(37, twinSenseScanPercent(400.0, 800, 0, 75))
        assertEquals(75, twinSenseScanPercent(800.0, 800, 0, 75))
        assertEquals(75, twinSenseScanPercent(900.0, 800, 0, 75))
    }

    @Test fun advancedAudioProgressStartsAfterSignatureStageAndCapsAtItsBoundary() {
        assertEquals(30, twinSenseScanPercent(0.0, 20, 30, 85))
        assertEquals(57, twinSenseScanPercent(10.0, 20, 30, 85))
        assertEquals(85, twinSenseScanPercent(20.0, 20, 30, 85))
    }

    @Test fun comparisonProgressReachesCompletionOnlyAfterAllCandidates() {
        assertEquals(92, twinSenseScanPercent(0.0, 100, 92, 100))
        assertEquals(96, twinSenseScanPercent(50.0, 100, 92, 100))
        assertEquals(100, twinSenseScanPercent(100.0, 100, 92, 100))
    }
}
