package digital.anchorstudio.soundprint

import android.content.SharedPreferences

/** A retry marker survives eviction of its diagnostic. All paths run off the UI thread. */
internal class ClapScanFailures(private val db: MusicLibraryDatabase) {
    fun migrate(prefs: SharedPreferences) = synchronized(migrationLock) {
        // A failed center clip (e.g. a silent bridge) says nothing about the whole song.
        // Retry old failures once. Keep any subsequent failures for explicit retry.
        if (prefs.getString("failure_audio_version", null) == CLAP_MODEL_VERSION) return@synchronized
        clear()
        check(prefs.edit().remove("failures").putString("failure_audio_version", CLAP_MODEL_VERSION).commit())
    }

    fun forTracks(ids: List<String>): Map<String, String> {
        require(ids.size <= SoundprintLimits.MAX_BATCH_SIZE)
        if (ids.isEmpty()) return emptyMap()
        return db.readableDatabase.rawQuery(
            "SELECT track_id,message FROM clap_scan_failures WHERE track_id IN (${ids.joinToString(",") { "?" }})",
            ids.toTypedArray()
        ).use { c -> buildMap {
            while (c.moveToNext()) put(c.getString(0), c.getString(1)?.moodScanText() ?: FALLBACK)
        } }
    }

    fun page(offset: Int): Map<String, String> = db.readableDatabase.rawQuery(
        """SELECT f.track_id,f.message FROM clap_scan_failures f JOIN tracks t ON t.id=f.track_id
            WHERE t.is_available=1 AND NOT EXISTS(SELECT 1 FROM soundprint_trash s WHERE s.track_id=t.id)
            ORDER BY f.track_id LIMIT ? OFFSET ?""",
        arrayOf(SoundprintLimits.BATCH_SIZE.toString(), offset.coerceAtLeast(0).toString())
    ).use { c -> buildMap {
        while (c.moveToNext()) put(c.getString(0), c.getString(1)?.moodScanText() ?: FALLBACK)
    } }

    fun record(id: String, message: String) {
        val sql = db.writableDatabase
        sql.beginTransaction()
        try {
            sql.execSQL("INSERT OR REPLACE INTO clap_scan_failures(track_id,message) SELECT id,? FROM tracks WHERE id=?",
                arrayOf(message.take(512), id))
            trim()
            sql.setTransactionSuccessful()
        } finally {
            sql.endTransaction()
        }
    }

    private fun trim() {
        db.writableDatabase.execSQL("""UPDATE clap_scan_failures SET message=NULL
            WHERE rowid <= (SELECT rowid FROM clap_scan_failures WHERE message IS NOT NULL
            ORDER BY rowid DESC LIMIT 1 OFFSET ${SoundprintLimits.MAX_ERRORS}) AND message IS NOT NULL""")
    }

    fun remove(ids: Collection<String>) {
        require(ids.size <= SoundprintLimits.MAX_BATCH_SIZE)
        if (ids.isNotEmpty()) db.writableDatabase.delete("clap_scan_failures",
            "track_id IN (${ids.joinToString(",") { "?" }})", ids.toTypedArray())
    }

    fun clear() = db.writableDatabase.delete("clap_scan_failures", null, null)

    private companion object {
        val migrationLock = Any()
        const val FALLBACK = "Could not analyse this song. Retry or assign a mood."
    }
}
