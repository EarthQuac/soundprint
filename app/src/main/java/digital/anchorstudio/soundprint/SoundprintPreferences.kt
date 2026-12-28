package digital.anchorstudio.soundprint

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.soundprintPreferences by preferencesDataStore(name = "soundprint_preferences")

internal data class SoundprintThemeSettings(
    val themeMode: String = "dark",
    val palette: String = "Lavender",
    val lockScreenPlayerEnabled: Boolean = false
)

/** Shared theme and lock-screen preferences. Theme values retain legacy defaults for existing installs. */
internal object SoundprintPreferences {
    private val themeModeKey = stringPreferencesKey("theme_mode")
    private val paletteKey = stringPreferencesKey("palette")
    private val lockScreenPlayerKey = booleanPreferencesKey("lock_screen_player_enabled")

    fun themeSettings(context: Context): Flow<SoundprintThemeSettings> =
        context.applicationContext.soundprintPreferences.data.map { values ->
            val legacy = context.applicationContext.getSharedPreferences("soundprint_native_preferences", Context.MODE_PRIVATE)
            SoundprintThemeSettings(
                themeMode = values[themeModeKey] ?: (legacy.getString("theme", "dark") ?: "dark"),
                palette = values[paletteKey] ?: (legacy.getString("palette", "Lavender") ?: "Lavender"),
                lockScreenPlayerEnabled = values[lockScreenPlayerKey] ?: false
            )
        }

    suspend fun setThemeMode(context: Context, value: String) {
        val safe = value.takeIf { it in setOf("dark", "light", "system") } ?: "dark"
        context.applicationContext.soundprintPreferences.edit { it[themeModeKey] = safe }
        context.applicationContext.getSharedPreferences("soundprint_native_preferences", Context.MODE_PRIVATE)
            .edit().putString("theme", safe).apply()
    }

    suspend fun setPalette(context: Context, value: String) {
        val safe = value.takeIf { it in setOf("Amber", "Blue", "Emerald", "Mono", "Lavender", "Aurora", "Sakura", "Vesper") } ?: "Lavender"
        context.applicationContext.soundprintPreferences.edit { it[paletteKey] = safe }
        context.applicationContext.getSharedPreferences("soundprint_native_preferences", Context.MODE_PRIVATE)
            .edit().putString("palette", safe).apply()
    }

    suspend fun setLockScreenPlayerEnabled(context: Context, enabled: Boolean) {
        context.applicationContext.soundprintPreferences.edit { it[lockScreenPlayerKey] = enabled }
        context.applicationContext.getSharedPreferences("soundprint_native_preferences", Context.MODE_PRIVATE)
            .edit().putBoolean("lock_screen_player_enabled", enabled).apply()
    }
}

/** Device-only Settings queries. App backup includes only the theme DataStore. */
internal class SettingsSearchHistory(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("settings_search_history", Context.MODE_PRIVATE)

    fun recent(): List<String> = (0..2).mapNotNull { prefs.getString("term_$it", null) }

    fun commit(query: String): List<String> {
        val term = query.trim()
        if (term.isEmpty()) return recent()
        val next = (listOf(term) + recent().filterNot { it.equals(term, ignoreCase = true) }).take(3)
        val edit = prefs.edit().clear()
        next.forEachIndexed { index, value -> edit.putString("term_$index", value) }
        edit.apply()
        return next
    }

    fun clear() = prefs.edit().clear().apply()
}


internal val SHORT_TRACK_SECONDS = listOf(0, 5, 10, 15, 20, 25, 30)

/** Zero disables the filter. Unknown durations are never evidence of a short track. */
internal fun isShortTrack(durationMs: Long, cutoffSeconds: Int): Boolean =
    durationMs > 0L && durationMs < cutoffSeconds * 1_000L

internal object SoundprintImportPreferences {
    const val CUTOFF_KEY = "short_track_cutoff_seconds"

    fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences("soundprint_native_preferences", Context.MODE_PRIVATE)

    // Preserve each old switch until the user makes a choice in either control.
    private fun savedCutoff(context: Context): Int? =
        prefs(context).getInt(CUTOFF_KEY, -1).takeIf { it in SHORT_TRACK_SECONDS }

    fun importCutoffSeconds(context: Context): Int = savedCutoff(context)
        ?: if (prefs(context).getBoolean("skip_short_import_tracks", false)) 5 else 0

    fun playbackCutoffSeconds(context: Context): Int = savedCutoff(context)
        ?: if (context.applicationContext.getSharedPreferences("soundprint_playback_options", Context.MODE_PRIVATE)
                .getBoolean("ignore_short_tracks", false)) 30 else 0

    fun setCutoffSeconds(context: Context, seconds: Int) {
        require(seconds in SHORT_TRACK_SECONDS)
        prefs(context).edit().putInt(CUTOFF_KEY, seconds).apply()
    }
}
