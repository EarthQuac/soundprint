package digital.anchorstudio.soundprint

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.sqrt

class VibeBlenderTest {
    @Test fun blendsVectorsUsingTheRequestedWeightAndNormalizes() {
        val blended = VibeBlender.blendVectors(floatArrayOf(1f, 0f), floatArrayOf(0f, 1f), 0.30f)
        val norm = sqrt(blended.sumOf { it.toDouble() * it.toDouble() }).toFloat()
        assertEquals(0.7f / sqrt(0.7f * 0.7f + 0.3f * 0.3f), blended[0], 0.00001f)
        assertEquals(0.3f / sqrt(0.7f * 0.7f + 0.3f * 0.3f), blended[1], 0.00001f)
        assertEquals(1f, norm, 0.00001f)
    }

    @Test fun zeroAndOneWeightsSelectTheOriginalVectors() {
        assertArrayEquals(floatArrayOf(1f, 0f), VibeBlender.blendVectors(floatArrayOf(1f, 0f), floatArrayOf(0f, 1f), 0f), 0.00001f)
        assertArrayEquals(floatArrayOf(0f, 1f), VibeBlender.blendVectors(floatArrayOf(1f, 0f), floatArrayOf(0f, 1f), 1f), 0.00001f)
    }

    @Test fun rejectsMismatchedDimensionsAndNonFiniteWeights() {
        assertThrows(IllegalArgumentException::class.java) {
            VibeBlender.blendVectors(floatArrayOf(1f), floatArrayOf(1f, 0f), 0.5f)
        }
        assertThrows(IllegalArgumentException::class.java) {
            VibeBlender.blendVectors(floatArrayOf(1f), floatArrayOf(1f), Float.NaN)
        }
    }

    @Test fun oppositeVectorsAreRejectedInsteadOfProducingAnUnusableZeroDirection() {
        assertThrows(IllegalArgumentException::class.java) {
            VibeBlender.blendVectors(floatArrayOf(1f, 0f), floatArrayOf(-1f, 0f), 0.5f)
        }
    }

    @Test fun rejectsWeightsOutsideTheBlendRange() {
        assertThrows(IllegalArgumentException::class.java) {
            VibeBlender.blendVectors(floatArrayOf(1f, 0f), floatArrayOf(0f, 1f), -0.1f)
        }
        assertThrows(IllegalArgumentException::class.java) {
            VibeBlender.blendVectors(floatArrayOf(1f, 0f), floatArrayOf(0f, 1f), 1.1f)
        }
    }

    @Test fun cosineSimilarityIsDimensionSafeAndUsesTheFullVector() {
        assertEquals(0.8f, ClapVibeMath.cosineSimilarity(floatArrayOf(2f, 0f), floatArrayOf(4f, 3f))!!, 0.00001f)
        assertEquals(-1f, ClapVibeMath.cosineSimilarity(floatArrayOf(1f, 0f), floatArrayOf(-2f, 0f))!!, 0.00001f)
        assertEquals(null, ClapVibeMath.cosineSimilarity(floatArrayOf(1f), floatArrayOf(1f, 0f)))
        assertEquals(null, ClapVibeMath.cosineSimilarity(floatArrayOf(0f, 0f), floatArrayOf(1f, 0f)))
    }
    @Test fun blendsThreeMoodVectorsUsingRelativeWeights() {
        val blended = ClapVibeMath.blendWeightedVectors(
            listOf(floatArrayOf(1f, 0f, 0f) to 0.5f, floatArrayOf(0f, 1f, 0f) to 0.3f, floatArrayOf(0f, 0f, 1f) to 0.2f)
        )
        val norm = sqrt(blended.sumOf { it.toDouble() * it.toDouble() }).toFloat()
        assertEquals(0.5f / sqrt(0.38f), blended[0], 0.00001f)
        assertEquals(0.3f / sqrt(0.38f), blended[1], 0.00001f)
        assertEquals(0.2f / sqrt(0.38f), blended[2], 0.00001f)
        assertEquals(1f, norm, 0.00001f)
    }

    @Test fun weightedBlendRejectsInvalidWeightsAndTooManyMoods() {
        assertThrows(IllegalArgumentException::class.java) {
            ClapVibeMath.blendWeightedVectors(listOf(floatArrayOf(1f) to 0f, floatArrayOf(0f) to 0f))
        }
        assertThrows(IllegalArgumentException::class.java) {
            ClapVibeMath.blendWeightedVectors(listOf(floatArrayOf(1f) to -0.1f, floatArrayOf(0f) to 1f))
        }
        assertThrows(IllegalArgumentException::class.java) {
            ClapVibeMath.blendWeightedVectors((0..VibeBlender.MAX_BLEND_MOODS).map { floatArrayOf(1f, 0f) to 1f })
        }
        assertThrows(IllegalArgumentException::class.java) {
            ClapVibeMath.blendWeightedVectors(listOf(floatArrayOf(1f) to Float.NaN, floatArrayOf(0f) to 1f))
        }
    }

    @Test fun weightedBlendUsesSavedMainMoodProfileScores() {
        val profile = ClapMoodProfile(
            trackId = "track",
            sourceSize = 1L,
            sourceModifiedAt = 1L,
            modelVersion = CLAP_PROFILE_VERSION,
            analyzedAt = 1L,
            scores = mapOf("feel_good" to 0.80f, "romantic" to 0.60f)
        )
        val weights = linkedMapOf("feel_good" to 0.25f, "romantic" to 0.75f)
        assertEquals(0.30f, weightedMainMoodProfileScore(profile, weights)!!, 0.00001f)
        assertEquals(0.60f, weightedMainMoodProfileScore(profile, weights, 0.5f)!!, 0.00001f)
    }

    @Test fun savedProfileBlendRejectsMomentsAndTreatsMissingMoodScoresAsNeutral() {
        val profile = ClapMoodProfile(
            trackId = "track",
            sourceSize = 1L,
            sourceModifiedAt = 1L,
            modelVersion = CLAP_PROFILE_VERSION,
            analyzedAt = 1L,
            scores = mapOf("feel_good" to 0.80f)
        )
        assertNull(weightedMainMoodProfileScore(profile, mapOf("work_out" to 1f, "feel_good" to 1f)))
        assertEquals(0.30f, weightedMainMoodProfileScore(profile, mapOf("feel_good" to 0.5f, "romantic" to 0.5f))!!, 0.00001f)
        assertNull(weightedMainMoodProfileScore(null, mapOf("feel_good" to 1f, "romantic" to 1f)))
        assertEquals(9, SoundprintMood.entries.count { it.category == "Main Mood" })
        assertTrue(SoundprintMood.entries.filter { it.category == "Main Mood" }.all { it.id in setOf(
            "feel_good", "energize", "romantic", "focus", "sleep", "peaceful", "sad_melancholy", "party", "hype"
        ) })
    }

}
