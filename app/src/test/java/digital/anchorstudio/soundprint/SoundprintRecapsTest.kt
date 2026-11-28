package digital.anchorstudio.soundprint

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

class SoundprintRecapsTest {
    private fun at(year: Int, month: Int, day: Int, hour: Int = 12): Long =
        Calendar.getInstance().apply { clear(); set(year, month - 1, day, hour, 0, 0) }.timeInMillis

    private fun track(id: String, artist: String, genre: String, addedAt: Long) = MusicTrack(
        id = id, uri = "content://$id", title = "Title $id", artist = artist,
        album = "Album", albumArtist = artist, genre = genre, durationMs = 180_000L,
        trackNumber = 1, year = 2026, mimeType = "audio/mpeg", sizeBytes = 1L,
        modifiedAt = 1L, folder = "Music", artworkUri = null, addedAt = addedAt,
        isFavorite = false, playCount = 0, lastPlayedAt = null
    )

    private var nextId = 1L
    private fun event(trackId: String, type: HistoryEventType, timestamp: Long, positionMs: Long = 0L) =
        LibraryHistoryEvent(nextId++, trackId, type, timestamp, positionMs, 180_000L)

    @Test fun periodsListMonthsThenYearsNewestFirstAndIgnoreEmptyListening() {
        val events = listOf(
            event("a", HistoryEventType.LISTEN, at(2026, 3, 5), 60_000L),
            event("a", HistoryEventType.LISTEN, at(2026, 11, 2), 120_000L),
            event("a", HistoryEventType.LISTEN, at(2025, 12, 31), 30_000L),
            event("a", HistoryEventType.PLAY, at(2024, 1, 1)),
            event("a", HistoryEventType.LISTEN, at(2024, 1, 1), 0L)
        )
        val periods = listRecapPeriods(events)
        assertEquals(listOf("2026-11", "2026-03", "2025-12", "2026", "2025"), periods.map { it.key })
        assertEquals(RecapType.MONTH, periods[0].type)
        assertEquals(RecapType.YEAR, periods[3].type)
        assertEquals(180_000L, periods[3].totalMs)
    }

    @Test fun recapRanksSongsArtistsAndPeakHourWithinThePeriodOnly() {
        val tracks = listOf(
            track("a", "Artist One", "Rock", at(2026, 11, 1)),
            track("b", "Artist Two", "Pop", at(2026, 10, 1)),
            track("c", "Unknown artist", "", at(2026, 11, 20))
        )
        val events = listOf(
            event("a", HistoryEventType.PLAY, at(2026, 11, 3, 21)),
            event("a", HistoryEventType.LISTEN, at(2026, 11, 3, 21), 300_000L),
            event("b", HistoryEventType.LISTEN, at(2026, 11, 4, 8), 120_000L),
            event("c", HistoryEventType.LISTEN, at(2026, 11, 5, 8), 60_000L),
            event("a", HistoryEventType.LISTEN, at(2026, 10, 30, 9), 999_000L)
        )
        val period = RecapPeriod("2026-11", RecapType.MONTH, "November 2026", 480_000L)
        val recap = buildRecap(period, events, tracks, emptyMap())
        assertEquals(480_000L, recap.totalMs)
        assertEquals(1, recap.plays)
        assertEquals(listOf("a", "b", "c"), recap.topSongs.map { it.track.id })
        assertEquals(listOf("Artist One", "Artist Two"), recap.topArtists.map { it.name })
        assertEquals("Rock", recap.topGenre)
        assertEquals(21, recap.peakHour)
        assertEquals(listOf("a", "c"), recap.newSongs.map { it.id })
    }

    @Test fun moodWeightsListeningTimeAndEmptyRecapIsSafe() {
        val tracks = listOf(track("a", "Artist One", "Rock", at(2026, 1, 1)), track("b", "Artist Two", "Pop", at(2026, 1, 1)))
        val moods = mapOf(
            "a" to ClapMoodProfile("a", 1L, 1L, "v", 1L, mapOf("chill" to 0.9f, "party" to 0.1f)),
            "b" to ClapMoodProfile("b", 1L, 1L, "v", 1L, mapOf("party" to 0.9f))
        )
        val events = listOf(
            event("a", HistoryEventType.LISTEN, at(2026, 2, 1), 600_000L),
            event("b", HistoryEventType.LISTEN, at(2026, 2, 2), 60_000L)
        )
        val month = RecapPeriod("2026-02", RecapType.MONTH, "February 2026", 660_000L)
        assertEquals("Chill", buildRecap(month, events, tracks, moods).topMood)
        val empty = buildRecap(RecapPeriod("2020-01", RecapType.MONTH, "January 2020", 0L), events, tracks, moods)
        assertEquals(0L, empty.totalMs)
        assertNull(empty.peakHour)
        assertTrue(empty.topSongs.isEmpty() && empty.topArtists.isEmpty())
    }
}
