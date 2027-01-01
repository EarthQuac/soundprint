package digital.anchorstudio.soundprint

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.util.JsonReader
import java.io.File
import java.io.StringReader
import java.nio.ByteBuffer
import java.util.UUID
import org.json.JSONArray

/**
 * All methods run on the scanner's IO dispatcher, under its process-wide mutex.
 * Candidate index rows are scratch data. Only changing the single published run
 * pointer makes a complete generation visible, including after process death.
 */
internal class TwinSenseStore(private val context: Context, private val library: MusicLibraryManager) :
    TwinSenseCandidates.Pages {
    private val db get() = MusicLibraryDatabase.getInstance(context).writableDatabase

    companion object {
        const val PAGE_SIZE = 10
        private const val ADVANCED = "advanced:"
        private const val BASIC = "basic:"
        private const val BATCH = SoundprintLimits.BATCH_SIZE
        private const val PREFS = "soundprint_soundprint"

        fun createSchema(db: SQLiteDatabase) {
            db.execSQL("CREATE TABLE IF NOT EXISTS ts_state(slot INTEGER PRIMARY KEY, run TEXT NOT NULL, scanned INTEGER, reused INTEGER, failed INTEGER, completed INTEGER)")
            db.execSQL("CREATE TABLE IF NOT EXISTS ts_samples(id TEXT PRIMARY KEY, size INTEGER, modified INTEGER, mime TEXT, signature TEXT)")
            db.execSQL("CREATE TABLE IF NOT EXISTS ts_input(id TEXT PRIMARY KEY, parent TEXT, sample TEXT, hash TEXT, title TEXT, file TEXT, duration INTEGER, bands BLOB)")
            db.execSQL("CREATE INDEX IF NOT EXISTS ts_duration ON ts_input(duration,id)")
            db.execSQL("CREATE TABLE IF NOT EXISTS ts_keys(term TEXT, id TEXT, PRIMARY KEY(term,id)) WITHOUT ROWID")
            db.execSQL("""CREATE TABLE IF NOT EXISTS ts_nodes(
                seq INTEGER PRIMARY KEY, run TEXT, id TEXT, size INTEGER, modified INTEGER, quality REAL, added INTEGER,
                active INTEGER DEFAULT 0, component INTEGER, cleanup INTEGER, UNIQUE(run,id))""")
            db.execSQL("CREATE INDEX IF NOT EXISTS ts_rank ON ts_nodes(run,active,cleanup,quality DESC,added DESC,seq)")
            db.execSQL("""CREATE TABLE IF NOT EXISTS ts_matches(
                seq INTEGER PRIMARY KEY, run TEXT, a TEXT, b TEXT, kind TEXT, confidence INTEGER, warning INTEGER,
                reasons TEXT, eligible INTEGER, rank INTEGER, component INTEGER, priority INTEGER, UNIQUE(run,a,b))""")
            db.execSQL("CREATE INDEX IF NOT EXISTS ts_order ON ts_matches(run,priority DESC,component,rank DESC,seq)")
            db.execSQL("CREATE INDEX IF NOT EXISTS ts_component ON ts_matches(run,component,rank DESC)")
            db.execSQL("CREATE INDEX IF NOT EXISTS ts_edges ON ts_matches(run,seq)")
            db.execSQL("CREATE INDEX IF NOT EXISTS ts_members ON ts_nodes(run,seq)")
            db.execSQL("CREATE TABLE IF NOT EXISTS ts_undo(token TEXT, id TEXT, removed INTEGER, PRIMARY KEY(token,id))")
        }

        fun clear(db: SQLiteDatabase) {
            for (table in listOf("ts_state", "ts_input", "ts_samples", "ts_keys", "ts_matches", "ts_nodes", "ts_undo")) {
                db.delete(table, null, null)
            }
        }
    }

    private inline fun transaction(block: (SQLiteDatabase) -> Unit) {
        val database = db
        database.beginTransactionNonExclusive()
        try {
            block(database)
            database.setTransactionSuccessful()
        } finally {
            database.endTransaction()
        }
    }

    // The published run key travels with every page and undo snapshot. Older runs used bare UUIDs.
    fun beginRun(advanced: Boolean?, session: String? = null): String {
        val prefix = when (advanced) {
            true -> ADVANCED
            false -> BASIC
            null -> "" // Importing a legacy scan with no recorded mode.
        }
        val run = prefix + (session ?: UUID.randomUUID().toString())
        if (session != null && db.rawQuery("SELECT 1 FROM ts_state WHERE run=? AND slot IN (1,2)",
                arrayOf(run)).use { it.moveToFirst() }) return run
        transaction { database ->
            for (table in listOf("ts_nodes", "ts_matches")) {
                database.delete(table, "run NOT IN (SELECT run FROM ts_state WHERE slot=1)", null)
            }
            database.delete("ts_state", "slot=3", null)
            database.delete("ts_keys", null, null)
            database.delete("ts_input", null, null)
            database.delete("ts_samples", "id NOT IN (SELECT id FROM tracks)", null)
            database.execSQL("INSERT OR REPLACE INTO ts_state(slot,run) VALUES(2,?)", arrayOf(run))
        }
        return run
    }

    // Slot 2 commits indexed tracks and comparison offset with the rows they describe.
    // Slot 3 holds the exact immutable candidate count. Only slot 1 is visible to readers.
    data class Resume(val done: Int, val reused: Int, val failed: Int, val compared: Long,
                      val pairs: Long?, val matches: Long, val published: Boolean)

    fun resume(run: String) = db.rawQuery("""SELECT scanned,reused,failed,completed,
        (SELECT scanned FROM ts_state WHERE slot=3 AND run=s.run),
        (SELECT COUNT(*) FROM ts_matches WHERE run=s.run),slot
        FROM ts_state s WHERE run=? AND slot IN (1,2)""", arrayOf(run)).use { c ->
        check(c.moveToFirst())
        Resume(c.getInt(0), c.getInt(1), c.getInt(2), c.getLong(3),
            if (c.isNull(4)) null else c.getLong(4), c.getLong(5), c.getInt(6) == 1)
    }

    fun indexRows(): Long = db.rawQuery("""SELECT (SELECT COUNT(*) FROM ts_keys) +
        (SELECT COUNT(*) FROM ts_input WHERE duration>0 AND bands IS NOT NULL)""", null)
        .use { it.moveToFirst(); it.getLong(0) }

    fun counted(run: String, pairs: Long) = transaction { database ->
        requireSlot(run, 2)
        database.execSQL("INSERT OR REPLACE INTO ts_state(slot,run,scanned) VALUES(3,?,?)", arrayOf<Any>(run, pairs))
    }

    fun hasStaging() = db.rawQuery("SELECT 1 FROM ts_state WHERE slot=2", null).use { it.moveToFirst() }

    fun staged(tracks: List<MusicTrack>): Set<String> {
        if (tracks.isEmpty()) return emptySet()
        val ids = tracks.map { it.id }.toTypedArray()
        return db.rawQuery("SELECT id FROM ts_input WHERE id IN (${ids.joinToString(",") { "?" }})", ids)
            .use { c -> buildSet { while (c.moveToNext()) add(c.getString(0)) } }
    }

    /** Previews never decompress or materialise the fingerprint collection. */
    fun fingerprintIds(tracks: List<MusicTrack>): Set<String> {
        if (tracks.isEmpty()) return emptySet()
        val ids = tracks.map { it.id }
        return db.rawQuery("""SELECT f.track_id FROM soundprint_fingerprints f JOIN tracks t ON t.id=f.track_id
            WHERE f.track_id IN (${ids.joinToString(",") { "?" }}) AND f.fingerprint_version=?
              AND f.source_size=t.size_bytes AND f.source_modified_at=t.modified_at
              AND f.frame_count BETWEEN 8 AND $MAX_TWINSENSE_FRAMES AND f.feature_bands=24
              AND length(f.compressed_features) BETWEEN 1 AND $MAX_TWINSENSE_COMPRESSED_BYTES""",
            (ids + TwinSenseFingerprint.CURRENT_VERSION.toString()).toTypedArray()).use { c ->
            buildSet { while (c.moveToNext()) add(c.getString(0)) }
        }
    }

    private fun requireSlot(run: String, slot: Int) {
        check(db.rawQuery("SELECT 1 FROM ts_state WHERE slot=? AND run=?", arrayOf(slot.toString(), run))
            .use { it.moveToFirst() }) { "The library changed. Please refresh TwinSense." }
    }

    fun samples(tracks: List<MusicTrack>): Map<String, String> {
        require(tracks.size in 1..BATCH)
        val byId = tracks.associateBy { it.id }
        val sql = "SELECT id,size,modified,mime,signature FROM ts_samples WHERE id IN (${tracks.joinToString(",") { "?" }})"
        return db.rawQuery(sql, byId.keys.toTypedArray()).use { c ->
            buildMap {
                while (c.moveToNext()) {
                    val track = byId.getValue(c.getString(0))
                    if (c.getLong(1) == track.sizeBytes && c.getLong(2) == track.modifiedAt && c.getString(3) == track.mimeType) {
                        put(track.id, c.getString(4))
                    }
                }
            }
        }
    }

    fun index(run: String, rows: List<Pair<MusicTrack, TwinSenseCandidates.Row>>,
              reused: Int = 0, failed: Int = 0) = transaction { database ->
        requireSlot(run, 2)
        require(rows.size <= BATCH)
        database.execSQL("UPDATE ts_state SET scanned=coalesce(scanned,0)+?,reused=?,failed=? WHERE slot=2",
            arrayOf(rows.size, reused, failed))
        for ((track, row) in rows) {
            val bands = row.bands?.let { values ->
                ByteBuffer.allocate(values.size * 8).apply { values.forEach { putDouble(it) } }.array()
            }
            database.execSQL("INSERT INTO ts_input VALUES(?,?,?,?,?,?,?,?)", arrayOf(
                row.id, row.parent, row.sample, row.hash, row.title, row.file, row.duration, bands
            ))
            for (key in row.keys) database.execSQL("INSERT INTO ts_keys VALUES(?,?)", arrayOf(key, row.id))
            if (row.sample != null) database.execSQL("INSERT OR REPLACE INTO ts_samples VALUES(?,?,?,?,?)",
                arrayOf(row.id, track.sizeBytes, track.modifiedAt, track.mimeType, row.sample))
        }
    }

    override fun read(audio: Boolean, cursor: TwinSenseCandidates.Entry?): List<TwinSenseCandidates.Entry> {
        val key = if (audio) "i.duration" else "k.term"
        val id = if (audio) "i.id" else "k.id"
        val from = if (audio) "ts_input i WHERE i.duration>0 AND i.bands IS NOT NULL"
            else "ts_keys k CROSS JOIN ts_input i WHERE i.id=k.id"
        val after = if (cursor == null) "" else "AND ($key,$id) > (?,?)"
        val sql = """SELECT $key,i.id,i.parent,i.sample,i.hash,i.title,i.file,i.duration,i.bands
            FROM $from $after ORDER BY $key,$id LIMIT $BATCH"""
        return db.rawQuery(sql, cursor?.let { arrayOf(it.key, it.row.id) }).use { c ->
            buildList {
                while (c.moveToNext()) {
                    val bands = if (!audio) null else ByteBuffer.wrap(c.getBlob(8)).let { data ->
                        DoubleArray(24) { data.double }
                    }
                    add(TwinSenseCandidates.Entry(c.getString(0), TwinSenseCandidates.Row(
                        c.getString(1), c.getString(2), c.getString(3), c.getString(4), c.getString(5),
                        c.getString(6), c.getLong(7), bands
                    )))
                }
            }
        }
    }

    fun append(run: String, matches: List<TwinSenseMatch>, compared: Long? = null) {
        if (matches.isEmpty() && compared == null) return
        require(matches.size <= BATCH)
        transaction { database ->
            requireSlot(run, 2)
            if (compared != null) database.execSQL("UPDATE ts_state SET completed=? WHERE slot=2", arrayOf(compared))
            val tracks = matches.flatMap { listOf(it.first, it.second) }.distinctBy { it.id }
            for (track in tracks) {
                database.execSQL("INSERT OR IGNORE INTO ts_nodes(run,id,size,modified,quality,added) VALUES(?,?,?,?,?,?)",
                    arrayOf(run, track.id, track.sizeBytes, track.modifiedAt, TwinSenseCleanupPlanner.quality(track), track.addedAt))
            }
            for (match in matches) {
                val rank = match.confidence + if (match.kind == TwinSenseMatchKind.EXACT_AUDIO) 1000 else 0
                database.execSQL("""INSERT INTO ts_matches(run,a,b,kind,confidence,warning,reasons,eligible,rank)
                    VALUES(?,?,?,?,?,?,?,?,?)""", arrayOf(run, match.first.id, match.second.id, match.kind.name,
                    match.confidence, if (match.versionWarning) 1 else 0, JSONArray(match.reasons).toString(),
                    if (TwinSenseCleanupPlanner.eligible(match)) 1 else 0, rank))
            }
        }
    }

    private val active = """EXISTS(SELECT 1 FROM tracks t WHERE t.id=ts_nodes.id AND t.is_available=1
        AND t.size_bytes=ts_nodes.size AND t.modified_at=ts_nodes.modified
        AND t.id NOT IN (SELECT track_id FROM soundprint_trash))"""
    private val activeEdges = """FROM ts_matches m
        JOIN ts_nodes x ON x.run=m.run AND x.id=m.a AND x.active=1
        JOIN ts_nodes y ON y.run=m.run AND y.id=m.b AND y.active=1"""

    /** Rebuild connected components when tracks leave or re-enter the library.
     * Separate forests keep alternate versions out of Smart Cleanup, even in a
     * group spanning many result pages. No graph adjacency list is retained. */
    private fun regroup(run: String, checkpoint: () -> Unit) {
        val args = arrayOf(run)
        db.execSQL("UPDATE ts_nodes SET active=($active) WHERE run=?", args)
        val groupFile = File(context.cacheDir, "twinsense-groups.tmp")
        val cleanupFile = File(context.cacheDir, "twinsense-cleanup.tmp")
        try {
            TwinSenseComponents(groupFile).use { groups ->
                TwinSenseComponents(cleanupFile).use { cleanup ->
                    var after = 0L
                    while (true) {
                        checkpoint()
                        val before = after
                        db.rawQuery("""SELECT m.seq,x.seq,y.seq,m.eligible $activeEdges
                            WHERE m.run=? AND m.seq>? ORDER BY m.seq LIMIT $BATCH""",
                            arrayOf(run, after.toString())).use { c ->
                            while (c.moveToNext()) {
                                after = c.getLong(0)
                                groups.union(c.getInt(1), c.getInt(2))
                                if (c.getInt(3) == 1) cleanup.union(c.getInt(1), c.getInt(2))
                            }
                        }
                        if (before == after) break
                    }
                    var seq = 0
                    while (true) {
                        checkpoint()
                        val page = db.rawQuery("SELECT seq FROM ts_nodes WHERE run=? AND seq>? AND active=1 ORDER BY seq LIMIT $BATCH",
                            arrayOf(run, seq.toString())).use { c -> buildList { while (c.moveToNext()) add(c.getInt(0)) } }
                        if (page.isEmpty()) break
                        for (id in page) {
                            db.execSQL("UPDATE ts_nodes SET component=?,cleanup=? WHERE seq=?", arrayOf(groups.root(id), cleanup.root(id), id))
                        }
                        seq = page.last()
                    }
                }
            }
        } finally {
            groupFile.delete()
            cleanupFile.delete()
        }
        checkpoint()
        db.execSQL("UPDATE ts_matches SET component=NULL,priority=NULL WHERE run=?", args)
        db.execSQL("""UPDATE ts_matches SET component=(SELECT x.component FROM ts_nodes x
            WHERE x.run=ts_matches.run AND x.id=ts_matches.a AND x.active=1)
            WHERE run=? AND EXISTS(SELECT 1 FROM ts_nodes y WHERE y.run=ts_matches.run AND y.id=ts_matches.b AND y.active=1)""", args)
        db.execSQL("""UPDATE ts_matches SET priority=(SELECT max(rank) FROM ts_matches m
            WHERE m.run=ts_matches.run AND m.component=ts_matches.component)
            WHERE run=? AND component IS NOT NULL""", args)
    }

    fun publish(run: String, summary: TwinSenseScanResult, checkpoint: () -> Unit) = transaction { database ->
        requireSlot(run, 2)
        regroup(run, checkpoint)
        checkpoint()
        database.execSQL("INSERT OR REPLACE INTO ts_state VALUES(1,?,?,?,?,?)",
            arrayOf(run, summary.tracksScanned, summary.fingerprintsReused, summary.failed, summary.completedAt))
        database.delete("ts_state", "slot IN (2,3)", null)
        database.delete("ts_input", null, null)
        database.delete("ts_keys", null, null)
        checkpoint()
    }

    private val removalFilter = """n.run=? AND n.active=1 AND n.seq<>(
        SELECT keeper.seq FROM ts_nodes keeper WHERE keeper.run=n.run AND keeper.active=1 AND keeper.cleanup=n.cleanup
        ORDER BY keeper.quality DESC,keeper.added DESC,keeper.seq LIMIT 1)"""

    fun load(offset: Long, checkpoint: () -> Unit): TwinSenseScanResult? {
        val summary = db.rawQuery("SELECT run,scanned,reused,failed,completed FROM ts_state WHERE slot=1", null).use { c ->
            if (!c.moveToFirst()) return null
            TwinSenseScanResult(emptyList(), c.getInt(1), c.getInt(2), c.getInt(3), c.getLong(4), runId = c.getString(0))
        }
        val run = summary.runId
        val args = arrayOf(run)
        val advanced = when {
            run.startsWith(ADVANCED) -> true
            run.startsWith(BASIC) -> false
            // Only Advanced could reuse decoded fingerprints or produce an acoustic match.
            else -> summary.fingerprintsReused > 0 || db.rawQuery(
                "SELECT 1 FROM ts_matches WHERE run=? AND kind='ACOUSTIC' LIMIT 1", args
            ).use { it.moveToFirst() }
        }
        val changed = db.rawQuery("SELECT 1 FROM ts_nodes WHERE run=? AND active<>($active) LIMIT 1", args)
            .use { it.moveToFirst() }
        if (changed) transaction { regroup(run, checkpoint) }
        val (count, duplicates) = db.rawQuery("""SELECT count(*),sum(kind<>'ALTERNATIVE' AND warning=0)
            FROM ts_matches WHERE run=? AND component IS NOT NULL""", args)
            .use { c -> c.moveToFirst(); c.getLong(0) to c.getLong(1) }
        val start = offset.coerceIn(0L, ((count - 1).coerceAtLeast(0L) / PAGE_SIZE) * PAGE_SIZE)
        val rows = db.rawQuery("""SELECT a,b,kind,confidence,warning,reasons,component,priority FROM ts_matches
            WHERE run=? AND component IS NOT NULL ORDER BY priority DESC,component,rank DESC,seq LIMIT $PAGE_SIZE OFFSET ?""",
            arrayOf(run, start.toString())).use { c ->
            buildList {
                while (c.moveToNext()) {
                    val reasons = JSONArray(c.getString(5))
                    add(SavedMatch(c.getString(0), c.getString(1), TwinSenseMatchKind.valueOf(c.getString(2)),
                        c.getInt(3), c.getInt(4) == 1, List(reasons.length()) { reasons.getString(it) },
                        c.getString(6), c.getInt(7) >= 1000))
                }
            }
        }
        checkpoint()
        val byId = library.tracksByIds(rows.flatMap { listOf(it.a, it.b) })
        val groups = rows.groupBy { it.component }.map { (id, group) ->
            val matches = group.map { it.resolve(byId) }
            TwinSenseDuplicateGroup(id, matches.flatMap { listOf(it.first, it.second) }.distinctBy { it.id }
                .sortedBy { it.title.lowercase() }, matches, group.first().exact)
        }
        val cleanup = db.rawQuery("SELECT count(*) FROM ts_nodes n WHERE $removalFilter", args)
            .use { c -> c.moveToFirst(); c.getInt(0) }
        return summary.copy(groups = groups, matchCount = count, duplicateCount = duplicates,
            offset = start, cleanupCount = cleanup, advanced = advanced)
    }

    data class Mutation(val succeeded: Int, val failed: Int, val token: String)

    /** A move remains individually recoverable in the Recycle Bin even if the
     * process is killed. Undo owns the exact removal timestamp, never a later removal. */
    fun change(
        result: TwinSenseScanResult?, single: String?, undo: String?, checkpoint: () -> Unit
    ): Mutation {
        val token = undo ?: UUID.randomUUID().toString()
        val run = result?.runId.orEmpty()
        if (undo == null) {
            requireSlot(run, 1)
            check(!db.rawQuery("SELECT 1 FROM ts_nodes WHERE run=? AND active<>($active) LIMIT 1", arrayOf(run))
                .use { it.moveToFirst() }) { "The library changed. Refresh TwinSense and try again." }
            db.delete("ts_undo", "removed<?", arrayOf((System.currentTimeMillis() - 86_400_000L).toString()))
        }
        var after = ""
        var succeeded = 0
        var failed = 0
        while (true) {
            checkpoint()
            val rows = when {
                undo != null -> db.rawQuery("""SELECT u.id FROM ts_undo u JOIN soundprint_trash t
                    ON t.track_id=u.id AND t.removed_at=u.removed WHERE u.token=? AND u.id>? ORDER BY u.id LIMIT $BATCH""",
                    arrayOf(undo, after))
                single != null -> db.rawQuery("SELECT id FROM ts_nodes WHERE run=? AND id=? AND active=1",
                    arrayOf(run, single))
                else -> db.rawQuery("""SELECT n.id FROM ts_nodes n WHERE $removalFilter AND n.id>?
                    ORDER BY n.id LIMIT $BATCH""", arrayOf(run, after))
            }.use { c -> buildList { while (c.moveToNext()) add(c.getString(0)) } }
            if (rows.isEmpty()) break
            val moved = mutableListOf<String>()
            for (id in rows) {
                checkpoint()
                try {
                    if (undo != null) library.restoreFromRecycleBin(id)
                    else {
                        library.moveToRecycleBin(id, if (single != null) "TwinSense duplicate review" else "TwinSense Smart Cleanup")
                        moved.add(id)
                    }
                    succeeded++
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    failed++
                }
            }
            if (moved.isNotEmpty()) {
                val placeholders = moved.joinToString(",") { "?" }
                db.execSQL("""INSERT INTO ts_undo(token,id,removed) SELECT ?,track_id,removed_at
                    FROM soundprint_trash WHERE track_id IN ($placeholders)""", (listOf(token) + moved).toTypedArray())
            }
            if (single != null) break
            after = rows.last()
        }
        return Mutation(succeeded, failed, token)
    }

    private data class SavedMatch(
        val a: String, val b: String, val kind: TwinSenseMatchKind, val confidence: Int,
        val warning: Boolean, val reasons: List<String>, val component: String = "", val exact: Boolean = false
    ) {
        fun resolve(tracks: Map<String, MusicTrack>) =
            TwinSenseMatch(tracks.getValue(a), tracks.getValue(b), kind, confidence, reasons, warning)
    }

    /** The old preferences API returns a string. Parse it incrementally without
     * constructing a second entire JSON tree. Only retire it after atomic publish. */
    fun migrate(checkpoint: () -> Unit) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val raw = prefs.getString("last_scan", null) ?: return
        if (db.rawQuery("SELECT 1 FROM ts_state WHERE slot=1", null).use { !it.moveToFirst() }) {
            val run = beginRun(advanced = null)
            val batch = mutableListOf<SavedMatch>()
            fun flush() {
                if (batch.isEmpty()) return
                val byId = library.tracksByIds(batch.flatMap { listOf(it.a, it.b) })
                append(run, batch.filter { it.a in byId && it.b in byId }.map { it.resolve(byId) })
                batch.clear()
            }
            var scanned = 0
            var reused = 0
            var failed = 0
            var completed = 0L
            JsonReader(StringReader(raw)).use { reader ->
                reader.beginObject()
                while (reader.hasNext()) {
                    when (reader.nextName()) {
                        "tracksScanned" -> scanned = reader.nextInt()
                        "fingerprintsReused" -> reused = reader.nextInt()
                        "failed" -> failed = reader.nextInt()
                        "completedAt" -> completed = reader.nextLong()
                        "matches" -> {
                            reader.beginArray()
                            while (reader.hasNext()) {
                                checkpoint()
                                batch.add(readMatch(reader))
                                if (batch.size == BATCH) flush()
                            }
                            reader.endArray()
                            flush()
                        }
                        else -> reader.skipValue()
                    }
                }
                reader.endObject()
            }
            publish(run, TwinSenseScanResult(emptyList(), scanned, reused, failed, completed), checkpoint)
        }
        check(prefs.edit().clear().commit()) { "Could not retire the previous TwinSense cache." }
    }

    private fun readMatch(reader: JsonReader): SavedMatch {
        var a: String? = null
        var b: String? = null
        var kind: TwinSenseMatchKind? = null
        var confidence = 0
        var warning = false
        val reasons = mutableListOf<String>()
        reader.beginObject()
        while (reader.hasNext()) {
            when (reader.nextName()) {
                "firstId" -> a = reader.nextString()
                "secondId" -> b = reader.nextString()
                "kind" -> kind = TwinSenseMatchKind.valueOf(reader.nextString())
                "confidence" -> confidence = reader.nextInt()
                "versionWarning" -> warning = reader.nextBoolean()
                "reasons" -> {
                    reader.beginArray()
                    while (reader.hasNext()) reasons.add(reader.nextString())
                    reader.endArray()
                }
                else -> reader.skipValue()
            }
        }
        reader.endObject()
        return SavedMatch(requireNotNull(a), requireNotNull(b), requireNotNull(kind), confidence, warning, reasons)
    }
}
