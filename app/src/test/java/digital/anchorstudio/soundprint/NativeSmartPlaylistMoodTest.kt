package digital.anchorstudio.soundprint

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class NativeSmartPlaylistMoodTest {
    private fun track(uri: String) = MusicTrack(
        id = UUID.nameUUIDFromBytes(uri.toByteArray()).toString(),
        uri = uri, title = uri.substringAfterLast('/'), artist = "Artist", album = "Album",
        albumArtist = "Artist", genre = "Hip-Hop", durationMs = 180_000,
        trackNumber = 1, year = 2025, mimeType = "audio/mpeg", sizeBytes = 1024,
        modifiedAt = 100, folder = "Music", artworkUri = null, addedAt = 100,
        isFavorite = false, playCount = 0, lastPlayedAt = null
    )

    private fun moodPlaylist(label: String) = NativeSmartPlaylist(
        name = label,
        groups = listOf(SmartConditionGroup(conditions = listOf(
            SmartCondition(field = SmartField.MOOD_LABEL, operator = SmartOperator.EQ, value = label)
        )))
    )

    @Test fun clap2WorkoutAndHeavyVibesMapToDifferentLegacyLabels() {
        assertEquals(setOf("workout", "upbeat"), legacyMoodLabelsForClapVibe("gym_beast_mode"))
        assertEquals(setOf("intense", "angry"), legacyMoodLabelsForClapVibe("heavy_and_aggressive"))
        SoundprintMood.entries.forEach { mood ->
            assertTrue("Missing legacy mood mapping for ${mood.id}", legacyMoodLabelsForClapVibe(mood.id).isNotEmpty())
        }
    }

    @Test fun workoutAndIntenseAreSeparateLegacyAliasesForNewVibes() {
        val gymTrack = track("content://music/gym-track")
        val heavyTrack = track("content://music/heavy-track")
        val profiles = mapOf(
            gymTrack.id to AudioRuleProfile(
                energy = 97.0, moodLabel = "workout", moodLabels = setOf("workout", "upbeat")
            ),
            heavyTrack.id to AudioRuleProfile(
                energy = 99.0, moodLabel = "intense", moodLabels = setOf("intense", "angry")
            )
        )
        val context = SmartPlaylistContext(
            tracks = listOf(gymTrack, heavyTrack),
            stats = emptyMap(),
            audioProfiles = profiles
        )

        assertEquals(listOf(gymTrack), evaluateNativeSmartPlaylist(moodPlaylist("workout"), context))
        assertEquals(listOf(heavyTrack), evaluateNativeSmartPlaylist(moodPlaylist("intense"), context))
    }

    @Test fun legacySingleMoodLabelProfilesStillMatch() {
        val legacyTrack = track("content://music/legacy-workout")
        val context = SmartPlaylistContext(
            tracks = listOf(legacyTrack),
            stats = emptyMap(),
            audioProfiles = mapOf(legacyTrack.id to AudioRuleProfile(moodLabel = "workout"))
        )
        assertEquals(listOf(legacyTrack), evaluateNativeSmartPlaylist(moodPlaylist("workout"), context))
    }
}
