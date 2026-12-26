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
    fun autoEqOwnsAllGainsAndRestoresTheOriginalManualProfile() {
        val manual = SoundprintEqSettings(List(10) { 0.95f }, preamp = -0.5f, bass = 1f, treble = -1f)
        val active = manual.effective(autoEq = true, moodId = "focus")
        assertEquals(soundprintAutoEqCurve("focus"), active.levels)
        assertEquals(0f, active.preamp, 0f)
        assertEquals(0f, active.bass, 0f)
        assertEquals(0f, active.treble, 0f)
        assertEquals(manual, manual.effective(autoEq = false, moodId = "focus"))
        assertEquals(0.95f, manual.levels.first(), 0f)
    }

    @Test
    fun waitingForAnalysisNeverLeaksManualOrPreviousTrackGains() {
        val manual = SoundprintEqSettings(List(10) { -1f }, 1f, -1f, 1f)
        val flat = SoundprintEqSettings(List(10) { 0f })
        assertEquals(flat, manual.effective(true, null))
        assertEquals(flat, manual.effective(true, "unknown"))
        assertEquals(flat, manual.effective(true, "party").effective(true, null))
    }

    @Test
    fun autoEqPreferenceIsScopedToTheSong() {
        assertNotEquals(soundprintAutoEqPreferenceKey("song-a"), soundprintAutoEqPreferenceKey("song-b"))
        assertEquals("audio_lab_auto_song:song-a", soundprintAutoEqPreferenceKey("song-a"))
    }
}
