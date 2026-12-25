package digital.anchorstudio.soundprint

import androidx.media3.common.Player
import org.junit.Assert.*
import org.junit.Test

class LaunchStabilityTest {
    @Test fun terminationRequiresAnEndedOrStoppedSession() {
        for (state in listOf(Player.STATE_READY, Player.STATE_BUFFERING)) {
            assertFalse(lockPlayerTerminal(state, 1, true))
        }
        assertFalse(lockPlayerTerminal(Player.STATE_IDLE, 1, false))
        assertTrue(lockPlayerTerminal(Player.STATE_IDLE, 0, false))
        assertTrue(lockPlayerTerminal(Player.STATE_IDLE, 1, true))
        assertTrue(lockPlayerTerminal(Player.STATE_ENDED, 1, true))
    }

    @Test fun cardUsesOnlyConfirmedFacts() {
        val song = LyricsLookupCandidate("Signal", "Other", "Album", 103.0, "[00:01]Hi", null)
        fun checks(c: LyricsLookupCandidate, duration: Long = 100000L) =
            assessLyricsCandidate(c, "Signal", "Artist", "Album", duration).evidence.lyricCardFacts().map { it.second }
        assertEquals(listOf(true, true, true), checks(song))
        assertEquals(listOf(true, false, true), checks(song, 0L))
        assertEquals(listOf(true, false, true), checks(song.copy(durationSeconds = 0.0)))
        assertEquals(listOf(true, false, false), checks(song.copy(durationSeconds = 107.0, syncedLyrics = null, plainLyrics = "Hi")))
        assertEquals(listOf(false, false, false), checks(song.copy(title = "Signal (live)", durationSeconds = 125.0, instrumental = true)))
    }

    @Test fun lineAndWordBoundariesAtSimulatedSixtyHz() {
        val lines = parseSoundprintLrc("[offset:10]\n[00:01.003]<00:01.031>One <00:01.446>two\n[00:02.099]Next line of lyrics")
        val starts = lines.map { it.timeMs }.toLongArray()
        val words = lines.first().words.map { it.timeMs }.toLongArray()
        assertArrayEquals(longArrayOf(1013, 2109), starts)
        assertArrayEquals(longArrayOf(1041, 1456), words)
        for (times in listOf(starts, words)) {
            for ((index, start) in times.withIndex()) {
                assertEquals(index, soundprintLastLineAtOrBefore(times, start))
                assertEquals(index - 1, soundprintLastLineAtOrBefore(times, start - 1))
                val observed = (0L..150L).map { it * 1000 / 60 }.first { soundprintLastLineAtOrBefore(times, it) == index }
                assertTrue(observed - start in 0L..16L)
            }
        }
        val longSong = LongArray(10000) { it * 500L }
        assertEquals(9999, soundprintLastLineAtOrBefore(longSong, 5000000))
        assertEquals(1, soundprintLastLineAtOrBefore(longSong, 500))
    }
}
