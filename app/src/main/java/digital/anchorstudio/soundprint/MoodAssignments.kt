package digital.anchorstudio.soundprint

import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

/** One entry per song. Preserve selection order for features that need a single primary mood. */
internal object MoodAssignments {
    const val KEY = "mood_corrections"
    private val catalogue = SoundprintMood.entries.associateBy { it.id }

    fun titles(ids: Set<String>) = ids.joinToString(", ") { catalogue.getValue(it).title }

    private fun ids(value: Any?): Set<String> = buildSet {
        when (value) {
            is String -> if (value in catalogue) add(value)
            is JSONArray -> for (index in 0 until value.length()) {
                val id = value.optString(index)
                if (id in catalogue) add(id)
            }
        }
    }

    fun read(prefs: SharedPreferences): Map<String, Set<String>> {
        val raw = prefs.getString(KEY, null) ?: return emptyMap()
        val json = runCatching { JSONObject(raw) }.getOrNull() ?: return emptyMap()
        return buildMap {
            for (trackId in json.keys()) {
                val moods = ids(json.opt(trackId))
                if (moods.isNotEmpty()) put(trackId, moods)
            }
        }
    }

    // Compare only this song. A delayed Undo must neither overwrite a later edit
    // nor roll back changes to a different song. Call on the IO dispatcher.
    @Synchronized
    fun replace(prefs: SharedPreferences, trackId: String, expected: Set<String>, next: Set<String>): Boolean {
        require(next.all { it in catalogue })
        val previous = prefs.getString(KEY, null)
        val json = JSONObject(previous ?: "{}")
        if (ids(json.opt(trackId)) != expected) return false
        when (next.size) {
            0 -> json.remove(trackId)
            1 -> json.put(trackId, next.first())
            else -> json.put(trackId, JSONArray(next.toList()))
        }
        if (!prefs.edit().putString(KEY, json.toString()).commit()) {
            // Android changes the in-memory value even if writing to disk fails.
            prefs.edit().putString(KEY, previous).apply()
            error("Could not save moods")
        }
        return true
    }

    @Synchronized
    fun clear(prefs: SharedPreferences) {
        check(prefs.edit().remove(KEY).commit())
    }
}
