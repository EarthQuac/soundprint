package digital.anchorstudio.soundprint

import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PlaylistPlaybackPresetStoreTest {
    private lateinit var context: Context
    private lateinit var store: PlaylistPlaybackPresetStore

    @Before fun setUp() {
        context = RuntimeEnvironment.getApplication()
        context.getSharedPreferences("soundprint_playlist_playback_presets", Context.MODE_PRIVATE)
            .edit().clear().commit()
        store = PlaylistPlaybackPresetStore(context)
    }

    @Test fun presetsPersistIndependentlyPerPlaylist() {
        val workouts = PlaylistPlaybackPreset(
            enabled = true,
            extraBass = true,
            shuffle = true,
            repeat = PlaylistRepeatPreset.ALL,
            loudnessLeveling = true
        )
        val chill = PlaylistPlaybackPreset(enabled = true, repeat = PlaylistRepeatPreset.ONE)

        store.set("workouts", workouts)
        store.set("chill", chill)

        assertEquals(workouts, store.get("workouts"))
        assertEquals(chill, store.get("chill"))
        assertEquals(PlaylistPlaybackPreset(), store.get("unknown"))
    }

    @Test fun smartPlaylistDefaultsMatchTheirMood() {
        val workout = defaultSmartPlaylistPreset("preset-workout")
        val nightDrive = defaultSmartPlaylistPreset("preset-night-drive")
        assertTrue(workout?.enabled == true)
        assertTrue(workout?.extraBass == true)
        assertTrue(workout?.loudnessLeveling == true)
        assertFalse(workout?.shuffle == true)
        assertFalse(nightDrive?.extraBass == true)
        assertTrue(nightDrive?.loudnessLeveling == true)
        assertEquals(null, defaultSmartPlaylistPreset("custom-rule"))
    }

    @Test fun everyBuiltInPlaylistPresetKeepsShuffleOffByDefault() {
        listOf("workout", "party", "chill", "focus", "night-drive", "sleep", "rediscover", "fresh", "heavy-rotation")
            .forEach { style -> assertFalse("$style must not enable shuffle automatically", playlistPresetForStyle(style).shuffle) }
    }

    @Test fun explicitUserChoiceOverridesSmartPlaylistDefaultAndPersistsStyle() {
        val default = defaultSmartPlaylistPreset("preset-workout")!!
        assertTrue(store.get("preset-workout", default).extraBass)
        val disabled = default.copy(enabled = false, style = "custom")
        store.set("preset-workout", disabled)
        assertEquals(disabled, store.get("preset-workout", default))
    }

    @Test fun invalidSavedRepeatFallsBackToOff() {
        context.getSharedPreferences("soundprint_playlist_playback_presets", Context.MODE_PRIVATE)
            .edit().putString("broken_repeat", "NOT_A_REPEAT").commit()

        assertEquals(PlaylistRepeatPreset.OFF, store.get("broken").repeat)
    }

    @Test fun deletingPlaylistRemovesOnlyItsPreset() {
        store.set("workouts", PlaylistPlaybackPreset(enabled = true, extraBass = true))
        store.set("chill", PlaylistPlaybackPreset(enabled = true, shuffle = true))

        store.delete("workouts")

        assertEquals(PlaylistPlaybackPreset(), store.get("workouts"))
        assertTrue(store.get("chill").enabled)
        assertTrue(store.get("chill").shuffle)
        assertFalse(store.get("chill").extraBass)
    }
}
