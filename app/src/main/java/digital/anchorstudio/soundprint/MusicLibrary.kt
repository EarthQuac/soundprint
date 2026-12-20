package digital.anchorstudio.soundprint

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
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
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicInteger
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID
import java.util.zip.ZipInputStream
import org.json.JSONArray
import org.json.JSONObject
import kotlin.coroutines.coroutineContext

private const val MAX_LIBRARY_BACKUP_BYTES = 128L * 1024L * 1024L
private const val MAX_FOLDER_SCAN_FILES = 25_000
private const val MAX_FOLDER_SCAN_DIRECTORIES = 10_000
private const val MAX_SCAN_ERRORS_RETAINED = 500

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
data class LibraryScanResult(val visited: Int, val imported: Int, val updated: Int, val skipped: Int, val unavailable: Int, val errors: List<LibraryScanError>, val discoveredUris: List<String> = emptyList())
data class LibraryScanError(val uri: String?, val message: String)
data class MusicAlbum(val name: String, val artist: String, val trackCount: Int, val artworkUri: String?, val totalDurationMs: Long)
data class MusicArtist(val name: String, val trackCount: Int, val albumCount: Int)
enum class TrackSort { TITLE, ARTIST, ALBUM, DATE_ADDED, DURATION, YEAR, PLAY_COUNT, LAST_PLAYED }

