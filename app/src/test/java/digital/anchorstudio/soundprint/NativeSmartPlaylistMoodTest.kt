package digital.anchorstudio.soundprint

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class NativeSmartPlaylistMoodTest {
    @Test fun smartPlaylistMoodChoicesUseOnlyTheCurrentDiscoverCatalog() {
        assertEquals(SoundprintMood.entries.map { it.id to it.title }, smartPlaylistMoodOptions)
        assertTrue(smartPlaylistMoodOptions.any { it.first == "romantic" })
        assertFalse(smartPlaylistMoodOptions.any { it.first == "nostalgic" })
        assertFalse(smartPlaylistMoodOptions.any { it.first == "dreamy" })
        assertFalse(smartPlaylistMoodOptions.any { it.first == "angry" })
    }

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

    @Test fun curatedWorkoutAndRoadTripMapToTheirLegacyLabels() {
        assertEquals(setOf("workout", "upbeat"), legacyMoodLabelsForClapVibe("work_out"))
        assertEquals(setOf("driving", "upbeat"), legacyMoodLabelsForClapVibe("road_trip"))
        assertEquals(setOf("intense", "confident"), legacyMoodLabelsForClapVibe("hype"))
        SoundprintMood.entries.forEach { mood ->
            assertTrue("Missing legacy mood mapping for ${mood.id}", legacyMoodLabelsForClapVibe(mood.id).isNotEmpty())
        }
    }

    @Test fun workOutAndRoadTripRemainDistinctLegacyAliases() {
        val gymTrack = track("content://music/workout-track")
        val roadTrack = track("content://music/road-track")
        val profiles = mapOf(
            gymTrack.id to AudioRuleProfile(
                energy = 97.0, moodLabel = "workout", moodLabels = setOf("workout", "upbeat")
            ),
            roadTrack.id to AudioRuleProfile(
                energy = 78.0, moodLabel = "driving", moodLabels = setOf("driving", "upbeat")
            )
        )
        val context = SmartPlaylistContext(
            tracks = listOf(gymTrack, roadTrack),
            stats = emptyMap(),
            audioProfiles = profiles
        )

        assertEquals(listOf(gymTrack), evaluateNativeSmartPlaylist(moodPlaylist("workout"), context))
        assertEquals(listOf(roadTrack), evaluateNativeSmartPlaylist(moodPlaylist("driving"), context))
    }

    @Test fun exactClapMoodIdsAreMatchableInSmartPlaylists() {
        val rainy = track("content://music/rainy-drive")
        val gym = track("content://music/gym")
        val hype = track("content://music/hype")
        val context = SmartPlaylistContext(
            tracks = listOf(rainy, gym, hype),
            stats = emptyMap(),
            audioProfiles = mapOf(
                rainy.id to AudioRuleProfile(moodIds = setOf("rainy_night_drive")),
                gym.id to AudioRuleProfile(moodIds = setOf("work_out")),
                hype.id to AudioRuleProfile(moodIds = setOf("hype"))
            )
        )
        assertEquals(listOf(rainy), evaluateNativeSmartPlaylist(moodPlaylist("rainy_night_drive"), context))
        assertEquals(listOf(gym), evaluateNativeSmartPlaylist(moodPlaylist("work_out"), context))
        assertEquals(listOf(hype), evaluateNativeSmartPlaylist(moodPlaylist("hype"), context))
    }

    @Test fun workoutPresetMatchesOnlyTheExactDiscoverWorkOutMood() {
        val workouts = listOf(
            track("content://music/workout-one"),
            track("content://music/workout-two")
        )
        val otherHighEnergy = (1..9).map { track("content://music/high-energy-$it") }
        val profiles = buildMap {
            workouts.forEach { put(it.id, AudioRuleProfile(
                energy = 96.0,
                moodIds = setOf("work_out"),
                moodLabels = setOf("workout", "upbeat", "party")
            )) }
            otherHighEnergy.forEachIndexed { index, song ->
                val moodId = if (index % 2 == 0) "party" else "energize"
                put(song.id, AudioRuleProfile(
                    energy = 98.0,
                    moodIds = setOf(moodId),
                    moodLabels = setOf("party", "upbeat", "intense")
                ))
            }
        }
        val playlist = nativeSmartPlaylistPresets().first { it.id == "preset-workout" }
        assertEquals(null, playlist.limit)
        val result = evaluateNativeSmartPlaylist(
            playlist,
            SmartPlaylistContext(tracks = workouts + otherHighEnergy, stats = emptyMap(), audioProfiles = profiles)
        )
        assertEquals("Workout must contain exactly the tracks Discover classifies as Work out.", workouts, result)
    }

    @Test fun nightDrivePresetMatchesItsSpecificClapMoment() {
        val rainyDrive = track("content://music/rainy-night-drive")
        val chillOnly = track("content://music/chill-only")
        val roadTrip = track("content://music/road-trip")
        val context = SmartPlaylistContext(
            tracks = listOf(rainyDrive, chillOnly, roadTrip),
            stats = emptyMap(),
            audioProfiles = mapOf(
                rainyDrive.id to AudioRuleProfile(moodIds = setOf("rainy_night_drive"), moodLabels = setOf("late-night", "driving")),
                chillOnly.id to AudioRuleProfile(moodIds = setOf("wind_down"), moodLabels = setOf("chill")),
                roadTrip.id to AudioRuleProfile(moodIds = setOf("road_trip"), moodLabels = setOf("driving", "upbeat"))
            )
        )
        val playlist = nativeSmartPlaylistPresets().first { it.id == "preset-night-drive" }
        assertEquals(listOf(rainyDrive), evaluateNativeSmartPlaylist(playlist, context))
    }

    @Test fun newCuratedMoodsHaveSmartPlaylistEnergyAndLegacyMappings() {
        assertTrue(legacyMoodLabelsForClapVibe("peaceful").contains("peaceful"))
        assertTrue(legacyMoodLabelsForClapVibe("sad_melancholy").containsAll(setOf("sad", "melancholy")))
        assertTrue(legacyMoodLabelsForClapVibe("party").contains("party"))
        assertTrue(legacyMoodLabelsForClapVibe("studying").contains("focus"))
        assertTrue(legacyMoodLabelsForClapVibe("winding_down").contains("chill"))
        assertTrue(legacyMoodLabelsForClapVibe("hype").containsAll(setOf("intense", "confident")))
    }

    @Test fun heavyRotationRemainsBasedOnActualPlayCount() {
        val heavy = track("content://music/heavy-rotation").copy(playCount = 7)
        val fresh = track("content://music/fresh-track").copy(playCount = 1)
        val playlist = nativeSmartPlaylistPresets().first { it.id == "preset-heavy-rotation" }
        assertEquals(listOf(heavy), evaluateNativeSmartPlaylist(
            playlist,
            SmartPlaylistContext(tracks = listOf(heavy, fresh), stats = emptyMap())
        ))
    }

    @Test fun familiarAliasesStillMatchClapMoodProfiles() {
        val workout = track("content://music/workout-alias")
        val chill = track("content://music/chill-alias")
        val context = SmartPlaylistContext(
            tracks = listOf(workout, chill),
            stats = emptyMap(),
            audioProfiles = mapOf(
                workout.id to AudioRuleProfile(moodLabels = setOf("workout"), moodIds = setOf("work_out")),
                chill.id to AudioRuleProfile(moodLabels = setOf("chill"), moodIds = setOf("wind_down"))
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
                    moodIds = setOf("work_out"),
                    moodLabels = setOf("workout", "upbeat")
                )
            )
        )

        assertEquals(listOf(rainyTrack), evaluateNativeSmartPlaylist(moodPlaylist("rainy_night_drive"), context))
        assertEquals(listOf(gymTrack), evaluateNativeSmartPlaylist(moodPlaylist("work_out"), context))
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
                chillTrack.id to AudioRuleProfile(moodIds = setOf("wind_down"), moodLabels = setOf("chill", "focus")),
                focusTrack.id to AudioRuleProfile(moodIds = setOf("focus"), moodLabels = setOf("focus", "instrumental")),
                legacyTrack.id to AudioRuleProfile(moodLabel = "chill")
            )
        )

        assertEquals(listOf(chillTrack, legacyTrack), evaluateNativeSmartPlaylist(moodPlaylist("chill"), context))
        assertEquals(listOf(chillTrack, focusTrack), evaluateNativeSmartPlaylist(moodPlaylist("focus"), context))
    }

    @Test fun automaticPlaylistsPreferenceControlsAllScreenResultCalculations() {
        val matching = track("content://music/smart-playlist-preference-match").copy(genre = "Electronic")
        val notMatching = track("content://music/smart-playlist-preference-no-match").copy(genre = "Rock")
        val playlist = NativeSmartPlaylist(
            id = "preference-test",
            name = "Electronic",
            groups = listOf(SmartConditionGroup(conditions = listOf(
                SmartCondition(field = SmartField.GENRE, operator = SmartOperator.EQ, value = "Electronic")
            )))
        )
        val context = SmartPlaylistContext(
            tracks = listOf(matching, notMatching),
            stats = emptyMap()
        )

        val enabledResults = evaluateSmartPlaylistResults(true, listOf(playlist), context)
        assertEquals(listOf(matching), enabledResults[playlist.id])

        val pausedResults = evaluateSmartPlaylistResults(false, listOf(playlist), context)
        assertEquals(emptyList<MusicTrack>(), pausedResults[playlist.id])
        assertTrue(pausedResults.containsKey(playlist.id))
    }

}
