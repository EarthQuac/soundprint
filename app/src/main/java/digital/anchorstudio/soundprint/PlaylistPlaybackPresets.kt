package digital.anchorstudio.soundprint

import android.content.Context

internal enum class PlaylistRepeatPreset { OFF, ALL, ONE }

internal data class PlaylistPlaybackPreset(
    val enabled: Boolean = false,
    val extraBass: Boolean = false,
    val shuffle: Boolean = false,
    val repeat: PlaylistRepeatPreset = PlaylistRepeatPreset.OFF,
    val loudnessLeveling: Boolean = false,
    val style: String = "custom"
)

internal fun playlistPresetForStyle(style: String): PlaylistPlaybackPreset = when (style.lowercase()) {
    "workout" -> PlaylistPlaybackPreset(true, extraBass = true, shuffle = false, repeat = PlaylistRepeatPreset.ALL, loudnessLeveling = true, style = "workout")
    "party" -> PlaylistPlaybackPreset(true, extraBass = true, shuffle = false, repeat = PlaylistRepeatPreset.ALL, loudnessLeveling = true, style = "party")
    "chill" -> PlaylistPlaybackPreset(true, extraBass = false, shuffle = false, repeat = PlaylistRepeatPreset.ALL, loudnessLeveling = true, style = "chill")
    "focus" -> PlaylistPlaybackPreset(true, extraBass = false, shuffle = false, repeat = PlaylistRepeatPreset.OFF, loudnessLeveling = true, style = "focus")
    "night-drive" -> PlaylistPlaybackPreset(true, extraBass = false, shuffle = false, repeat = PlaylistRepeatPreset.ALL, loudnessLeveling = true, style = "night-drive")
    "sleep" -> PlaylistPlaybackPreset(true, extraBass = false, shuffle = false, repeat = PlaylistRepeatPreset.OFF, loudnessLeveling = true, style = "sleep")
    "rediscover" -> PlaylistPlaybackPreset(true, extraBass = false, shuffle = false, repeat = PlaylistRepeatPreset.OFF, loudnessLeveling = true, style = "rediscover")
    "fresh" -> PlaylistPlaybackPreset(true, extraBass = false, shuffle = false, repeat = PlaylistRepeatPreset.OFF, loudnessLeveling = true, style = "fresh")
    "heavy-rotation" -> PlaylistPlaybackPreset(true, extraBass = false, shuffle = false, repeat = PlaylistRepeatPreset.ALL, loudnessLeveling = true, style = "heavy-rotation")
    else -> PlaylistPlaybackPreset(style = "custom")
}

internal fun defaultSmartPlaylistPreset(playlistId: String): PlaylistPlaybackPreset? = when (playlistId) {
    "preset-workout" -> playlistPresetForStyle("workout")
    "preset-night-drive" -> playlistPresetForStyle("night-drive")
    "preset-rediscover" -> playlistPresetForStyle("rediscover")
    "preset-fresh" -> playlistPresetForStyle("fresh")
    "preset-heavy-rotation" -> playlistPresetForStyle("heavy-rotation")
    else -> null
}

/** Per-playlist preferences are kept independently of the playlist's song list. */
internal class PlaylistPlaybackPresetStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("soundprint_playlist_playback_presets", Context.MODE_PRIVATE)

    fun get(playlistId: String): PlaylistPlaybackPreset = get(playlistId, PlaylistPlaybackPreset())

    fun get(playlistId: String, defaultValue: PlaylistPlaybackPreset): PlaylistPlaybackPreset {
        val key = playlistId
        if (!prefs.contains("${key}_enabled")) return defaultValue
        return PlaylistPlaybackPreset(
            enabled = prefs.getBoolean("${key}_enabled", false),
            extraBass = prefs.getBoolean("${key}_bass", false),
            shuffle = prefs.getBoolean("${key}_shuffle", false),
            repeat = runCatching {
                PlaylistRepeatPreset.valueOf(prefs.getString("${key}_repeat", "OFF") ?: "OFF")
            }.getOrDefault(PlaylistRepeatPreset.OFF),
            loudnessLeveling = prefs.getBoolean("${key}_leveling", false),
            style = prefs.getString("${key}_style", defaultValue.style) ?: defaultValue.style
        )
    }

    fun set(playlistId: String, preset: PlaylistPlaybackPreset) {
        prefs.edit()
            .putBoolean("${playlistId}_enabled", preset.enabled)
            .putBoolean("${playlistId}_bass", preset.extraBass)
            .putBoolean("${playlistId}_shuffle", preset.shuffle)
            .putString("${playlistId}_repeat", preset.repeat.name)
            .putBoolean("${playlistId}_leveling", preset.loudnessLeveling)
            .putString("${playlistId}_style", preset.style)
            .apply()
    }

    fun delete(playlistId: String) {
        prefs.edit()
            .remove("${playlistId}_enabled")
            .remove("${playlistId}_bass")
            .remove("${playlistId}_shuffle")
            .remove("${playlistId}_repeat")
            .remove("${playlistId}_leveling")
            .remove("${playlistId}_style")
            .apply()
    }
}
