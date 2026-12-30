package digital.anchorstudio.soundprint

import org.junit.Assert.*
import org.junit.Test

class ClapWindowSamplesTest {
    @Test fun silenceIsRejectedBeforeInferenceWithoutFilteringQuietMusic() {
        val samples = FloatArray(640_000)
        assertFalse(hasClapSignal(samples))
        samples[samples.lastIndex] = 1f / 32768f
        assertTrue(hasClapSignal(samples))
    }

    @Test fun rejectsConstantOffsetsAndInvalidPcm() {
        assertFalse(hasClapSignal(FloatArray(32000) { .03f }))
        assertThrows(IllegalArgumentException::class.java) { hasClapSignal(floatArrayOf(0f, Float.NaN, 1f)) }
    }

    @Test fun streamingInterpolationMatchesLinearReference() {
        for (rate in listOf(8_000, 32_000, 44_100, 96_000, 192_000)) {
            val source = FloatArray(rate) { (it % 71) / 71f }
            lateinit var actual: FloatArray
            val samples = ClapWindowSamples { actual = it.copyOf() }
            source.forEach { samples.add(it, rate) }
            samples.finish()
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

    @Test fun fullWindowsReuseOneBufferAndFlushTheTail() {
        var first: FloatArray? = null
        var windows = 0
        val samples = ClapWindowSamples {
            when (windows++) {
                0 -> first = it
                1 -> assertSame(first, it)
                2 -> assertEquals(60_000, it.size)
            }
        }
        repeat(1_340_000) { samples.add(0f, 32_000) }
        samples.finish()
        assertEquals(3, windows)
    }
}