/** SQLite is the source of truth. Schema upgrades are additive and preserve existing user data. */
class MusicLibraryDatabase(context: Context) :
    SQLiteOpenHelper(context.applicationContext, "soundprint_music_library.db", null, 10) {

    init { setWriteAheadLoggingEnabled(true) }

    companion object {
        private val holder = ContextScopedSingleton { MusicLibraryDatabase(it) }
        fun getInstance(context: Context): MusicLibraryDatabase = holder.get(context)
    }

    override fun onCreate(db: SQLiteDatabase) { createSchema(db); createClapEmbeddingSchema(db) }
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
    fun upsert(track: MusicTrack, scanId: String? = null): Boolean {
        val values = trackValues(track).apply {
            put("is_available", if (track.isAvailable) 1 else 0)
            put("last_seen_scan_id", scanId)
        }
        val db = writableDatabase
        // Avoid a SELECT-before-write for every imported track.
        val inserted = db.insertWithOnConflict("tracks", null, values, SQLiteDatabase.CONFLICT_IGNORE) != -1L
        if (!inserted) {
            values.remove("id"); values.remove("added_at"); values.remove("is_favorite")
            values.remove("play_count"); values.remove("last_played_at"); values.remove("source_uri")
            db.update("tracks", values, "uri=?", arrayOf(track.uri))
        }
        if (!track.sourceUri.isNullOrBlank()) recordTrackSource(track.id,track.sourceUri,track.uri,scanId,true)
        return inserted
    }
    fun recordTrackSource(trackId:String,sourceUri:String,fileUri:String,scanId:String?,available:Boolean) {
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

    fun findByUri(uri:String):MusicTrack? =
        readableDatabase.rawQuery("SELECT * FROM tracks WHERE uri=?",arrayOf(uri)).use { if(it.moveToFirst()) it.toMusicTrack() else null }
    fun findById(id:String):MusicTrack? =
        readableDatabase.rawQuery("SELECT * FROM tracks WHERE id=?",arrayOf(id)).use { if(it.moveToFirst()) it.toMusicTrack() else null }

    /** Fetch many tracks with bounded IN queries instead of one SELECT per ID. */
    fun findByIds(ids: List<String>): Map<String, MusicTrack> {
        val selected = ids.asSequence().filter { it.isNotBlank() }.distinct().toList()
        if (selected.isEmpty()) return emptyMap()
        val result = LinkedHashMap<String, MusicTrack>(selected.size)
        selected.chunked(900).forEach { batch ->
            val placeholders = batch.joinToString(",") { "?" }
            readableDatabase.rawQuery("SELECT * FROM tracks WHERE id IN ($placeholders)", batch.toTypedArray()).use { cursor ->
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

    fun count(availableOnly:Boolean=true):Int {
        val availability=if(availableOnly) " AND is_available=1" else ""
        return readableDatabase.rawQuery("SELECT COUNT(*) FROM tracks WHERE id NOT IN(SELECT track_id FROM soundprint_trash)$availability",null)
            .use { if(it.moveToFirst()) it.getInt(0) else 0 }
    }
    fun updateTrack(track:MusicTrack) {
        val values=trackValues(track).apply {
            remove("id"); remove("uri"); remove("added_at"); remove("is_favorite")
            remove("play_count"); remove("last_played_at")
        }
        writableDatabase.update("tracks",values,"id=?",arrayOf(track.id))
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
            selected.chunked(900).forEach { batch ->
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
    /** One pass over the library for scans: uri -> (id,size,modified) instead of a SELECT per file. */
    data class KnownTrack(val id:String,val uri:String,val sizeBytes:Long,val modifiedAt:Long)
    fun knownTracksByUri():Map<String,KnownTrack> {
        val result=HashMap<String,KnownTrack>()
        readableDatabase.rawQuery("SELECT uri,id,size_bytes,modified_at FROM tracks",null).use { c ->
            while(c.moveToNext()) result[c.getString(0)]=KnownTrack(c.getString(1),c.getString(0),c.getLong(2),c.getLong(3))
        }
        return result
    }
    fun resetAllPlayStats() {
        writableDatabase.execSQL("UPDATE tracks SET play_count=0,last_played_at=NULL")
    }
    fun toggleFavorite(id:String):Boolean {
        writableDatabase.execSQL("UPDATE tracks SET is_favorite=CASE is_favorite WHEN 1 THEN 0 ELSE 1 END WHERE id=?",arrayOf(id))
        return readableDatabase.rawQuery("SELECT is_favorite FROM tracks WHERE id=?",arrayOf(id)).use { it.moveToFirst() && it.getInt(0)==1 }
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
    fun markSourceMissing(sourceUri:String) {
        writableDatabase.execSQL("UPDATE track_sources SET is_available=0 WHERE source_uri=?",arrayOf(sourceUri))
        refreshAvailabilityForSource(sourceUri)
    }
    fun completeSourceScan(sourceUri:String,scanId:String,traversalSucceeded:Boolean):Int =
        if(traversalSucceeded) markUnseenUnavailable(sourceUri,scanId) else 0

    fun markUnseenUnavailable(sourceUri:String,scanId:String):Int {
        val newlyUnavailable = readableDatabase.rawQuery(
            """SELECT COUNT(*) FROM tracks t
               WHERE t.is_available=1
                 AND t.id IN (SELECT track_id FROM track_sources WHERE source_uri=? AND is_available=1)
                 AND NOT EXISTS (SELECT 1 FROM track_sources other
                                 WHERE other.track_id=t.id AND other.source_uri<>? AND other.is_available=1)""",
            arrayOf(sourceUri, sourceUri)
        ).use { if (it.moveToFirst()) it.getInt(0) else 0 }
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.execSQL("UPDATE track_sources SET is_available=0 WHERE source_uri=? AND (last_seen_scan_id IS NULL OR last_seen_scan_id<>?)", arrayOf(sourceUri, scanId))
            refreshAvailabilityForSource(sourceUri)
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
        return newlyUnavailable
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
            affected.chunked(900).forEach { batch ->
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
        ids.distinct().chunked(900).forEach { batch ->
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

    fun recordScanError(sourceUri:String?,fileUri:String?,message:String) {
        writableDatabase.insert("library_scan_errors",null,ContentValues().apply {
            put("source_uri",sourceUri);put("file_uri",fileUri);put("message",message.take(1000));put("occurred_at",System.currentTimeMillis())
        })
    }
    fun scanErrors(limit:Int=100):List<LibraryScanError> =
        readableDatabase.rawQuery("SELECT file_uri,message FROM library_scan_errors ORDER BY occurred_at DESC LIMIT ?",arrayOf(limit.coerceIn(1,1000).toString()))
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
            db.delete("tracks",null,null);db.delete("playlist_tracks",null,null);db.delete("playlists",null,null)
            db.delete("soundprint_trash",null,null);db.delete("soundprint_fingerprints",null,null)
            // Keep library_sources and library_file_sources as recovery bookmarks.
            // Their persisted Android URI grants are intentionally retained by the repository.
            db.delete("track_sources",null,null);db.delete("library_scan_errors",null,null)
            db.delete("audio_analysis_cache",null,null);db.delete("clap_audio_embeddings",null,null);db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }
    /** Bulk delete: one DELETE per table per 900 ids instead of seven statements per track. */
    private fun deleteTracksAndReferences(db:SQLiteDatabase,ids:List<String>) {
        ids.distinct().chunked(900).forEach { batch ->
            val ph=batch.joinToString(",") { "?" }
            val args=batch.toTypedArray()
            db.delete("playlist_tracks","track_id IN ($ph)",args)
            db.delete("track_sources","track_id IN ($ph)",args)
            db.delete("soundprint_trash","track_id IN ($ph)",args)
            db.delete("soundprint_fingerprints","track_id IN ($ph)",args)
            db.delete("clap_audio_embeddings","track_id IN ($ph)",args)
            // Cache keys are "clap:<id>:..." / "twinsense:<id>:..."; prefix match cannot use IN.
            batch.forEach { id ->
                db.delete("audio_analysis_cache","fingerprint LIKE ? OR fingerprint LIKE ?",arrayOf("clap:"+id+":%","twinsense:"+id+":%"))
            }
            db.delete("tracks","id IN ($ph)",args)
        }
    }
    private fun deleteTrackAndReferences(db:SQLiteDatabase,id:String) {
        db.delete("playlist_tracks","track_id=?",arrayOf(id))
        db.delete("track_sources","track_id=?",arrayOf(id))
        db.delete("soundprint_trash","track_id=?",arrayOf(id))
        db.delete("soundprint_fingerprints","track_id=?",arrayOf(id))
        db.delete("audio_analysis_cache","fingerprint LIKE ? OR fingerprint LIKE ?",arrayOf("clap:"+id+":%","twinsense:"+id+":%"))
        db.delete("clap_audio_embeddings","track_id=?",arrayOf(id))
        db.delete("tracks","id=?",arrayOf(id))
    }
    fun removeTrackRecord(id:String) {
        val db=writableDatabase;db.beginTransaction()
        try { deleteTrackAndReferences(db,id);db.setTransactionSuccessful() }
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
            if(!c.moveToFirst()) null else TwinSenseFingerprint(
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
        }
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
        if (dimension <= 0 || bytes.size != dimension * 4) return null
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
    fun forEachClapMoodProfile(profileVersion: String, action: (MusicTrack, ClapMoodProfile) -> Unit): Int {
        var visited = 0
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
                 AND t.id NOT IN(SELECT track_id FROM soundprint_trash)""",
            arrayOf(profileVersion)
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
                    require(root.getString("modelVersion") == profileVersion)
                    val scoreJson = root.getJSONObject("scores")
                    val scores = scoreJson.keys().asSequence().associateWith { scoreJson.getDouble(it).toFloat() }
                    require(scores.values.all { it.isFinite() && it in 0f..1f })
                    ClapMoodProfile(
                        trackId = track.id,
                        sourceSize = track.sizeBytes,
                        sourceModifiedAt = track.modifiedAt,
                        modelVersion = profileVersion,
                        analyzedAt = root.getLong("analyzedAt"),
                        scores = scores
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

    fun deleteClapEmbedding(trackId: String) {
        writableDatabase.delete("clap_audio_embeddings", "track_id=?", arrayOf(trackId))
    }

    fun saveAnalysis(fingerprint:String,profileJson:String,sourceSize:Long,sourceMime:String) {
        writableDatabase.insertWithOnConflict("audio_analysis_cache",null,ContentValues().apply {
            put("fingerprint",fingerprint);put("profile_json",profileJson);put("source_size",sourceSize);put("source_mime",sourceMime);put("created_at",System.currentTimeMillis())
        },SQLiteDatabase.CONFLICT_REPLACE)
    }
    fun analysis(fingerprint:String):String? =
        readableDatabase.rawQuery("SELECT profile_json FROM audio_analysis_cache WHERE fingerprint=?",arrayOf(fingerprint)).use { if(it.moveToFirst()) it.getString(0) else null }
    fun deleteAnalysisForTrack(trackId:String) {
        writableDatabase.delete("audio_analysis_cache","fingerprint LIKE ?",arrayOf("clap:"+trackId+":%"))
        deleteClapEmbedding(trackId)
    }
    fun deleteTwinSenseAudioAnalysis(trackId:String) {
        writableDatabase.delete("audio_analysis_cache","fingerprint LIKE ?",arrayOf("twinsense:"+trackId+":%"))
    }

    private val backupTables=listOf("tracks","library_sources","library_file_sources","track_sources","playlists","playlist_tracks","soundprint_trash","soundprint_fingerprints","audio_analysis_cache","clap_audio_embeddings","library_scan_errors")

    fun writeBackup(output:OutputStream, managementTables:JSONObject? = null) {
        val root=JSONObject().put("format","soundprint-native-library").put("formatVersion",1).put("exportedAt",System.currentTimeMillis())
        val tables=JSONObject()
        backupTables.forEach { table ->
            val rows=JSONArray()
            readableDatabase.rawQuery("SELECT * FROM $table",null).use { cursor ->
                while(cursor.moveToNext()) {
                    val row=JSONObject()
                    cursor.columnNames.forEachIndexed { index,name ->
                        val value:Any?=when(cursor.getType(index)) {
                            Cursor.FIELD_TYPE_NULL -> JSONObject.NULL
                            Cursor.FIELD_TYPE_INTEGER -> cursor.getLong(index)
                            Cursor.FIELD_TYPE_FLOAT -> cursor.getDouble(index)
                            Cursor.FIELD_TYPE_BLOB -> android.util.Base64.encodeToString(cursor.getBlob(index),android.util.Base64.NO_WRAP)
                            else -> cursor.getString(index)
                        }
                        row.put(name,value ?: JSONObject.NULL)
                    }
                    rows.put(row)
                }
            }
            tables.put(table,rows)
        }
        root.put("tables",tables)
        if (managementTables != null) root.put("managementTables", managementTables)
        output.write(root.toString().toByteArray(Charsets.UTF_8));output.flush()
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
        backupTables.forEach { table ->
            tables.optJSONArray(table)?.let { rows ->
                for (index in 0 until rows.length()) rows.getJSONObject(index)
            }
        }
        // Snapshot existing track IDs once instead of SELECTing once per restored row.
        val existingTrackIds = if (replaceExisting) emptySet() else readableDatabase.rawQuery("SELECT id FROM tracks", null).use { cursor ->
            buildSet { while (cursor.moveToNext()) add(cursor.getString(0)) }
        }
        val db=writableDatabase;var restored=0;db.beginTransaction()
        try {
            if(replaceExisting) backupTables.asReversed().forEach { db.delete(it,null,null) }
            val order=listOf("tracks","library_sources","library_file_sources","track_sources","playlists","playlist_tracks","soundprint_trash","soundprint_fingerprints","audio_analysis_cache","clap_audio_embeddings","library_scan_errors")
            order.forEach { table ->
                val rows=tables.optJSONArray(table) ?: JSONArray()
                // Column names from the backup file end up in SQL text, so only accept real columns.
                val knownColumns=mutableSetOf<String>()
                db.rawQuery("PRAGMA table_info($table)",null).use { c ->
                    while(c.moveToNext()) knownColumns += c.getString(c.getColumnIndexOrThrow("name"))
                }
                for(index in 0 until rows.length()) {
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
                    if(table=="tracks" && !preserveAvailability &&
                        (replaceExisting || row.optString("id") !in existingTrackIds)
                    ) values.put("is_available",0)
                    if(table=="track_sources" && !preserveAvailability) values.put("is_available",0)
                    check(db.insertWithOnConflict(table,null,values,SQLiteDatabase.CONFLICT_REPLACE) != -1L) {
                        "Could not restore row ${index + 1} from $table."
                    }
                    restored++
                }
            }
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
        onProgress:(LibraryScanProgress)->Unit={}
    ):LibraryScanResult = withContext(Dispatchers.IO) {
        runCatching { app.contentResolver.takePersistableUriPermission(treeUri,android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        val root=DocumentFile.fromTreeUri(app,treeUri) ?: throw IllegalArgumentException("Android could not open the selected folder.")
        if(!hasPersistedReadPermission(treeUri)) throw SecurityException("Folder permission is not persisted. Re-select the folder to grant access.")
        if(!root.canRead()) throw SecurityException("Soundprint cannot read this folder. Re-select it to grant access.")
        scanRoot(root,treeUri.toString(),onProgress,useCustomArtwork)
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
        val errors = mutableListOf<LibraryScanError>()
        var scannedDirectories = 0
        val discoveredUris = mutableListOf<String>()
        var traversalLimitReached = false
        fun recordError(error: LibraryScanError) {
            synchronized(errors) {
                if (errors.size < MAX_SCAN_ERRORS_RETAINED) errors.add(error)
            }
        }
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
                recordError(LibraryScanError(directory.uri.toString(), error.message ?: "Could not read this folder."))
            }
        }
        if (traversalLimitReached) {
            recordError(LibraryScanError(root.uri.toString(),
                "Folder scan reached Soundprint's safety limit of $MAX_FOLDER_SCAN_FILES audio files or $MAX_FOLDER_SCAN_DIRECTORIES folders. Narrow the selected folder and scan again."))
        }
        var visited = 0
        var skipped = 0
        val knownByUri = db.knownTracksByUri()
        onProgress(LibraryScanProgress(root.name ?: "Watched folder", 0, 0, 0, errors.size, audioFiles.size, 0, "Checking for new audio files", "Scanning folders"))
        audioFiles.forEach { file ->
            coroutineContext.ensureActive()
            visited++
            val fileUri = file.uri.toString()
            val existing = knownByUri[fileUri]
            val currentTitle = file.name ?: "Audio file $visited"
            if (existing != null) {
                db.recordTrackSource(existing.id, treeUri.toString(), fileUri, null, true)
                skipped++
            } else {
                // Folder access can expose a different SAF URI for audio already imported
                // through MediaStore or another picker. Compare the actual file hash so
                // choosing a watched folder never queues an already-known song again.
                val contentHash = hashContent(file.uri)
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
                errors = errors.size,
                total = audioFiles.size,
                updated = 0,
                currentTitle = currentTitle,
                stage = "Finding new songs"
            ))
        }
        LibraryScanResult(visited, 0, 0, skipped, 0, errors.toList(), discoveredUris)
    }

    /**
     * Import files discovered through a persisted tree grant. Child document URIs do
     * not each have their own persisted permission, so validate the tree grant and
     * read the descendants through it instead of requiring per-file grants.
     */
    suspend fun importDiscoveredWatchedFolderFiles(
        treeUri: Uri,
        fileUris: List<Uri>,
        onProgress: (LibraryScanProgress) -> Unit = {}
    ): LibraryScanResult = withContext(Dispatchers.IO) {
        val root = DocumentFile.fromTreeUri(app, treeUri)
            ?: throw IllegalArgumentException("Android could not open the watched folder.")
        if (!hasPersistedReadPermission(treeUri) || !root.canRead()) {
            throw SecurityException("Folder access is no longer available. Choose the watched folder again.")
        }
        val selected = fileUris.distinctBy { it.toString() }
        val errors = mutableListOf<LibraryScanError>()
        var visited = 0
        var imported = 0
        var updated = 0
        var skipped = 0
        selected.forEach { uri ->
            coroutineContext.ensureActive()
            visited++
            var currentTitle = "Audio file $visited"
            try {
                val file = DocumentFile.fromSingleUri(app, uri)
                currentTitle = file?.name ?: currentTitle
                if (file == null || !file.isFile || !isSupported(file)) {
                    skipped++
                } else {
                    val track = readMetadata(file, treeUri.toString(), isCustomArtworkEnabled())
                    currentTitle = track.title
                    val canonical = track.contentHash?.let { db.findCanonicalByHash(it, track.uri) }
                    if (canonical != null) {
                        // A matching audio file may already be in the library under a
                        // different provider URI. Associate this folder source with the
                        // existing track instead of creating a second library entry.
                        db.recordTrackSource(canonical, treeUri.toString(), track.uri, null, true)
                        skipped++
                    } else if (db.upsert(track)) imported++ else updated++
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
                errors = errors.size,
                total = selected.size,
                updated = updated,
                currentTitle = currentTitle,
                stage = "Adding discovered songs"
            ))
        }
        LibraryScanResult(visited, imported, updated, skipped, 0, errors)
    }

    private data class ZipAudioExtraction(val uris: List<Uri>, val skippedEntries: Int)

    /**
     * Extract audio entries only. Entries are streamed directly into app-owned
     * Music/SoundPrint storage; archive paths are never written to disk.
     */
    private suspend fun extractAudioFromZip(archiveUri: Uri): ZipAudioExtraction {
        val maxEntryBytes = 250L * 1024L * 1024L
        val maxArchiveAudioBytes = 500L * 1024L * 1024L
        val resolver = app.contentResolver
        val created = mutableListOf<Uri>()
        var totalBytes = 0L
        var skippedEntries = 0
        try {
            val source = resolver.openInputStream(archiveUri)
                ?: throw java.io.IOException("Soundprint could not open this ZIP archive.")
            ZipInputStream(source.buffered()).use { zip ->
                var entryCount = 0
                while (true) {
                    coroutineContext.ensureActive()
                    val entry = zip.nextEntry ?: break
                    entryCount++
                    require(entryCount <= 1000) { "This ZIP contains too many entries (maximum 1,000)." }
                    if (entry.isDirectory) {
                        zip.closeEntry()
                        continue
                    }
                    val entryName = entry.name.substringAfterLast('/').substringAfterLast(92.toChar())
                    val extension = entryName.substringAfterLast('.', "").lowercase(Locale.ROOT)
                    if (extension !in AUDIO_EXTENSIONS) {
                        skippedEntries++
                        zip.closeEntry()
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
                    var entryBytes = 0L
                    try {
                        val output = resolver.openOutputStream(destination, "w")
                            ?: throw java.io.IOException("Android could not write an extracted audio file.")
                        output.use { out ->
                            val buffer = ByteArray(64 * 1024)
                            while (true) {
                                coroutineContext.ensureActive()
                                val count = zip.read(buffer)
                                if (count < 0) break
                                entryBytes += count
                                totalBytes += count
                                require(entryBytes <= maxEntryBytes) { "A ZIP audio file exceeds the 250 MB extraction limit." }
                                require(totalBytes <= maxArchiveAudioBytes) { "This ZIP exceeds the 500 MB total audio extraction limit." }
                                out.write(buffer, 0, count)
                            }
                        }
                        if (entryBytes == 0L) {
                            resolver.delete(destination, null, null)
                            created.remove(destination)
                            skippedEntries++
                        } else if (Build.VERSION.SDK_INT >= 29) {
                            resolver.update(destination, ContentValues().apply {
                                put(MediaStore.Audio.Media.IS_PENDING, 0)
                            }, null, null)
                        }
                    } catch (error: Exception) {
                        resolver.delete(destination, null, null)
                        created.remove(destination)
                        throw error
                    } finally {
                        zip.closeEntry()
                    }
                }
            }
            return ZipAudioExtraction(created, skippedEntries)
        } catch (error: Exception) {
            created.forEach { uri -> runCatching { resolver.delete(uri, null, null) } }
            throw error
        }
    }

    suspend fun importFiles(
        fileUris:List<Uri>,
        useCustomArtwork:Boolean = isCustomArtworkEnabled(),
        onProgress:(LibraryScanProgress)->Unit={}
    ):LibraryScanResult = withContext(Dispatchers.IO) {
        val errors:MutableList<LibraryScanError> =java.util.Collections.synchronizedList(mutableListOf<LibraryScanError>())
        val selected=fileUris.distinctBy { it.toString() }
        val audioUris=mutableListOf<Uri>()
        var archiveCount=0
        var skipped=0
        selected.forEach { uri ->
            coroutineContext.ensureActive()
            val name=DocumentFile.fromSingleUri(app,uri)?.name.orEmpty()
            val mime=app.contentResolver.getType(uri).orEmpty().lowercase(Locale.ROOT)
            val isZip=name.endsWith(".zip", ignoreCase=true) || mime == "application/zip" || mime == "application/x-zip-compressed"
            if (isZip) {
                archiveCount++
                onProgress(LibraryScanProgress(
                    sourceName = "Selected audio files",
                    visited = archiveCount - 1,
                    imported = 0,
                    skipped = skipped,
                    errors = errors.size,
                    total = selected.size,
                    currentTitle = name.ifBlank { "ZIP archive" },
                    stage = "Extracting audio from ZIP"
                ))
                try {
                    val extraction = extractAudioFromZip(uri)
                    audioUris += extraction.uris
                    skipped += extraction.skippedEntries
                    if (extraction.uris.isEmpty()) skipped++
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (error: Exception) {
                    skipped++
                    errors += LibraryScanError(uri.toString(), error.message ?: "Could not extract audio from this ZIP archive.")
                }
            } else {
                audioUris += uri
            }
        }
        val selectedAudio=audioUris.distinctBy { it.toString() }
        val totalFiles=selectedAudio.size + archiveCount
        val importGate=Semaphore(importParallelism())
        val dbLock=Mutex()
        val aVisited=AtomicInteger(archiveCount)
        val aImported=AtomicInteger(0)
        val aUpdated=AtomicInteger(0)
        val aSkipped=AtomicInteger(skipped)
        val throttle=ScanProgressThrottle(onProgress)
        var lastTitle="Audio file"
        fun snapshot(title:String)=LibraryScanProgress(
            sourceName = "Selected audio files",
            visited = aVisited.get(),
            imported = aImported.get(),
            skipped = aSkipped.get(),
            errors = errors.size,
            total = totalFiles,
            updated = aUpdated.get(),
            currentTitle = title
        )
        coroutineScope {
            selectedAudio.chunked(importParallelism()).forEach { batch ->
                batch.map { uri ->
                async {
                    importGate.withPermit {
                        coroutineContext.ensureActive()
                        var currentTitle="Audio file"
                        try {
                            runCatching { app.contentResolver.takePersistableUriPermission(uri,android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION) }
                            if(!hasPersistedReadPermission(uri)) throw SecurityException("Android did not grant persistent access to this audio file.")
                            val file=DocumentFile.fromSingleUri(app,uri)
                            currentTitle = file?.name ?: currentTitle
                            if(file==null || !file.isFile || !isSupported(file)) aSkipped.incrementAndGet()
                            else {
                                val track=readMetadata(file,uri.toString(),useCustomArtwork)
                                currentTitle = track.title
                                dbLock.withLock {
                                    val canonical=track.contentHash?.let { db.findCanonicalByHash(it,track.uri) }
                                    if(db.upsert(track.copy(duplicateOf=canonical))) aImported.incrementAndGet() else aUpdated.incrementAndGet()
                                    db.saveFileSource(uri.toString(),file.name ?: "Audio file")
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
        throttle.publish(snapshot(lastTitle),force=true)
        LibraryScanResult(aVisited.get(),aImported.get(),aUpdated.get(),aSkipped.get(),0,errors.toList())
    }

    suspend fun rescanSavedFolders(onProgress:(LibraryScanProgress)->Unit={}):LibraryScanResult = withContext(Dispatchers.IO) {
        val total=MutableScanResult()
        db.sources().forEach { source ->
            coroutineContext.ensureActive()
            try {
                val sourceUri=Uri.parse(source.uri)
                val root=if(hasPersistedReadPermission(sourceUri)) DocumentFile.fromTreeUri(app,sourceUri) else null
                if(root==null || !root.canRead()) {
                    db.markSourceMissing(source.uri);total.unavailable++
                    val message="Folder is unavailable or its permission was revoked."
                    total.errors+=LibraryScanError(source.uri,message);db.recordScanError(source.uri,null,message)
                } else total.add(scanRoot(root,source.uri,onProgress))
            } catch(cancel:CancellationException) { throw cancel }
            catch(error:Exception) {
                val message=error.message ?: "Folder scan failed."
                total.errors+=LibraryScanError(source.uri,message);db.recordScanError(source.uri,null,message)
            }
        }
        total.result()
    }

    suspend fun rescanSavedFiles(onProgress:(LibraryScanProgress)->Unit={}):LibraryScanResult = withContext(Dispatchers.IO) {
        val errors=mutableListOf<LibraryScanError>();var visited=0;var imported=0;var updated=0;var unavailable=0
        db.fileSources().forEach { (rawUri,name) ->
            coroutineContext.ensureActive()
            val uri=Uri.parse(rawUri)
            if(!hasPersistedReadPermission(uri)) {
                db.markSourceMissing(rawUri);unavailable++
                val message="Permission for this audio file is no longer available."
                errors+=LibraryScanError(rawUri,message);db.recordScanError(rawUri,rawUri,message)
            } else try {
                val file=DocumentFile.fromSingleUri(app,uri)
                if(file==null || !file.exists() || !file.canRead()) { db.markSourceMissing(rawUri);unavailable++ }
                else {
                    val track=readMetadata(file,rawUri,isCustomArtworkEnabled())
                    val canonical=track.contentHash?.let { db.findCanonicalByHash(it,track.uri) }
                    if(db.upsert(track.copy(duplicateOf=canonical))) imported++ else updated++
                }
            } catch(cancel:CancellationException) { throw cancel }
            catch(error:Exception) {
                val message=error.message ?: "Could not rescan this audio file."
                errors+=LibraryScanError(rawUri,message);db.recordScanError(rawUri,rawUri,message)
            }
            visited++;onProgress(LibraryScanProgress(name,visited,imported,0,errors.size))
        }
        LibraryScanResult(visited,imported,updated,0,unavailable,errors)
    }

    /** Scan the device-wide MediaStore audio collection after Android grants audio access. */
    suspend fun scanDeviceAudio(onProgress:(LibraryScanProgress)->Unit={}):LibraryScanResult = withContext(Dispatchers.IO) {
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
            MediaStore.Audio.Media.DISPLAY_NAME
        )
        val errors = mutableListOf<LibraryScanError>()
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
            val total = rows.count
            onProgress(LibraryScanProgress("Device music", 0, 0, 0, 0, total, 0, "Finding audio files", "Scanning device"))
            while (rows.moveToNext()) {
                coroutineContext.ensureActive()
                visited++
                val mediaUri = android.content.ContentUris.withAppendedId(collection, rows.getLong(idColumn))
                val name = rows.getString(nameColumn) ?: "Audio file $visited"
                try {
                    val file = DocumentFile.fromSingleUri(app, mediaUri)
                    if (file == null || !file.isFile || !isSupported(file)) {
                        skipped++
                    } else {
                        val track = readMetadata(file, collection.toString(), isCustomArtworkEnabled())
                        val canonical = track.contentHash?.let { db.findCanonicalByHash(it, track.uri) }
                        if (db.upsert(track.copy(duplicateOf = canonical))) imported++ else updated++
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
                    errors = errors.size,
                    total = total,
                    updated = updated,
                    currentTitle = name,
                    stage = "Importing device music"
                ))
            }
        }
        LibraryScanResult(visited, imported, updated, skipped, 0, errors)
    }

    suspend fun rescanAllSavedSources(onProgress:(LibraryScanProgress)->Unit={}):LibraryScanResult {
        val folders=rescanSavedFolders(onProgress);val files=rescanSavedFiles(onProgress)
        return LibraryScanResult(folders.visited+files.visited,folders.imported+files.imported,
            folders.updated+files.updated,folders.skipped+files.skipped,folders.unavailable+files.unavailable,
            folders.errors+files.errors)
    }

    private fun hasPersistedReadPermission(uri:Uri):Boolean =
        uri.authority == android.provider.MediaStore.AUTHORITY ||
            app.contentResolver.persistedUriPermissions.any { it.uri==uri && it.isReadPermission }

    private suspend fun scanRoot(root:DocumentFile,sourceUri:String,onProgress:(LibraryScanProgress)->Unit,useCustomArtwork:Boolean = isCustomArtworkEnabled()):LibraryScanResult {
        val scanId=UUID.randomUUID().toString()
        val errors:MutableList<LibraryScanError> =java.util.Collections.synchronizedList(mutableListOf<LibraryScanError>())
        var skipped=0
        var traversalFailed=false

        // Report activity immediately. Folder discovery can itself take time on
        // cloud-backed SAF providers, so never leave the UI looking idle.
        val audioFiles=mutableListOf<DocumentFile>()
        val directories=ArrayDeque<DocumentFile>()
        var scannedDirectories=0
        var traversalLimitReached=false
        fun recordError(error: LibraryScanError) {
            synchronized(errors) {
                if (errors.size < MAX_SCAN_ERRORS_RETAINED) errors.add(error)
            }
        }
        onProgress(LibraryScanProgress(
            sourceName = root.name ?: "Music folder",
            visited = 0, imported = 0, skipped = 0, errors = 0,
            total = 0, updated = 0,
            currentTitle = "Preparing folder scan",
            stage = "Scanning folders"
        ))
        directories.add(root)
        while(directories.isNotEmpty() && !traversalLimitReached) {
            coroutineContext.ensureActive()
            val directory=directories.removeLast()
            onProgress(LibraryScanProgress(
                sourceName = root.name ?: "Music folder",
                visited = 0, imported = 0, skipped = skipped, errors = errors.size,
                total = 0, updated = 0,
                currentTitle = "Scanning folders · $scannedDirectories checked · ${audioFiles.size} audio files found",
                stage = "Scanning folders"
            ))
            val children=try { directory.listFiles() }
            catch(cancel:CancellationException) { throw cancel }
            catch(error:Exception) {
                val message=error.message ?: "Cannot read this folder."
                recordError(LibraryScanError(directory.uri.toString(),message))
                db.recordScanError(sourceUri,directory.uri.toString(),message)
                traversalFailed=true
                continue
            }
            scannedDirectories++
            children.forEach { child ->
                coroutineContext.ensureActive()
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
                visited = 0, imported = 0, skipped = skipped, errors = errors.size,
                total = 0, updated = 0,
                currentTitle = "Scanning folders · $scannedDirectories checked · ${audioFiles.size} audio files found",
                stage = "Scanning folders"
            ))
        }
        if (traversalLimitReached) {
            traversalFailed = true
            recordError(LibraryScanError(root.uri.toString(),
                "Folder scan reached Soundprint's safety limit of $MAX_FOLDER_SCAN_FILES audio files or $MAX_FOLDER_SCAN_DIRECTORIES folders. Narrow the selected folder and scan again."))
        }

        onProgress(LibraryScanProgress(
            sourceName = root.name ?: "Music folder",
            visited = 0, imported = 0, skipped = skipped, errors = errors.size,
            total = audioFiles.size, updated = 0,
            currentTitle = "Found ${audioFiles.size} audio files",
            stage = "Importing tracks"
        ))
        // Files are read in parallel (hashing and tag reading dominate the time); database writes stay
        // serialized so duplicate detection and source bookkeeping behave exactly as before.
        val importGate=Semaphore(importParallelism())
        val dbLock=Mutex()
        val knownByUri=db.knownTracksByUri()
        val aVisited=AtomicInteger(0)
        val aImported=AtomicInteger(0)
        val aUpdated=AtomicInteger(0)
        val aSkipped=AtomicInteger(skipped)
        val throttle=ScanProgressThrottle(onProgress)
        val sourceName=root.name ?: "Music folder"
        var lastTitle="Importing"
        fun snapshot(title:String)=LibraryScanProgress(
            sourceName = sourceName,
            visited = aVisited.get(),
            imported = aImported.get(),
            skipped = aSkipped.get(),
            errors = errors.size,
            total = audioFiles.size,
            updated = aUpdated.get(),
            currentTitle = title
        )
        coroutineScope {
            audioFiles.chunked(importParallelism()).forEach { batch ->
                batch.map { child ->
                async {
                    importGate.withPermit {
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
                                val track=readMetadata(child,sourceUri,useCustomArtwork)
                                currentTitle=track.title
                                dbLock.withLock {
                                    val canonical=track.contentHash?.let { db.findCanonicalByHash(it,track.uri) }
                                    if(db.upsert(track.copy(duplicateOf=canonical),scanId)) aImported.incrementAndGet()
                                    else aUpdated.incrementAndGet()
                                }
                            }
                        } catch(cancel:CancellationException) { throw cancel }
                        catch(error:Exception) {
                            aSkipped.incrementAndGet()
                            val message=error.message ?: "Could not read audio metadata."
                            recordError(LibraryScanError(child.uri.toString(),message))
                            dbLock.withLock {
                                db.recordScanError(sourceUri,child.uri.toString(),message)
                                db.findByUri(child.uri.toString())?.let { existing ->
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
        throttle.publish(snapshot(lastTitle),force=true)

        db.saveSource(sourceUri,root.name ?: "Music folder",scanId)
        val unavailable=db.completeSourceScan(sourceUri,scanId,!traversalFailed && errors.isEmpty())
        return LibraryScanResult(aVisited.get(),aImported.get(),aUpdated.get(),aSkipped.get(),unavailable,errors.toList())
    }

    private fun isSupported(file:DocumentFile):Boolean {
        val mime=(file.type ?: app.contentResolver.getType(file.uri)).orEmpty().lowercase(Locale.ROOT)
        val ext=file.name?.substringAfterLast('.', "")?.lowercase(Locale.ROOT).orEmpty()
        return mime.startsWith("audio/") || ext in AUDIO_EXTENSIONS
    }

    private suspend fun readMetadata(file:DocumentFile,sourceUri:String?,useCustomArtwork:Boolean):MusicTrack {
        val uri=file.uri;val retriever=MediaMetadataRetriever()
        val old=db.findByUri(uri.toString())
        val fileSize=file.length().coerceAtLeast(0)
        val fileModified=file.lastModified().coerceAtLeast(0)
        var title=old?.title ?: file.name?.substringBeforeLast('.')?.takeIf { it.isNotBlank() } ?: "Unknown title"
        var artist=old?.artist ?: "Unknown artist";var album=old?.album ?: "Unknown album"
        var albumArtist=old?.albumArtist ?: "";var genre=old?.genre ?: ""
        var duration=old?.durationMs ?: 0L;var trackNumber=old?.trackNumber ?: 0
        var discNumber=old?.discNumber ?: 0;var year=old?.year ?: 0;var bitrate=old?.bitrate ?: 0
        var embeddedArt:ByteArray?=null;var sampleRate=0;var channels=0;var encoding=old?.encoding.orEmpty()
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
            embeddedArt=retriever.embeddedPicture
        } catch(_:Exception) {
            // Preserve filename fallbacks; one malformed file must not abort a folder scan.
        } finally { runCatching { retriever.release() } }

        val extractor=MediaExtractor()
        try {
            extractor.setDataSource(app,uri,null)
            for(index in 0 until extractor.trackCount) {
                val format=extractor.getTrackFormat(index)
                if(format.getString(MediaFormat.KEY_MIME).orEmpty().startsWith("audio/")) {
                    encoding=format.getString(MediaFormat.KEY_MIME).orEmpty()
                    if(format.containsKey(MediaFormat.KEY_SAMPLE_RATE)) sampleRate=format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    if(format.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) channels=format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    if(format.containsKey(MediaFormat.KEY_BIT_RATE) && bitrate==0) bitrate=format.getInteger(MediaFormat.KEY_BIT_RATE)
                    break
                }
            }
        } catch(_:Exception) {
            // MediaExtractor is not supported by every provider/codec; basic metadata remains usable.
        } finally { runCatching { extractor.release() } }

        val mime=file.type ?: app.contentResolver.getType(uri)
            ?: MimeTypeMap.getSingleton().getMimeTypeFromExtension(file.name?.substringAfterLast('.')?.lowercase(Locale.ROOT).orEmpty())
            ?: "application/octet-stream"
        val hash=if(old!=null && old.sizeBytes==fileSize && old.modifiedAt==fileModified) old.contentHash else hashContent(uri)
        val trackId=old?.id ?: UUID.nameUUIDFromBytes(uri.toString().toByteArray()).toString()
        // Existing artwork may be a user-selected SoundPrint catalogue cover.
        // Re-importing the source must never replace a user's explicit artwork choice.
        val artwork=old?.artworkUri?.takeIf { it.isNotBlank() }
            ?: embeddedArt?.let { cacheArtwork(it,uri.toString()) }
            ?: if(useCustomArtwork && isProArtworkEntitled()) SoundprintArtwork.uri(app,trackId) else null
        return MusicTrack(
            id=trackId,
            uri=uri.toString(),title=title.trim().ifBlank { "Unknown title" },artist=artist.trim().ifBlank { "Unknown artist" },
            album=album.trim().ifBlank { "Unknown album" },albumArtist=albumArtist.trim(),genre=genre.trim(),
            durationMs=duration.coerceAtLeast(0),trackNumber=trackNumber.coerceAtLeast(0),year=year.coerceAtLeast(0),
            mimeType=mime,sizeBytes=fileSize,modifiedAt=fileModified,
            folder=file.parentFile?.name.orEmpty(),artworkUri=artwork,addedAt=old?.addedAt ?: System.currentTimeMillis(),
            isFavorite=old?.isFavorite ?: false,playCount=old?.playCount ?: 0,lastPlayedAt=old?.lastPlayedAt,
            bitrate=bitrate.coerceAtLeast(0),sampleRate=sampleRate.coerceAtLeast(0),channelCount=channels.coerceAtLeast(0),
            encoding=encoding,discNumber=discNumber.coerceAtLeast(0),contentHash=hash,sourceUri=sourceUri ?: old?.sourceUri,isAvailable=true,
            fileName=file.name.orEmpty()
        )
    }

    private suspend fun hashContent(uri:Uri):String? {
        val digest=MessageDigest.getInstance("SHA-256")
        return try {
            val stream:InputStream=app.contentResolver.openInputStream(uri) ?: return null
            stream.use { input ->
                val buffer=ByteArray(64*1024)
                while(true) { coroutineContext.ensureActive();val read=input.read(buffer);if(read<0) break;digest.update(buffer,0,read) }
            }
            digest.digest().joinToString("") { "%02x".format(it) }
        } catch(cancel:CancellationException) { throw cancel }
        catch(_:Exception) { null }
    }

    suspend fun ensureArtwork(trackId:String):MusicTrack? = withContext(Dispatchers.IO) {
        val current = db.findById(trackId) ?: return@withContext null
        val existing = current.artworkUri
        if (!existing.isNullOrBlank()) {
            val usable = if (existing.startsWith("/")) {
                java.io.File(existing).let { it.isFile && it.canRead() && it.length() > 0L }
            } else {
                runCatching {
                    app.contentResolver.openInputStream(Uri.parse(existing))?.use { it.read() >= 0 } ?: false
                }.getOrDefault(false)
            }
            if (usable) return@withContext current
        }

        // A stale URI must not block recovery. Try the original audio's embedded cover first.
        val recovered = try {
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(app, Uri.parse(current.uri))
                retriever.embeddedPicture?.let { cacheArtwork(it, current.uri) }
            } finally {
                runCatching { retriever.release() }
            }
        } catch (_: Exception) {
            null
        }

        // If embedded art is absent (or unreadable), use the deterministic in-app fallback
        // only when the Pro display setting is enabled. Never write to the audio file.
        val replacement = recovered
            ?: if (isCustomArtworkEnabled()) SoundprintArtwork.uri(app, current.id) else null
        if (replacement == existing) current
        else current.copy(artworkUri = replacement).also(db::updateTrack)
    }

    private fun isProArtworkEntitled(): Boolean =
        SoundprintProGate.hasVerifiedProAccess()

    private fun isCustomArtworkEnabled():Boolean =
        isProArtworkEntitled() &&
            app.getSharedPreferences("soundprint_native_preferences",Context.MODE_PRIVATE)
                .getBoolean("custom_artwork_enabled",false)

    suspend fun setCustomArtworkEnabled(enabled:Boolean):Int = withContext(Dispatchers.IO) {
        if (enabled && !isProArtworkEntitled()) {
            app.getSharedPreferences("soundprint_native_preferences", Context.MODE_PRIVATE)
                .edit().putBoolean("custom_artwork_enabled", false).apply()
            return@withContext 0
        }
        var changed=0
        db.tracks().forEach { track ->
            coroutineContext.ensureActive()
            try {
                if (!enabled) {
                    // Remove only Soundprint-generated covers. Embedded/cached covers stay intact.
                    if (SoundprintArtwork.isBundledUri(app, track.artworkUri)) {
                        db.updateTrack(track.copy(artworkUri=null))
                        changed++
                    }
                } else if (applyArtworkFor(track)) changed++
            } catch (cancel:CancellationException) {
                throw cancel
            } catch (_:Exception) {
                // One unreadable song must not stop the rest of the library from being updated.
            }
        }
        changed
    }

    /** One-time: rewrite saved numeric cover ids (which change between builds) to stable drawable names. */
    suspend fun migrateBundledArtworkUris():Int = withContext(Dispatchers.IO) {
        var changed=0
        db.tracks(availableOnly=false).forEach { track ->
            coroutineContext.ensureActive()
            try {
                val migrated = SoundprintArtwork.migrateLegacyUri(app, track.artworkUri, track.id)
                if (migrated != null && migrated != track.artworkUri) {
                    db.updateTrack(track.copy(artworkUri=migrated))
                    changed++
                }
            } catch (cancel:CancellationException) {
                throw cancel
            } catch (_:Exception) {
            }
        }
        changed
    }

    /** Gives every song that currently has no cover its Custom artwork, when the setting is on. */
    suspend fun repairMissingArtwork():Int = withContext(Dispatchers.IO) {
        if (!isCustomArtworkEnabled()) return@withContext 0
        var changed=0
        db.tracks().filter { it.artworkUri.isNullOrBlank() }.forEach { track ->
            coroutineContext.ensureActive()
            try {
                if (applyArtworkFor(track)) changed++
            } catch (cancel:CancellationException) {
                throw cancel
            } catch (_:Exception) {
            }
        }
        changed
    }

    private suspend fun applyArtworkFor(track:MusicTrack):Boolean {
        val before = track.artworkUri
        val recovered = ensureArtwork(track.id) ?: track
        if (recovered.artworkUri.isNullOrBlank()) {
            db.updateTrack(recovered.copy(artworkUri=SoundprintArtwork.uri(app,track.id)))
        }
        return db.findById(track.id)?.artworkUri != before
    }

    private fun cacheArtwork(bytes:ByteArray,uri:String):String? = runCatching {
        if(!artworkDir.exists()) artworkDir.mkdirs()
        val key=MessageDigest.getInstance("SHA-256").digest(uri.toByteArray()).joinToString("") { "%02x".format(it) }
        val target=java.io.File(artworkDir,"${key}.jpg")
        if(!target.exists()) target.writeBytes(bytes)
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
    fun writeBackup(output:OutputStream, managementTables:JSONObject? = null)=db.writeBackup(output, managementTables)
    fun restoreBackup(input:InputStream,replaceExisting:Boolean=false,preserveAvailability:Boolean=false)=db.restoreBackup(input,replaceExisting,preserveAvailability)
    fun restoreBackup(root:JSONObject,replaceExisting:Boolean=false,preserveAvailability:Boolean=false)=db.restoreBackup(root,replaceExisting,preserveAvailability)

    fun removeTrackRecord(id:String) {
        db.removeTrackRecord(id)
        twinSenseTrashBackup(id).delete()
    }
    fun saveAnalysis(fingerprint:String,profileJson:String,size:Long,mime:String)=db.saveAnalysis(fingerprint,profileJson,size,mime)
    fun saveTwinSenseFingerprint(fingerprint:TwinSenseFingerprint)=db.saveTwinSenseFingerprint(fingerprint)
    fun twinSenseFingerprint(trackId:String,size:Long,modifiedAt:Long)=db.twinSenseFingerprint(trackId,size,modifiedAt)
    fun deleteTwinSenseFingerprint(trackId:String) {
        db.deleteTwinSenseFingerprint(trackId)
        db.deleteTwinSenseAudioAnalysis(trackId)
    }
    fun cachedAnalysis(fingerprint:String)=db.analysis(fingerprint)
    fun saveTwinSenseAudioAnalysis(trackId:String,fingerprint:String,profileJson:String,size:Long,mime:String) {
        db.deleteTwinSenseAudioAnalysis(trackId)
        db.saveAnalysis(fingerprint,profileJson,size,mime)
    }
    fun saveClapMoodProfile(
        track: MusicTrack,
        profileVersion: String,
        scores: Map<String, Float>,
        embedding: FloatArray,
        audioModelVersion: String = profileVersion
    ) {
        require(scores.values.all { it.isFinite() && it in 0f..1f }) { "CLAP2 returned invalid mood scores." }
        val contentHash=track.contentHash.orEmpty()
        val payload=JSONObject().put("trackId",track.id).put("sourceSize",track.sizeBytes)
            .put("sourceModifiedAt",track.modifiedAt).put("contentHash",contentHash).put("modelVersion",profileVersion)
            .put("analyzedAt",System.currentTimeMillis()).put("scores",JSONObject().apply { scores.forEach { (key,value) -> put(key,value.toDouble()) } })
        db.saveClapProfile(
            "clap:${track.id}:${track.sizeBytes}:${track.modifiedAt}:$contentHash:${track.mimeType}:$profileVersion",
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
        val key="clap:${track.id}:${track.sizeBytes}:${track.modifiedAt}:${track.contentHash.orEmpty()}:${track.mimeType}:$modelVersion"
        val raw=db.analysis(key) ?: return null
        return runCatching {
            val root=JSONObject(raw);val scores=root.getJSONObject("scores")
            ClapMoodProfile(track.id,root.getLong("sourceSize"),root.getLong("sourceModifiedAt"),
                root.getString("modelVersion"),root.getLong("analyzedAt"),
                scores.keys().asSequence().associateWith { scores.getDouble(it).toFloat() })
        }.getOrNull()
    }
    fun clearClapMoodProfile(trackId:String) {
        db.deleteAnalysisForTrack(trackId)
    }

    private class MutableScanResult {
        var visited=0;var imported=0;var updated=0;var skipped=0;var unavailable=0
        val errors=mutableListOf<LibraryScanError>()
        fun add(r:LibraryScanResult) { visited+=r.visited;imported+=r.imported;updated+=r.updated;skipped+=r.skipped;unavailable+=r.unavailable;errors+=r.errors }
        fun result()=LibraryScanResult(visited,imported,updated,skipped,unavailable,errors)
    }
    companion object {
        private val holder = ContextScopedSingleton { MusicLibraryRepository(it) }
        fun getInstance(context: Context): MusicLibraryRepository = holder.get(context)

        private val AUDIO_EXTENSIONS=setOf("mp3","m4a","m4b","aac","flac","wav","ogg","opus","wma","aiff","aif","alac","ape","mka","ac3","eac3","caf","3gp","3gpp","3g2","amr","au","snd","mp2","mpa","mpeg","mpg","tta","wv","tak","dsf","dff")
    }
}


/** 2-4 files are read at once: enough to overlap storage and CPU work without starving a low-end phone. */
private fun importParallelism():Int = (Runtime.getRuntime().availableProcessors() / 2).coerceIn(2, 4)

/** Forwards import progress at most a few times per second; the final update is always sent. */
private class ScanProgressThrottle(
    private val sink:(LibraryScanProgress)->Unit,
    private val minIntervalMs:Long = 250L
) {
    private var last = 0L
    @Synchronized fun publish(progress:LibraryScanProgress,force:Boolean = false) {
        val now = android.os.SystemClock.elapsedRealtime()
        if (force || now - last >= minIntervalMs) {
            last = now
            sink(progress)
        }
    }
}
