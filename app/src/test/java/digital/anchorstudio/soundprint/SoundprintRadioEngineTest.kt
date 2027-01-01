package digital.anchorstudio.soundprint

import kotlin.random.Random
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class SoundprintRadioEngineTest {
    private val now = 200L * 86_400_000L
    private val artistRadio = RadioStation(artists = setOf("Alpha"))
    private fun song(id: String, artist: String = "Alpha", genre: String = "Jazz") =
        MusicTrack(
            id, "content://music/$id", id, artist, "Album $artist", artist, genre, 180_000L,
            1, 2026, "audio/mp4", 100L, 1L, "Music", null, 1L, false, 0, null
        )

    private fun queue(
        station: RadioStation,
        tracks: List<MusicTrack>,
        pro: Boolean = true,
        history: Boolean = true,
        profiles: Map<String, FloatArray> = emptyMap(),
        playlists: Map<String, Set<String>> = emptyMap(),
        exclude: Set<String> = emptySet(),
        previous: String? = null,
        left: Long? = null
    ) = rankRadio(station, tracks, profiles, playlists, pro, history, exclude, previous, left, now, Random(43))

    @Test fun freeRadioAcceptsAnArtistAndFeedbackOnly() {
        val tracks = listOf(song("a"), song("b", "Beta"))
        val free = artistRadio.copy(likedIds = setOf("a"), reducedArtists = setOf("Beta"))
        assertFalse(free.requiresPro)
        assertEquals("a", queue(free, tracks, pro = false).first().id)
        listOf(
            artistRadio.copy(artists = setOf("Alpha", "Beta")), artistRadio.copy(minutes = 0),
            artistRadio.copy(trackIds = setOf("b")), artistRadio.copy(moods = mapOf("party" to .5f)),
            artistRadio.copy(energy = 1f), artistRadio.copy(variety = 0f),
            artistRadio.copy(familiarity = 0f), artistRadio.copy(excludeRecent = true),
            artistRadio.copy(repetition = RadioRepetition.ALLOW)
        ).forEach {
            assertTrue(it.requiresPro)
            assertTrue(queue(it, tracks, pro = false).isEmpty())
        }
    }

    @Test fun stationRoundTripAndLivePlaylistResolution() {
        val station = RadioStation(
            playlistIds = setOf("list"), moods = mapOf("hype" to .65f),
            repetition = RadioRepetition.ALLOW, minutes = 30,
            likedIds = setOf("a"), similarIds = setOf("a"), reducedArtists = setOf("Beta")
        )
        assertEquals(station, Json.decodeFromString<RadioStation>(Json.encodeToString(station)))
        val tracks = listOf(song("a"), song("b", "Beta", "Rock"))
        val fromPlaylist = RadioStation(playlistIds = setOf("list"))
        assertTrue(queue(fromPlaylist, tracks).isEmpty())
        for (id in listOf("a", "b")) {
            assertEquals(id, queue(fromPlaylist, tracks, playlists = mapOf("list" to setOf(id))).first().id)
        }
    }

    @Test fun eachSeedTypeCanAnchorAndMissingSourcesNeverBecomeRandomPlay() {
        val tracks = listOf(song("a"), song("b", "Beta", "Rock"))
        listOf(
            RadioStation(artists = setOf(" beta ")), RadioStation(trackIds = setOf("b")),
            RadioStation(albums = setOf("Album Beta")), RadioStation(genres = setOf("rock"))
        ).forEach { assertEquals("b", queue(it, tracks).first().id) }
        assertTrue(queue(RadioStation(), tracks).isEmpty())
        assertTrue(queue(RadioStation(trackIds = setOf("gone")), tracks).isEmpty())
        assertTrue(queue(artistRadio.copy(energy = Float.NaN), tracks).isEmpty())
        assertTrue(queue(artistRadio.copy(minutes = -1), tracks).isEmpty())
    }

    @Test fun timedSessionsStopOnTrackBoundariesAndRetuningRespectsRemainingTime() {
        val tracks = List(55) { song(it.toString()) }
        for (minutes in listOf(30, 60, 120)) {
            assertEquals(minutes / 3, queue(artistRadio.copy(minutes = minutes), tracks).size)
        }
        assertEquals(2, queue(artistRadio, tracks, left = 180_001L).size)
        assertEquals(0, queue(artistRadio, tracks, left = 0L).size)
        assertEquals(10, queue(artistRadio.copy(minutes = 30), tracks.map { it.copy(durationMs = 0L) }).size)
    }

    @Test fun continuousRefillsExcludeCurrentBatchAndUnavailableOrDuplicateTracks() {
        val tracks = List(64) { song(it.toString()) } + song("0") + song("removed").copy(isAvailable = false)
        val station = artistRadio.copy(minutes = 0)
        val first = queue(station, tracks).map { it.id }
        val refill = queue(station, tracks, exclude = first.toSet()).map { it.id }
        assertEquals(30, first.size)
        assertEquals(30, refill.size)
        assertEquals(60, (first + refill).distinct().size)
        assertFalse("removed" in first + refill)
    }

    @Test fun avoidIsStrictAcrossBatchesWhileReduceCanFallbackToSameArtist() {
        val tracks = listOf(song("a"), song("b"), song("c", "Beta"), song("d", "Beta"))
        val strict = artistRadio.copy(repetition = RadioRepetition.AVOID)
        assertEquals(listOf("Beta", "Alpha", "Beta", "Alpha"),
            queue(strict, tracks, previous = "ALPHA").map { it.artist })
        assertEquals(1, queue(strict, tracks.take(2)).size)
        assertEquals(2, queue(artistRadio, tracks.take(2)).size)
    }

    @Test fun historyOptOutAndForgottenGemsUseOnlyRealPlays() {
        val tracks = listOf(song("never"), song("forgotten").copy(lastPlayedAt = 1L),
            song("recent").copy(lastPlayedAt = now - 100L, isFavorite = true))
        val station = artistRadio.copy(excludeRecent = true, familiarity = 1f)
        val result = queue(station, tracks)
        assertEquals(listOf("forgotten", "never"), result.map { it.id })
        assertEquals(queue(station, tracks.map { it.copy(lastPlayedAt = null) }),
            queue(station, tracks, history = false).map { it.copy(lastPlayedAt = null) })
        assertEquals("recent", queue(artistRadio.copy(familiarity = 0f), tracks).first().id)
    }

    @Test fun manualCorrectionReplacesModelAndEnergyUsesSmartPlaylistScale() {
        val profile = ClapMoodProfile("a", 100L, 1L, CLAP_PROFILE_VERSION, 2L,
            mapOf("hype" to .7f, "sleep" to .4f))
        val loud = radioProfile(profile, null)
        val calm = radioProfile(profile, setOf("sleep"))
        assertEquals(.98f, radioEnergy(loud)!!, .0001f)
        assertEquals(.05f, radioEnergy(calm)!!, .0001f)
        assertNull(radioEnergy(radioProfile(profile.copy(modelVersion = "old"), null)))
        val tracks = listOf(song("a"), song("b"))
        val profiles = mapOf("a" to loud, "b" to calm)
        assertEquals("a", queue(artistRadio.copy(energy = 1f), tracks, profiles = profiles).first().id)
        assertEquals("b", queue(artistRadio.copy(energy = 0f), tracks, profiles = profiles).first().id)
        val mixed = artistRadio.copy(moods = mapOf("hype" to .1f, "sleep" to .9f))
        assertEquals("b", queue(mixed, tracks, profiles = profiles).first().id)
    }

    @Test fun feedbackSurvivesExclusionOfPlayingTrackAndReranksTheTail() {
        val tracks = listOf(song("a"), song("playing", "Beta", "Rock"), song("b", "Beta", "Rock"))
        val station = artistRadio.copy(similarIds = setOf("playing"))
        assertEquals("b", queue(station, tracks, exclude = setOf("playing")).first().id)
        val tonedDown = station.copy(reducedArtists = setOf(" beta "))
        assertEquals("a", queue(tonedDown, tracks, exclude = setOf("playing")).first().id)
    }
}
