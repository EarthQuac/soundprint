package digital.anchorstudio.soundprint

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TwinSenseScanProgressTest {
    @Test fun findingsUseIndependentCountsForDuplicatesAndAlternatives() {
        val oneEach = TwinSenseScanResult(emptyList(), 3, 0, 0, matchCount = 2, duplicateCount = 1)
        assertEquals("1 possible duplicate", oneEach.duplicateLabel())
        assertEquals("1 possible alternative", oneEach.alternativeLabel())
        val multiple = oneEach.copy(duplicateCount = 0)
        assertEquals("0 possible duplicates", multiple.duplicateLabel())
        assertEquals("2 possible alternatives", multiple.alternativeLabel())
    }

    @Test fun advancedTrackProgressIncludesLiveDecoderWorkWithoutInflatingCompletedSongCount() {
        assertEquals(312.5, twinSenseScanProgressValue(312, 800, listOf(50, 0)), 0.0001)
        assertEquals(313.0, twinSenseScanProgressValue(312, 800, listOf(100, 0)), 0.0001)
        assertEquals(800.0, twinSenseScanProgressValue(800, 800, listOf(100, 100)), 0.0001)
    }

    @Test fun firstPhaseRemainsCompleteWhileSecondPhaseTracksItsOwnComparisons() {
        val progress = TwinSenseScanProgress(
            scanCompleted = 800,
            scanTotal = 800,
            comparisonCompleted = 312,
            comparisonTotal = 680,
            scanFinished = true,
            comparisonStarted = true,
            advanced = true
        )

        assertTrue(progress.scanFinished)
        assertTrue(progress.comparisonStarted)
        assertFalse(progress.comparisonFinished)
        assertEquals(312, progress.comparisonCompleted)
        assertEquals(680, progress.comparisonTotal)
    }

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
