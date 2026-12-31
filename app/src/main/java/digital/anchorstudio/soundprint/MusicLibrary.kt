package digital.anchorstudio.soundprint

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.graphics.BitmapFactory
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import androidx.documentfile.provider.DocumentFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicInteger
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID
import androidx.core.database.sqlite.transaction
import org.json.JSONArray
import org.json.JSONObject
import kotlin.coroutines.coroutineContext

private fun JSONObject.readClapEvidence(): ClapTrackEvidence? {
    val evidence = optJSONObject("trackEvidence") ?: return null
    return ClapTrackEvidence(
        evidence.getDouble("meanVocals").toFloat(), evidence.getDouble("peakVocals").toFloat(),
        evidence.getDouble("meanNorm").toFloat(), evidence.getBoolean("instrumentalMatch")
    )
}

internal const val MAX_LIBRARY_BACKUP_BYTES = 128L * 1024L * 1024L
private const val MAX_FOLDER_SCAN_FILES = 25_000
private const val MAX_FOLDER_SCAN_DIRECTORIES = 10_000

/** Read external backups with a hard ceiling so malformed files cannot exhaust app memory. */
internal fun readLibraryBackup(input: InputStream): ByteArray {
    val output = ByteArrayOutputStream()
    val buffer = ByteArray(64 * 1024)
    var total = 0L
    while (true) {
        val count = input.read(buffer)
        if (count < 0) break
        total += count
        require(total <= MAX_LIBRARY_BACKUP_BYTES) {
            "This library backup is larger than Soundprint's 128 MB restore limit."
        }
        output.write(buffer, 0, count)
    }
    return output.toByteArray()
}

data class MusicTrack(
    val id: String, val uri: String, val title: String, val artist: String,
    val album: String, val albumArtist: String, val genre: String, val durationMs: Long,
    val trackNumber: Int, val year: Int, val mimeType: String, val sizeBytes: Long,
    val modifiedAt: Long, val folder: String, val artworkUri: String?, val addedAt: Long,
    val isFavorite: Boolean, val playCount: Int, val lastPlayedAt: Long?,
    val bitrate: Int = 0, val sampleRate: Int = 0, val channelCount: Int = 0,
    val encoding: String = "", val discNumber: Int = 0, val contentHash: String? = null, val duplicateOf: String? = null,
    val sourceUri: String? = null, val isAvailable: Boolean = true, val fileName: String = ""
)
data class MusicPlaylist(val id: String, val name: String, val trackIds: List<String>)
data class MusicLibrarySource(val uri: String, val displayName: String, val lastScannedAt: Long)
data class LibraryScanProgress(
    val sourceName: String,
    val visited: Int,
    val imported: Int,
    val skipped: Int,
    val errors: Int,
    val total: Int = 0,
    val updated: Int = 0,
    val currentTitle: String = "",
    val stage: String = "Importing tracks"
)
data class LibraryScanResult(val visited: Int, val imported: Int, val updated: Int, val skipped: Int, val unavailable: Int, val errors: List<LibraryScanError>, val discoveredUris: List<String> = emptyList(), val errorCount: Int = errors.size)
data class LibraryScanError(val uri: String?, val message: String)
data class MusicAlbum(val name: String, val artist: String, val trackCount: Int, val artworkUri: String?, val totalDurationMs: Long)
data class MusicArtist(val name: String, val trackCount: Int, val albumCount: Int)
enum class TrackSort { TITLE, ARTIST, ALBUM, DATE_ADDED, DURATION, YEAR, PLAY_COUNT, LAST_PLAYED }

