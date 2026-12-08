package digital.anchorstudio.soundprint

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
}
