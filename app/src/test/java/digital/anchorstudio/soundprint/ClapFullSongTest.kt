package digital.anchorstudio.soundprint

import org.junit.Assert.*
import org.junit.Test

class ClapFullSongTest {
    @Test fun onlySuspectEdgesAgainstEstablishedMusicLoseWeight() {
        fun section(edge: Boolean, level: Float, music: Float, noise: Float) =
            ClapSectionWeight(edge, floatArrayOf(-level, level), music, noise)
        val body = section(false, .4f, .26f, .13f)
        val weak = section(true, .04f, .17f, .16f)
        fun count(window: ClapSectionWeight, interior: List<ClapSectionWeight> = listOf(body, body)) =
            window.effectiveSamples(640000, ClapSectionWeight.reference(interior + window,
                CLAP_MOOD_CONFIDENCE_THRESHOLD), CLAP_MOOD_CONFIDENCE_THRESHOLD)
        assertEquals(64000, count(weak))
        assertEquals(64000, count(section(true, .4f, .17f, .24f)))
        assertEquals(640000, count(section(true, .04f, .24f, .12f)))
        assertEquals(640000, count(section(false, .01f, .14f, .24f)))
        assertEquals(640000, count(section(true, .4f, .17f, .16f)))
        assertEquals(640000, count(weak, listOf(body)))
        assertEquals(640000, count(weak, emptyList()))
        assertNotEquals(ClapCacheVersions(audioRevision = 2).audio, CLAP_MODEL_VERSION)
        assertEquals(.20f, CLAP_MOOD_CONFIDENCE_THRESHOLD, 0f)
    }

    @Test fun reducedMoodWeightNeverReducesVocalEvidence() {
        val pool = ClapTrackAccumulator()
        pool.add(floatArrayOf(1f, 0f), 640000, -.05f)
        pool.add(floatArrayOf(0f, 1f), 640000, .03f, 64000)
        assertEquals(.1f, pool.embedding()[1] / pool.embedding()[0], .000001f)
        assertEquals(-.01f, pool.evidence().meanVocals, .000001f)
        assertEquals(.03f, pool.evidence().peakVocals, .000001f)
        assertNull(pool.evidence().copy(instrumentalMatch = true).instrumentalScore())
    }

    @Test fun streamKeepsResamplingPhaseAndFinalFractionAcrossWindows() {
        for (rate in listOf(8_000, 44_100, 48_000)) {
            val lengths = mutableListOf<Int>()
            var offset = 0
            val pcm = ClapWindowSamples { samples ->
                lengths += samples.size
                samples.forEachIndexed { i, value ->
                    val position = (offset + i).toLong() * rate / 32_000.0
                    val left = position.toInt()
                    val mix = (position - left).toFloat()
                    val a = (left % 37) / 37f
                    val b = (minOf(left + 1, rate * 81 / 2 - 1) % 37) / 37f
                    if (kotlin.math.abs(value - (a + (b - a) * mix)) > 1e-6f) fail("Discontinuity at ${offset + i}")
                }
                offset += samples.size
            }
            repeat(rate * 81 / 2) { pcm.add((it % 37) / 37f, rate) }
            pcm.finish()
            assertEquals(listOf(640_000, 640_000, 16_000), lengths)
        }
    }

    @Test fun exactBoundaryHasNoPhantomWindow() {
        val lengths = mutableListOf<Int>()
        val pcm = ClapWindowSamples { lengths += it.size }
        repeat(2 * 640_000) { pcm.add(1f, 32_000) }
        pcm.finish()
        assertEquals(listOf(640_000, 640_000), lengths)
    }

    @Test fun poolingWeightsRealDurationAndOneVocalTailVetoesTheTrack() {
        val track = ClapTrackAccumulator()
        track.add(floatArrayOf(1f, 0f), 640_000, -.05f)
        track.add(floatArrayOf(0f, 1f), 32_000, .06f)
        val embedding = track.embedding()
        assertEquals(.05f, embedding[1] / embedding[0], 1e-6f)
        assertTrue(track.evidence().meanVocals < -.04f)
        assertEquals(.06f, track.evidence().peakVocals, 1e-6f)
        assertNull(track.evidence().copy(instrumentalMatch = true).instrumentalScore())
    }

    @Test fun vocalsAnywhereOverrideSilenceAndInstrumentalSections() {
        for (index in 0..2) {
            val track = ClapTrackAccumulator()
            repeat(3) { track.add(floatArrayOf(1f), 640_000, if (it == index) .05f else -.06f) }
            assertNull(track.evidence().copy(instrumentalMatch = true).instrumentalScore())
        }
        assertThrows(IllegalArgumentException::class.java) { ClapTrackAccumulator().embedding() }
    }

    @Test fun normalizationDoesNotPromoteWeakSecondaryMoodsAcrossTheSeventeenPrompts() {
        val track = ClapTrackAccumulator()
        track.add(floatArrayOf(1f, 0f), 32_000, -.02f)
        track.add(floatArrayOf(0f, 1f), 32_000, -.02f)
        val norm = track.evidence().meanNorm
        assertEquals(kotlin.math.sqrt(.5f), norm, .00001f)
        for (mood in SoundprintMood.entries) {
            val raw = SoundprintMood.entries.map { it.id to if (it == mood) .31f else .25f }
            val scores = ClapMoodScoring.classify(raw, .10f, ClapDimensions(0f, 0f, 0f), norm)
            assertEquals(setOf(mood.id), scores.keys)
        }
    }

    @Test fun instrumentalEvidenceIsIndependentOfMoodAndConservativeWhenUncertain() {
        val profile = ClapMoodProfile("song", 1, 2, CLAP_PROFILE_VERSION, 3,
            mapOf("party" to .84f), ClapTrackEvidence(-.03f, -.01f, .98f, true))
        assertTrue(clapSoundsInstrumental(profile))
        assertNotNull(clapMoodMatchScore(profile, setOf("sad_melancholy"), "instrumental"))
        assertNull(clapMoodMatchScore(profile, setOf("sad_melancholy"), "party"))
        assertEquals(1f, clapMoodMatchScore(profile, setOf("sad_melancholy"), "sad_melancholy")!!)
        assertFalse(clapSoundsInstrumental(profile.copy(evidence = ClapTrackEvidence(0f, 0f, 1f, true))))
        assertFalse(clapSoundsInstrumental(profile.copy(evidence = ClapTrackEvidence(-.03f, .05f, .95f, true))))
        assertFalse(clapSoundsInstrumental(profile.copy(modelVersion = "old")))
        assertTrue(clapSoundsInstrumental(profile.copy(scores = emptyMap())))
        assertFalse(clapSoundsInstrumental(profile.copy(evidence = ClapTrackEvidence(-.03f, -.01f, .98f))))
    }
}
