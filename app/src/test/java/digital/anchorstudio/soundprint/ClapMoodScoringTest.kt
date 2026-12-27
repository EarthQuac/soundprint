package digital.anchorstudio.soundprint

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ClapMoodScoringTest {
    @Test fun strongVocalsAndNegativeValenceKeepAnEnergeticBreakupSongOutOfFocusAndFeelGood() {
        val raw = listOf("feel_good" to .21f, "sad_melancholy" to .23f, "focus" to .21f, "hype" to .14f)
        val scores = ClapMoodScoring.classify(raw, .14f, ClapDimensions(.04f, -.025f, .05f))
        assertEquals(setOf("sad_melancholy"), scores.keys)
    }

    @Test fun cheerfulInstrumentalGrooveCanBeFocusAndFeelGoodWithoutBecomingHype() {
        val raw = listOf("focus" to .265f, "feel_good" to .234f, "after_work" to .236f, "hype" to .12f)
        val scores = ClapMoodScoring.classify(raw, .20f, ClapDimensions(-.06f, .017f, -.026f))
        assertEquals(setOf("focus", "feel_good"), scores.keys)
    }

    @Test fun controlsWinBeforeAnyDimensionCanBoostANoiseWindow() {
        val raw = listOf("focus" to .247f, "feel_good" to .235f)
        assertTrue(ClapMoodScoring.classify(raw, .25f, ClapDimensions(1f, 1f, -1f)).isEmpty())
    }

    @Test fun energyOnlyAdjustsHypeAndNeutralEvidenceLeavesEveryLabelAlone() {
        val energetic = ClapDimensions(1f, 0f, 0f)
        val neutral = ClapDimensions(0f, 0f, 0f)
        for (mood in SoundprintMood.entries) {
            assertEquals(.20f, neutral.adjust(mood.id, .20f), .00001f)
            val expected = if (mood == SoundprintMood.HYPE) .215f else .20f
            assertEquals(expected, energetic.adjust(mood.id, .20f), .00001f)
        }
    }

    @Test fun nonMusicMustLoseBeforeAssigningAnyOfTheSeventeenLabels() {
        SoundprintMood.entries.forEach { mood ->
            val candidates = listOf(mood.id to .25f, "other" to .21f, "broken" to 1.1f)
            assertTrue(ClapMoodScoring.storeAboveThreshold(candidates, .20f, .26f).isEmpty())
            assertTrue(ClapMoodScoring.storeAboveThreshold(candidates, .20f, .25f).isEmpty())
            assertEquals(setOf(mood.id), ClapMoodScoring.storeAboveThreshold(candidates, .20f, .22f).keys)
            assertEquals(setOf(mood.id, "other"), ClapMoodScoring.storeAboveThreshold(candidates, .20f, .15f).keys)
        }
    }

    @Test fun storesEveryCredibleMatchAcrossExactlySeventeenCuratedChoices() {
        val matches = SoundprintMood.entries.mapIndexed { index, mood ->
            mood.id to (0.42f - index * 0.001f)
        }
        val stored = ClapMoodScoring.storeAboveThreshold(matches, CLAP_MOOD_CONFIDENCE_THRESHOLD)
        assertEquals(17, SoundprintMood.entries.size)
        assertEquals(SoundprintMood.entries.size, stored.size)
        assertTrue(stored.containsKey("work_out"))
        assertTrue(stored.containsKey("road_trip"))
        assertTrue(stored.containsKey("peaceful"))
        assertTrue(stored.containsKey("sad_melancholy"))
        assertTrue(stored.containsKey("party"))
        assertTrue(stored.containsKey("hype"))
        assertEquals(0.42f - SoundprintMood.entries.indexOf(SoundprintMood.HYPE) * 0.001f,
            stored.getValue("hype") * 2f - 1f, 0.00001f)
    }

    @Test fun appliesThresholdIndependentlyAndRejectsInvalidSimilarities() {
        val stored = ClapMoodScoring.storeAboveThreshold(
            listOf("workout" to 0.55f, "intense" to 0.24f, "chill" to 0.19f,
                "invalid" to Float.NaN, "infinite" to Float.POSITIVE_INFINITY),
            0.20f
        )
        assertEquals(setOf("workout", "intense"), stored.keys)
        assertEquals(0.775f, stored.getValue("workout"), 0.00001f)
        assertEquals(0.62f, stored.getValue("intense"), 0.00001f)
        assertFalse(stored.containsKey("chill"))
    }

    @Test fun profileSimilarityConvertsPersistedScoreBackToCosine() {
        val profile = ClapMoodProfile("track", 1L, 2L, CLAP_PROFILE_VERSION, 3L,
            mapOf("work_out" to 0.80f))
        assertEquals(0.60f, profile.similarity(SoundprintMood.WORK_OUT)!!, 0.00001f)
        assertEquals(null, profile.similarity(SoundprintMood.FEEL_GOOD))
    }

    @Test fun instrumentalFilterUsesOnlyTheCuratedFocusDescription() {
        val profile = ClapMoodProfile("track", 1L, 2L, CLAP_PROFILE_VERSION, 3L,
            mapOf("focus" to 0.80f, "work_out" to 0.95f))
        assertEquals(0.60f, clapMoodMatchScore(profile, null, "instrumental")!!, 0.00001f)
    }

    @Test fun legacyMoodRequiresAtLeastOneCredibleMappedCuratedChoice() {
        val profile = ClapMoodProfile("track", 1L, 2L, CLAP_PROFILE_VERSION, 3L,
            mapOf("focus" to 0.58f, "work_out" to 0.95f))
        assertEquals(null, clapMoodMatchScore(profile, null, "instrumental"))
    }

    @Test fun manualCorrectionsOverrideExactAndLegacyMoodMatching() {
        val profile = ClapMoodProfile("track", 1L, 2L, CLAP_PROFILE_VERSION, 3L,
            mapOf("work_out" to 0.95f))
        assertEquals(1f, clapMoodMatchScore(profile, "focus", "instrumental")!!)
        assertEquals(null, clapMoodMatchScore(profile, "focus", "workout"))
        assertEquals(1f, clapMoodMatchScore(profile, "work_out", "work_out")!!)
    }
}
