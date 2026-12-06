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
}
