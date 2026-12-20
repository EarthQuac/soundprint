package digital.anchorstudio.soundprint

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LockScreenWaveformTest {
    @Test
    fun waveformIsStablePerTrackAndHasBoundedBars() {
        val first = lockScreenWaveformHeights("track-123")
        assertEquals(34, first.size)
        assertEquals(first, lockScreenWaveformHeights("track-123"))
        assertNotEquals(first, lockScreenWaveformHeights("track-456"))
        assertTrue(first.all { it in 0.22f..0.94f })
    }
}
