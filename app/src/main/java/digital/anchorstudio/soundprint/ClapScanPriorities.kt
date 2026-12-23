package digital.anchorstudio.soundprint

import android.content.SharedPreferences
import org.json.JSONArray

/** UI and worker have separate scanners but share the same process-local preferences. */
internal class ClapScanPriorities(private val preferences: SharedPreferences) {
    private var encoded: String? = null
    private var cached = emptyList<ClapAssignment>()

    @Synchronized
    fun read(): List<ClapAssignment> {
        val value = preferences.getString(KEY, null)
        if (value != encoded) {
            cached = runCatching {
                val rows = JSONArray(value ?: "[]")
                List(rows.length()) { index ->
                    val row = rows.getJSONArray(index)
                    ClapAssignment(row.getString(0), ClapPriority.valueOf(row.getString(1)))
                }
            }.getOrDefault(emptyList())
            encoded = value
        }
        return cached
    }

    fun assign(id: String, priority: ClapPriority) = synchronized(writeLock) {
        val current = read()
        val updated = current.assign(id, priority)
        if (updated !== current) save(updated)
        updated
    }

    fun remove(ids: Set<String>) = synchronized(writeLock) {
        val current = read()
        if (current.any { it.id in ids }) save(current.filterNot { it.id in ids })
    }

    private fun save(entries: List<ClapAssignment>) {
        val rows = JSONArray()
        for (entry in entries) rows.put(JSONArray().put(entry.id).put(entry.priority.name))
        preferences.edit().putString(KEY, rows.toString()).apply()
    }

    companion object {
        const val KEY = "analysis_priorities"
        private val writeLock = Any()
    }
}
