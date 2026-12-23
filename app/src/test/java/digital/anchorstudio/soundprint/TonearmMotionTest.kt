package digital.anchorstudio.soundprint

import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import org.junit.Test

class TonearmMotionTest {
    @Test fun cueCannotStartWhenLiftedCancelledParkedOrOnAnotherTrack() {
        val cue = TonearmMotion.release(110f)
        check(cue == TonearmMotion.LOWERING)
        check(cue.canStart(true, 110f, 0f))
        check(!cue.canStart(true, 110f, 0.01f))
        check(!cue.canStart(false, 110f, 0f))
        check(!cue.canStart(true, TonearmMotion.PARK_ANGLE, 0f))
        check(!TonearmMotion.REST.canStart(true, 110f, 0f))
        check(!TonearmMotion.HELD.canStart(true, 110f, 0f))
    }

    @Test fun externalPlaybackAndPauseUpdateContactButCannotOverrideAnActiveDrag() {
        check(TonearmMotion.REST.sync(true) == TonearmMotion.CONTACT)
        check(TonearmMotion.CONTACT.sync(false) == TonearmMotion.REST)
        check(TonearmMotion.HELD.sync(true) == TonearmMotion.HELD)
        check(TonearmMotion.HELD.sync(false) == TonearmMotion.HELD)
        check(TonearmMotion.LOWERING.sync(false) == TonearmMotion.LOWERING)
        check(TonearmMotion.LOWERING.sync(true) == TonearmMotion.CONTACT)
    }

    @Test fun onlyTheGroovedSurfaceAcceptsTheStylus() {
        listOf(65f, 84f, 97f, 125f, 132f, 170f, Float.NaN).forEach {
            check(TonearmMotion.release(it) == TonearmMotion.REST)
        }
        check(TonearmMotion.groove(300, 0) == 100f)
        check(TonearmMotion.groove(-1, 300) == 100f)
        check(TonearmMotion.groove(301, 300) == 119f)
        var previous = Double.MAX_VALUE
        for (position in 0L..300L) {
            val degrees = TonearmMotion.groove(position, 300L)
            check(TonearmMotion.release(degrees) == TonearmMotion.LOWERING)
            val angle = Math.toRadians(degrees.toDouble())
            val x = 0.46 + 0.5 * cos(angle) + 0.075 * cos(angle + 0.45)
            val y = -0.44 + 0.5 * sin(angle) + 0.075 * sin(angle + 0.45)
            val radius = hypot(x, y)
            check(radius in 0.155..0.37 && radius < previous)
            previous = radius
        }
    }
}
