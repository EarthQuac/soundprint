package digital.anchorstudio.soundprint

import org.junit.Assert.*
import org.junit.Test

class ClapWindowSamplesTest {
    @Test fun silenceIsRejectedBeforeInferenceWithoutFilteringQuietMusic() {
        val samples = FloatArray(640_000)
        assertThrows(IllegalArgumentException::class.java) { requireClapSignal(samples) }
        samples[samples.lastIndex] = 1f / 32768f
        requireClapSignal(samples)
    }

    @Test fun rejectsConstantOffsetsAndInvalidPcm() {
        assertThrows(IllegalArgumentException::class.java) { requireClapSignal(FloatArray(32000) { .03f }) }
        assertThrows(IllegalArgumentException::class.java) { requireClapSignal(floatArrayOf(0f, Float.NaN, 1f)) }
    }

    @Test fun streamingInterpolationMatchesLinearReference() {
        for (rate in listOf(8_000, 32_000, 44_100, 96_000, 192_000)) {
            val source = FloatArray(rate) { (it % 71) / 71f }
            val samples = ClapWindowSamples()
            source.forEach { samples.add(it, rate) }
            val actual = samples.toArray()
            assertEquals(32_000, actual.size)
            actual.forEachIndexed { i, value ->
                val position = i * rate.toLong() / 32_000.0
                val left = position.toInt()
                val mix = (position - left).toFloat()
                val expected = source[left] * (1f - mix) + source[minOf(left + 1, source.lastIndex)] * mix
                assertEquals(expected, value, 1e-6f)
            }
        }
    }

    @Test fun twentySecondWindowStopsGrowing() {
        val samples = ClapWindowSamples()
        repeat(700_000) { samples.add(0f, 32_000) }
        assertTrue(samples.full)
        assertEquals(640_000, samples.toArray().size)
    }
}
