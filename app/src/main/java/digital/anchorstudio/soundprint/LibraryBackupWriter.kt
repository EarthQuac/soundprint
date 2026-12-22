package digital.anchorstudio.soundprint

import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.util.Base64
import java.io.Writer
import org.json.JSONObject

/** Only trusted in-app Undo includes scan state that can drive cleanup actions. */
internal enum class LibraryBackupScope { EXPORT, UNDO, HISTORY, RECYCLE_BIN }

/**
 * Keep the version-one JSON wire format while emitting one row at a time.
 * Only fixed, application-owned table names reach this query.
 */
internal fun SQLiteDatabase.writeLibraryTables(
    writer: Writer,
    tables: List<String>,
    scope: LibraryBackupScope,
    recycled: Set<String>
) {
    writer.write("{")
    var firstTable = true
    for (table in tables) {
        val sql = when (scope) {
            LibraryBackupScope.HISTORY -> when (table) {
                "tracks" -> "SELECT id,play_count,last_played_at FROM tracks WHERE play_count>0 OR last_played_at IS NOT NULL"
                "history_events" -> "SELECT * FROM history_events"
                else -> continue
            }
            LibraryBackupScope.RECYCLE_BIN -> when (table) {
                "tracks", "track_sources", "soundprint_trash", "soundprint_fingerprints", "clap_audio_embeddings",
                "playlist_tracks", "audio_analysis_cache", "history_events", "managed_playlist_tracks",
                "rediscovery_session_tracks", "recycle_bin", "clap_scan_failures" -> "SELECT * FROM $table"
                else -> continue
            }
            LibraryBackupScope.UNDO -> when (table) {
                "ts_state" -> "SELECT * FROM ts_state WHERE slot=1"
                "ts_nodes", "ts_matches" -> "SELECT * FROM $table WHERE run IN (SELECT run FROM ts_state WHERE slot=1)"
                else -> "SELECT * FROM $table"
            }
            LibraryBackupScope.EXPORT -> "SELECT * FROM $table"
        }
        if (!firstTable) writer.write(",")
        firstTable = false
        writer.write(JSONObject.quote(table))
        writer.write(":[")
        rawQuery(sql, null).use { cursor ->
            val columns = cursor.columnNames
            var firstRow = true
            while (cursor.moveToNext()) {
                if (scope == LibraryBackupScope.RECYCLE_BIN && !cursor.belongsToTrash(table, recycled)) continue
                val row = JSONObject()
                columns.forEachIndexed { index, name ->
                    val value: Any? = when (cursor.getType(index)) {
                        Cursor.FIELD_TYPE_NULL -> JSONObject.NULL
                        Cursor.FIELD_TYPE_INTEGER -> cursor.getLong(index)
                        Cursor.FIELD_TYPE_FLOAT -> cursor.getDouble(index)
                        Cursor.FIELD_TYPE_BLOB -> Base64.encodeToString(cursor.getBlob(index), Base64.NO_WRAP)
                        else -> cursor.getString(index)
                    }
                    row.put(name, value ?: JSONObject.NULL)
                }
                if (!firstRow) writer.write(",")
                firstRow = false
                writer.write(row.toString())
            }
        }
        writer.write("]")
    }
    writer.write("}")
}

private fun Cursor.belongsToTrash(table: String, ids: Set<String>): Boolean {
    if (table == "audio_analysis_cache") {
        val key = getString(getColumnIndexOrThrow("fingerprint"))
        if (!key.startsWith("clap:") && !key.startsWith("twinsense:")) return false
        val start = key.indexOf(':') + 1
        val end = key.indexOf(':', start)
        return end > start && key.substring(start, end) in ids
    }
    val column = if (table == "tracks") "id" else "track_id"
    return getString(getColumnIndexOrThrow(column)) in ids
}
