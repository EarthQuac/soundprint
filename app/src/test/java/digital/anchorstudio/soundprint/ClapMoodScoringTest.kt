package digital.anchorstudio.soundprint

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ClapMoodScoringTest {
    @Test fun retainsEveryCredibleMoodInsteadOfOnlyTheTopThree() {
        val matches = SoundprintMood.entries.mapIndexed { index, mood ->
            mood.id to (0.42f - index * 0.001f)
        }
        val stored = ClapMoodScoring.storeAboveThreshold(matches, CLAP_MOOD_CONFIDENCE_THRESHOLD)
        assertEquals("Every one of the 36 credible moods must survive classification.",
            SoundprintMood.entries.size, stored.size)
        assertTrue(stored.containsKey("gym_beast_mode"))
        assertTrue(stored.containsKey("heavy_and_aggressive"))
        assertTrue(stored.getValue("gym_beast_mode") > stored.getValue("heavy_and_aggressive"))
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
            mapOf("gym_beast_mode" to 0.80f))
        assertEquals(0.60f, profile.similarity(SoundprintMood.GYM_BEAST_MODE)!!, 0.00001f)
        assertEquals(null, profile.similarity(SoundprintMood.HEAVY_AND_AGGRESSIVE))
    }

    @Test fun legacyInstrumentalAggregatesAllCredibleClapVibes() {
        val profile = ClapMoodProfile("track", 1L, 2L, CLAP_PROFILE_VERSION, 3L, mapOf(
            "deep_focus" to 0.70f,
            "code_and_grind" to 0.72f,
            "pure_instrumental" to 0.80f,
            "classical_and_piano" to 0.75f,
            "ambient_drift" to 0.68f,
            "gym_beast_mode" to 0.95f
        ))
        val score = clapMoodMatchScore(profile, null, "instrumental")
        assertEquals(0.60f, score!!, 0.00001f)
    }

    @Test fun legacyMoodRequiresAtLeastOneCredibleMappedVibe() {
        val profile = ClapMoodProfile("track", 1L, 2L, CLAP_PROFILE_VERSION, 3L,
            mapOf("pure_instrumental" to 0.58f, "gym_beast_mode" to 0.95f))
        assertEquals(null, clapMoodMatchScore(profile, null, "instrumental"))
    }

    @Test fun manualCorrectionsOverrideBothExactAndLegacyMoodMatching() {
        val profile = ClapMoodProfile("track", 1L, 2L, CLAP_PROFILE_VERSION, 3L,
            mapOf("gym_beast_mode" to 0.95f))
        assertEquals(1f, clapMoodMatchScore(profile, "ambient_drift", "instrumental")!!)
        assertEquals(null, clapMoodMatchScore(profile, "ambient_drift", "workout"))
        assertEquals(1f, clapMoodMatchScore(profile, "gym_beast_mode", "gym_beast_mode")!!)
    }
}
