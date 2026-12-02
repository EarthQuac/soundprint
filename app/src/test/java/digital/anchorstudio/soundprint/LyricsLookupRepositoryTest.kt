package digital.anchorstudio.soundprint

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LyricsLookupRepositoryTest {
    @Test
    fun cleansAudioFileNamesAndOfficialAudioSuffixesBeforeSearching() {
        assertEquals("Daylight", cleanLyricsTrackText("Daylight.mp3"))
        assertEquals("Daylight", cleanLyricsTrackText("Daylight (Official Audio)"))
        assertEquals("David Kushner", cleanLyricsArtist("David Kushner (feat. Someone)"))
    }

    @Test
    fun exactTitleAndArtistOutrankLooseOrWrongArtistSuggestions() {
        val exact = LyricsLookupCandidate(
            title = "The Search",
            artist = "NF",
            album = "The Search",
            durationSeconds = 247.0,
            syncedLyrics = "[00:01.00]line",
            plainLyrics = null
        )
        val wrongArtist = exact.copy(artist = "Another Artist")
        val similarTitle = exact.copy(title = "Search", artist = "NF")
        assertTrue(
            scoreLyricsCandidate(exact, "The Search", "NF", "The Search", 247_000L) >
                scoreLyricsCandidate(wrongArtist, "The Search", "NF", "The Search", 247_000L)
        )
        assertTrue(
            scoreLyricsCandidate(exact, "The Search", "NF", "The Search", 247_000L) >
                scoreLyricsCandidate(similarTitle, "The Search", "NF", "The Search", 247_000L)
        )
    }

    @Test
    fun retryAfterWaitIsBoundedForInteractiveLookups() {
        assertEquals(1_000L, lyricsRetryDelayMillis(1L))
        assertEquals(2_000L, lyricsRetryDelayMillis(2L))
        assertEquals(null, lyricsRetryDelayMillis(3L))
        assertEquals(null, lyricsRetryDelayMillis(Long.MAX_VALUE))
        assertEquals(null, lyricsRetryDelayMillis(null))
    }

    @Test
    fun durationAndAlbumMetadataImproveCandidateRanking() {
        val exactRecording = LyricsLookupCandidate(
            title = "Daylight", artist = "David Kushner", album = "The Dichotomy",
            durationSeconds = 212.0, syncedLyrics = null, plainLyrics = "lyrics"
        )
        val wrongRecording = exactRecording.copy(album = "Other album", durationSeconds = 260.0)
        assertTrue(
            scoreLyricsCandidate(exactRecording, "Daylight", "David Kushner", "The Dichotomy", 212_000L) >
                scoreLyricsCandidate(wrongRecording, "Daylight", "David Kushner", "The Dichotomy", 212_000L)
        )
    }
}
