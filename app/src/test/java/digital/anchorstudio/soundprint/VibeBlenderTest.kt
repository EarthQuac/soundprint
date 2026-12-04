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

    @Test fun oppositeVectorsProduceFiniteZeroVector() {
        val blended = VibeBlender.blendVectors(floatArrayOf(1f, 0f), floatArrayOf(-1f, 0f), 0.5f)
        assertTrue(blended.all { it.isFinite() })
        assertArrayEquals(floatArrayOf(0f, 0f), blended, 0f)
    }
}
