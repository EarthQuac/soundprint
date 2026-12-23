package digital.anchorstudio.soundprint

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sin

class AuraAudioAnalysisTest {
    private fun feedKickPattern(analyzer: AuraAudioAnalyzer, intervals: FloatArray, sampleRate: Int = 44_100): Int {
        var time = 0f
        var nextKick = 0f
        var intervalIndex = 0
        var beatPulses = 0
        var previousBeat = 0f
        val totalSeconds = intervals.sum() + 0.25f
        val totalSamples = (totalSeconds * sampleRate).toInt()
        for (sampleIndex in 0 until totalSamples) {
            val phase = time - nextKick
            val kick = if (phase in 0f..0.085f) {
                (0.9f * sin(2.0 * PI * 70.0 * phase) * exp(-phase * 30.0)).toFloat()
            } else 0f
            analyzer.processFrame(kick)
            if (previousBeat <= 0.95f && analyzer.beat > 0.95f) beatPulses++
            previousBeat = analyzer.beat
            time += 1f / sampleRate
            if (intervalIndex < intervals.size && time >= nextKick + intervals[intervalIndex]) {
                nextKick += intervals[intervalIndex]
                intervalIndex++
            }
        }
        return beatPulses
    }

    @Test
    fun syntheticKickDrumProducesBeatPulsesAndStableTempo() {
        val analyzer = AuraAudioAnalyzer(44_100)
        val pulses = feedKickPattern(analyzer, FloatArray(12) { 0.5f })
        assertTrue("synthetic kick should create distinct beat pulses", pulses >= 10)
        assertTrue("tempo should settle near 120 BPM", analyzer.bpm in 115f..125f)
        assertTrue("steady kick intervals should be confident", analyzer.confidence > 0.6f)
    }

    @Test
    fun medianTempoEstimateRejectsAnIrregularBeatStream() {
        val stable = AuraAudioAnalyzer(44_100)
        feedKickPattern(stable, floatArrayOf(0.50f, 0.52f, 0.48f, 0.51f, 0.50f, 0.49f, 0.51f))
        assertTrue(stable.bpm in 112f..128f)
        assertTrue(stable.confidence > 0.6f)

        val inconsistent = AuraAudioAnalyzer(44_100)
        feedKickPattern(inconsistent, floatArrayOf(0.30f, 0.80f, 0.30f, 0.80f, 0.30f, 0.80f, 0.30f))
        assertTrue("irregular beat intervals should have low confidence", inconsistent.confidence < 0.6f)
    }

    @Test
    fun beatSyncedLapIsAWholeNumberOfBeatsWithinTenToTwentySeconds() {
        val analyzer = AuraAudioAnalyzer(44_100)
        feedKickPattern(analyzer, FloatArray(12) { 0.5f })
        val lap = analyzer.recommendedOrbitSeconds()
        val beatCount = lap * analyzer.bpm / 60f
        assertTrue(lap in 10f..20f)
        assertEquals(beatCount.roundToInt().toFloat(), beatCount, 0.001f)
    }

    @Test
    fun slowedModeRestoresNormalSpeedWhenSwitchingModesOrDisablingAura() {
        val off = AuraPresets.find("Off")
        assertEquals(0, off.bassBoost.toInt())
        assertEquals(-9000, off.reverbLevel.toInt())
        assertEquals(0.85f, AuraPresets.playbackSpeed("Slowed + Reverb"), 0.0001f)
        assertEquals(1f, AuraPresets.playbackSpeed("Pulse"), 0.0001f)
        assertEquals(1f, AuraPresets.playbackSpeed("Dreamspace"), 0.0001f)
        assertEquals(1f, AuraPresets.playbackSpeed("Off"), 0.0001f)
        assertEquals(1f, AuraPresets.playbackSpeed("Slowed + Reverb", auraEnabled = false), 0.0001f)
    }
    @Test
    fun quietSyntheticKicksRemainDetectableWithAutomaticGain() {
        val analyzer = AuraAudioAnalyzer(44_100)
        var time = 0f
        var nextKick = 0f
        var pulses = 0
        var previous = 0f
        var peakLevel = 0f
        val totalSamples = (7.0 * 44_100).toInt()
        for (i in 0 until totalSamples) {
            val phase = time - nextKick
            val kick = if (phase in 0f..0.085f) {
                (0.06f * sin(2.0 * PI * 70.0 * phase) * exp(-phase * 30.0)).toFloat()
            } else 0f
            analyzer.processFrame(kick)
            if (previous <= 0.95f && analyzer.beat > 0.95f) pulses++
            previous = analyzer.beat
            if (analyzer.level > peakLevel) peakLevel = analyzer.level
            time += 1f / 44_100f
            if (time >= nextKick + 0.5f) nextKick += 0.5f
        }
        assertTrue("quiet kicks should remain detectable", pulses >= 8)
        assertTrue("quiet RMS should be lifted into the visible level range", peakLevel > 0.05f)
    }

    @Test
    fun lowConfidenceBeatSyncUsesManualFallbackAndConfidentTempoUsesWholeBeats() {
        assertEquals(15f, recommendedAuraOrbitSeconds(120f, 0.59f), 0.0001f)
        val lap = recommendedAuraOrbitSeconds(120f, 0.95f)
        val beatCount = lap * 120f / 60f
        assertTrue(lap in 10f..20f)
        assertEquals(beatCount.roundToInt().toFloat(), beatCount, 0.001f)
    }

    @Test
    fun switchingAwayFromSlowedModeRestoresNormalSpeed() {
        assertEquals(0.85f, AuraPresets.playbackSpeed("Slowed + Reverb", true), 0.0001f)
        assertEquals(1f, AuraPresets.playbackSpeed("Pulse", true), 0.0001f)
        assertEquals(1f, AuraPresets.playbackSpeed("Dreamspace", true), 0.0001f)
        assertEquals(1f, AuraPresets.playbackSpeed("Slowed + Reverb", false), 0.0001f)
        // Service recreation and Aura dismissal both resolve through the inactive-state policy.
        assertEquals(1f, AuraPresets.playbackSpeed("Slowed + Reverb", auraEnabled = false), 0.0001f)
    }

    @Test
    fun bassDropsOutweighQuietPassagesAndTrebleWithoutRetriggeringOnSustainedNotes() {
        for (rate in listOf(44100, 48000)) {
            val analyzer = AuraAudioAnalyzer(rate)
            fun tone(hz: Int, gain: Float) {
                repeat(rate / 5) { i -> analyzer.processFrame(gain * sin(2 * PI * i * hz / rate).toFloat()) }
            }
            tone(3000, .8f)
            assertTrue(analyzer.level > .8f && analyzer.bass < .05f && analyzer.impact < .05f)
            tone(60, .02f)
            assertTrue(analyzer.impact < .10f)
            tone(60, .9f)
            assertTrue(analyzer.bass > .9f && analyzer.impact > .20f)
            repeat(5) { tone(60, .9f) }
            assertTrue(analyzer.impact < .01f && analyzer.bass > .9f)
            analyzer.reset()
            assertTrue(analyzer.impact == 0f && analyzer.level == 0f && analyzer.bass == 0f)
        }
    }
}
