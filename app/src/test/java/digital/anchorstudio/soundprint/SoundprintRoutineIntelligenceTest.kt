package digital.anchorstudio.soundprint

import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SoundprintRoutineIntelligenceTest {
    private val utc = TimeZone.getTimeZone("UTC")
    private val dayMs = 24L * 60L * 60L * 1000L

    private fun obs(day: Int, mood: String, minute: Int, sessions: Int = 1) =
        RoutineObservation(day, mood, minute / 60, minute, sessions)

    @Test
    fun learnsWorkoutAroundFourPmFromRepeatedDays() {
        val observations = (1..4).map { obs(20_000 + it, "work_out", 16 * 60 + 5 + it) }
        assertEquals("work_out", routineMoodForHour(observations, 16))
        assertEquals("work_out", routineMoodForHour(observations, 15))
        assertNull(routineMoodForHour(observations, 9))
        val minute = routineStartMinuteOfDay(observations, "work_out", 16)
        assertNotNull(minute)
        assertTrue(minute!! in (16 * 60)..(16 * 60 + 12))
    }

    @Test
    fun timingEvidenceNeverInventsAMoodAndHistoryCanBeReclassified() {
        val events = (1..4).map { day ->
            LibraryHistoryEvent(0L, "song", HistoryEventType.LISTEN,
                (20_000L + day) * dayMs + 16 * 3_600_000L, 40_000L, 180_000L)
        }
        val now = 20_005L * dayMs
        val timing = deriveRoutineObservations(events, { TIMING_ONLY }, now, zone = utc)
        assertEquals(4, timing.size)
        assertNull(routineMoodForHour(timing, 16))
        val classified = deriveRoutineObservations(events, { "work_out" }, now, zone = utc)
        assertEquals("work_out", routineMoodForHour(classified + timing, 16))
    }

    @Test
    fun ignoresWeakEvidence() {
        val twoDays = listOf(obs(20_001, "work_out", 965, 2), obs(20_002, "work_out", 966, 2))
        assertNull(routineMoodForHour(twoDays, 16))
    }

    @Test
    fun mergeKeepsEarliestStartAndHighestSessions() {
        val a = listOf(obs(20_001, "work_out", 970, 1))
        val b = listOf(obs(20_001, "work_out", 962, 3), obs(20_002, "focus", 600))
        val merged = mergeRoutineObservations(a, b)
        assertEquals(2, merged.size)
        val workout = merged.first { it.moodId == "work_out" }
        assertEquals(962, workout.startMinute)
        assertEquals(3, workout.sessions)
        assertEquals(merged.toSet(), mergeRoutineObservations(b, a).toSet())
    }

    @Test
    fun derivesObservationsFromEventsWithoutTrackIdentifiers() {
        val base = 20_000L * dayMs
        fun event(track: String, day: Int, minute: Int, owner: String?, listened: Long = 40_000L) = LibraryHistoryEvent(
            0L, track, HistoryEventType.LISTEN, base + day * dayMs + minute * 60_000L, listened, 200_000L, null, owner, true
        )
        val events = (0 until 4).map { event("song-a", it, 16 * 60 + 5, "alpha") } +
            event("song-b", 0, 16 * 60 + 20, "alpha") +
            event("song-c", 1, 9 * 60, "alpha", listened = 5_000L) +
            event("song-d", 2, 16 * 60 + 30, "someone-else")
        val now = base + 5 * dayMs
        val moods = mapOf("song-a" to "work_out", "song-b" to "work_out", "song-c" to "focus", "song-d" to "work_out")
        val all = deriveRoutineObservations(events, { moods[it] }, now, zone = utc)
        val day0 = all.first { it.day == 20_000 && it.moodId == "work_out" }
        assertEquals(2, day0.sessions)
        assertEquals(16 * 60 + 5, day0.startMinute)
        assertTrue(all.none { it.moodId == "focus" })
        val owned = deriveRoutineObservations(events, { moods[it] }, now, ownerUserId = "alpha", zone = utc)
        assertEquals(2, all.first { it.day == 20_002 }.sessions)
        assertEquals(1, owned.first { it.day == 20_002 }.sessions)
        assertEquals(all.size, owned.size)
    }

    @Test
    fun prunesOldAndInvalidObservations() {
        val now = 20_100L * dayMs
        val kept = obs(20_090, "focus", 600)
        val old = obs(20_000, "focus", 600)
        val invalid = RoutineObservation(20_090, "focus", 3, 600, 1)
        assertEquals(listOf(kept), pruneRoutineObservations(listOf(kept, old, invalid), now, utc))
    }
}