/** SQLite is the source of truth. Schema upgrades are additive and preserve existing user data. */
class MusicLibraryDatabase(context: Context) :
    SQLiteOpenHelper(context.applicationContext, "soundprint_music_library.db", null, 12) {

    init { setWriteAheadLoggingEnabled(true) }

    companion object {
        private val holder = ContextScopedSingleton { MusicLibraryDatabase(it) }
        fun getInstance(context: Context): MusicLibraryDatabase = holder.get(context)
    }

    override fun onCreate(db: SQLiteDatabase) {
        createSchema(db)
        migrateToV11(db)
        migrateToV12(db)
    }

    private fun migrateToV12(db: SQLiteDatabase) {
        // Legacy covers do not have provenance. Leave them untouched; only new automatic
        // assignments are recorded, so a manually picked catalogue cover is never inferred.
        db.execSQL("CREATE TABLE IF NOT EXISTS generated_artwork_assignments(track_id TEXT PRIMARY KEY, artwork_uri TEXT NOT NULL, previous_uri TEXT)")
        db.execSQL("CREATE TABLE IF NOT EXISTS generated_artwork_cycle(id INTEGER PRIMARY KEY CHECK(id=1), remaining_names TEXT NOT NULL, last_name TEXT NOT NULL)")
    }

    private fun migrateToV11(db: SQLiteDatabase) {
        db.execSQL("CREATE INDEX IF NOT EXISTS tracks_active_id_idx ON tracks(is_available,id)")
        db.execSQL("CREATE TABLE IF NOT EXISTS library_scan_errors(id INTEGER PRIMARY KEY AUTOINCREMENT, source_uri TEXT, file_uri TEXT, message TEXT NOT NULL, occurred_at INTEGER NOT NULL)")
        db.execSQL("CREATE INDEX IF NOT EXISTS library_scan_errors_time_idx ON library_scan_errors(occurred_at)")
        trimScanErrors(db)
        db.execSQL("CREATE TABLE IF NOT EXISTS clap_scan_failures(track_id TEXT NOT NULL PRIMARY KEY REFERENCES tracks(id) ON DELETE CASCADE,message TEXT)")
        TwinSenseStore.createSchema(db)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) migrateToV2(db)
        if (oldVersion < 3) migrateToV3(db)
        if (oldVersion < 4) migrateToV4(db)
        if (oldVersion < 5) createSoundprintSchema(db)
        if (oldVersion < 6) migrateToV6(db)
        if (oldVersion < 7) migrateToV7(db)
        if (oldVersion < 8) createClapEmbeddingSchema(db)
        if (oldVersion < 9) migrateToV9(db)
        if (oldVersion < 10) migrateToV10(db)
        // Idempotent safety net: databases upgraded from older versions must always have these tables,
        // otherwise every library query that filters out trashed songs would fail.
        ensureCoreTables(db)
        if (oldVersion < 11) migrateToV11(db)
        if (oldVersion < 12) migrateToV12(db)
    }

    private fun ensureCoreTables(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS soundprint_trash(track_id TEXT PRIMARY KEY, removed_at INTEGER NOT NULL, reason TEXT NOT NULL)")
        db.execSQL("CREATE TABLE IF NOT EXISTS audio_analysis_cache(fingerprint TEXT PRIMARY KEY, profile_json TEXT NOT NULL, source_size INTEGER NOT NULL, source_mime TEXT NOT NULL, created_at INTEGER NOT NULL)")
        createClapEmbeddingSchema(db)
        migrateToV9(db)
    }

    private fun createSchema(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE tracks(
            id TEXT PRIMARY KEY, uri TEXT NOT NULL UNIQUE, title TEXT NOT NULL, artist TEXT NOT NULL,
            album TEXT NOT NULL, album_artist TEXT NOT NULL, genre TEXT NOT NULL, duration_ms INTEGER NOT NULL,
            track_number INTEGER NOT NULL, year INTEGER NOT NULL, mime_type TEXT NOT NULL, size_bytes INTEGER NOT NULL,
            modified_at INTEGER NOT NULL, folder TEXT NOT NULL, artwork_uri TEXT, added_at INTEGER NOT NULL,
            is_favorite INTEGER NOT NULL DEFAULT 0, play_count INTEGER NOT NULL DEFAULT 0, last_played_at INTEGER,
            bitrate INTEGER NOT NULL DEFAULT 0, sample_rate INTEGER NOT NULL DEFAULT 0,
            channel_count INTEGER NOT NULL DEFAULT 0, encoding TEXT NOT NULL DEFAULT '', disc_number INTEGER NOT NULL DEFAULT 0,
            content_hash TEXT, duplicate_of TEXT, source_uri TEXT, is_available INTEGER NOT NULL DEFAULT 1,
            last_seen_scan_id TEXT, file_name TEXT NOT NULL DEFAULT '')""")
        createIndexes(db)
        db.execSQL("CREATE TABLE playlists(id TEXT PRIMARY KEY, name TEXT NOT NULL, created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL)")
        db.execSQL("CREATE TABLE playlist_tracks(playlist_id TEXT NOT NULL, track_id TEXT NOT NULL, position INTEGER NOT NULL, PRIMARY KEY(playlist_id,track_id))")
        db.execSQL("CREATE INDEX playlist_tracks_order_idx ON playlist_tracks(playlist_id,position)")
        db.execSQL("CREATE TABLE soundprint_trash(track_id TEXT PRIMARY KEY, removed_at INTEGER NOT NULL, reason TEXT NOT NULL)")
        db.execSQL("CREATE TABLE audio_analysis_cache(fingerprint TEXT PRIMARY KEY, profile_json TEXT NOT NULL, source_size INTEGER NOT NULL, source_mime TEXT NOT NULL, created_at INTEGER NOT NULL)")
        createSoundprintSchema(db)
        createClapEmbeddingSchema(db)
        db.execSQL("CREATE TABLE library_sources(uri TEXT PRIMARY KEY, display_name TEXT NOT NULL, last_scanned_at INTEGER NOT NULL, last_scan_id TEXT)")
        db.execSQL("CREATE TABLE library_scan_errors(id INTEGER PRIMARY KEY AUTOINCREMENT, source_uri TEXT, file_uri TEXT, message TEXT NOT NULL, occurred_at INTEGER NOT NULL)")
        db.execSQL("CREATE INDEX library_scan_errors_time_idx ON library_scan_errors(occurred_at)")
        createSourceMapSchema(db)
        createFileSourceSchema(db)
    }

    private fun createClapEmbeddingSchema(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE IF NOT EXISTS clap_audio_embeddings(
            track_id TEXT PRIMARY KEY, model_version TEXT NOT NULL, dimension INTEGER NOT NULL,
            embedding BLOB NOT NULL, updated_at INTEGER NOT NULL,
            source_size INTEGER NOT NULL DEFAULT -1, source_modified_at INTEGER NOT NULL DEFAULT -1,
            content_hash TEXT NOT NULL DEFAULT '', mime_type TEXT NOT NULL DEFAULT '')""")
        db.execSQL("CREATE INDEX IF NOT EXISTS clap_embedding_model_track_idx ON clap_audio_embeddings(model_version,track_id)")
    }

    private fun migrateToV9(db: SQLiteDatabase) {
        val columns = mutableSetOf<String>()
        db.rawQuery("PRAGMA table_info(clap_audio_embeddings)", null).use { cursor ->
            while (cursor.moveToNext()) columns += cursor.getString(cursor.getColumnIndexOrThrow("name"))
        }
        if ("source_size" !in columns) db.execSQL("ALTER TABLE clap_audio_embeddings ADD COLUMN source_size INTEGER NOT NULL DEFAULT -1")
        if ("source_modified_at" !in columns) db.execSQL("ALTER TABLE clap_audio_embeddings ADD COLUMN source_modified_at INTEGER NOT NULL DEFAULT -1")
        if ("content_hash" !in columns) db.execSQL("ALTER TABLE clap_audio_embeddings ADD COLUMN content_hash TEXT NOT NULL DEFAULT ''")
        if ("mime_type" !in columns) db.execSQL("ALTER TABLE clap_audio_embeddings ADD COLUMN mime_type TEXT NOT NULL DEFAULT ''")
    }

    private fun migrateToV10(db: SQLiteDatabase) {
        // Version-eight and earlier databases may not yet contain these support tables.
        // Create them before indexing so the migration is safe from every historical schema.
        db.execSQL("CREATE TABLE IF NOT EXISTS soundprint_trash(track_id TEXT PRIMARY KEY, removed_at INTEGER NOT NULL, reason TEXT NOT NULL)")
        db.execSQL("CREATE TABLE IF NOT EXISTS library_sources(uri TEXT PRIMARY KEY, display_name TEXT NOT NULL, last_scanned_at INTEGER NOT NULL, last_scan_id TEXT)")
        createFileSourceSchema(db)
        createIndexes(db)
        db.execSQL("CREATE INDEX IF NOT EXISTS soundprint_trash_removed_idx ON soundprint_trash(removed_at DESC,track_id)")
        db.execSQL("CREATE INDEX IF NOT EXISTS library_sources_name_idx ON library_sources(display_name COLLATE NOCASE)")
        db.execSQL("CREATE INDEX IF NOT EXISTS library_file_sources_name_idx ON library_file_sources(display_name COLLATE NOCASE)")
    }

    private fun createSoundprintSchema(db:SQLiteDatabase) {
        db.execSQL("""CREATE TABLE IF NOT EXISTS soundprint_fingerprints(
            track_id TEXT PRIMARY KEY, source_size INTEGER NOT NULL, source_modified_at INTEGER NOT NULL,
            duration_ms INTEGER NOT NULL, sample_rate INTEGER NOT NULL, frame_count INTEGER NOT NULL,
            feature_bands INTEGER NOT NULL, compressed_features BLOB NOT NULL, generated_at INTEGER NOT NULL,
            fingerprint_version INTEGER NOT NULL)""")
        db.execSQL("CREATE INDEX IF NOT EXISTS soundprint_fingerprint_version_idx ON soundprint_fingerprints(fingerprint_version)")
    }

    private fun createSourceMapSchema(db:SQLiteDatabase) {
        db.execSQL("""CREATE TABLE IF NOT EXISTS track_sources(
            track_id TEXT NOT NULL, source_uri TEXT NOT NULL, file_uri TEXT NOT NULL,
            last_seen_scan_id TEXT, is_available INTEGER NOT NULL DEFAULT 1,
            PRIMARY KEY(track_id,source_uri))""")
        db.execSQL("CREATE INDEX IF NOT EXISTS track_sources_source_idx ON track_sources(source_uri,is_available,last_seen_scan_id)")
        db.execSQL("CREATE INDEX IF NOT EXISTS track_sources_file_idx ON track_sources(file_uri)")
    }
    private fun migrateToV3(db:SQLiteDatabase) {
        createSourceMapSchema(db)
        db.execSQL("""INSERT OR IGNORE INTO track_sources(track_id,source_uri,file_uri,last_seen_scan_id,is_available)
            SELECT id,source_uri,uri,last_seen_scan_id,is_available FROM tracks WHERE source_uri IS NOT NULL AND source_uri <> ''""")
    }
    private fun createFileSourceSchema(db:SQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS library_file_sources(uri TEXT PRIMARY KEY,display_name TEXT NOT NULL,last_scanned_at INTEGER NOT NULL)")
    }
    private fun migrateToV4(db:SQLiteDatabase) { createFileSourceSchema(db) }
    private fun migrateToV6(db:SQLiteDatabase) {
        val columns = mutableSetOf<String>()
        db.rawQuery("PRAGMA table_info(tracks)", null).use { c ->
            while (c.moveToNext()) columns += c.getString(c.getColumnIndexOrThrow("name"))
        }
        if ("encoding" !in columns) db.execSQL("ALTER TABLE tracks ADD COLUMN encoding TEXT NOT NULL DEFAULT ''")
    }

    private fun migrateToV7(db:SQLiteDatabase) {
        val columns = mutableSetOf<String>()
        db.rawQuery("PRAGMA table_info(tracks)", null).use { c ->
            while (c.moveToNext()) columns += c.getString(c.getColumnIndexOrThrow("name"))
        }
        if ("file_name" !in columns) db.execSQL("ALTER TABLE tracks ADD COLUMN file_name TEXT NOT NULL DEFAULT ''")
    }

    private fun createIndexes(db: SQLiteDatabase) {
        db.execSQL("CREATE INDEX IF NOT EXISTS tracks_title_idx ON tracks(title COLLATE NOCASE)")
        db.execSQL("CREATE INDEX IF NOT EXISTS tracks_artist_idx ON tracks(artist COLLATE NOCASE)")
        db.execSQL("CREATE INDEX IF NOT EXISTS tracks_album_idx ON tracks(album COLLATE NOCASE)")
        db.execSQL("CREATE INDEX IF NOT EXISTS tracks_hash_idx ON tracks(content_hash)")
        db.execSQL("CREATE INDEX IF NOT EXISTS tracks_source_idx ON tracks(source_uri,is_available)")
        db.execSQL("CREATE INDEX IF NOT EXISTS tracks_recent_idx ON tracks(last_played_at DESC)")
        db.execSQL("CREATE INDEX IF NOT EXISTS tracks_available_title_idx ON tracks(is_available,title COLLATE NOCASE,id)")
        db.execSQL("CREATE INDEX IF NOT EXISTS tracks_available_artist_idx ON tracks(is_available,artist COLLATE NOCASE,title COLLATE NOCASE,id)")
        db.execSQL("CREATE INDEX IF NOT EXISTS tracks_available_album_idx ON tracks(is_available,album COLLATE NOCASE,track_number,id)")
        db.execSQL("CREATE INDEX IF NOT EXISTS tracks_favorite_title_idx ON tracks(is_favorite,is_available,title COLLATE NOCASE,id)")
        db.execSQL("CREATE INDEX IF NOT EXISTS tracks_available_recent_idx ON tracks(is_available,last_played_at DESC,id)")
        db.execSQL("CREATE INDEX IF NOT EXISTS tracks_hash_available_idx ON tracks(content_hash,is_available,added_at)")
    }

    private fun migrateToV2(db: SQLiteDatabase) {
        val columns = mutableSetOf<String>()
        db.rawQuery("PRAGMA table_info(tracks)", null).use { c ->
            while (c.moveToNext()) columns += c.getString(c.getColumnIndexOrThrow("name"))
        }
        listOf(
            "bitrate INTEGER NOT NULL DEFAULT 0", "sample_rate INTEGER NOT NULL DEFAULT 0",
            "channel_count INTEGER NOT NULL DEFAULT 0", "disc_number INTEGER NOT NULL DEFAULT 0",
            "content_hash TEXT", "duplicate_of TEXT", "source_uri TEXT",
            "is_available INTEGER NOT NULL DEFAULT 1", "last_seen_scan_id TEXT"
        ).forEach { definition ->
            val name = definition.substringBefore(' ')
            if (name !in columns) db.execSQL("ALTER TABLE tracks ADD COLUMN $definition")
        }
        val sourceColumns = mutableSetOf<String>()
        db.rawQuery("PRAGMA table_info(library_sources)", null).use { c ->
            while (c.moveToNext()) sourceColumns += c.getString(c.getColumnIndexOrThrow("name"))
        }
        if ("last_scan_id" !in sourceColumns) db.execSQL("ALTER TABLE library_sources ADD COLUMN last_scan_id TEXT")
        db.execSQL("CREATE TABLE IF NOT EXISTS library_scan_errors(id INTEGER PRIMARY KEY AUTOINCREMENT, source_uri TEXT, file_uri TEXT, message TEXT NOT NULL, occurred_at INTEGER NOT NULL)")
        db.execSQL("CREATE INDEX IF NOT EXISTS playlist_tracks_order_idx ON playlist_tracks(playlist_id,position)")
        db.execSQL("CREATE INDEX IF NOT EXISTS library_scan_errors_time_idx ON library_scan_errors(occurred_at)")
        createIndexes(db)
    }

    /** Updating an existing row never replaces it, so favourites, history and playlist references survive. */
    fun upsert(track: MusicTrack, scanId: String? = null): Boolean = writableDatabase.transaction {
        val values = trackValues(track).apply {
            put("is_available", if (track.isAvailable) 1 else 0)
            put("last_seen_scan_id", scanId)
        }
        val db = writableDatabase
        // Avoid a SELECT-before-write for every imported track.
        val inserted = db.insertWithOnConflict("tracks", null, values, SQLiteDatabase.CONFLICT_IGNORE) != -1L
        var actualId = track.id
        if (!inserted) {
            values.remove("id"); values.remove("added_at"); values.remove("is_favorite")
            values.remove("play_count"); values.remove("last_played_at"); values.remove("source_uri")
            if (db.update("tracks", values, "uri=? AND id=?", arrayOf(track.uri, track.id)) == 0) {
                // Restored rows and concurrent URI changes can carry a different stable ID.
                check(db.update("tracks", values, "uri=?", arrayOf(track.uri)) == 1) {
                    "The selected track changed during import."
                }
                actualId = android.database.DatabaseUtils.stringForQuery(
                    db, "SELECT id FROM tracks WHERE uri=?", arrayOf(track.uri)
                )
            }
        }
        if (!track.sourceUri.isNullOrBlank()) recordTrackSource(actualId,track.sourceUri,track.uri,scanId,true)
        inserted
    }
    fun recordTrackSource(trackId:String,sourceUri:String,fileUri:String,scanId:String?,available:Boolean) = writableDatabase.transaction {
        writableDatabase.insertWithOnConflict("track_sources",null,ContentValues().apply {
            put("track_id",trackId);put("source_uri",sourceUri);put("file_uri",fileUri)
            put("last_seen_scan_id",scanId);put("is_available",if(available) 1 else 0)
        },SQLiteDatabase.CONFLICT_REPLACE)
        writableDatabase.execSQL("UPDATE tracks SET is_available=1 WHERE id=?",arrayOf(trackId))
    }

    private fun trackValues(t: MusicTrack) = ContentValues().apply {
        put("id",t.id); put("uri",t.uri); put("title",t.title); put("artist",t.artist)
        put("album",t.album); put("album_artist",t.albumArtist); put("genre",t.genre)
        put("duration_ms",t.durationMs); put("track_number",t.trackNumber); put("year",t.year)
        put("mime_type",t.mimeType); put("size_bytes",t.sizeBytes); put("modified_at",t.modifiedAt)
        put("folder",t.folder); put("artwork_uri",t.artworkUri); put("added_at",t.addedAt)
        put("is_favorite",if(t.isFavorite) 1 else 0); put("play_count",t.playCount); put("last_played_at",t.lastPlayedAt)
        put("bitrate",t.bitrate); put("sample_rate",t.sampleRate); put("channel_count",t.channelCount)
        put("encoding",t.encoding); put("disc_number",t.discNumber); put("content_hash",t.contentHash); put("duplicate_of",t.duplicateOf)
        put("file_name",t.fileName)
        put("source_uri",t.sourceUri); put("is_available",if(t.isAvailable) 1 else 0)
    }

    // Re-scanning a saved source must never hide an existing library entry.
    internal fun shouldSkipImport(track: MusicTrack, cutoffSeconds: Int): Boolean =
        isShortTrack(track.durationMs, cutoffSeconds) && findByUri(track.uri) == null

    fun findByUri(uri:String):MusicTrack? =
        readableDatabase.rawQuery("SELECT * FROM tracks WHERE uri=?",arrayOf(uri)).use { if(it.moveToFirst()) it.toMusicTrack() else null }
    fun findById(id:String):MusicTrack? =
        readableDatabase.rawQuery("SELECT * FROM tracks WHERE id=?",arrayOf(id)).use { if(it.moveToFirst()) it.toMusicTrack() else null }

    /** Fetch many tracks with bounded IN queries instead of one SELECT per ID. */
    fun findByIds(ids: List<String>, activeOnly: Boolean = false): Map<String, MusicTrack> {
        val result = LinkedHashMap<String, MusicTrack>()
        val active = if (activeOnly) " AND is_available=1 AND id NOT IN(SELECT track_id FROM soundprint_trash)" else ""
        ids.asSequence().filter { it.isNotBlank() }.chunked(SoundprintLimits.BATCH_SIZE).forEach { batch ->
            val placeholders = batch.joinToString(",") { "?" }
            readableDatabase.rawQuery("SELECT * FROM tracks WHERE id IN ($placeholders)$active", batch.toTypedArray()).use { cursor ->
                while (cursor.moveToNext()) {
                    val track = cursor.toMusicTrack()
                    result[track.id] = track
                }
            }
        }
        return result
    }
    fun restoreListeningStatsUndoRows(rows:JSONArray) {
        val db=writableDatabase
        db.beginTransaction()
        try {
            for(index in 0 until rows.length()) {
                val row=rows.getJSONObject(index)
                val values=ContentValues().apply {
                    put("play_count",row.optInt("play_count"))
                    if(row.isNull("last_played_at")) putNull("last_played_at") else put("last_played_at",row.optLong("last_played_at"))
                }
                // Do not overwrite activity recorded after Clear History was undone.
                db.update("tracks",values,"id=? AND play_count=0 AND last_played_at IS NULL",arrayOf(row.getString("id")))
            }
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }
    fun findCanonicalByHash(hash:String, excludingUri:String):String? =
        readableDatabase.rawQuery("SELECT id FROM tracks WHERE content_hash=? AND uri<>? AND is_available=1 ORDER BY added_at LIMIT 1",arrayOf(hash,excludingUri))
            .use { if(it.moveToFirst()) it.getString(0) else null }

    fun tracks(query:String="", sort:TrackSort=TrackSort.TITLE, ascending:Boolean=true, favoritesOnly:Boolean=false, availableOnly:Boolean=true):List<MusicTrack> {
        val order = when(sort) {
            TrackSort.TITLE -> "title COLLATE NOCASE"
            TrackSort.ARTIST -> "artist COLLATE NOCASE,title COLLATE NOCASE"
            TrackSort.ALBUM -> "album COLLATE NOCASE,track_number"
            TrackSort.DATE_ADDED -> "added_at"
            TrackSort.DURATION -> "duration_ms"
            TrackSort.YEAR -> "year"
            TrackSort.PLAY_COUNT -> "play_count"
            TrackSort.LAST_PLAYED -> "last_played_at"
        }
        val clauses=mutableListOf("id NOT IN(SELECT track_id FROM soundprint_trash)")
        val args=mutableListOf<String>()
        if(availableOnly) clauses += "is_available=1"
        if(favoritesOnly) clauses += "is_favorite=1"
        val searchTokens = soundprintSearchTokens(query)
        searchTokens.forEach { token ->
            clauses += "(title LIKE ? ESCAPE '\\' OR artist LIKE ? ESCAPE '\\' OR album LIKE ? ESCAPE '\\' OR album_artist LIKE ? ESCAPE '\\' OR genre LIKE ? ESCAPE '\\' OR folder LIKE ? ESCAPE '\\' OR file_name LIKE ? ESCAPE '\\')"
            // Every typed word must match somewhere in the song metadata. Escape SQL wildcards
            // so searches such as "100% Love" and file names remain literal.
            val escaped = token.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")
            repeat(7) { args += "%$escaped%" }
        }
        val direction=if(ascending) "ASC" else "DESC"
        val searchOrder = if (searchTokens.isEmpty()) "$order $direction" else {
            val phrase = query.trim().replace(Regex("\\s+"), " ")
            val escapedPhrase = phrase.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")
            args += phrase
            args += "$escapedPhrase%"
            args += "%$escapedPhrase%"
            // Prefer the exact title, then a title beginning with the whole query,
            // then a title containing the phrase, before other metadata matches.
            "CASE WHEN title = ? COLLATE NOCASE THEN 0 WHEN title LIKE ? ESCAPE '\\' THEN 1 WHEN title LIKE ? ESCAPE '\\' THEN 2 ELSE 3 END, $order $direction"
        }
        return readableDatabase.rawQuery("SELECT * FROM tracks WHERE ${clauses.joinToString(" AND ")} ORDER BY $searchOrder",args.toTypedArray())
            .use { c -> buildList { while(c.moveToNext()) add(c.toMusicTrack()) } }
    }

    /** Use tracks_available_title_idx. The ID breaks ties even across page boundaries. */
    internal fun clapTitlePage(after: MusicTrack?): List<MusicTrack> {
        // Keep the index range seek on SQLite engines without row-value comparisons.
        val seek = if (after == null) "" else
            " AND title COLLATE NOCASE >= ? AND (title COLLATE NOCASE > ? OR id > ?)"
        val args = if (after == null) emptyArray<String>() else arrayOf(after.title, after.title, after.id)
        return readableDatabase.rawQuery(
            """SELECT * FROM tracks WHERE is_available=1
               AND id NOT IN(SELECT track_id FROM soundprint_trash)$seek
               ORDER BY title COLLATE NOCASE, id LIMIT ${SoundprintLimits.BATCH_SIZE}""",
            args
        ).use { cursor -> buildList { while (cursor.moveToNext()) add(cursor.toMusicTrack()) } }
    }

    /** Seek by the stable binary ID. Deletes in earlier pages cannot skip later rows. */
    fun trackPage(
        afterId: String? = null,
        limit: Int = SoundprintLimits.BATCH_SIZE,
        availableOnly: Boolean = true
    ): List<MusicTrack> {
        val active = if (availableOnly) " AND is_available=1" else ""
        val seek = if (afterId == null) "" else " AND id>?"
        val size = limit.coerceIn(1, SoundprintLimits.MAX_BATCH_SIZE).toString()
        val args = if (afterId == null) arrayOf(size) else arrayOf(afterId, size)
        return readableDatabase.rawQuery(
            "SELECT * FROM tracks WHERE id NOT IN(SELECT track_id FROM soundprint_trash)$active$seek ORDER BY id ASC LIMIT ?",
            args
        ).use { cursor -> buildList { while (cursor.moveToNext()) add(cursor.toMusicTrack()) } }
    }

    fun count(availableOnly:Boolean=true):Int {
        val availability=if(availableOnly) " AND is_available=1" else ""
        return readableDatabase.rawQuery("SELECT COUNT(*) FROM tracks WHERE id NOT IN(SELECT track_id FROM soundprint_trash)$availability",null)
            .use { if(it.moveToFirst()) it.getInt(0) else 0 }
    }
    /** A background cover repair must never overwrite a newer user edit or unrelated tags. */
    internal fun updateArtworkIfUnchanged(track: MusicTrack, replacement: String?): Boolean {
        val previous = track.artworkUri
        val args = mutableListOf(track.id, track.uri, track.sizeBytes.toString(), track.modifiedAt.toString())
        val expected = if (previous == null) "artwork_uri IS NULL" else {
            args += previous
            "artwork_uri=?"
        }
        return writableDatabase.update("tracks", ContentValues().apply { put("artwork_uri",replacement) },
            "id=? AND uri=? AND size_bytes=? AND modified_at=? AND $expected", args.toTypedArray()) == 1
    }

    /**
     * Allocate only after a track exists, within the same transaction as its cover update.
     * No failed/stale write consumes a cover. A previous known auto-assignment is reusable
     * after toggling the setting off/on, without advancing the shuffled cycle.
     */
    internal fun assignGeneratedArtworkIfUnchanged(
        track: MusicTrack,
        catalogue: List<String>,
        allowed: () -> Boolean
    ): String? = writableDatabase.transaction {
        if (!allowed() || catalogue.isEmpty()) return@transaction null
        val saved = findById(track.id) ?: return@transaction null
        if (!saved.isAvailable || isInTrash(saved.id) || saved.artworkUri != track.artworkUri ||
            saved.uri != track.uri || saved.sizeBytes != track.sizeBytes || saved.modifiedAt != track.modifiedAt) {
            return@transaction null
        }
        val byName = catalogue.associateBy { it.substringAfterLast('/') }
        val db = writableDatabase
        val prior = db.rawQuery("SELECT artwork_uri FROM generated_artwork_assignments WHERE track_id=?", arrayOf(track.id))
            .use { if (it.moveToFirst()) it.getString(0) else null }
            ?.takeIf { it in catalogue }
        if (prior != null) {
            return@transaction if (allowed() && updateArtworkIfUnchanged(track, prior)) prior else null
        }
        val state = db.rawQuery("SELECT remaining_names,last_name FROM generated_artwork_cycle WHERE id=1", null).use {
            if (it.moveToFirst()) it.getString(0).split(',').filter(String::isNotBlank) to it.getString(1)
            else emptyList<String>() to null
        }
        val pick = pickNextArtwork(byName.keys.toList(), state.first, state.second)
        val uri = requireNotNull(byName[pick.name])
        if (!allowed() || !updateArtworkIfUnchanged(track, uri)) return@transaction null
        db.insertWithOnConflict("generated_artwork_assignments", null, ContentValues().apply {
            put("track_id", track.id); put("artwork_uri", uri)
            // Preserve even an unavailable original reference. It can be restored later.
            put("previous_uri", track.artworkUri?.takeIf(String::isNotBlank))
        }, SQLiteDatabase.CONFLICT_REPLACE).also { check(it != -1L) }
        db.insertWithOnConflict("generated_artwork_cycle", null, ContentValues().apply {
            put("id", 1); put("remaining_names", pick.remaining.joinToString(",")); put("last_name", pick.name)
        }, SQLiteDatabase.CONFLICT_REPLACE).also { check(it != -1L) }
        uri
    }

    /** All import routes use the same atomic allocator; manual/embedded art wins. */
    internal fun upsertImportedTrack(
        track: MusicTrack,
        scanId: String? = null,
        catalogue: List<String>,
        allowed: () -> Boolean
    ): Boolean = writableDatabase.transaction {
        val current = findByUri(track.uri)
        val incomingArtwork = track.artworkUri?.takeUnless { current != null && it in catalogue }
        val incoming = track.copy(artworkUri = current?.artworkUri?.takeIf(String::isNotBlank) ?: incomingArtwork)
        val inserted = upsert(incoming, scanId)
        if (incoming.artworkUri.isNullOrBlank() && allowed()) {
            findByUri(track.uri)?.takeIf { it.artworkUri.isNullOrBlank() }?.let {
                assignGeneratedArtworkIfUnchanged(it, catalogue, allowed)
            }
        }
        inserted
    }

    /** The gate's off transition removes only artwork we know was generated automatically. */
    internal fun hideGeneratedArtwork(track: MusicTrack): Boolean = writableDatabase.transaction {
        val known = writableDatabase.rawQuery(
            "SELECT artwork_uri,previous_uri FROM generated_artwork_assignments WHERE track_id=?", arrayOf(track.id)
        ).use { if (it.moveToFirst()) it.getString(0) to it.getString(1) else null }
        known != null && known.first == track.artworkUri && updateArtworkIfUnchanged(track, known.second)
    }

    /** A formerly unavailable original can win back its place without losing its reference. */
    internal fun previousArtworkForGenerated(track: MusicTrack): String? =
        readableDatabase.rawQuery(
            "SELECT previous_uri FROM generated_artwork_assignments WHERE track_id=? AND artwork_uri=?",
            arrayOf(track.id, track.artworkUri.orEmpty())
        ).use { if (it.moveToFirst()) it.getString(0) else null }

    fun updateTrack(track:MusicTrack) = writableDatabase.transaction {
        val before = findById(track.id)
        val values=trackValues(track).apply {
            remove("id"); remove("uri"); remove("added_at"); remove("is_favorite")
            remove("play_count"); remove("last_played_at")
        }
        val changed = writableDatabase.update("tracks",values,"id=?",arrayOf(track.id))
        // An explicit edit supersedes old auto-provenance, even for another catalogue cover.
        if (changed > 0 && before?.artworkUri != track.artworkUri) {
            writableDatabase.delete("generated_artwork_assignments", "track_id=?", arrayOf(track.id))
        }
        Unit
    }
    fun updateTracksMetadata(
        ids:List<String>,
        title:String? = null,
        artist:String? = null,
        album:String? = null,
        genre:String? = null
    ):Int {
        val selected=ids.distinct().filter { it.isNotBlank() }
        if(selected.isEmpty()) return 0
        val values=ContentValues()
        title?.trim()?.takeIf { it.isNotEmpty() }?.let { values.put("title",it) }
        artist?.trim()?.takeIf { it.isNotEmpty() }?.let { values.put("artist",it) }
        album?.trim()?.takeIf { it.isNotEmpty() }?.let { values.put("album",it) }
        genre?.trim()?.takeIf { it.isNotEmpty() }?.let { values.put("genre",it) }
        if(values.size()==0) return 0
        val db=writableDatabase
        var changed=0
        db.beginTransaction()
        try {
            selected.asSequence().chunked(SoundprintLimits.BATCH_SIZE).forEach { batch ->
                val placeholders=batch.joinToString(",") { "?" }
                changed += db.update(
                    "tracks",
                    values,
                    "id IN ($placeholders) AND is_available=1 AND id NOT IN(SELECT track_id FROM soundprint_trash)",
                    batch.toTypedArray()
                )
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        return changed
    }
    fun resetPlayStats(id:String) {
        writableDatabase.execSQL("UPDATE tracks SET play_count=0,last_played_at=NULL WHERE id=?",arrayOf(id))
    }
    /** Load only the current scan page. Never copy the whole library into an import. */
    internal fun tracksForImport(uris: List<String>): Map<String, MusicTrack> {
        require(uris.size <= SoundprintLimits.MAX_BATCH_SIZE)
        if (uris.isEmpty()) return emptyMap()
        val args = uris.joinToString(",") { "?" }
        return readableDatabase.rawQuery("SELECT * FROM tracks WHERE uri IN ($args)", uris.toTypedArray())
            .use { cursor -> buildMap {
                while (cursor.moveToNext()) {
                    val track = cursor.toMusicTrack()
                    put(track.uri, track)
                }
            } }
    }

    internal fun savedFileCount(): Int = readableDatabase.rawQuery(
        "SELECT COUNT(*) FROM library_file_sources", null
    ).use { it.moveToFirst(); it.getInt(0) }

    internal fun scanSourcePage(files: Boolean, afterUri: String): List<MusicLibrarySource> {
        val table = if (files) "library_file_sources" else "library_sources"
        return readableDatabase.rawQuery(
            "SELECT uri,display_name,last_scanned_at FROM $table WHERE uri>? ORDER BY uri LIMIT ?",
            arrayOf(afterUri, SoundprintLimits.BATCH_SIZE.toString())
        ).use { cursor -> buildList {
            while (cursor.moveToNext()) add(MusicLibrarySource(cursor.getString(0), cursor.getString(1), cursor.getLong(2)))
        } }
    }

    fun resetAllPlayStats() {
        writableDatabase.execSQL("UPDATE tracks SET play_count=0,last_played_at=NULL")
    }
    fun toggleFavorite(id:String):Boolean = writableDatabase.transaction {
        execSQL("UPDATE tracks SET is_favorite=CASE is_favorite WHEN 1 THEN 0 ELSE 1 END WHERE id=?",arrayOf(id))
        rawQuery("SELECT is_favorite FROM tracks WHERE id=?",arrayOf(id)).use { it.moveToFirst() && it.getInt(0)==1 }
    }
    fun setFavorite(id:String,favorite:Boolean) {
        writableDatabase.execSQL("UPDATE tracks SET is_favorite=? WHERE id=?",arrayOf(if(favorite) 1 else 0,id))
    }
    fun markPlayed(id:String) {
        writableDatabase.execSQL("UPDATE tracks SET play_count=play_count+1,last_played_at=? WHERE id=?",arrayOf(System.currentTimeMillis(),id))
    }
    fun recentlyPlayed(limit:Int=50):List<MusicTrack> =
        readableDatabase.rawQuery("SELECT * FROM tracks WHERE last_played_at IS NOT NULL AND is_available=1 AND id NOT IN(SELECT track_id FROM soundprint_trash) ORDER BY last_played_at DESC LIMIT ?",arrayOf(limit.coerceAtLeast(1).toString()))
            .use { c -> buildList { while(c.moveToNext()) add(c.toMusicTrack()) } }

    fun albums():List<MusicAlbum> =
        readableDatabase.rawQuery("""SELECT album,COALESCE(NULLIF(album_artist,''),artist),COUNT(*),
            (SELECT artwork_uri FROM tracks t2 WHERE t2.album=t.album AND t2.artwork_uri IS NOT NULL LIMIT 1),
            SUM(duration_ms) FROM tracks t WHERE is_available=1 AND id NOT IN(SELECT track_id FROM soundprint_trash)
            GROUP BY album,COALESCE(NULLIF(album_artist,''),artist) ORDER BY album COLLATE NOCASE""",null)
            .use { c -> buildList { while(c.moveToNext()) add(MusicAlbum(c.getString(0),c.getString(1),c.getInt(2),c.getString(3),c.getLong(4))) } }
    fun artists():List<MusicArtist> =
        readableDatabase.rawQuery("""SELECT artist,COUNT(*),COUNT(DISTINCT album) FROM tracks
            WHERE is_available=1 AND id NOT IN(SELECT track_id FROM soundprint_trash)
            GROUP BY artist COLLATE NOCASE ORDER BY artist COLLATE NOCASE""",null)
            .use { c -> buildList { while(c.moveToNext()) add(MusicArtist(c.getString(0),c.getInt(1),c.getInt(2))) } }

    fun createPlaylist(name:String):String {
        require(name.isNotBlank()) { "Playlist name cannot be empty." }
        val id=UUID.randomUUID().toString(); val now=System.currentTimeMillis()
        writableDatabase.insertOrThrow("playlists",null,ContentValues().apply { put("id",id);put("name",name.trim());put("created_at",now);put("updated_at",now) })
        return id
    }
    fun addToPlaylist(playlistId:String,trackId:String) {
        require(findById(trackId)!=null) { "Track does not exist." }
        val db=writableDatabase; db.beginTransaction()
        try {
            val pos=db.rawQuery("SELECT COALESCE(MAX(position),-1)+1 FROM playlist_tracks WHERE playlist_id=?",arrayOf(playlistId)).use { if(it.moveToFirst()) it.getInt(0) else 0 }
            db.insertWithOnConflict("playlist_tracks",null,ContentValues().apply { put("playlist_id",playlistId);put("track_id",trackId);put("position",pos) },SQLiteDatabase.CONFLICT_IGNORE)
            db.execSQL("UPDATE playlists SET updated_at=? WHERE id=?",arrayOf(System.currentTimeMillis(),playlistId))
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }
    fun playlists():List<MusicPlaylist> {
        val grouped = LinkedHashMap<String, Pair<String, MutableList<String>>>()
        readableDatabase.rawQuery(
            """SELECT p.id,p.name,pt.track_id
               FROM playlists p LEFT JOIN playlist_tracks pt ON pt.playlist_id=p.id
               ORDER BY p.name COLLATE NOCASE,pt.position""", null
        ).use { cursor ->
            while (cursor.moveToNext()) {
                val id = cursor.getString(0)
                val entry = grouped.getOrPut(id) { cursor.getString(1) to mutableListOf() }
                if (!cursor.isNull(2)) entry.second += cursor.getString(2)
            }
        }
        return grouped.map { (id, value) -> MusicPlaylist(id, value.first, value.second) }
    }

    fun saveSource(uri:String,name:String,scanId:String?=null) {
        writableDatabase.insertWithOnConflict("library_sources",null,ContentValues().apply {
            put("uri",uri);put("display_name",name);put("last_scanned_at",System.currentTimeMillis());put("last_scan_id",scanId)
        },SQLiteDatabase.CONFLICT_REPLACE)
    }
    fun sources():List<MusicLibrarySource> =
        readableDatabase.rawQuery("SELECT uri,display_name,last_scanned_at FROM library_sources ORDER BY display_name COLLATE NOCASE",null)
            .use { c -> buildList { while(c.moveToNext()) add(MusicLibrarySource(c.getString(0),c.getString(1),c.getLong(2))) } }
    fun markSourceMissing(sourceUri:String) = writableDatabase.transaction {
        writableDatabase.execSQL("UPDATE track_sources SET is_available=0 WHERE source_uri=?",arrayOf(sourceUri))
        refreshAvailabilityForSource(sourceUri)
    }
    fun completeSourceScan(sourceUri:String,scanId:String,traversalSucceeded:Boolean):Int =
        if(traversalSucceeded) markUnseenUnavailable(sourceUri,scanId) else 0

    fun markUnseenUnavailable(sourceUri:String,scanId:String):Int = writableDatabase.transaction {
        val newlyUnavailable = readableDatabase.rawQuery(
            """SELECT COUNT(*) FROM tracks t
               WHERE t.is_available=1
                 AND t.id IN (SELECT track_id FROM track_sources WHERE source_uri=? AND is_available=1
                              AND (last_seen_scan_id IS NULL OR last_seen_scan_id<>?))
                 AND NOT EXISTS (SELECT 1 FROM track_sources other
                                 WHERE other.track_id=t.id AND other.source_uri<>? AND other.is_available=1)""",
            arrayOf(sourceUri, scanId, sourceUri)
        ).use { if (it.moveToFirst()) it.getInt(0) else 0 }
        execSQL("UPDATE track_sources SET is_available=0 WHERE source_uri=? AND (last_seen_scan_id IS NULL OR last_seen_scan_id<>?)", arrayOf(sourceUri, scanId))
        refreshAvailabilityForSource(sourceUri)
        newlyUnavailable
    }
    private fun refreshAvailabilityForSource(sourceUri:String) {
        writableDatabase.execSQL("""UPDATE tracks SET is_available=CASE
            WHEN EXISTS(SELECT 1 FROM track_sources ts WHERE ts.track_id=tracks.id AND ts.is_available=1) THEN 1
            WHEN EXISTS(SELECT 1 FROM track_sources ts WHERE ts.track_id=tracks.id) THEN 0
            ELSE is_available END WHERE id IN(SELECT track_id FROM track_sources WHERE source_uri=?)""",arrayOf(sourceUri))
    }
    fun removeSource(sourceUri:String):List<String> {
        val affected=mutableListOf<String>();val db=writableDatabase;db.beginTransaction()
        try {
            db.rawQuery("SELECT DISTINCT track_id FROM track_sources WHERE source_uri=?",arrayOf(sourceUri)).use { c -> while(c.moveToNext()) affected+=c.getString(0) }
            db.delete("track_sources","source_uri=?",arrayOf(sourceUri));db.delete("library_sources","uri=?",arrayOf(sourceUri));db.delete("library_file_sources","uri=?",arrayOf(sourceUri))
            affected.asSequence().chunked(SoundprintLimits.BATCH_SIZE).forEach { batch ->
                val placeholders = batch.joinToString(",") { "?" }
                db.execSQL(
                    """UPDATE tracks SET is_available=CASE
                         WHEN EXISTS(SELECT 1 FROM track_sources ts WHERE ts.track_id=tracks.id AND ts.is_available=1)
                         THEN 1 ELSE 0 END WHERE id IN ($placeholders)""",
                    batch.toTypedArray()
                )
            }
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
        return affected
    }
    fun captureSourceUndoSnapshot(sourceUri:String):ByteArray {
        val root=JSONObject()
        val ids=mutableListOf<String>()
        fun rows(table:String,where:String):JSONArray {
            val result=JSONArray()
            readableDatabase.rawQuery("SELECT * FROM $table WHERE $where",arrayOf(sourceUri)).use { cursor ->
                while(cursor.moveToNext()) {
                    val row=JSONObject()
                    cursor.columnNames.forEachIndexed { index,name ->
                        val value:Any?=when(cursor.getType(index)) {
                            android.database.Cursor.FIELD_TYPE_NULL -> JSONObject.NULL
                            android.database.Cursor.FIELD_TYPE_INTEGER -> cursor.getLong(index)
                            android.database.Cursor.FIELD_TYPE_FLOAT -> cursor.getDouble(index)
                            else -> cursor.getString(index)
                        }
                        row.put(name,value ?: JSONObject.NULL)
                    }
                    if(table=="track_sources") ids += row.optString("track_id")
                    result.put(row)
                }
            }
            return result
        }
        root.put("track_sources",rows("track_sources","source_uri=?"))
        root.put("library_sources",rows("library_sources","uri=?"))
        root.put("library_file_sources",rows("library_file_sources","uri=?"))
        val availability=JSONArray()
        ids.distinct().asSequence().chunked(SoundprintLimits.BATCH_SIZE).forEach { batch ->
            val placeholders = batch.joinToString(",") { "?" }
            readableDatabase.rawQuery("SELECT id,is_available FROM tracks WHERE id IN ($placeholders)", batch.toTypedArray()).use { cursor ->
                while (cursor.moveToNext()) availability.put(JSONObject().put("id",cursor.getString(0)).put("is_available",cursor.getInt(1)))
            }
        }
        root.put("track_availability",availability)
        return root.toString().toByteArray(Charsets.UTF_8)
    }
    fun restoreSourceUndoSnapshot(snapshot:ByteArray) {
        val root=JSONObject(snapshot.toString(Charsets.UTF_8))
        val db=writableDatabase
        db.beginTransaction()
        try {
            fun restoreRows(table:String) {
                val rows=root.optJSONArray(table) ?: JSONArray()
                for(index in 0 until rows.length()) {
                    val row=rows.getJSONObject(index);val values=ContentValues()
                    row.keys().forEach { key ->
                        when(val value=row.opt(key)) {
                            null,JSONObject.NULL -> values.putNull(key)
                            is Boolean -> values.put(key,if(value) 1 else 0)
                            is Int -> values.put(key,value)
                            is Long -> values.put(key,value)
                            is Double -> values.put(key,value)
                            else -> values.put(key,value.toString())
                        }
                    }
                    db.insertWithOnConflict(table,null,values,SQLiteDatabase.CONFLICT_REPLACE)
                }
            }
            restoreRows("library_sources")
            restoreRows("library_file_sources")
            restoreRows("track_sources")
            val availability=root.optJSONArray("track_availability") ?: JSONArray()
            for(index in 0 until availability.length()) {
                val row=availability.getJSONObject(index)
                db.update("tracks",ContentValues().apply { put("is_available",row.optInt("is_available")) },"id=?",arrayOf(row.getString("id")))
            }
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }
    fun saveFileSource(uri:String,name:String) {
        writableDatabase.insertWithOnConflict("library_file_sources",null,ContentValues().apply {
            put("uri",uri);put("display_name",name);put("last_scanned_at",System.currentTimeMillis())
        },SQLiteDatabase.CONFLICT_REPLACE)
    }
    fun fileSources():List<Pair<String,String>> =
        readableDatabase.rawQuery("SELECT uri,display_name FROM library_file_sources ORDER BY display_name COLLATE NOCASE",null)
            .use { c -> buildList { while(c.moveToNext()) add(c.getString(0) to c.getString(1)) } }

    private fun trimScanErrors(db: SQLiteDatabase) {
        db.execSQL("""DELETE FROM library_scan_errors WHERE id <= (
            SELECT id FROM library_scan_errors ORDER BY id DESC LIMIT 1 OFFSET ${SoundprintLimits.MAX_ERRORS}
        )""")
    }

    fun recordScanError(sourceUri:String?,fileUri:String?,message:String) = writableDatabase.transaction {
        insertOrThrow("library_scan_errors",null,ContentValues().apply {
            put("source_uri",sourceUri);put("file_uri",fileUri);put("message",message.take(1000));put("occurred_at",System.currentTimeMillis())
        })
        trimScanErrors(this)
    }
    fun scanErrors(limit:Int=SoundprintLimits.BATCH_SIZE):List<LibraryScanError> =
        readableDatabase.rawQuery("SELECT file_uri,message FROM library_scan_errors ORDER BY occurred_at DESC,id DESC LIMIT ?",arrayOf(limit.coerceIn(1,SoundprintLimits.MAX_ERRORS).toString()))
            .use { c -> buildList { while(c.moveToNext()) add(LibraryScanError(c.getString(0),c.getString(1))) } }
    fun hasLibraryDataToClear(): Boolean {
        val tables = listOf(
            "tracks", "playlist_tracks", "playlists", "soundprint_trash",
            "soundprint_fingerprints", "track_sources", "library_scan_errors",
            "audio_analysis_cache", "clap_audio_embeddings"
        )
        return tables.any { table ->
            readableDatabase.rawQuery("SELECT 1 FROM $table LIMIT 1", null).use { it.moveToFirst() }
        }
    }

    fun clearLibrary() {
        val db=writableDatabase; db.beginTransaction()
        try {
            TwinSenseStore.clear(db)
            db.delete("clap_scan_failures",null,null)
            db.delete("generated_artwork_assignments",null,null)
            db.delete("generated_artwork_cycle",null,null)
            db.delete("tracks",null,null);db.delete("playlist_tracks",null,null);db.delete("playlists",null,null)
            db.delete("soundprint_trash",null,null);db.delete("soundprint_fingerprints",null,null)
            // Keep library_sources and library_file_sources as recovery bookmarks.
            // Their persisted Android URI grants are intentionally retained by the repository.
            db.delete("track_sources",null,null);db.delete("library_scan_errors",null,null)
            db.delete("audio_analysis_cache",null,null);db.delete("clap_audio_embeddings",null,null);db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }
    /**
     * Fingerprints are prefixed by "kind:trackId:". In the binary primary-key index
     * the next delimiter after ':' is ';'. Range bounds keep IDs containing LIKE
     * wildcards literal, and allow one indexed DELETE for an entire batch.
     */
    private fun deleteAnalysisBatch(db: SQLiteDatabase, ids: List<String>, kind: String) {
        require(ids.size in 1..SoundprintLimits.BATCH_SIZE)
        val args = ids.flatMap { listOf("$kind:$it:", "$kind:$it;") }
        db.delete("audio_analysis_cache", ids.joinToString(" OR ") { "(fingerprint>=? AND fingerprint<?)" }, args.toTypedArray())
    }

    /** Bulk delete inside the caller's transaction, with a bounded bind count. */
    private fun deleteTracksAndReferences(db:SQLiteDatabase,ids:List<String>) {
        ids.asSequence().chunked(SoundprintLimits.BATCH_SIZE).forEach { batch ->
            val ph=batch.joinToString(",") { "?" }
            val args=batch.toTypedArray()
            db.delete("playlist_tracks","track_id IN ($ph)",args)
            db.delete("track_sources","track_id IN ($ph)",args)
            db.delete("soundprint_trash","track_id IN ($ph)",args)
            db.delete("soundprint_fingerprints","track_id IN ($ph)",args)
            db.delete("clap_audio_embeddings","track_id IN ($ph)",args)
            db.delete("clap_scan_failures","track_id IN ($ph)",args)
            db.delete("generated_artwork_assignments","track_id IN ($ph)",args)
            deleteAnalysisBatch(db, batch, "clap")
            deleteAnalysisBatch(db, batch, "twinsense")
            db.delete("tracks","id IN ($ph)",args)
        }
    }
    fun removeTrackRecord(id:String) {
        val db=writableDatabase;db.beginTransaction()
        try { deleteTracksAndReferences(db,listOf(id));db.setTransactionSuccessful() }
        finally { db.endTransaction() }
    }
    fun moveToTrash(id:String,reason:String="user") {
        val db=writableDatabase;db.beginTransaction()
        try {
            check(findById(id)!=null) { "Song not found." }
            db.insertWithOnConflict("soundprint_trash",null,ContentValues().apply {
                put("track_id",id);put("removed_at",System.currentTimeMillis());put("reason",reason)
            },SQLiteDatabase.CONFLICT_REPLACE)
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }
    fun ensureTrashEntry(id:String,removedAt:Long,reason:String) {
        writableDatabase.insertWithOnConflict("soundprint_trash",null,ContentValues().apply {
            put("track_id",id);put("removed_at",removedAt);put("reason",reason)
        },SQLiteDatabase.CONFLICT_REPLACE)
    }
    fun isInTrash(id:String):Boolean =
        readableDatabase.rawQuery("SELECT 1 FROM soundprint_trash WHERE track_id=?",arrayOf(id)).use { it.moveToFirst() }
    fun recycleBinRecords():List<Triple<String,Long,String>> =
        readableDatabase.rawQuery("SELECT track_id,removed_at,reason FROM soundprint_trash ORDER BY removed_at DESC",null).use { c ->
            buildList { while(c.moveToNext()) add(Triple(c.getString(0),c.getLong(1),c.getString(2))) }
        }
    fun updateTrackUriForRestore(id:String,uri:String) {
        val db=writableDatabase;db.beginTransaction()
        try {
            val changed=db.update("tracks",ContentValues().apply {
                put("uri",uri);putNull("source_uri");put("is_available",1)
            },"id=?",arrayOf(id))
            check(changed==1) { "The track is no longer in Soundprint's library." }
            db.delete("track_sources","track_id=?",arrayOf(id))
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }
    fun restoreFromTrash(id:String) {
        val db=writableDatabase;db.beginTransaction()
        try {
            check(db.delete("soundprint_trash","track_id=?",arrayOf(id)) == 1) { "Recycle Bin item not found." }
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }
    fun emptyTrashAndDeleteTracks():List<String> {
        val db=writableDatabase;db.beginTransaction()
        try {
            val ids=mutableListOf<String>()
            db.rawQuery("SELECT track_id FROM soundprint_trash",null).use { c -> while(c.moveToNext()) ids += c.getString(0) }
            deleteTracksAndReferences(db,ids)
            db.setTransactionSuccessful()
            return ids
        } finally { db.endTransaction() }
    }
    fun purgeExpiredTrashAndDeleteTracks(cutoff:Long):List<String> {
        val db=writableDatabase;db.beginTransaction()
        try {
            val ids=mutableListOf<String>()
            db.rawQuery("SELECT track_id FROM soundprint_trash WHERE removed_at < ?",arrayOf(cutoff.toString())).use { c ->
                while(c.moveToNext()) ids += c.getString(0)
            }
            deleteTracksAndReferences(db,ids)
            db.setTransactionSuccessful()
            return ids
        } finally { db.endTransaction() }
    }
    fun pruneTrash(now:Long=System.currentTimeMillis()):Int =
        writableDatabase.delete("soundprint_trash","removed_at < ?",arrayOf((now-30L*86_400_000L).toString()))
    fun saveTwinSenseFingerprint(fingerprint:TwinSenseFingerprint) {
        require(fingerprint.featureBands == 24 && fingerprint.frameCount in 8..MAX_TWINSENSE_FRAMES) {
            "TwinSense fingerprint metadata is outside the supported bounds."
        }
        require(fingerprint.compressedFeatures.size in 1..MAX_TWINSENSE_COMPRESSED_BYTES) {
            "TwinSense fingerprint data is outside the supported size limit."
        }
        require(fingerprint.frameCount.toLong() * fingerprint.featureBands <= MAX_TWINSENSE_FEATURE_BYTES) {
            "TwinSense fingerprint feature data is too large."
        }
        writableDatabase.insertWithOnConflict("soundprint_fingerprints",null,ContentValues().apply {
            put("track_id",fingerprint.trackId);put("source_size",fingerprint.sourceSize)
            put("source_modified_at",fingerprint.sourceModifiedAt);put("duration_ms",fingerprint.durationMs)
            put("sample_rate",fingerprint.sampleRate);put("frame_count",fingerprint.frameCount)
            put("feature_bands",fingerprint.featureBands);put("compressed_features",fingerprint.compressedFeatures)
            put("generated_at",fingerprint.generatedAt);put("fingerprint_version",fingerprint.version)
        },SQLiteDatabase.CONFLICT_REPLACE)
    }
    fun twinSenseFingerprint(trackId:String,sourceSize:Long,sourceModifiedAt:Long):TwinSenseFingerprint? =
        readableDatabase.rawQuery("SELECT * FROM soundprint_fingerprints WHERE track_id=? AND source_size=? AND source_modified_at=? AND fingerprint_version=? AND length(compressed_features) BETWEEN 1 AND $MAX_TWINSENSE_COMPRESSED_BYTES",
            arrayOf(trackId,sourceSize.toString(),sourceModifiedAt.toString(),TwinSenseFingerprint.CURRENT_VERSION.toString())).use { c ->
            if(!c.moveToFirst()) null else readTwinSenseFingerprint(c)
        }

    fun twinSenseFingerprints(tracks:List<MusicTrack>):Map<String,TwinSenseFingerprint> = buildMap {
        tracks.asSequence().chunked(SoundprintLimits.BATCH_SIZE).forEach { batch ->
            val requested = batch.associateBy { it.id }
            val marks = requested.keys.joinToString(",") { "?" }
            readableDatabase.rawQuery(
                """SELECT f.* FROM soundprint_fingerprints f JOIN tracks t ON t.id=f.track_id
                   WHERE f.track_id IN ($marks) AND f.fingerprint_version=?
                     AND f.source_size=t.size_bytes AND f.source_modified_at=t.modified_at
                     AND f.frame_count BETWEEN 8 AND $MAX_TWINSENSE_FRAMES AND f.feature_bands=24
                     AND length(f.compressed_features) BETWEEN 1 AND $MAX_TWINSENSE_COMPRESSED_BYTES""",
                (requested.keys.toList() + TwinSenseFingerprint.CURRENT_VERSION.toString()).toTypedArray()
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    val fingerprint = readTwinSenseFingerprint(cursor)
                    val track = requested.getValue(fingerprint.trackId)
                    if (fingerprint.sourceSize == track.sizeBytes && fingerprint.sourceModifiedAt == track.modifiedAt) {
                        put(track.id, fingerprint)
                    }
                }
            }
        }
    }

    private fun readTwinSenseFingerprint(c: Cursor) = TwinSenseFingerprint(
                trackId=c.getString(c.getColumnIndexOrThrow("track_id")),
                sourceSize=c.getLong(c.getColumnIndexOrThrow("source_size")),
                sourceModifiedAt=c.getLong(c.getColumnIndexOrThrow("source_modified_at")),
                durationMs=c.getLong(c.getColumnIndexOrThrow("duration_ms")),
                sampleRate=c.getInt(c.getColumnIndexOrThrow("sample_rate")),
                frameCount=c.getInt(c.getColumnIndexOrThrow("frame_count")),
                featureBands=c.getInt(c.getColumnIndexOrThrow("feature_bands")),
                compressedFeatures=c.getBlob(c.getColumnIndexOrThrow("compressed_features")),
                generatedAt=c.getLong(c.getColumnIndexOrThrow("generated_at")),
                version=c.getInt(c.getColumnIndexOrThrow("fingerprint_version"))
            )
    fun deleteTwinSenseFingerprint(trackId:String) { writableDatabase.delete("soundprint_fingerprints","track_id=?",arrayOf(trackId)) }

    fun saveClapEmbedding(track: MusicTrack, modelVersion: String, embedding: FloatArray) {
        require(embedding.isNotEmpty() && embedding.all(Float::isFinite)) { "CLAP2 embedding must contain finite values." }
        val norm = kotlin.math.sqrt(embedding.sumOf { it.toDouble() * it.toDouble() })
        require(norm.isFinite() && norm > 1e-12) { "CLAP2 embedding must have a non-zero norm." }
        val normalized = FloatArray(embedding.size) { (embedding[it] / norm).toFloat() }
        val bytes = java.nio.ByteBuffer.allocate(normalized.size * 4).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        normalized.forEach(bytes::putFloat)
        writableDatabase.insertWithOnConflict("clap_audio_embeddings", null, ContentValues().apply {
            put("track_id", track.id); put("model_version", modelVersion); put("dimension", normalized.size)
            put("embedding", bytes.array()); put("updated_at", System.currentTimeMillis())
            put("source_size", track.sizeBytes); put("source_modified_at", track.modifiedAt)
            put("content_hash", track.contentHash.orEmpty()); put("mime_type", track.mimeType)
        }, SQLiteDatabase.CONFLICT_REPLACE)
    }

    /** Saves the profile and its matching source-bound audio vector atomically. */
    fun saveClapProfile(
        fingerprint: String,
        profileJson: String,
        track: MusicTrack,
        audioModelVersion: String,
        embedding: FloatArray
    ) {
        val database = writableDatabase
        database.beginTransaction()
        try {
            saveAnalysis(fingerprint, profileJson, track.sizeBytes, track.mimeType)
            saveClapEmbedding(track, audioModelVersion, embedding)
            database.setTransactionSuccessful()
        } finally {
            database.endTransaction()
        }
    }

    private fun readClapEmbedding(cursor: android.database.Cursor, dimensionIndex: Int, blobIndex: Int): FloatArray? {
        val dimension = cursor.getInt(dimensionIndex)
        val bytes = cursor.getBlob(blobIndex)
        if (dimension <= 0 || bytes.size.toLong() != dimension.toLong() * Float.SIZE_BYTES) return null
        val buffer = java.nio.ByteBuffer.wrap(bytes).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        val values = FloatArray(dimension) { buffer.float }
        if (values.any { !it.isFinite() }) return null
        val norm = kotlin.math.sqrt(values.sumOf { it.toDouble() * it.toDouble() })
        if (!norm.isFinite() || norm <= 1e-12) return null
        return FloatArray(dimension) { (values[it] / norm).toFloat() }
    }

    /** Returns only vectors whose source fingerprint still matches the current track row. */
    fun clapEmbeddings(modelVersion: String): Map<String, FloatArray> =
        readableDatabase.rawQuery(
            """SELECT e.track_id,e.dimension,e.embedding
               FROM clap_audio_embeddings e
               INNER JOIN tracks t ON t.id=e.track_id
               WHERE e.model_version=? AND e.source_size=t.size_bytes
                 AND e.source_modified_at=t.modified_at
                 AND e.content_hash=COALESCE(t.content_hash,'')
                 AND e.mime_type=t.mime_type""",
            arrayOf(modelVersion)
        ).use { cursor ->
            buildMap {
                while (cursor.moveToNext()) {
                    readClapEmbedding(cursor, 1, 2)?.let { put(cursor.getString(0), it) }
                }
            }
        }

    /**
     * Streams active tracks joined to their exact current CLAP profile in one indexed query.
     * The fingerprint join validates source size, modified time, content hash, MIME type and
     * profile version before JSON is parsed; no per-track follow-up SELECT is needed.
     */
    fun forEachClapMoodProfile(profileVersion: String, action: (MusicTrack, ClapMoodProfile) -> Unit): Int =
        visitClapProfiles(profileVersion, null, false, action)

    fun clapMoodProfiles(
        tracks: List<MusicTrack>, profileVersion: String, evidenceOnly: Boolean = false
    ): Map<String, ClapMoodProfile> = buildMap {
        tracks.asSequence().chunked(SoundprintLimits.BATCH_SIZE).forEach { batch ->
            val requested = batch.associateBy { it.id }
            visitClapProfiles(profileVersion, requested.keys, evidenceOnly) { track, profile ->
                val expected = requested.getValue(track.id)
                if (expected.sizeBytes == track.sizeBytes && expected.modifiedAt == track.modifiedAt &&
                    expected.mimeType == track.mimeType && expected.contentHash.orEmpty() == track.contentHash.orEmpty()
                ) put(track.id, profile)
            }
        }
    }

    private fun visitClapProfiles(
        profileVersion: String,
        ids: Set<String>?,
        evidenceOnly: Boolean,
        action: (MusicTrack, ClapMoodProfile) -> Unit
    ): Int {
        var visited = 0
        val filter = if (ids == null) "" else " AND t.id IN (${ids.joinToString(",") { "?" }})"
        readableDatabase.rawQuery(
            """SELECT t.*, a.profile_json
               FROM tracks t
               INNER JOIN audio_analysis_cache a
                 ON a.fingerprint = (
                    'clap:' || t.id || ':' || t.size_bytes || ':' || t.modified_at || ':' ||
                    COALESCE(t.content_hash,'') || ':' || t.mime_type || ':' || ?
                 )
                AND a.source_size = t.size_bytes
                AND a.source_mime = t.mime_type
               WHERE t.is_available=1
                 AND t.id NOT IN(SELECT track_id FROM soundprint_trash)$filter""",
            (listOf(clapEvidenceKey(profileVersion)) + ids.orEmpty()).toTypedArray()
        ).use { cursor ->
            val profileIndex = cursor.getColumnIndexOrThrow("profile_json")
            while (cursor.moveToNext()) {
                val track = cursor.toMusicTrack()
                val profile = runCatching {
                    val root = JSONObject(cursor.getString(profileIndex))
                    require(root.getString("trackId") == track.id)
                    require(root.getLong("sourceSize") == track.sizeBytes)
                    require(root.getLong("sourceModifiedAt") == track.modifiedAt)
                    require(root.optString("contentHash") == track.contentHash.orEmpty())
                    val storedVersion = root.getString("modelVersion")
                    require(storedVersion == profileVersion ||
                        (evidenceOnly && clapEvidenceKey(storedVersion) == profileVersion))
                    val scoreJson = root.getJSONObject("scores")
                    val scores = scoreJson.keys().asSequence().associateWith { scoreJson.getDouble(it).toFloat() }
                    require(scores.values.all { it.isFinite() && it in 0f..1f })
                    ClapMoodProfile(
                        trackId = track.id,
                        sourceSize = track.sizeBytes,
                        sourceModifiedAt = track.modifiedAt,
                        modelVersion = storedVersion,
                        analyzedAt = root.getLong("analyzedAt"),
                        scores = scores,
                        evidence = root.readClapEvidence()
                    )
                }.getOrNull() ?: continue
                action(track, profile)
                visited++
            }
        }
        return visited
    }

    /** Returns IDs only; avoids decoding every embedding merely to check cache presence. */
    fun clapEmbeddingTrackIds(modelVersion: String): Set<String> =
        readableDatabase.rawQuery(
            """SELECT e.track_id
               FROM clap_audio_embeddings e
               INNER JOIN tracks t ON t.id=e.track_id
               WHERE e.model_version=? AND e.source_size=t.size_bytes
                 AND e.source_modified_at=t.modified_at
                 AND e.content_hash=COALESCE(t.content_hash,'')
                 AND e.mime_type=t.mime_type AND t.is_available=1
                 AND t.id NOT IN(SELECT track_id FROM soundprint_trash)""",
            arrayOf(modelVersion)
        ).use { cursor -> buildSet { while (cursor.moveToNext()) add(cursor.getString(0)) } }

    /** Streams validated active-track embeddings one row at a time to avoid a library-sized FloatArray map. */
    fun forEachClapEmbedding(modelVersion: String, action: (MusicTrack, FloatArray) -> Unit): Int {
        var visited = 0
        readableDatabase.rawQuery(
            """SELECT e.track_id,e.dimension,e.embedding,t.*
               FROM clap_audio_embeddings e
               INNER JOIN tracks t ON t.id=e.track_id
               WHERE e.model_version=? AND e.source_size=t.size_bytes
                 AND e.source_modified_at=t.modified_at
                 AND e.content_hash=COALESCE(t.content_hash,'')
                 AND e.mime_type=t.mime_type AND t.is_available=1
                 AND t.id NOT IN(SELECT track_id FROM soundprint_trash)""",
            arrayOf(modelVersion)
        ).use { cursor ->
            while (cursor.moveToNext()) {
                val embedding = readClapEmbedding(cursor, 1, 2) ?: continue
                action(cursor.toMusicTrack(), embedding)
                visited++
            }
        }
        return visited
    }

    fun clapEmbedding(track: MusicTrack, modelVersion: String): FloatArray? =
        readableDatabase.rawQuery(
            """SELECT dimension,embedding FROM clap_audio_embeddings
               WHERE track_id=? AND model_version=? AND source_size=?
                 AND source_modified_at=? AND content_hash=? AND mime_type=?""",
            arrayOf(track.id, modelVersion, track.sizeBytes.toString(), track.modifiedAt.toString(),
                track.contentHash.orEmpty(), track.mimeType)
        ).use { cursor ->
            if (!cursor.moveToFirst()) null else readClapEmbedding(cursor, 0, 1)
        }

    /** Only reuse embeddings with the same model and audio coverage. */
    fun clapEmbeddings(tracks: List<MusicTrack>, modelVersion: String): Map<String, FloatArray> = buildMap {
        tracks.asSequence().chunked(SoundprintLimits.BATCH_SIZE).forEach { batch ->
            val requested = batch.associateBy { it.id }
            val marks = requested.keys.joinToString(",") { "?" }
            readableDatabase.rawQuery(
                """SELECT e.track_id,e.dimension,e.embedding,e.source_size,e.source_modified_at,e.content_hash,e.mime_type
                   FROM clap_audio_embeddings e JOIN tracks t ON t.id=e.track_id
                   WHERE e.track_id IN ($marks) AND e.model_version=?
                     AND e.source_size=t.size_bytes AND e.source_modified_at=t.modified_at
                     AND e.content_hash=COALESCE(t.content_hash,'') AND e.mime_type=t.mime_type
                     AND t.is_available=1 AND t.id NOT IN(SELECT track_id FROM soundprint_trash)""",
                (requested.keys.toList() + modelVersion).toTypedArray()
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    val track = requested.getValue(cursor.getString(0))
                    if (track.sizeBytes != cursor.getLong(3) || track.modifiedAt != cursor.getLong(4) ||
                        track.contentHash.orEmpty() != cursor.getString(5) || track.mimeType != cursor.getString(6)
                    ) continue
                    readClapEmbedding(cursor, 1, 2)?.let { put(track.id, it) }
                }
            }
        }
    }

    fun deleteClapEmbedding(trackId: String) {
        writableDatabase.delete("clap_audio_embeddings", "track_id=?", arrayOf(trackId))
    }

    fun saveAnalysis(fingerprint:String,profileJson:String,sourceSize:Long,sourceMime:String) {
        writableDatabase.insertWithOnConflict("audio_analysis_cache",null,ContentValues().apply {
            put("fingerprint",fingerprint);put("profile_json",profileJson);put("source_size",sourceSize);put("source_mime",sourceMime);put("created_at",System.currentTimeMillis())
        },SQLiteDatabase.CONFLICT_REPLACE)
    }
    fun analyses(keys:List<String>):Map<String,String> = buildMap {
        keys.asSequence().chunked(SoundprintLimits.BATCH_SIZE).forEach { batch ->
            val marks = batch.joinToString(",") { "?" }
            readableDatabase.rawQuery("SELECT fingerprint,profile_json FROM audio_analysis_cache WHERE fingerprint IN ($marks)", batch.toTypedArray()).use { cursor ->
                while (cursor.moveToNext()) put(cursor.getString(0),cursor.getString(1))
            }
        }
    }
    fun analysis(fingerprint:String):String? =
        readableDatabase.rawQuery("SELECT profile_json FROM audio_analysis_cache WHERE fingerprint=?",arrayOf(fingerprint)).use { if(it.moveToFirst()) it.getString(0) else null }
    fun deleteAnalysisForTrack(trackId:String) = deleteClapProfiles(listOf(trackId))
    fun deleteClapProfiles(ids:List<String>) = deleteCachedProfiles(ids, clap = true)
    fun deleteTwinSenseFingerprints(ids:List<String>) = deleteCachedProfiles(ids, clap = false)

    private fun deleteCachedProfiles(ids:List<String>, clap:Boolean) {
        if (ids.isEmpty()) return
        val db = writableDatabase
        db.beginTransaction()
        try {
            ids.asSequence().chunked(SoundprintLimits.BATCH_SIZE).forEach { batch ->
                val placeholders = batch.joinToString(",") { "?" }
                deleteAnalysisBatch(db, batch, if (clap) "clap" else "twinsense")
                db.delete(if (clap) "clap_audio_embeddings" else "soundprint_fingerprints",
                    "track_id IN ($placeholders)", batch.toTypedArray())
            }
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }

    fun deleteTwinSenseAudioAnalysis(trackId:String) =
        deleteAnalysisBatch(writableDatabase, listOf(trackId), "twinsense")

    fun replaceTwinSenseAudioAnalysis(trackId:String,fingerprint:String,profileJson:String,size:Long,mime:String) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            deleteTwinSenseAudioAnalysis(trackId)
            saveAnalysis(fingerprint,profileJson,size,mime)
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }

    private val backupTables=listOf("tracks","library_sources","library_file_sources","track_sources","playlists","playlist_tracks","soundprint_trash","soundprint_fingerprints","audio_analysis_cache","clap_audio_embeddings","library_scan_errors")

    private val scanUndoTables = listOf("clap_scan_failures", "ts_nodes", "ts_matches", "ts_state")

    fun writeBackup(output:OutputStream, managementTables:JSONObject? = null) {
        streamBackup(output, LibraryBackupScope.EXPORT, emptySet(),
            managementTables?.let { tables -> { writer: java.io.Writer -> writer.write(tables.toString()) } })
    }

    internal fun streamBackup(
        output: OutputStream,
        scope: LibraryBackupScope,
        recycled: Set<String>,
        writeManagement: ((java.io.Writer) -> Unit)?
    ) {
        val writer = output.bufferedWriter(Charsets.UTF_8)
        writer.write("""{"format":"soundprint-native-library","formatVersion":1,"exportedAt":${System.currentTimeMillis()},"tables":""")
        val tables = if (scope == LibraryBackupScope.EXPORT) backupTables else backupTables + scanUndoTables
        readableDatabase.writeLibraryTables(writer, tables, scope, recycled)
        if (writeManagement != null) {
            writer.write(""","managementTables":""")
            writeManagement(writer)
        }
        writer.write("}")
        writer.flush()
    }

    fun restoreBackup(input:InputStream,replaceExisting:Boolean,preserveAvailability:Boolean = false):Int {
        val root=JSONObject(readLibraryBackup(input).toString(Charsets.UTF_8))
        return restoreBackup(root, replaceExisting, preserveAvailability)
    }

    fun restoreBackup(root: JSONObject, replaceExisting:Boolean,preserveAvailability:Boolean = false):Int {
        require(root.optString("format")=="soundprint-native-library") { "This is not a Soundprint library backup." }
        require(root.optInt("formatVersion",0) in 1..1) { "This backup version is not supported." }
        val tables=root.optJSONObject("tables") ?: throw IllegalArgumentException("Backup is missing its data tables.")
        require(tables.optJSONArray("tracks") != null) { "Backup is missing the tracks table." }
        // Only process-generated Undo snapshots can restore a cleanup decision.
        val order = if (preserveAvailability) backupTables + scanUndoTables else backupTables
        order.forEach { table ->
            tables.optJSONArray(table)?.let { rows ->
                for (index in 0 until rows.length()) rows.getJSONObject(index)
            }
        }
        val db=writableDatabase;var restored=0;db.beginTransaction()
        try {
            if (replaceExisting) {
                if (preserveAvailability) TwinSenseStore.clear(db)
                db.delete("clap_scan_failures", null, null)
                backupTables.asReversed().forEach { db.delete(it,null,null) }
            }
            order.forEach { table ->
                val rows=tables.optJSONArray(table) ?: JSONArray()
                // Column names from the backup file end up in SQL text, so only accept real columns.
                val knownColumns=mutableSetOf<String>()
                db.rawQuery("PRAGMA table_info($table)",null).use { c ->
                    while(c.moveToNext()) knownColumns += c.getString(c.getColumnIndexOrThrow("name"))
                }
                var existingById: Map<String,Pair<String,Int>> = emptyMap()
                var existingUris: Set<String> = emptySet()
                for(index in 0 until rows.length()) {
                    if (table == "tracks" && !replaceExisting && !preserveAvailability &&
                        index % SoundprintLimits.BATCH_SIZE == 0
                    ) {
                        val end = minOf(index + SoundprintLimits.BATCH_SIZE, rows.length())
                        val ids = (index until end).map { rows.getJSONObject(it).getString("id") }
                        val uris = (index until end).map { rows.getJSONObject(it).getString("uri") }
                        val marks = ids.joinToString(",") { "?" }
                        existingById = db.rawQuery(
                            "SELECT id,uri,is_available FROM tracks WHERE id IN ($marks) OR uri IN ($marks)",
                            (ids + uris).toTypedArray()
                        ).use { cursor ->
                            buildMap { while (cursor.moveToNext()) put(cursor.getString(0), cursor.getString(1) to cursor.getInt(2)) }
                        }
                        existingUris = existingById.values.mapTo(hashSetOf()) { it.first }
                    }
                    val row=rows.getJSONObject(index);val values=ContentValues()
                    row.keys().forEach { key ->
                        if(key !in knownColumns) return@forEach
                        val value=row.opt(key)
                        when(value) {
                            null,JSONObject.NULL -> values.putNull(key)
                            is Boolean -> values.put(key,if(value) 1 else 0)
                            is Int -> values.put(key,value)
                            is Long -> values.put(key,value)
                            is Double -> values.put(key,value)
                            is String -> if(
                                (table=="soundprint_fingerprints" && key=="compressed_features") ||
                                (table=="clap_audio_embeddings" && key=="embedding")
                            ) {
                                values.put(key,android.util.Base64.decode(value,android.util.Base64.DEFAULT))
                            } else values.put(key,value)
                            else -> values.put(key,value.toString())
                        }
                    }
                    if (table == "tracks" && !preserveAvailability) {
                        val id = row.getString("id")
                        val uri = row.getString("uri")
                        require(id.isNotBlank() && uri.isNotBlank()) { "A backup track is missing its identity." }
                        val existing = existingById[id]
                        require(if (existing == null) uri !in existingUris else existing.first == uri) {
                            "A backup song conflicts with an existing file location. The restore was cancelled."
                        }
                        // Imported availability flags never grant access, even for a known ID.
                        values.put("is_available",existing?.second ?: 0)
                    }
                    if(table=="track_sources" && !preserveAvailability) values.put("is_available",0)
                    check(db.insertWithOnConflict(table,null,values,SQLiteDatabase.CONFLICT_REPLACE) != -1L) {
                        "Could not restore row ${index + 1} from $table."
                    }
                    restored++
                }
            }
            trimScanErrors(db)
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
        return restored
    }

    private fun Cursor.toMusicTrack():MusicTrack {
        fun s(name:String)=getString(getColumnIndexOrThrow(name))
        fun n(name:String)=getLong(getColumnIndexOrThrow(name))
        val last=getColumnIndexOrThrow("last_played_at")
        return MusicTrack(
            id=s("id"),uri=s("uri"),title=s("title"),artist=s("artist"),album=s("album"),albumArtist=s("album_artist"),
            genre=s("genre"),durationMs=n("duration_ms"),trackNumber=n("track_number").toInt(),year=n("year").toInt(),
            mimeType=s("mime_type"),sizeBytes=n("size_bytes"),modifiedAt=n("modified_at"),folder=s("folder"),
            artworkUri=s("artwork_uri"),addedAt=n("added_at"),isFavorite=n("is_favorite")==1L,playCount=n("play_count").toInt(),
            lastPlayedAt=if(isNull(last)) null else getLong(last),bitrate=n("bitrate").toInt(),sampleRate=n("sample_rate").toInt(),
            channelCount=n("channel_count").toInt(),encoding=s("encoding"),discNumber=n("disc_number").toInt(),contentHash=s("content_hash"),
            duplicateOf=s("duplicate_of"),sourceUri=s("source_uri"),isAvailable=n("is_available")==1L,
            fileName=s("file_name")
        )
    }
}

class MusicLibraryRepository(context:Context) {
    private val app=context.applicationContext
    private val db=MusicLibraryDatabase.getInstance(app)
    /** Batch lookup includes trashed rows for history and Recycle Bin screens. */
    fun tracksByIds(ids:List<String>) = db.findByIds(ids)
    fun activeTracksByIds(ids:List<String>) = db.findByIds(ids, activeOnly = true)
    fun trackPage(afterId: String?, limit: Int) = db.trackPage(afterId, limit)
    fun trackByUri(uri:String) = db.findByUri(uri)

    // MediaStore owns these rows. A picker grant / DocumentFile.canRead() cannot
    // tell us whether the creating app can actually read a scoped-storage item.
    internal suspend fun readLinkAudio(uri: Uri): MusicTrack = SoundprintLimits.withScanWorker {
        require(uri.scheme == "content" && uri.authority == MediaStore.AUTHORITY)
        val resolver = app.contentResolver
        val size = checkNotNull(resolver.openFileDescriptor(uri, "r")).use { it.statSize }
        check(size != 0L)
        val columns = arrayOf(MediaStore.Audio.Media.DISPLAY_NAME, MediaStore.Audio.Media.MIME_TYPE,
            MediaStore.Audio.Media.DATE_MODIFIED)
        val info = checkNotNull(resolver.query(uri, columns, null, null, null)).use { row ->
            check(row.moveToFirst())
            AudioInfo(uri, row.getString(0).orEmpty(), row.getString(1), size.coerceAtLeast(0),
                row.getLong(2) * 1000L, "SoundPrint")
        }
        val track = decodeMetadata(info, uri.toString(), db.findByUri(uri.toString()))
        if (!track.encoding.startsWith("audio/") && track.durationMs <= 0L) {
            throw LinkImportError("Android could not read audio from this file. Try a direct MP3, WAV or OGG link.")
        }
        track
    }

    internal fun commitLinkAudio(track: MusicTrack, useCustomArtwork: Boolean): Pair<LibraryScanResult, String> =
        db.writableDatabase.transaction {
            val added = saveImportedFile(track, useCustomArtwork)
            val title = finishLinkImport(Uri.parse(track.uri))
            LibraryScanResult(1, if (added) 1 else 0, if (added) 0 else 1, 0, 0, emptyList()) to title
        }

    private fun saveImportedFile(track: MusicTrack, useCustomArtwork: Boolean): Boolean {
        val canonical = track.contentHash?.let { db.findCanonicalByHash(it, track.uri) }
        val added = upsertImportedTrack(track.copy(duplicateOf = canonical), useCustomArtwork = useCustomArtwork)
        db.saveFileSource(track.uri, track.fileName.ifBlank { "Audio file" })
        return added
    }

    // An Android media scan can index the download before our worker does. Treat
    // that update as a new addition on Home without changing playback history.
    internal fun finishLinkImport(uri: Uri): String {
        val track = checkNotNull(trackByUri(uri.toString()))
        check(!isInTrash(track.id))
        val values = android.content.ContentValues().apply { put("added_at", System.currentTimeMillis()) }
        check(db.writableDatabase.update("tracks", values,
            "id=? AND uri=? AND is_available=1", arrayOf(track.id, uri.toString())) == 1)
        return track.title
    }
    fun isInTrash(id:String) = db.isInTrash(id)
    private val artworkCatalogue by lazy { SoundprintArtwork.catalogueUris(app) }
    private val artworkDir=java.io.File(app.filesDir,"music-artwork")
    private val twinSenseTrashDir=java.io.File(app.filesDir,"twinsense-trash")

    init {
        twinSenseTrashDir.listFiles()?.filter { it.name.endsWith(".tmp") }?.forEach { it.delete() }
    }

    private fun twinSenseTrashBackup(id:String):java.io.File {
        val safeId=id.replace(Regex("[^A-Za-z0-9_-]"),"_")
        return java.io.File(twinSenseTrashDir,"${safeId}.audio")
    }

    private fun createTwinSenseTrashBackup(track:MusicTrack):java.io.File {
        if(!twinSenseTrashDir.exists() && !twinSenseTrashDir.mkdirs()) {
            throw java.io.IOException("Soundprint could not create a recovery folder for Recycle Bin.")
        }
        val target=twinSenseTrashBackup(track.id)
        if(target.isFile && (track.sizeBytes<=0L || target.length()==track.sizeBytes)) return target
        val temporary=java.io.File(twinSenseTrashDir,"${target.name}.tmp")
        temporary.delete()
        try {
            val input=app.contentResolver.openInputStream(Uri.parse(track.uri))
                ?: throw java.io.IOException("The original audio file is no longer readable.")
            input.use { source ->
                temporary.outputStream().buffered().use { output -> source.copyTo(output,64*1024) }
            }
            if(track.sizeBytes>0L && temporary.length()!=track.sizeBytes) {
                throw java.io.IOException("The recovery copy is incomplete. The track was left in your library.")
            }
            if(target.exists()) target.delete()
            if(!temporary.renameTo(target)) throw java.io.IOException("Soundprint could not save the Recycle Bin recovery copy.")
            return target
        } catch(error:Exception) {
            temporary.delete()
            throw error
        }
    }

    suspend fun importTree(
        treeUri:Uri,
        useCustomArtwork:Boolean = isCustomArtworkEnabled(),
        cutoffSeconds: Int = SoundprintImportPreferences.importCutoffSeconds(app),
        onProgress:(LibraryScanProgress)->Unit={}
    ):LibraryScanResult = withContext(Dispatchers.IO) {
        if (!hasPersistedReadPermission(treeUri)) {
            app.contentResolver.takePersistableUriPermission(treeUri,android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val root=DocumentFile.fromTreeUri(app,treeUri) ?: throw IllegalArgumentException("Android could not open the selected folder.")
        if(!hasPersistedReadPermission(treeUri)) throw SecurityException("Folder permission is not persisted. Re-select the folder to grant access.")
        if(!root.canRead()) throw SecurityException("Soundprint cannot read this folder. Re-select it to grant access.")
        scanRoot(root,treeUri.toString(),onProgress,useCustomArtwork,cutoffSeconds)
    }

    /**
     * Discovery only: this method never imports tracks. The caller stores discovered
     * URIs for review or passes them to importFiles when Auto-add is enabled.
     */
    suspend fun discoverWatchedFolder(
        treeUri: Uri,
        onProgress: (LibraryScanProgress) -> Unit = {}
    ): LibraryScanResult = withContext(Dispatchers.IO) {
        val root = DocumentFile.fromTreeUri(app, treeUri)
            ?: throw IllegalArgumentException("Android could not open the watched folder.")
        if (!hasPersistedReadPermission(treeUri) || !root.canRead()) {
            throw SecurityException("Folder access is no longer available. Choose the folder again.")
        }
        val directories = ArrayDeque<DocumentFile>().apply { add(root) }
        val audioFiles = mutableListOf<DocumentFile>()
        val errors = MusicScanErrors()
        var scannedDirectories = 0
        val cutoffSeconds = SoundprintImportPreferences.importCutoffSeconds(app)
        val discoveredUris = mutableListOf<String>()
        var traversalLimitReached = false
        while (directories.isNotEmpty() && !traversalLimitReached) {
            coroutineContext.ensureActive()
            val directory = directories.removeLast()
            if (scannedDirectories >= MAX_FOLDER_SCAN_DIRECTORIES) {
                traversalLimitReached = true
                break
            }
            scannedDirectories++
            try {
                directory.listFiles().forEach { child ->
                    coroutineContext.ensureActive()
                    when {
                        child.isDirectory -> {
                            if (directories.size + scannedDirectories >= MAX_FOLDER_SCAN_DIRECTORIES) {
                                traversalLimitReached = true
                            } else directories.add(child)
                        }
                        child.isFile && audioFiles.size < MAX_FOLDER_SCAN_FILES &&
                            runCatching { isSupported(child) }.getOrDefault(false) -> audioFiles.add(child)
                        child.isFile && audioFiles.size >= MAX_FOLDER_SCAN_FILES -> traversalLimitReached = true
                    }
                    if (traversalLimitReached) return@forEach
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Exception) {
                errors += LibraryScanError(directory.uri.toString(), error.message ?: "Could not read this folder.")
            }
        }
        if (traversalLimitReached) {
            errors += LibraryScanError(root.uri.toString(),
                "Folder scan reached Soundprint's safety limit of $MAX_FOLDER_SCAN_FILES audio files or $MAX_FOLDER_SCAN_DIRECTORIES folders. Narrow the selected folder and scan again.")
        }
        var visited = 0
        var skipped = 0
        onProgress(LibraryScanProgress(root.name ?: "Watched folder", 0, 0, 0, errors.total, audioFiles.size, 0, "Checking for new audio files", "Scanning folders"))
        audioFiles.asSequence().chunked(SoundprintLimits.BATCH_SIZE).forEach { page ->
            val knownByUri = db.tracksForImport(page.map { it.uri.toString() })
            page.forEach { file ->
            coroutineContext.ensureActive()
            visited++
            val fileUri = file.uri.toString()
            val existing = knownByUri[fileUri]
            val currentTitle = file.name ?: "Audio file $visited"
            if (existing != null) {
                db.recordTrackSource(existing.id, treeUri.toString(), fileUri, null, true)
                skipped++
            } else if (cutoffSeconds > 0 && isShortTrack(watchedDurationMs(file.uri), cutoffSeconds)) {
                // Avoid repeatedly hashing and re-queuing ignored clips on every watch pass.
                skipped++
            } else {
                // Folder access can expose a different SAF URI for audio already imported
                // through MediaStore or another picker. Compare the actual file hash so
                // choosing a watched folder never queues an already-known song again.
                val contentHash = SoundprintLimits.withScanWorker { hashContent(file.uri) }
                val canonicalId = contentHash?.let { db.findCanonicalByHash(it, fileUri) }
                if (canonicalId != null) {
                    db.recordTrackSource(canonicalId, treeUri.toString(), fileUri, null, true)
                    skipped++
                } else {
                    if (discoveredUris.size < MAX_FOLDER_SCAN_FILES) discoveredUris += fileUri
                }
            }
            onProgress(LibraryScanProgress(
                sourceName = root.name ?: "Watched folder",
                visited = visited,
                imported = 0,
                skipped = skipped,
                errors = errors.total,
                total = audioFiles.size,
                updated = 0,
                currentTitle = currentTitle,
                stage = "Finding new songs"
            ))
        }
        }
        LibraryScanResult(visited, 0, 0, skipped, 0, errors.snapshot(), discoveredUris, errors.total)
    }

    /**
     * Import files discovered through a persisted tree grant. Child document URIs do
     * not each have their own persisted permission, so validate the tree grant and
     * read the descendants through it instead of requiring per-file grants.
     */
    suspend fun importDiscoveredWatchedFolderFiles(
        treeUri: Uri,
        fileUris: List<Uri>,
        cutoffSeconds: Int = SoundprintImportPreferences.importCutoffSeconds(app),
        onProgress: (LibraryScanProgress) -> Unit = {}
    ): LibraryScanResult = withContext(Dispatchers.IO) {
        val root = DocumentFile.fromTreeUri(app, treeUri)
            ?: throw IllegalArgumentException("Android could not open the watched folder.")
        if (!hasPersistedReadPermission(treeUri) || !root.canRead()) {
            throw SecurityException("Folder access is no longer available. Choose the watched folder again.")
        }
        val selected = fileUris.distinctBy { it.toString() }
        val errors = MusicScanErrors()
        var visited = 0
        var imported = 0
        var updated = 0
        var skipped = 0
        selected.forEach { uri ->
            awaitImportBoundary()
            visited++
            var currentTitle = "Audio file $visited"
            try {
                require(uri.scheme == "content" && uri.authority == treeUri.authority &&
                    android.provider.DocumentsContract.isTreeUri(uri) &&
                    android.provider.DocumentsContract.getTreeDocumentId(uri) == android.provider.DocumentsContract.getTreeDocumentId(treeUri)
                ) { "This file does not belong to the selected folder." }
                val file = DocumentFile.fromSingleUri(app, uri)
                currentTitle = file?.name ?: currentTitle
                if (file == null || !file.isFile || !isSupported(file)) {
                    skipped++
                } else {
                    val track = readMetadata(file, treeUri.toString())
                    currentTitle = track.title
                    val canonical = track.contentHash?.let { db.findCanonicalByHash(it, track.uri) }
                    if (canonical != null) {
                        // A matching audio file may already be in the library under a
                        // different provider URI. Associate this folder source with the
                        // existing track instead of creating a second library entry.
                        db.recordTrackSource(canonical, treeUri.toString(), track.uri, null, true)
                        skipped++
                    } else if (db.shouldSkipImport(track, cutoffSeconds)) {
                        skipped++
                    } else if (upsertImportedTrack(track)) imported++ else updated++
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Exception) {
                skipped++
                val message = error.message ?: "Could not import this discovered song."
                errors += LibraryScanError(uri.toString(), message)
                db.recordScanError(treeUri.toString(), uri.toString(), message)
            }
            onProgress(LibraryScanProgress(
                sourceName = root.name ?: "Watched folder",
                visited = visited,
                imported = imported,
                skipped = skipped,
                errors = errors.total,
                total = selected.size,
                updated = updated,
                currentTitle = currentTitle,
                stage = "Adding discovered songs"
            ))
        }
        LibraryScanResult(visited, imported, updated, skipped, 0, errors.snapshot(), errorCount = errors.total)
    }

    /**
     * Extract audio entries only. Entries are streamed directly into app-owned
     * Music/SoundPrint storage; archive paths are never written to disk.
     */
    private suspend fun extractAudioFromZip(
        archiveUri: Uri, checkpoint: ImportMediaCheckpoint?
    ): ImportMediaCheckpoint.Output {
        val context = coroutineContext
        val resolver = app.contentResolver
        fun publish(uris: List<Uri>) {
            if (Build.VERSION.SDK_INT >= 29) {
                val published = ContentValues().apply { put(MediaStore.Audio.Media.IS_PENDING, 0) }
                uris.forEach { destination ->
                    context.ensureActive()
                    check(resolver.update(destination, published, null, null) == 1) { "Android could not publish extracted audio." }
                }
            }
        }
        checkpoint?.read()?.let { ready ->
            publish(ready.uris)
            return ready
        }
        val created = mutableListOf<Uri>()
        var skippedEntries = 0
        try {
            val source = resolver.openInputStream(archiveUri)
                ?: throw java.io.IOException("Soundprint could not open this ZIP archive.")
            BoundedZipReader(source.buffered()) {
                context.ensureActive()
                context[ImportGate]?.checkCancelled()
            }.use { zip ->
                while (true) {
                    awaitImportBoundary()
                    val entry = zip.nextEntry() ?: break
                    if (entry.isDirectory) {
                        zip.copyEntry(null)
                        continue
                    }
                    val entryName = entry.name.substringAfterLast('/').substringAfterLast(92.toChar())
                    val extension = entryName.substringAfterLast('.', "").lowercase(Locale.ROOT)
                    if (extension !in AUDIO_EXTENSIONS) {
                        skippedEntries++
                        zip.copyEntry(null)
                        continue
                    }
                    val safeName = entryName.filter { it.isLetterOrDigit() || it in " ._()-" }
                        .trim().take(120).ifBlank { "SoundPrint-audio.$extension" }
                    val mime = when (extension) {
                        "mp3", "mp2", "mpa", "mpeg", "mpg" -> "audio/mpeg"
                        "m4a", "m4b" -> "audio/mp4"
                        "wav" -> "audio/wav"
                        "flac" -> "audio/flac"
                        "ogg", "opus" -> "audio/ogg"
                        "aac" -> "audio/aac"
                        "amr" -> "audio/amr"
                        else -> "audio/$extension"
                    }
                    val values = ContentValues().apply {
                        put(MediaStore.Audio.Media.DISPLAY_NAME, safeName)
                        put(MediaStore.Audio.Media.MIME_TYPE, mime)
                        if (Build.VERSION.SDK_INT >= 29) {
                            put(MediaStore.Audio.Media.RELATIVE_PATH, "Music/SoundPrint/Extracted")
                            put(MediaStore.Audio.Media.IS_PENDING, 1)
                        }
                    }
                    val destination = resolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, values)
                        ?: throw java.io.IOException("Android could not create an extracted audio file.")
                    created += destination
                    val output = resolver.openOutputStream(destination, "w")
                        ?: throw java.io.IOException("Android could not write an extracted audio file.")
                    if (output.use { zip.copyEntry(it) } == 0L) {
                        check(resolver.delete(destination, null, null) == 1) { "Could not remove empty music file." }
                        created.removeAt(created.lastIndex)
                        skippedEntries++
                    }
                }
            }
            // Do not expose partial audio if a later entry fails CRC or violates a limit.
            context.ensureActive()
            val result = ImportMediaCheckpoint.Output(created, skippedEntries)
            checkpoint?.save(result)
            publish(created)
            return result
        } catch (error: Exception) {
            checkpoint?.clear()
            created.forEach { uri ->
                try {
                    resolver.delete(uri, null, null)
                } catch (cleanup: Exception) {
                    error.addSuppressed(cleanup)
                }
            }
            throw error
        }
    }

    suspend fun importFiles(
        fileUris:List<Uri>,
        useCustomArtwork:Boolean = isCustomArtworkEnabled(),
        cutoffSeconds: Int = SoundprintImportPreferences.importCutoffSeconds(app),
        onProgress:(LibraryScanProgress)->Unit={}
    ):LibraryScanResult = importQueuedFiles(fileUris, useCustomArtwork, null, cutoffSeconds, onProgress)

    internal suspend fun importQueuedFiles(
        fileUris: List<Uri>,
        useCustomArtwork: Boolean,
        checkpointDir: java.io.File?,
        cutoffSeconds: Int,
        onProgress: (LibraryScanProgress) -> Unit
    ):LibraryScanResult = withContext(Dispatchers.IO) {
        val errors = MusicScanErrors()
        val selected=fileUris.distinctBy { it.toString() }
        var totalFiles = selected.size
        val dbLock=Mutex()
        val aVisited=AtomicInteger(0)
        val aImported=AtomicInteger(0)
        val aUpdated=AtomicInteger(0)
        val aSkipped=AtomicInteger(0)
        val throttle=ScanProgressThrottle(onProgress, gate = coroutineContext[ImportGate])
        var lastTitle="Audio file"
        fun snapshot(title:String)=LibraryScanProgress(
            sourceName = "Selected audio files",
            visited = aVisited.get(),
            imported = aImported.get(),
            skipped = aSkipped.get(),
            errors = errors.total,
            total = totalFiles,
            updated = aUpdated.get(),
            currentTitle = title
        )
        suspend fun importAudioPage(page: List<Uri>) = coroutineScope {
            val known = db.tracksForImport(page.map(Uri::toString))
            page.chunked(importParallelism()).forEach { batch ->
                awaitImportBoundary()
                batch.map { uri ->
                async {
                    SoundprintLimits.withScanWorker {
                        coroutineContext.ensureActive()
                        var currentTitle="Audio file"
                        try {
                            if (!hasPersistedReadPermission(uri)) {
                                app.contentResolver.takePersistableUriPermission(uri,android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                check(hasPersistedReadPermission(uri)) { "Android did not grant persistent access to this audio file." }
                            }
                            val file=DocumentFile.fromSingleUri(app,uri)
                            currentTitle = file?.name ?: currentTitle
                            if (file == null || !file.canRead()) throw SecurityException("This audio file is no longer readable.")
                            if(!file.isFile || !isSupported(file)) aSkipped.incrementAndGet()
                            else {
                                val track=decodeMetadata(file,uri.toString(),known[uri.toString()])
                                currentTitle = track.title
                                dbLock.withLock {
                                    coroutineContext.ensureActive()
                                    if (db.shouldSkipImport(track, cutoffSeconds)) {
                                        aSkipped.incrementAndGet()
                                        return@withLock
                                    }
                                    val inserted = db.writableDatabase.transaction {
                                        saveImportedFile(track, useCustomArtwork)
                                    }
                                    if(inserted) aImported.incrementAndGet() else aUpdated.incrementAndGet()
                                }
                            }
                        } catch(cancel:CancellationException) { throw cancel }
                        catch(error:Exception) {
                            aSkipped.incrementAndGet()
                            val item=LibraryScanError(uri.toString(),error.message ?: "Could not import this file.")
                            errors+=item
                            dbLock.withLock { db.recordScanError(null,item.uri,item.message) }
                        }
                        lastTitle=currentTitle
                        aVisited.incrementAndGet()
                        throttle.publish(snapshot(currentTitle))
                    }
                }
                }.awaitAll()
            }
        }
        // Import each archive as it completes. A selection containing many ZIPs must
        // never accumulate all of their output URIs or schedule all imports at once.
        val pending = ArrayList<Uri>(SoundprintLimits.BATCH_SIZE)
        suspend fun flush() {
            if (pending.isEmpty()) return
            importAudioPage(pending)
            pending.clear()
        }
        for ((index, uri) in selected.withIndex()) {
            awaitImportBoundary()
            val name: String
            val mime: String
            try {
                require(uri.scheme == "content" && !uri.authority.isNullOrBlank()) { "Choose a document or media file." }
                name = DocumentFile.fromSingleUri(app,uri)?.name.orEmpty()
                mime = app.contentResolver.getType(uri).orEmpty().lowercase(Locale.ROOT)
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Exception) {
                errors += LibraryScanError(uri.toString(), error.message ?: "Could not read this file.")
                aVisited.incrementAndGet()
                aSkipped.incrementAndGet()
                continue
            }
            if (name.endsWith(".zip", ignoreCase=true) || mime == "application/zip" || mime == "application/x-zip-compressed") {
                flush()
                onProgress(snapshot(name.ifBlank { "ZIP archive" }).copy(stage = "Extracting audio from ZIP"))
                val extraction = try {
                    val checkpoint = checkpointDir?.let { ImportMediaCheckpoint(it, index) }
                    SoundprintLimits.withScanWorker { extractAudioFromZip(uri, checkpoint) }
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (error: Exception) {
                    aSkipped.incrementAndGet()
                    val item = LibraryScanError(uri.toString(), error.message ?: "Could not extract this ZIP archive.")
                    errors += item
                    db.recordScanError(null,item.uri,item.message)
                    null
                }
                aVisited.incrementAndGet()
                if (extraction != null) {
                    aSkipped.addAndGet(extraction.skippedEntries)
                    if (extraction.uris.isEmpty()) aSkipped.incrementAndGet()
                    totalFiles += extraction.uris.size
                    extraction.uris.asSequence().chunked(SoundprintLimits.BATCH_SIZE).forEach { importAudioPage(it) }
                }
            } else {
                pending.add(uri)
                if (pending.size == SoundprintLimits.BATCH_SIZE) flush()
            }
        }
        flush()
        throttle.publish(snapshot(lastTitle),force=true)
        LibraryScanResult(aVisited.get(),aImported.get(),aUpdated.get(),aSkipped.get(),0,errors.snapshot(),errorCount=errors.total)
    }

    private suspend fun forEachSavedSource(files: Boolean, action: suspend (MusicLibrarySource) -> Unit) {
        var afterUri = ""
        while (true) {
            coroutineContext.ensureActive()
            val page = db.scanSourcePage(files, afterUri)
            if (page.isEmpty()) break
            for (source in page) action(source)
            afterUri = page.last().uri
        }
    }

    suspend fun rescanSavedFolders(
        cutoffSeconds: Int = SoundprintImportPreferences.importCutoffSeconds(app),
        useCustomArtwork: Boolean = isCustomArtworkEnabled(),
        onProgress:(LibraryScanProgress)->Unit={}
    ):LibraryScanResult = withContext(Dispatchers.IO) {
        val total=MutableScanResult()
        forEachSavedSource(files = false) { source ->
            awaitImportBoundary()
            try {
                val sourceUri=Uri.parse(source.uri)
                val root=if(hasPersistedReadPermission(sourceUri)) DocumentFile.fromTreeUri(app,sourceUri) else null
                if(root==null || !root.canRead()) {
                    db.markSourceMissing(source.uri);total.unavailable++
                    val message="Folder is unavailable or its permission was revoked."
                    total.errors+=LibraryScanError(source.uri,message);db.recordScanError(source.uri,null,message)
                } else total.add(scanRoot(root,source.uri,onProgress,useCustomArtwork,cutoffSeconds))
            } catch(cancel:CancellationException) { throw cancel }
            catch(error:Exception) {
                val message=error.message ?: "Folder scan failed."
                total.errors+=LibraryScanError(source.uri,message);db.recordScanError(source.uri,null,message)
            }
        }
        total.result()
    }

    suspend fun rescanSavedFiles(
        cutoffSeconds: Int = SoundprintImportPreferences.importCutoffSeconds(app),
        useCustomArtwork: Boolean = isCustomArtworkEnabled(),
        onProgress:(LibraryScanProgress)->Unit={}
    ):LibraryScanResult = withContext(Dispatchers.IO) {
        val errors=MusicScanErrors();var visited=0;var imported=0;var updated=0;var unavailable=0;var skipped=0
        val total = db.savedFileCount()
        if (total > 0) onProgress(LibraryScanProgress("Saved files", 0, 0, 0, 0, total, stage = "Checking saved files"))
        forEachSavedSource(files = true) { (rawUri,name) ->
            awaitImportBoundary()
            val uri=Uri.parse(rawUri)
            if(!hasPersistedReadPermission(uri)) {
                db.markSourceMissing(rawUri);unavailable++
                val message="Permission for this audio file is no longer available."
                errors+=LibraryScanError(rawUri,message);db.recordScanError(rawUri,rawUri,message)
            } else try {
                val file=DocumentFile.fromSingleUri(app,uri)
                if(file==null || !file.exists() || !file.canRead()) { db.markSourceMissing(rawUri);unavailable++ }
                else {
                    val track=readMetadata(file,rawUri)
                    if (db.shouldSkipImport(track, cutoffSeconds)) skipped++
                    else {
                        val canonical=track.contentHash?.let { db.findCanonicalByHash(it,track.uri) }
                        if(upsertImportedTrack(track.copy(duplicateOf=canonical), useCustomArtwork = useCustomArtwork)) imported++ else updated++
                    }
                }
            } catch(cancel:CancellationException) { throw cancel }
            catch(error:Exception) {
                val message=error.message ?: "Could not rescan this audio file."
                errors+=LibraryScanError(rawUri,message);db.recordScanError(rawUri,rawUri,message)
            }
            visited++
            onProgress(LibraryScanProgress("Saved files", visited, imported, skipped, errors.total,
                total, updated, name, "Checking saved files"))
        }
        LibraryScanResult(visited,imported,updated,skipped,unavailable,errors.snapshot(),errorCount=errors.total)
    }

    /** Scan the device-wide MediaStore audio collection after Android grants audio access. */
    suspend fun scanDeviceAudio(
        cutoffSeconds: Int = SoundprintImportPreferences.importCutoffSeconds(app),
        useCustomArtwork: Boolean = isCustomArtworkEnabled(),
        onProgress:(LibraryScanProgress)->Unit={}
    ):LibraryScanResult = withContext(Dispatchers.IO) {
        val permission = if (android.os.Build.VERSION.SDK_INT >= 33) {
            android.Manifest.permission.READ_MEDIA_AUDIO
        } else {
            android.Manifest.permission.READ_EXTERNAL_STORAGE
        }
        if (androidx.core.content.ContextCompat.checkSelfPermission(app, permission) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            throw SecurityException("Allow Soundprint to access music and audio before scanning your device library.")
        }
        val collection = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        val projection = arrayOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.DISPLAY_NAME,
            MediaStore.Audio.Media.MIME_TYPE,
            MediaStore.Audio.Media.SIZE,
            MediaStore.Audio.Media.DATE_MODIFIED
        )
        val errors = MusicScanErrors()
        var visited = 0
        var imported = 0
        var updated = 0
        var skipped = 0
        val cursor = app.contentResolver.query(
            collection,
            projection,
            null,
            null,
            "${MediaStore.Audio.Media.DISPLAY_NAME} COLLATE NOCASE ASC"
        ) ?: throw IllegalStateException("Android could not read the device music library.")
        cursor.use { rows ->
            val idColumn = rows.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
            val nameColumn = rows.getColumnIndexOrThrow(MediaStore.Audio.Media.DISPLAY_NAME)
            val mimeColumn = rows.getColumnIndexOrThrow(MediaStore.Audio.Media.MIME_TYPE)
            val sizeColumn = rows.getColumnIndexOrThrow(MediaStore.Audio.Media.SIZE)
            val modifiedColumn = rows.getColumnIndexOrThrow(MediaStore.Audio.Media.DATE_MODIFIED)
            val total = rows.count
            onProgress(LibraryScanProgress("Device music", 0, 0, 0, 0, total, 0, "Finding audio files", "Scanning device"))
            while (rows.moveToNext()) {
                awaitImportBoundary()
                visited++
                val mediaUri = android.content.ContentUris.withAppendedId(collection, rows.getLong(idColumn))
                val name = rows.getString(nameColumn) ?: "Audio file $visited"
                try {
                    // Read these fields once in the collection query instead of querying the
                    // provider again for every DocumentFile property on every song.
                    val mime = rows.getString(mimeColumn) ?: app.contentResolver.getType(mediaUri)
                    if (!isSupported(mime, name)) {
                        skipped++
                    } else {
                        val info = AudioInfo(mediaUri, name, mime, rows.getLong(sizeColumn),
                            rows.getLong(modifiedColumn) * 1000L, "")
                        val track = SoundprintLimits.withScanWorker {
                            decodeMetadata(info, collection.toString(), db.findByUri(mediaUri.toString()))
                        }
                        if (db.shouldSkipImport(track, cutoffSeconds)) skipped++
                        else {
                            val canonical = track.contentHash?.let { db.findCanonicalByHash(it, track.uri) }
                            if (upsertImportedTrack(track.copy(duplicateOf = canonical), useCustomArtwork = useCustomArtwork)) imported++ else updated++
                        }
                    }
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (error: Exception) {
                    skipped++
                    val message = error.message ?: "Could not read this audio file."
                    errors += LibraryScanError(mediaUri.toString(), message)
                    db.recordScanError(collection.toString(), mediaUri.toString(), message)
                }
                onProgress(LibraryScanProgress(
                    sourceName = "Device music",
                    visited = visited,
                    imported = imported,
                    skipped = skipped,
                    errors = errors.total,
                    total = total,
                    updated = updated,
                    currentTitle = name,
                    stage = "Importing device music"
                ))
            }
        }
        LibraryScanResult(visited, imported, updated, skipped, 0, errors.snapshot(), errorCount = errors.total)
    }

    suspend fun rescanAllSavedSources(
        cutoffSeconds: Int = SoundprintImportPreferences.importCutoffSeconds(app),
        useCustomArtwork: Boolean = isCustomArtworkEnabled(),
        onProgress:(LibraryScanProgress)->Unit={}
    ):LibraryScanResult {
        val folders = rescanSavedFolders(cutoffSeconds, useCustomArtwork, onProgress)
        val files = rescanSavedFiles(cutoffSeconds, useCustomArtwork, onProgress)
        return MutableScanResult().apply { add(folders); add(files) }.result()
    }

    internal suspend fun importDeviceAndSavedMusic(
        cutoffSeconds: Int,
        useCustomArtwork: Boolean,
        onProgress: (LibraryScanProgress) -> Unit
    ): LibraryScanResult {
        // WorkManager persists each update. Keep the first and last count of each stage,
        // and avoid a database write and notification for every file in between.
        val throttle = ScanProgressThrottle(onProgress, minIntervalMs = 180L, gate = coroutineContext[ImportGate])
        val report: (LibraryScanProgress) -> Unit = { progress ->
            throttle.publish(progress, force = progress.total > 0 &&
                (progress.visited == 0 || progress.visited == progress.total))
        }
        val device = scanDeviceAudio(cutoffSeconds, useCustomArtwork, report)
        awaitImportBoundary()
        onProgress(LibraryScanProgress("Saved music", 0, 0, 0, 0, stage = "Checking saved locations"))
        val saved = rescanAllSavedSources(cutoffSeconds, useCustomArtwork) { progress ->
            report(if (progress.stage == "Importing tracks") progress.copy(stage = "Checking saved folder") else progress)
        }
        return MutableScanResult().apply { add(device); add(saved) }.result()
    }

    private fun hasPersistedReadPermission(uri:Uri):Boolean =
        uri.scheme == "content" && (uri.authority == android.provider.MediaStore.AUTHORITY ||
            app.contentResolver.persistedUriPermissions.any { it.uri==uri && it.isReadPermission })

    private suspend fun scanRoot(root:DocumentFile,sourceUri:String,onProgress:(LibraryScanProgress)->Unit,useCustomArtwork:Boolean = isCustomArtworkEnabled(),cutoffSeconds: Int = SoundprintImportPreferences.importCutoffSeconds(app)):LibraryScanResult = folderScanLock.withLock {
        val scanId=UUID.randomUUID().toString()
        val errors = MusicScanErrors()
        var skipped=0
        var traversalFailed=false

        // Report activity immediately. Folder discovery can itself take time on
        // cloud-backed SAF providers, so never leave the UI looking idle.
        val audioFiles=mutableListOf<DocumentFile>()
        val directories=ArrayDeque<DocumentFile>()
        var scannedDirectories=0
        var traversalLimitReached=false
        onProgress(LibraryScanProgress(
            sourceName = root.name ?: "Music folder",
            visited = 0, imported = 0, skipped = 0, errors = 0,
            total = 0, updated = 0,
            currentTitle = "Preparing folder scan",
            stage = "Scanning folders"
        ))
        directories.add(root)
        while(directories.isNotEmpty() && !traversalLimitReached) {
            awaitImportBoundary()
            val directory=directories.removeLast()
            onProgress(LibraryScanProgress(
                sourceName = root.name ?: "Music folder",
                visited = 0, imported = 0, skipped = skipped, errors = errors.total,
                total = 0, updated = 0,
                currentTitle = "Scanning folders · $scannedDirectories checked · ${audioFiles.size} audio files found",
                stage = "Scanning folders"
            ))
            val children=try { directory.listFiles() }
            catch(cancel:CancellationException) { throw cancel }
            catch(error:Exception) {
                val message=error.message ?: "Cannot read this folder."
                errors += LibraryScanError(directory.uri.toString(),message)
                db.recordScanError(sourceUri,directory.uri.toString(),message)
                traversalFailed=true
                continue
            }
            scannedDirectories++
            children.forEach { child ->
                awaitImportBoundary()
                when {
                    child.isDirectory -> {
                        if (directories.size + scannedDirectories >= MAX_FOLDER_SCAN_DIRECTORIES) traversalLimitReached = true
                        else directories.add(child)
                    }
                    child.isFile && audioFiles.size < MAX_FOLDER_SCAN_FILES &&
                        runCatching { isSupported(child) }.getOrDefault(false) -> audioFiles.add(child)
                    child.isFile && audioFiles.size >= MAX_FOLDER_SCAN_FILES -> traversalLimitReached = true
                }
                if (traversalLimitReached) return@forEach
            }
            onProgress(LibraryScanProgress(
                sourceName = root.name ?: "Music folder",
                visited = 0, imported = 0, skipped = skipped, errors = errors.total,
                total = 0, updated = 0,
                currentTitle = "Scanning folders · $scannedDirectories checked · ${audioFiles.size} audio files found",
                stage = "Scanning folders"
            ))
        }
        if (traversalLimitReached) {
            traversalFailed = true
            errors += LibraryScanError(root.uri.toString(),
                "Folder scan reached Soundprint's safety limit of $MAX_FOLDER_SCAN_FILES audio files or $MAX_FOLDER_SCAN_DIRECTORIES folders. Narrow the selected folder and scan again.")
        }

        onProgress(LibraryScanProgress(
            sourceName = root.name ?: "Music folder",
            visited = 0, imported = 0, skipped = skipped, errors = errors.total,
            total = audioFiles.size, updated = 0,
            currentTitle = "Found ${audioFiles.size} audio files",
            stage = "Importing tracks"
        ))
        // Files are read in parallel (hashing and tag reading dominate the time); database writes stay
        // serialized so duplicate detection and source bookkeeping behave exactly as before.
        val dbLock=Mutex()
        val aVisited=AtomicInteger(0)
        val aImported=AtomicInteger(0)
        val aUpdated=AtomicInteger(0)
        val aSkipped=AtomicInteger(skipped)
        val throttle=ScanProgressThrottle(onProgress, gate = coroutineContext[ImportGate])
        val sourceName=root.name ?: "Music folder"
        var lastTitle="Importing"
        fun snapshot(title:String)=LibraryScanProgress(
            sourceName = sourceName,
            visited = aVisited.get(),
            imported = aImported.get(),
            skipped = aSkipped.get(),
            errors = errors.total,
            total = audioFiles.size,
            updated = aUpdated.get(),
            currentTitle = title
        )
        coroutineScope {
            audioFiles.asSequence().chunked(SoundprintLimits.BATCH_SIZE).forEach { page ->
                val knownByUri = db.tracksForImport(page.map { it.uri.toString() })
                page.chunked(importParallelism()).forEach { batch ->
                    awaitImportBoundary()
                batch.map { child ->
                async {
                    SoundprintLimits.withScanWorker {
                        coroutineContext.ensureActive()
                        var currentTitle=child.name ?: "Audio file"
                        try {
                            val existing=knownByUri[child.uri.toString()]
                            val currentSize=child.length().coerceAtLeast(0L)
                            val currentModified=child.lastModified().coerceAtLeast(0L)
                            if(existing!=null && currentSize>0L &&
                                existing.sizeBytes==currentSize && existing.modifiedAt==currentModified) {
                                // Re-selecting an unchanged folder is a no-op for the track itself.
                                // Still record that this source saw the song so overlapping folders
                                // and source-removal accounting remain correct.
                                dbLock.withLock { db.recordTrackSource(existing.id,sourceUri,existing.uri,scanId,true) }
                                aSkipped.incrementAndGet()
                            } else {
                                val track=decodeMetadata(child,sourceUri,existing)
                                currentTitle=track.title
                                dbLock.withLock {
                                    if (db.shouldSkipImport(track, cutoffSeconds)) {
                                        aSkipped.incrementAndGet()
                                    } else {
                                        val canonical=track.contentHash?.let { db.findCanonicalByHash(it,track.uri) }
                                        if(upsertImportedTrack(track.copy(duplicateOf=canonical),scanId,useCustomArtwork)) aImported.incrementAndGet()
                                        else aUpdated.incrementAndGet()
                                    }
                                }
                            }
                        } catch(cancel:CancellationException) { throw cancel }
                        catch(error:Exception) {
                            aSkipped.incrementAndGet()
                            val message=error.message ?: "Could not read audio metadata."
                            errors += LibraryScanError(child.uri.toString(),message)
                            dbLock.withLock {
                                db.recordScanError(sourceUri,child.uri.toString(),message)
                                knownByUri[child.uri.toString()]?.let { existing ->
                                    db.recordTrackSource(existing.id,sourceUri,existing.uri,scanId,true)
                                }
                            }
                        }
                        lastTitle=currentTitle
                        aVisited.incrementAndGet()
                        throttle.publish(snapshot(currentTitle))
                    }
                }
                }.awaitAll()
                }
            }
        }
        throttle.publish(snapshot(lastTitle),force=true)
        awaitImportBoundary()
        val unavailable = db.writableDatabase.transaction {
            db.saveSource(sourceUri,sourceName,scanId)
            db.completeSourceScan(sourceUri,scanId,!traversalFailed && errors.total == 0)
        }
        LibraryScanResult(aVisited.get(),aImported.get(),aUpdated.get(),aSkipped.get(),unavailable,errors.snapshot(),errorCount=errors.total)
    }

    private fun isSupported(file: DocumentFile): Boolean =
        isSupported(file.type ?: app.contentResolver.getType(file.uri), file.name.orEmpty())

    private fun isSupported(mime: String?, name: String): Boolean =
        mime.orEmpty().startsWith("audio/", ignoreCase = true) ||
            name.substringAfterLast('.', "").lowercase(Locale.ROOT) in AUDIO_EXTENSIONS

    private fun upsertImportedTrack(track: MusicTrack, scanId: String? = null, useCustomArtwork: Boolean = isCustomArtworkEnabled()): Boolean =
        db.upsertImportedTrack(track, scanId, artworkCatalogue) { useCustomArtwork && isCustomArtworkEnabled() }

    private suspend fun readMetadata(file:DocumentFile,sourceUri:String?): MusicTrack =
        SoundprintLimits.withScanWorker {
            decodeMetadata(file, sourceUri, db.findByUri(file.uri.toString()))
        }

    private data class AudioInfo(
        val uri: Uri, val name: String, val type: String?, val size: Long, val modified: Long, val folder: String
    )

    private suspend fun decodeMetadata(
        file: DocumentFile, sourceUri: String?, old: MusicTrack?
    ): MusicTrack = decodeMetadata(AudioInfo(file.uri, file.name.orEmpty(), file.type,
        file.length(), file.lastModified(), file.parentFile?.name.orEmpty()), sourceUri, old)

    private suspend fun decodeMetadata(
        file: AudioInfo, sourceUri: String?, old: MusicTrack?
    ): MusicTrack = SoundprintLimits.withDecoder {
        val uri=file.uri
        val fileSize=file.size.coerceAtLeast(0)
        val fileModified=file.modified.coerceAtLeast(0)
        var title=old?.title ?: file.name.substringBeforeLast('.').takeIf { it.isNotBlank() } ?: "Unknown title"
        var artist=old?.artist ?: "Unknown artist";var album=old?.album ?: "Unknown album"
        var albumArtist=old?.albumArtist ?: "";var genre=old?.genre ?: ""
        var duration=old?.durationMs ?: 0L;var trackNumber=old?.trackNumber ?: 0
        var discNumber=old?.discNumber ?: 0;var year=old?.year ?: 0;var bitrate=old?.bitrate ?: 0
        var embeddedArt:ByteArray?=null;var sampleRate=0;var channels=0;var encoding=old?.encoding.orEmpty()
        val retriever=MediaMetadataRetriever()
        try {
            retriever.setDataSource(app,uri)
            fun value(key:Int)=retriever.extractMetadata(key)
            title=value(MediaMetadataRetriever.METADATA_KEY_TITLE)?.takeIf { it.isNotBlank() } ?: title
            artist=value(MediaMetadataRetriever.METADATA_KEY_ARTIST)?.takeIf { it.isNotBlank() } ?: artist
            album=value(MediaMetadataRetriever.METADATA_KEY_ALBUM)?.takeIf { it.isNotBlank() } ?: album
            albumArtist=value(MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST)?.takeIf { it.isNotBlank() } ?: albumArtist
            genre=value(MediaMetadataRetriever.METADATA_KEY_GENRE)?.takeIf { it.isNotBlank() } ?: genre
            duration=value(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: duration
            val trackTag=value(MediaMetadataRetriever.METADATA_KEY_CD_TRACK_NUMBER).orEmpty()
            trackNumber=trackTag.substringBefore('/').toIntOrNull() ?: trackNumber
            discNumber=value(MediaMetadataRetriever.METADATA_KEY_DISC_NUMBER)?.toIntOrNull()
                ?: trackTag.substringAfter('/',"").toIntOrNull() ?: discNumber
            year=value(MediaMetadataRetriever.METADATA_KEY_YEAR)?.take(4)?.toIntOrNull() ?: year
            bitrate=value(MediaMetadataRetriever.METADATA_KEY_BITRATE)?.toIntOrNull() ?: 0
            if (old?.artworkUri.isNullOrBlank()) embeddedArt=retriever.embeddedPicture
        } catch (cancel: CancellationException) { throw cancel }
        catch (denied: SecurityException) { throw denied }
        catch(_:Exception) {
            // Preserve filename fallbacks; one malformed file must not abort a folder scan.
        } finally { runCatching { retriever.release() } }

        val extractor=MediaExtractor()
        try {
            extractor.setDataSource(app,uri,null)
            for(index in 0 until extractor.trackCount) {
                val format=extractor.getTrackFormat(index)
                if(format.getString(MediaFormat.KEY_MIME).orEmpty().startsWith("audio/")) {
                    if (duration <= 0L && format.containsKey(MediaFormat.KEY_DURATION)) {
                        duration = format.getLong(MediaFormat.KEY_DURATION) / 1_000L
                    }
                    encoding=format.getString(MediaFormat.KEY_MIME).orEmpty()
                    if(format.containsKey(MediaFormat.KEY_SAMPLE_RATE)) sampleRate=format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    if(format.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) channels=format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    if(format.containsKey(MediaFormat.KEY_BIT_RATE) && bitrate==0) bitrate=format.getInteger(MediaFormat.KEY_BIT_RATE)
                    break
                }
            }
        } catch (cancel: CancellationException) { throw cancel }
        catch (denied: SecurityException) { throw denied }
        catch(_:Exception) {
            // MediaExtractor is not supported by every provider/codec; basic metadata remains usable.
        } finally { runCatching { extractor.release() } }

        val mime=file.type ?: app.contentResolver.getType(uri)
            ?: MimeTypeMap.getSingleton().getMimeTypeFromExtension(file.name.substringAfterLast('.').lowercase(Locale.ROOT))
            ?: "application/octet-stream"
        val hash=if(old!=null && old.sizeBytes==fileSize && old.modifiedAt==fileModified) old.contentHash else hashContent(uri)
        val trackId=old?.id ?: UUID.nameUUIDFromBytes(uri.toString().toByteArray()).toString()
        // Existing artwork may be a user-selected SoundPrint catalogue cover.
        // Re-importing the source must never replace a user's explicit artwork choice.
        val artwork=old?.artworkUri?.takeIf { it.isNotBlank() }
            ?: embeddedArt?.let { cacheArtwork(it,uri.toString()) }
        MusicTrack(
            id=trackId,
            uri=uri.toString(),title=title.trim().ifBlank { "Unknown title" },artist=artist.trim().ifBlank { "Unknown artist" },
            album=album.trim().ifBlank { "Unknown album" },albumArtist=albumArtist.trim(),genre=genre.trim(),
            durationMs=duration.coerceAtLeast(0),trackNumber=trackNumber.coerceAtLeast(0),year=year.coerceAtLeast(0),
            mimeType=mime,sizeBytes=fileSize,modifiedAt=fileModified,
            folder=file.folder,artworkUri=artwork,addedAt=old?.addedAt ?: System.currentTimeMillis(),
            isFavorite=old?.isFavorite ?: false,playCount=old?.playCount ?: 0,lastPlayedAt=old?.lastPlayedAt,
            bitrate=bitrate.coerceAtLeast(0),sampleRate=sampleRate.coerceAtLeast(0),channelCount=channels.coerceAtLeast(0),
            encoding=encoding,discNumber=discNumber.coerceAtLeast(0),contentHash=hash,sourceUri=sourceUri ?: old?.sourceUri,isAvailable=true,
            fileName=file.name
        )
    }

    private suspend fun watchedDurationMs(uri: Uri): Long = SoundprintLimits.withDecoder {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(app, uri)
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            // Full metadata decoding checks the duration again before insertion.
            0L
        } finally {
            runCatching { retriever.release() }
        }
    }

    private suspend fun hashContent(uri:Uri):String? {
        val digest=MessageDigest.getInstance("SHA-256")
        return try {
            val stream:InputStream=app.contentResolver.openInputStream(uri) ?: return null
            stream.use { input ->
                val buffer=ByteArray(64*1024)
                val gate = coroutineContext[ImportGate]
                while (true) {
                    coroutineContext.ensureActive()
                    gate?.checkCancelled()
                    val read = input.read(buffer)
                    if (read < 0) break
                    digest.update(buffer, 0, read)
                }
            }
            digest.digest().joinToString("") { "%02x".format(it) }
        } catch(cancel:CancellationException) { throw cancel }
        catch(denied:SecurityException) { throw denied }
        catch(_:java.io.IOException) { null }
    }

    suspend fun ensureArtwork(trackId:String):MusicTrack? = withContext(Dispatchers.IO) {
        val current = db.findById(trackId) ?: return@withContext null
        ensureArtwork(current)
    }

    private suspend fun ensureArtwork(current: MusicTrack): MusicTrack? {
        val existing = current.artworkUri
        val previous = if (existing in artworkCatalogue) db.previousArtworkForGenerated(current) else null
        if (previous != null && hasUsableArtwork(previous)) {
            return if (db.updateArtworkIfUnchanged(current, previous)) current.copy(artworkUri = previous)
            else db.findById(current.id)
        }
        if (hasUsableArtwork(existing)) return current

        // A stale URI must not block recovery. Try the original audio's embedded cover first.
        val recovered = SoundprintLimits.withDecoder {
            try {
                val retriever = MediaMetadataRetriever()
                try {
                    retriever.setDataSource(app, Uri.parse(current.uri))
                    retriever.embeddedPicture?.let { cacheArtwork(it, current.uri) }
                } finally {
                    retriever.release()
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                // A missing URI or malformed cover falls through to the configured fallback.
                null
            }
        }

        coroutineContext.ensureActive()
        if (recovered != null) {
            return if (db.updateArtworkIfUnchanged(current, recovered)) current.copy(artworkUri = recovered)
            else db.findById(current.id)
        }
        // A stale/absent cover can be replaced only after the Pro setting and verified
        // entitlement are checked again inside the transactional allocation.
        if (isCustomArtworkEnabled()) {
            val assigned = db.assignGeneratedArtworkIfUnchanged(current, artworkCatalogue, ::isCustomArtworkEnabled)
            return if (assigned != null) current.copy(artworkUri = assigned) else db.findById(current.id)
        }
        // Do not erase a user's unavailable artwork just because its storage is offline.
        return current
    }

    private fun hasUsableArtwork(uri: String?): Boolean {
        if (uri.isNullOrBlank()) return false
        if (uri in artworkCatalogue) return true // packaged, stable drawable names
        return runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            val input = if (uri.startsWith("/")) java.io.FileInputStream(uri)
                else app.contentResolver.openInputStream(Uri.parse(uri))
            input?.use { BitmapFactory.decodeStream(it, null, bounds) }
            bounds.outWidth > 0 && bounds.outHeight > 0
        }.getOrDefault(false)
    }

    private suspend fun forEachArtworkTrack(availableOnly:Boolean = true, action:suspend (MusicTrack)->Unit) {
        var afterId: String? = null
        while (true) {
            coroutineContext.ensureActive()
            val page = db.trackPage(afterId, availableOnly = availableOnly)
            if (page.isEmpty()) return
            for (track in page) {
                coroutineContext.ensureActive()
                action(track)
            }
            afterId = page.last().id
        }
    }

    private fun isProArtworkEntitled(): Boolean =
        SoundprintProGate.hasVerifiedProAccess()

    private fun isCustomArtworkEnabled():Boolean =
        isProArtworkEntitled() &&
            app.getSharedPreferences("soundprint_native_preferences",Context.MODE_PRIVATE)
                .getBoolean("custom_artwork_enabled",false)

    suspend fun setCustomArtworkEnabled(
        enabled: Boolean,
        onBatchChanged: () -> Unit = {},
        onProgress: ((LibraryScanProgress) -> Unit)? = null
    ): Int = withContext(Dispatchers.IO) {
        // A delayed job must never clear the user's choice during account verification.
        if (enabled && !isProArtworkEntitled()) return@withContext 0
        val total = if (onProgress == null) 0 else db.count()
        val throttle = onProgress?.let { ScanProgressThrottle(it, minIntervalMs = 150L) }
        var checked = 0
        var changed = 0
        fun snapshot() = LibraryScanProgress("Custom artwork", checked, 0, 0, 0,
            total, changed, stage = if (enabled) "Applying custom artwork" else "Hiding custom artwork")
        throttle?.publish(snapshot(), force = true)
        forEachArtworkTrack { track ->
            // Refresh visible songs while a large library is still being processed.
            val updated = if (enabled) applyArtworkFor(track) else db.hideGeneratedArtwork(track)
            if (updated) {
                changed++
                if (changed == 1 || changed % SoundprintLimits.BATCH_SIZE == 0) onBatchChanged()
            }
            checked++
            throttle?.publish(snapshot(), force = checked == total)
        }
        changed
    }

    /** One-time: rewrite saved numeric cover ids (which change between builds) to stable drawable names. */
    suspend fun migrateBundledArtworkUris():Int = withContext(Dispatchers.IO) {
        var changed = 0
        forEachArtworkTrack(availableOnly = false) { track ->
            val migrated = SoundprintArtwork.migrateLegacyUri(app,track.artworkUri,track.id)
            if (migrated != null && migrated != track.artworkUri &&
                db.updateArtworkIfUnchanged(track,migrated)
            ) changed++
        }
        changed
    }

    /** Gives every song that currently has no cover its Custom artwork, when the setting is on. */
    suspend fun repairMissingArtwork():Int = withContext(Dispatchers.IO) {
        if (!isCustomArtworkEnabled()) return@withContext 0
        var changed = 0
        forEachArtworkTrack { track ->
            if (!hasUsableArtwork(track.artworkUri) && applyArtworkFor(track)) changed++
        }
        changed
    }

    private suspend fun applyArtworkFor(track:MusicTrack):Boolean {
        val recovered = ensureArtwork(track) ?: return false
        return recovered.artworkUri != track.artworkUri
    }

    private fun cacheArtwork(bytes:ByteArray,uri:String):String? = runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        require(bounds.outWidth > 0 && bounds.outHeight > 0) { "Embedded artwork is not a readable image." }
        if(!artworkDir.exists()) artworkDir.mkdirs()
        val key=MessageDigest.getInstance("SHA-256").digest(uri.toByteArray()).joinToString("") { "%02x".format(it) }
        val target=java.io.File(artworkDir,"${key}.jpg")
        if (!hasUsableArtwork(target.absolutePath)) {
            val staging = java.io.File.createTempFile("cover-", ".tmp", artworkDir)
            try {
                staging.writeBytes(bytes)
                check(staging.renameTo(target)) { "Could not persist the cached artwork." }
            } finally {
                staging.delete()
            }
        }
        target.absolutePath
    }.getOrNull()

    fun tracks(query:String="",sort:TrackSort=TrackSort.TITLE,ascending:Boolean=true)=db.tracks(query,sort,ascending)
    fun favorites()=db.tracks(favoritesOnly=true)
    fun count()=db.count()
    fun playlists()=db.playlists()
    fun albums()=db.albums()
    fun artists()=db.artists()
    fun recentlyPlayed(limit:Int=50)=db.recentlyPlayed(limit)
    fun track(id:String)=db.findById(id)
    fun updateTrack(track:MusicTrack)=db.updateTrack(track)
    fun upsert(track:MusicTrack)=db.upsert(track)
    fun updateSongsMetadata(ids:List<String>,title:String?=null,artist:String?=null,album:String?=null,genre:String?=null)=
        db.updateTracksMetadata(ids,title,artist,album,genre)
    fun resetPlayStats(id:String)=db.resetPlayStats(id)
    internal fun eraseLibraryChoices(choices: Set<PrivacyCategory>) = db.writableDatabase.transaction {
        if (PrivacyCategory.FAVORITES in choices) execSQL("UPDATE tracks SET is_favorite=0 WHERE is_favorite<>0")
        if (PrivacyCategory.PLAYLISTS in choices) {
            delete("playlist_tracks", null, null)
            delete("playlists", null, null)
        }
        if (PrivacyCategory.ANALYSIS in choices) {
            delete("audio_analysis_cache", "fingerprint GLOB 'clap:*'", null)
            delete("clap_audio_embeddings", null, null)
            delete("clap_scan_failures", null, null)
        }
        Unit
    }

    internal fun rebuildPlayStats(history: SQLiteDatabase) = db.writableDatabase.transaction {
        execSQL("UPDATE tracks SET play_count=0,last_played_at=NULL")
        history.rawQuery("SELECT track_id,count(*),max(timestamp) FROM history_events WHERE event_type='PLAY' GROUP BY track_id", null).use {
            while (it.moveToNext()) execSQL("UPDATE tracks SET play_count=?,last_played_at=? WHERE id=?",
                arrayOf(it.getLong(1), it.getLong(2), it.getString(0)))
        }
    }

    fun resetAllPlayStats()=db.resetAllPlayStats()
    fun toggleFavorite(id:String)=db.toggleFavorite(id)
    fun setFavorite(id:String,favorite:Boolean)=db.setFavorite(id,favorite)
    fun markPlayed(id:String)=db.markPlayed(id)
    fun createPlaylist(name:String)=db.createPlaylist(name)
    fun addToPlaylist(playlistId:String,trackId:String)=db.addToPlaylist(playlistId,trackId)
    fun moveToTwinSenseTrash(id:String,reason:String="soundprint") {
        val track=db.findById(id) ?: throw IllegalArgumentException("Song not found.")
        val backup=createTwinSenseTrashBackup(track)
        try {
            db.moveToTrash(id,reason)
        } catch(error:Exception) {
            backup.delete()
            throw error
        }
    }
    fun restoreFromTwinSenseTrash(id:String) {
        val track=db.findById(id) ?: throw IllegalStateException("Recycle Bin item not found.")
        val backup=twinSenseTrashBackup(id)
        val originalReadable=runCatching {
            app.contentResolver.openInputStream(Uri.parse(track.uri))?.use { it.read() >= 0 } ?: false
        }.getOrDefault(false)
        if(!originalReadable) {
            check(backup.isFile) { "The original audio file is unavailable and its Recycle Bin recovery copy is missing." }
            db.updateTrackUriForRestore(id,Uri.fromFile(backup).toString())
        }
        db.restoreFromTrash(id)
    }
    fun ensureTwinSenseTrashEntry(id:String,removedAt:Long,reason:String) {
        val track=db.findById(id)
        if(track!=null && !twinSenseTrashBackup(id).isFile) runCatching { createTwinSenseTrashBackup(track) }
        db.ensureTrashEntry(id,removedAt,reason)
    }
    fun twinSenseTrashRecords()=db.recycleBinRecords()
    fun emptyTwinSenseTrash():List<String> = db.emptyTrashAndDeleteTracks().also { ids ->
        ids.forEach { twinSenseTrashBackup(it).delete() }
    }
    fun purgeExpiredTwinSenseTrash(cutoff:Long):List<String> = db.purgeExpiredTrashAndDeleteTracks(cutoff).also { ids ->
        ids.forEach { twinSenseTrashBackup(it).delete() }
    }
    fun pruneExpiredTrash()=db.pruneTrash()
    fun sources()=db.sources()
    fun fileSources()=db.fileSources()
    fun allSources():List<MusicLibrarySource> = sources() + fileSources().map { MusicLibrarySource(it.first,it.second,0L) }
    fun captureSourceUndoSnapshot(sourceUri:String):ByteArray = db.captureSourceUndoSnapshot(sourceUri)
    fun restoreSourceUndoSnapshot(snapshot:ByteArray) = db.restoreSourceUndoSnapshot(snapshot)
    fun restoreListeningStatsUndoRows(rows:JSONArray) = db.restoreListeningStatsUndoRows(rows)
    fun removeSource(sourceUri:String, releasePermission:Boolean = true):Boolean {
        val uri=Uri.parse(sourceUri)
        val released=if (releasePermission) runCatching {
            val permission=app.contentResolver.persistedUriPermissions.firstOrNull { it.uri==uri && it.isReadPermission }
            if(permission!=null) app.contentResolver.releasePersistableUriPermission(uri,android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
            true
        }.getOrDefault(false) else false
        db.removeSource(sourceUri)
        return released
    }
    fun scanErrors(limit:Int=100)=db.scanErrors(limit)
    fun hasLibraryDataToClear(): Boolean = db.hasLibraryDataToClear()

    fun clearLibrary() {
        // Clearing the library must not discard the user's saved source locations or
        // release SAF read grants: Rescan folders uses these to rebuild the index.
        db.clearLibrary()
        twinSenseTrashDir.listFiles()?.forEach { it.delete() }
    }
    internal fun <T> inLibraryTransaction(action: () -> T): T = db.writableDatabase.transaction { action() }
    fun writeBackup(output:OutputStream, managementTables:JSONObject? = null)=db.writeBackup(output, managementTables)
    internal fun streamBackup(
        output:OutputStream, scope:LibraryBackupScope, recycled:Set<String>, writeManagement:(java.io.Writer)->Unit
    ) = db.streamBackup(output, scope, recycled, writeManagement)
    fun restoreBackup(input:InputStream,replaceExisting:Boolean=false,preserveAvailability:Boolean=false)=db.restoreBackup(input,replaceExisting,preserveAvailability)
    fun restoreBackup(root:JSONObject,replaceExisting:Boolean=false,preserveAvailability:Boolean=false)=db.restoreBackup(root,replaceExisting,preserveAvailability)

    fun removeTrackRecord(id:String) {
        db.removeTrackRecord(id)
        twinSenseTrashBackup(id).delete()
    }
    fun saveAnalysis(fingerprint:String,profileJson:String,size:Long,mime:String)=db.saveAnalysis(fingerprint,profileJson,size,mime)
    fun saveTwinSenseFingerprint(fingerprint:TwinSenseFingerprint)=db.saveTwinSenseFingerprint(fingerprint)
    fun twinSenseFingerprints(tracks:List<MusicTrack>) = db.twinSenseFingerprints(tracks)
    fun cachedAnalyses(keys:List<String>) = db.analyses(keys)
    fun clapAudioEmbeddings(tracks:List<MusicTrack>, modelVersion:String) =
        db.clapEmbeddings(tracks, modelVersion)
    fun clapMoodProfiles(tracks:List<MusicTrack>, profileVersion:String) = db.clapMoodProfiles(tracks, profileVersion)
    internal fun clapEvidence(tracks: List<MusicTrack>) =
        db.clapMoodProfiles(tracks, CLAP_EVIDENCE_VERSION, evidenceOnly = true).mapValues { it.value.evidence }
    fun twinSenseFingerprint(trackId:String,size:Long,modifiedAt:Long)=db.twinSenseFingerprint(trackId,size,modifiedAt)
    fun deleteTwinSenseFingerprint(trackId:String) = deleteTwinSenseFingerprints(listOf(trackId))
    fun deleteTwinSenseFingerprints(trackIds:List<String>) = db.deleteTwinSenseFingerprints(trackIds)
    fun clearClapMoodProfiles(trackIds:List<String>) = db.deleteClapProfiles(trackIds)
    fun cachedAnalysis(fingerprint:String)=db.analysis(fingerprint)
    fun saveTwinSenseAudioAnalysis(trackId:String,fingerprint:String,profileJson:String,size:Long,mime:String) {
        db.replaceTwinSenseAudioAnalysis(trackId,fingerprint,profileJson,size,mime)
    }
    fun saveClapMoodProfile(
        track: MusicTrack,
        profileVersion: String,
        scores: Map<String, Float>,
        embedding: FloatArray,
        audioModelVersion: String = profileVersion,
        evidence: ClapTrackEvidence? = null
    ) {
        require(scores.values.all { it.isFinite() && it in 0f..1f }) { "CLAP2 returned invalid mood scores." }
        val contentHash=track.contentHash.orEmpty()
        val payload=JSONObject().put("trackId",track.id).put("sourceSize",track.sizeBytes)
            .put("sourceModifiedAt",track.modifiedAt).put("contentHash",contentHash).put("modelVersion",profileVersion)
            .put("analyzedAt",System.currentTimeMillis()).put("scores",JSONObject().apply { scores.forEach { (key,value) -> put(key,value.toDouble()) } })
        if (evidence != null) payload.put("trackEvidence", JSONObject()
            .put("meanVocals", evidence.meanVocals.toDouble()).put("peakVocals", evidence.peakVocals.toDouble())
            .put("meanNorm", evidence.meanNorm.toDouble()).put("instrumentalMatch", evidence.instrumentalMatch))
        db.saveClapProfile(
            "clap:${track.id}:${track.sizeBytes}:${track.modifiedAt}:$contentHash:${track.mimeType}:${clapEvidenceKey(profileVersion)}",
            payload.toString(), track, audioModelVersion, embedding
        )
    }
    fun clapAudioEmbedding(track: MusicTrack, modelVersion: String): FloatArray? = db.clapEmbedding(track, modelVersion)
    fun clapAudioEmbeddings(modelVersion: String): Map<String, FloatArray> = db.clapEmbeddings(modelVersion)
    fun clapAudioEmbeddingTrackIds(modelVersion: String): Set<String> = db.clapEmbeddingTrackIds(modelVersion)
    fun forEachClapAudioEmbedding(modelVersion: String, action: (MusicTrack, FloatArray) -> Unit): Int =
        db.forEachClapEmbedding(modelVersion, action)
    fun forEachClapMoodProfile(
        profileVersion: String,
        action: (MusicTrack, ClapMoodProfile) -> Unit
    ): Int = db.forEachClapMoodProfile(profileVersion, action)

    fun clapMoodProfile(track:MusicTrack,modelVersion:String):ClapMoodProfile? {
        val key="clap:${track.id}:${track.sizeBytes}:${track.modifiedAt}:${track.contentHash.orEmpty()}:${track.mimeType}:${clapEvidenceKey(modelVersion)}"
        val raw=db.analysis(key) ?: return null
        return runCatching {
            val root=JSONObject(raw);val scores=root.getJSONObject("scores")
            require(root.getString("modelVersion") == modelVersion)
            ClapMoodProfile(track.id,root.getLong("sourceSize"),root.getLong("sourceModifiedAt"),
                root.getString("modelVersion"),root.getLong("analyzedAt"),
                scores.keys().asSequence().associateWith { scores.getDouble(it).toFloat() }, root.readClapEvidence())
        }.getOrNull()
    }
    fun clearClapMoodProfile(trackId:String) {
        db.deleteAnalysisForTrack(trackId)
    }

    private class MutableScanResult {
        var visited=0;var imported=0;var updated=0;var skipped=0;var unavailable=0
        val errors=MusicScanErrors()
        fun add(r:LibraryScanResult) { visited+=r.visited;imported+=r.imported;updated+=r.updated;skipped+=r.skipped;unavailable+=r.unavailable;errors.merge(r) }
        fun result()=LibraryScanResult(visited,imported,updated,skipped,unavailable,errors.snapshot(),errorCount=errors.total)
    }
    companion object {
        // Concurrent traversals must not invalidate each other's last_seen_scan_id markers.
        private val folderScanLock = Mutex()
        private val holder = ContextScopedSingleton { MusicLibraryRepository(it) }
        fun getInstance(context: Context): MusicLibraryRepository = holder.get(context)

        internal val AUDIO_EXTENSIONS=setOf("mp3","m4a","m4b","aac","flac","wav","ogg","opus","wma","aiff","aif","alac","ape","mka","ac3","eac3","caf","3gp","3gpp","3g2","amr","au","snd","mp2","mpa","mpeg","mpg","tta","wv","tak","dsf","dff")
    }
}


// An interactive import must have exactly one song in flight when pause is pressed.
// Unattended maintenance can still overlap storage and CPU work.
private suspend fun importParallelism(): Int =
    if (coroutineContext[ImportGate] != null) 1
    else (Runtime.getRuntime().availableProcessors() / 2).coerceIn(2, 4)

/** Forwards import progress at most a few times per second; the final update is always sent. */
private class ScanProgressThrottle(
    private val sink:(LibraryScanProgress)->Unit,
    private val minIntervalMs:Long = 250L,
    private val gate: ImportGate? = null
) {
    private var last = 0L
    @Synchronized fun publish(progress:LibraryScanProgress,force:Boolean = false) {
        val now = android.os.SystemClock.elapsedRealtime()
        // A hold can last indefinitely. Publish the song that just finished.
        if (force || now - last >= minIntervalMs || gate?.pauseRequested == true) {
            last = now
            sink(progress)
        }
    }
}
