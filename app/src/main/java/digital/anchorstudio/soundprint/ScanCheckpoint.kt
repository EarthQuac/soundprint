package digital.anchorstudio.soundprint

import android.content.Context
import android.util.Base64
import androidx.work.Data

/** WorkManager clears progress while re-enqueueing. Keep only the latest counters,
 * never a title, URI, prediction deadline or copy of the actual analysis. */
internal class ScanCheckpoint(app: Context, private val name: String) {
    private val prefs = app.getSharedPreferences("scan_checkpoints", Context.MODE_PRIVATE)

    fun save(id: String, counters: Data) {
        val snapshot = ScanProgressTime(ScanProgressTime.decode(counters).condition).encode(counters)
        val encoded = Base64.encodeToString(snapshot.toByteArray(), Base64.NO_WRAP)
        prefs.edit().putString(name, "$id:$encoded").apply()
    }

    fun restore(id: String): Data {
        val value = prefs.getString(name, null)?.takeIf { it.startsWith("$id:") } ?: return Data.EMPTY
        return runCatching { Data.fromByteArray(Base64.decode(value.substringAfter(':'), Base64.NO_WRAP)) }
            .getOrDefault(Data.EMPTY)
    }

    fun clear() = prefs.edit().remove(name).apply()
}
