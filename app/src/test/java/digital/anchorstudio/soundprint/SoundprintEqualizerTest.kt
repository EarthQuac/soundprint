package digital.anchorstudio.soundprint

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SoundprintEqualizerTest {
    @Test
    fun comparisonReferenceBypassesEqWithoutChangingTheSavedEnabledSetting() {
        assertTrue(shouldApplySoundprintEq(enabled = true, compareReference = false))
        assertFalse(shouldApplySoundprintEq(enabled = true, compareReference = true))
        assertFalse(shouldApplySoundprintEq(enabled = false, compareReference = false))
    }

    @Test
    fun manualBandGainMapsToTwelveDecibels() {
        assertEquals(6f, soundprintEqBandGainDb(true, 0.5f, 0f, 0f, 0f, 4), 0.0001f)
        assertEquals(-12f, soundprintEqBandGainDb(true, -1f, 0f, 0f, 0f, 4), 0.0001f)
    }

    @Test
    fun preampAppliesAcrossEveryBand() {
        for (band in 0..9) {
            assertEquals(3f, soundprintEqBandGainDb(true, 0f, 0.25f, 0f, 0f, band), 0.0001f)
        }
    }

    @Test
    fun bassAndTrebleOnlyAffectTheirRespectiveEdgeBands() {
        assertEquals(6f, soundprintEqBandGainDb(true, 0f, 0f, 0.5f, 0f, 2), 0.0001f)
        assertEquals(0f, soundprintEqBandGainDb(true, 0f, 0f, 0.5f, 0f, 3), 0.0001f)
        assertEquals(6f, soundprintEqBandGainDb(true, 0f, 0f, 0f, 0.5f, 8), 0.0001f)
        assertEquals(0f, soundprintEqBandGainDb(true, 0f, 0f, 0f, 0.5f, 7), 0.0001f)
    }

    @Test
    fun disabledEqualizerAndInvalidBandAreAlwaysFlat() {
        assertEquals(0f, soundprintEqBandGainDb(false, 1f, 1f, 1f, 1f, 0), 0.0001f)
        assertEquals(0f, soundprintEqBandGainDb(true, 1f, 1f, 1f, 1f, 10), 0.0001f)
    }

    @Test
    fun combinedGainIsClampedToSafeTwelveDecibelRange() {
        assertEquals(12f, soundprintEqBandGainDb(true, 1f, 1f, 1f, 1f, 0), 0.0001f)
        assertEquals(-12f, soundprintEqBandGainDb(true, -1f, -1f, -1f, -1f, 9), 0.0001f)
    }

    @Test
    fun autoEqProvidesADistinctCurveForEveryClapMoodAndMoment() {
        val curves = SoundprintMood.entries.map { mood -> soundprintAutoEqCurve(mood.id) }
        assertEquals(SoundprintMood.entries.size, curves.distinct().size)
        curves.forEach { curve ->
            assertEquals(10, curve.size)
            assertTrue(curve.any { it != 0f })
            assertTrue(curve.all { it.isFinite() && it in -1f..1f })
        }
        assertEquals(List(10) { 0f }, soundprintAutoEqCurve("unknown_mood"))
        assertEquals(List(10) { 0f }, soundprintAutoEqCurve(null))
    }

    @Test
    fun autoEqMixesWithTheManualCurveAndClampsAtFaderLimits() {
        assertEquals(
            listOf(0.2f, -0.1f, 1f) + List(7) { 0f },
            soundprintAutoEqEffectiveLevels(
                listOf(0.1f, 0f, 0.95f) + List(7) { 0f },
                listOf(0.1f, -0.1f, 0.2f) + List(7) { 0f }
            )
        )
        assertEquals(List(10) { 0f }, soundprintAutoEqEffectiveLevels(emptyList(), emptyList()))
    }

    @Test
    fun autoEqPreferenceIsScopedToTheSong() {
        assertNotEquals(soundprintAutoEqPreferenceKey("song-a"), soundprintAutoEqPreferenceKey("song-b"))
        assertEquals("audio_lab_auto_song:song-a", soundprintAutoEqPreferenceKey("song-a"))
    }
}
