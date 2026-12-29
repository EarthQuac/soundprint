package digital.anchorstudio.soundprint

import kotlin.math.PI
import kotlin.math.sin
import org.junit.Assert.*
import org.junit.Test

class AuraSceneTest {
    private val scene = AuraScene(AuraWorld.INFINITY, AuraWorld.INFINITY, 0f, 0xffe65a13.toInt(),
        0xff7912aa.toInt(), AuraStrength.BALANCED, AuraQuality.AUTO, false, false, true, "first")

    @Test fun worldsRoundTripWithoutReinterpretingLegacySoundIds() {
        assertEquals(AuraWorld.SILK, AuraWorld.restore(null, true))
        assertEquals(AuraWorld.INFINITY, AuraWorld.restore(null, false))
        assertEquals(AuraWorld.SILK, AuraWorld.restore("invalid", true))
        for (item in AuraWorld.entries) {
            assertEquals(item, item.neighbour(1).neighbour(-1))
            assertEquals(item, AuraWorld.restore(item.name, true))
        }
        assertEquals(AuraWorld.SILK, AuraWorld.DREAMSPACE.neighbour(1))
        assertEquals("Original", AuraPresets.label("Off"))
        assertEquals("Deep Bass", AuraPresets.label("Pulse"))
        assertEquals("Ethereal", AuraPresets.label("Dreamspace"))
        assertEquals(850, AuraPresets.find("Pulse").bassBoost.toInt())
        assertEquals(.85f, AuraPresets.playbackSpeed("Slowed + Reverb"), .001f)
    }

    @Test fun bandsSeparateTonesAndResetAtTrackBoundaries() {
        for (rate in listOf(44100, 48000)) {
            val analyzer = AuraAudioAnalyzer(rate)
            fun tone(hz: Int) {
                analyzer.reset()
                repeat(rate / 3) { analyzer.processFrame(.35f * sin(2 * PI * hz * it / rate).toFloat()) }
            }
            tone(60)
            assertTrue(analyzer.bass > analyzer.mids * 3 && analyzer.treble < .01f)
            tone(900)
            assertTrue(analyzer.mids > analyzer.treble * 3 && analyzer.bass < .1f)
            tone(10500)
            assertTrue(analyzer.treble > analyzer.mids * 3 && analyzer.bass < .01f)
            analyzer.reset()
            assertEquals(0f, analyzer.mids + analyzer.treble, 0f)
        }
    }

    @Test fun pausingFreezesTimeAndChangingTracksDoesNotRestartTheCamera() {
        val motion = AuraMotion()
        val drop = AuraAnalysisSnapshot(.8f, .87f, .9f, mids = .4f, treble = .7f)
        repeat(20) { motion.advance(scene, drop, .033f) }
        val before = motion.uniforms.copyOf()
        motion.advance(scene.copy(playing = false), AuraAnalysisSnapshot(), 5f)
        assertArrayEquals(before, motion.uniforms, .00001f)
        motion.advance(scene.copy(trackId = "second", to = AuraWorld.PULSE, fraction = .5f),
            AuraAnalysisSnapshot(), .016f)
        val u = motion.uniforms
        assertTrue(u[3] > before[3] && u[9] > before[9])
        assertEquals(0f, u[8], .0001f)
        assertEquals(.5f, u[2], .0001f)
        assertEquals(230f / 255f, u[12], .0001f)
    }

    @Test fun sustainedLoadReducesQualityAndRecoveryIsGradual() {
        val budget = AuraBudget()
        repeat(12) { budget.sample(33f, 16.67f, false, AuraQuality.AUTO) }
        assertEquals(0, budget.tier)
        repeat(100) { budget.sample(33f, 33.3f, false, AuraQuality.AUTO) }
        assertEquals(0, budget.tier)
        repeat(510) { budget.sample(33f, 33.3f, false, AuraQuality.AUTO) }
        assertEquals(1, budget.tier)
        budget.sample(16f, 16.67f, true, AuraQuality.HIGH)
        assertEquals(0, budget.tier)
    }
}
