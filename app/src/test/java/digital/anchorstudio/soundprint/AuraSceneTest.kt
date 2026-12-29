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

    @Test fun infinityAdvancesIndependentlyOfPcmAndSurvivesTrackChanges() {
        val quiet = AuraMotion()
        val loud = AuraMotion()
        val silence = AuraAnalysisSnapshot()
        val kick = AuraAnalysisSnapshot(1f, 1f, 1f, orbitAngle = 1.2f, mids = .8f, treble = 1f)
        repeat(180) { frame ->
            val playing = scene.copy(trackId = if (frame < 80) "first" else "next", orbit = true)
            val before = quiet.uniforms[25]
            quiet.advance(playing, silence, 1f / 60f)
            loud.advance(playing, if (frame % 20 < 6) kick else silence, 1f / 60f)
            assertEquals(1f / 60f, quiet.uniforms[25] - before, .00001f)
            assertEquals(quiet.uniforms[25], loud.uniforms[25], 0f)
        }
        assertEquals(3f, loud.uniforms[25], .00001f)
        loud.advance(scene.copy(playing = false), kick, .06f)
        assertEquals(quiet.uniforms[25], loud.uniforms[25], 0f)
    }

    @Test fun committedTransitionsKeepAGlideEvenAfterALongSwipe() {
        assertEquals(2700, auraTransitionMillis(0f, commit = true, reduced = false))
        for (progress in listOf(.08f, .22f, .36f, .98f)) {
            assertTrue(auraTransitionMillis(progress, commit = true, reduced = false) in 2000..2700)
        }
        assertEquals(180, auraTransitionMillis(.1f, commit = true, reduced = true))
        assertEquals(580, auraTransitionMillis(.03f, commit = false, reduced = false))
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
