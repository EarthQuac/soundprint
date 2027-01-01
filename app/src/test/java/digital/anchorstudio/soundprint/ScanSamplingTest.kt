package digital.anchorstudio.soundprint

import org.junit.Assert.*
import org.junit.Test

class ScanSamplingTest {
    @Test fun exactFourMinuteSamplesAndGapChecks() {
        val mood = ScanSampling.mood(240_000)
        val twin = ScanSampling.twin(240_000)
        assertEquals(listOf(20L, 60L, 120L, 190L), mood.initial.map { it.start / 1000 })
        assertEquals(listOf(90L, 155L), mood.extra.map { it.start / 1000 })
        assertEquals(listOf(20L, 65L, 110L, 155L, 200L), twin.initial.map { it.start / 1000 })
        assertEquals(2, twin.extra.size)
        assertEquals(80_000L, mood.initial.sumOf { it.length })
        assertEquals(50_000L, twin.initial.sumOf { it.length })
    }

    @Test fun scalesToMixesWithoutOverlapOrUnboundedAudio() {
        val minutes = listOf(1, 2, 3, 4, 5, 10, 20, 60)
        assertEquals(listOf(2, 3, 4, 4, 5, 7, 10, 15), minutes.map { ScanSampling.mood(it * 60_000L).initial.size })
        assertEquals(listOf(2, 3, 4, 5, 5, 7, 9, 12), minutes.map { ScanSampling.twin(it * 60_000L).initial.size })
        for (duration in (1L..4_000_000L step 997) + listOf(20_000L, 40_000L, 43_200_000L)) {
            for (plan in listOf(ScanSampling.mood(duration), ScanSampling.twin(duration))) {
                val all = (plan.initial + plan.extra).sortedBy { it.start }
                assertTrue(all.all { it.start >= 0 && it.end <= duration && it.length > 0 })
                assertTrue(all.zipWithNext().all { it.first.end <= it.second.start })
                assertTrue(all.size <= 23)
            }
        }
        assertEquals(20_000L, ScanSampling.mood(0).initial.single().length)
        assertEquals(10_000L, ScanSampling.twin(0).initial.single().length)
    }

    @Test fun probeWeakAmbiguousMissingAndPossiblyInstrumentalSections() {
        val strong = ClapAnalysisResult(mapOf("party" to .70f), floatArrayOf(1f),
            ClapTrackEvidence(.01f, .02f, .95f))
        assertFalse(ScanSampling.uncertainMood(strong, false))
        assertTrue(ScanSampling.uncertainMood(strong, true))
        assertTrue(ScanSampling.uncertainMood(strong.copy(scores = emptyMap()), false))
        assertTrue(ScanSampling.uncertainMood(strong.copy(scores = mapOf("party" to .61f)), false))
        assertTrue(ScanSampling.uncertainMood(strong.copy(scores = strong.scores + ("hype" to .698f)), false))
        assertTrue(ScanSampling.uncertainMood(strong.copy(evidence = ClapTrackEvidence(-.03f, -.01f, .95f)), false))
        assertTrue(ScanSampling.uncertainMood(strong.copy(evidence = ClapTrackEvidence(.01f, .02f, .7f)), false))
        assertTrue(weakTwinSignal(ByteArray(200 * 24) { 128.toByte() }))
        assertFalse(weakTwinSignal(ByteArray(200 * 24) { (it % 251).toByte() }))
    }
}
