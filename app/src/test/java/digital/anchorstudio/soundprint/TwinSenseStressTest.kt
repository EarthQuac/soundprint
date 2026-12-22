package digital.anchorstudio.soundprint

import org.junit.Test

class TwinSenseStressTest {
    @Test fun tenThousandTracks() = TwinSenseStress.stress(10_000)
    @Test fun fiftyThousandTracks() = TwinSenseStress.stress(50_000)
    @Test fun deduplicatesOverlappingSourcesAndChecksCancellation() = TwinSenseStress.overlap()
    @Test fun componentPagesSurviveEviction() = TwinSenseStress.spill()
}
