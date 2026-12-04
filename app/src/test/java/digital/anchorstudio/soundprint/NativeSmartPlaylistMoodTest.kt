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

    @Test fun exactClapMoodIdsAreMatchableInSmartPlaylists() {
        val rainy = track("content://music/rainy-drive")
        val gym = track("content://music/gym")
        val context = SmartPlaylistContext(
            tracks = listOf(rainy, gym),
            stats = emptyMap(),
            audioProfiles = mapOf(
                rainy.id to AudioRuleProfile(moodIds = setOf("rainy_night_drive")),
                gym.id to AudioRuleProfile(moodIds = setOf("gym_beast_mode"))
            )
        )
        assertEquals(listOf(rainy), evaluateNativeSmartPlaylist(moodPlaylist("rainy_night_drive"), context))
        assertEquals(listOf(gym), evaluateNativeSmartPlaylist(moodPlaylist("gym_beast_mode"), context))
    }

    @Test fun familiarAliasesStillMatchClapMoodProfiles() {
        val workout = track("content://music/workout-alias")
        val chill = track("content://music/chill-alias")
        val context = SmartPlaylistContext(
            tracks = listOf(workout, chill),
            stats = emptyMap(),
            audioProfiles = mapOf(
                workout.id to AudioRuleProfile(moodLabels = setOf("workout"), moodIds = setOf("gym_beast_mode")),
                chill.id to AudioRuleProfile(moodLabels = setOf("chill"), moodIds = setOf("lo_fi_chill"))
            )
        )
        assertEquals(listOf(workout), evaluateNativeSmartPlaylist(moodPlaylist("workout"), context))
        assertEquals(listOf(chill), evaluateNativeSmartPlaylist(moodPlaylist("chill"), context))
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
    @Test fun exactClapMoodIdsFeedSmartPlaylistsWithoutLegacyLabelLoss() {
        val rainyTrack = track("content://music/rainy-drive")
        val gymTrack = track("content://music/gym-mode")
        val context = SmartPlaylistContext(
            tracks = listOf(rainyTrack, gymTrack),
            stats = emptyMap(),
            audioProfiles = mapOf(
                rainyTrack.id to AudioRuleProfile(moodIds = setOf("rainy_night_drive")),
                gymTrack.id to AudioRuleProfile(
                    moodIds = setOf("gym_beast_mode"),
                    moodLabels = setOf("workout", "upbeat")
                )
            )
        )

        assertEquals(listOf(rainyTrack), evaluateNativeSmartPlaylist(moodPlaylist("rainy_night_drive"), context))
        assertEquals(listOf(gymTrack), evaluateNativeSmartPlaylist(moodPlaylist("gym_beast_mode"), context))
        assertEquals(listOf(gymTrack), evaluateNativeSmartPlaylist(moodPlaylist("workout"), context))
    }

    @Test fun restoredBasicMoodsMatchClapVibesAndLegacyProfiles() {
        val chillTrack = track("content://music/chill")
        val focusTrack = track("content://music/focus")
        val legacyTrack = track("content://music/legacy-chill")
        val context = SmartPlaylistContext(
            tracks = listOf(chillTrack, focusTrack, legacyTrack),
            stats = emptyMap(),
            audioProfiles = mapOf(
                chillTrack.id to AudioRuleProfile(moodIds = setOf("lo_fi_chill"), moodLabels = setOf("chill", "focus")),
                focusTrack.id to AudioRuleProfile(moodIds = setOf("deep_focus"), moodLabels = setOf("focus", "instrumental")),
                legacyTrack.id to AudioRuleProfile(moodLabel = "chill")
            )
        )

        assertEquals(listOf(chillTrack, legacyTrack), evaluateNativeSmartPlaylist(moodPlaylist("chill"), context))
        assertEquals(listOf(chillTrack, focusTrack), evaluateNativeSmartPlaylist(moodPlaylist("focus"), context))
    }

}
