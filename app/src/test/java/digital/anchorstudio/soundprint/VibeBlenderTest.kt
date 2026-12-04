package digital.anchorstudio.soundprint

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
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
}
