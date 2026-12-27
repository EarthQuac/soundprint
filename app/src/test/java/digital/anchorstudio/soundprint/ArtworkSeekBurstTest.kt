package digital.anchorstudio.soundprint

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ArtworkSeekBurstTest {
    @Test fun singleTapDoesNotSeekAndFiveAcceptedTapsStack25Seconds() {
        val state = ArtworkSeekBurst()
        assertNull(state.tap(1, 100, 20_000, 100_000, 5_000, 300))
        repeat(5) { index ->
            val result = state.tap(1, 200L + index * 100, 20_000, 100_000, 5_000, 300)!!
            assertEquals(25_000L + index * 5_000, result.targetMs)
            assertEquals("+${(index + 1) * 5}s", result.label)
        }
    }

    @Test fun rewindUsesNegativeFeedbackAndClampsWithoutInflatingIt() {
        val state = ArtworkSeekBurst()
        assertNull(state.tap(-1, 100, 7_000, 60_000, 5_000, 300))
        assertEquals("−5s", state.tap(-1, 200, 7_000, 60_000, 5_000, 300)?.label)
        val atStart = state.tap(-1, 300, 7_000, 60_000, 5_000, 300)
        assertEquals(0L, atStart?.targetMs)
        assertEquals("−7s", atStart?.label)
        assertEquals(atStart, state.tap(-1, 400, 7_000, 60_000, 5_000, 300))
    }

    @Test fun timeoutCenterAndSideSwitchRequireNewDoubleTap() {
        val state = ArtworkSeekBurst()
        assertNull(state.tap(1, 100, 10_000, 60_000, 5_000, 300))
        assertNull(state.tap(1, 500, 10_000, 60_000, 5_000, 300))
        assertEquals("+5s", state.tap(1, 600, 10_000, 60_000, 5_000, 300)?.label)
        assertNull(state.tap(-1, 700, 15_000, 60_000, 5_000, 300))
        assertEquals("−5s", state.tap(-1, 800, 15_000, 60_000, 5_000, 300)?.label)
        assertNull(state.tap(0, 900, 10_000, 60_000, 5_000, 300))
        assertNull(state.tap(1, 950, 10_000, 60_000, 5_000, 300))
    }
}
