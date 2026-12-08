package digital.anchorstudio.soundprint

import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.MutableStateFlow
import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

enum class HistoryEventType { PLAY, SKIP, LISTEN }
data class LibraryHistoryEvent(val id:Long,val trackId:String,val type:HistoryEventType,val timestamp:Long,val positionMs:Long,val durationMs:Long,val syncId:String?=null,val ownerUserId:String?=null,val synced:Boolean=true)
data class LibraryListeningStats(val trackId:String,val plays:Int,val skips:Int,val lastPlayedAt:Long?,val totalListenedMs:Long)
data class ManagedPlaylist(val id:String,val name:String,val trackIds:List<String>,val createdAt:Long,val updatedAt:Long)
data class RecycleBinEntry(val track:MusicTrack,val removedAt:Long,val reason:String) {
    val expiresAt:Long get()=removedAt+RECYCLE_BIN_RETENTION_MS
}
data class LibraryAlbum(val id:String,val name:String,val artist:String,val tracks:List<MusicTrack>,val artworkUri:String?,val durationMs:Long)
data class LibraryArtist(val name:String,val tracks:List<MusicTrack>,val albums:Int)
data class LibraryCategory(val name:String,val tracks:List<MusicTrack>)
data class AudioRuleProfile(val energy:Double?=null,val tempo:Double?=null,val moodLabel:String?=null,val hasLyrics:Boolean?=null,val moodLabels:Set<String> = emptySet(),val moodIds:Set<String> = emptySet())
 
private val CLAP_LEGACY_MOOD_LABELS = mapOf(
    "rainy_night_drive" to setOf("late-night", "driving"),
    "3_am_overthinking" to setOf("late-night", "sad", "melancholy"),
    "midnight_city_neon" to setOf("late-night", "driving", "upbeat"),
    "afterhours_lounge" to setOf("late-night", "chill"),
    "highway_cruise" to setOf("driving", "upbeat"),
    "windows_down_sunset" to setOf("driving", "happy", "upbeat"),
    "main_character_walk" to setOf("confident", "upbeat"),
    "villain_arc" to setOf("intense", "angry"),
    "gym_beast_mode" to setOf("workout", "upbeat"),
    "pre_game_hype" to setOf("party", "upbeat"),
    "unstoppable" to setOf("confident", "upbeat"),
    "boss_mode" to setOf("confident"),
    "sunday_morning_coffee" to setOf("chill", "peaceful"),
    "golden_hour" to setOf("chill", "dreamy", "nostalgic"),
    "cloud_nine" to setOf("dreamy", "happy", "chill"),
    "lo_fi_chill" to setOf("chill", "focus"),
    "cozy_rainy_window" to setOf("chill", "peaceful"),
    "beach_and_poolside" to setOf("chill", "happy", "upbeat"),
    "deep_focus" to setOf("focus", "instrumental"),
    "code_and_grind" to setOf("focus", "instrumental"),
    "pure_instrumental" to setOf("instrumental"),
    "classical_and_piano" to setOf("instrumental", "focus", "peaceful"),
    "ambient_drift" to setOf("instrumental", "dreamy", "peaceful", "sleep"),
    "sleep_and_wind_down" to setOf("sleep", "peaceful"),
    "heartbreak_ballad" to setOf("sad", "melancholy", "romantic"),
    "nostalgic_throwback" to setOf("nostalgic", "melancholy"),
    "sad_and_rainy" to setOf("sad", "melancholy"),
    "euphoric_rush" to setOf("upbeat", "happy", "party"),
    "bittersweet" to setOf("melancholy", "nostalgic"),
    "dark_and_broody" to setOf("intense", "melancholy", "late-night"),
    "late_night_randb" to setOf("late-night", "romantic", "chill"),
    "afro_and_amapiano_groove" to setOf("party", "upbeat", "happy"),
    "club_and_festival" to setOf("party", "upbeat", "intense"),
    "feel_good_singalong" to setOf("happy", "upbeat", "party"),
    "acoustic_unplugged" to setOf("chill", "peaceful"),
    "heavy_and_aggressive" to setOf("intense", "angry"),
    "workout" to setOf("workout"),
    "driving" to setOf("driving"),
    "chill" to setOf("chill"),
    "focus" to setOf("focus"),
    "party" to setOf("party"),
    "upbeat" to setOf("upbeat"),
    "happy" to setOf("happy"),
    "sad" to setOf("sad"),
    "romantic" to setOf("romantic"),
    "sleep" to setOf("sleep"),
    "late-night" to setOf("late-night"),
    "angry" to setOf("angry"),
    "dreamy" to setOf("dreamy"),
    "peaceful" to setOf("peaceful"),
    "melancholy" to setOf("melancholy"),
    "confident" to setOf("confident"),
    "nostalgic" to setOf("nostalgic"),
    "intense" to setOf("intense"),
    "instrumental" to setOf("instrumental")
)

private val CLAP_VIBE_ENERGY = mapOf(
    "rainy_night_drive" to .34, "3_am_overthinking" to .16, "midnight_city_neon" to .65,
    "afterhours_lounge" to .32, "highway_cruise" to .78, "windows_down_sunset" to .72,
    "main_character_walk" to .72, "villain_arc" to .85, "gym_beast_mode" to .97,
    "pre_game_hype" to .98, "unstoppable" to .92, "boss_mode" to .64,
    "sunday_morning_coffee" to .20, "golden_hour" to .40, "cloud_nine" to .55,
    "lo_fi_chill" to .26, "cozy_rainy_window" to .15, "beach_and_poolside" to .72,
    "deep_focus" to .25, "code_and_grind" to .62, "pure_instrumental" to .50,
    "classical_and_piano" to .32, "ambient_drift" to .08, "sleep_and_wind_down" to .03,
    "heartbreak_ballad" to .16, "nostalgic_throwback" to .42, "sad_and_rainy" to .12,
    "euphoric_rush" to .97, "bittersweet" to .38, "dark_and_broody" to .58,
    "late_night_randb" to .38, "afro_and_amapiano_groove" to .82, "club_and_festival" to .98,
    "feel_good_singalong" to .82, "acoustic_unplugged" to .32, "heavy_and_aggressive" to .99
)

private val LEGACY_MOOD_ENERGY = mapOf(
    "workout" to .95, "upbeat" to .78, "chill" to .25, "focus" to .30, "sleep" to .05,
    "driving" to .65, "party" to .95, "happy" to .75, "sad" to .15, "romantic" to .35,
    "late-night" to .20, "angry" to .95, "dreamy" to .20, "peaceful" to .10,
    "melancholy" to .15, "confident" to .75, "nostalgic" to .35, "intense" to .95,
    "instrumental" to .35
)

internal fun legacyMoodLabelsForClapVibe(vibeId: String): Set<String> =
    CLAP_LEGACY_MOOD_LABELS[vibeId].orEmpty()

/**
 * The single matching contract shared by Discover and Find by Mood.
 * A manual correction overrides model scores; legacy mood aliases aggregate all
 * qualifying CLAP2 vibe scores mapped to that category.
 */
internal fun clapMoodMatchScore(
    profile: ClapMoodProfile?,
    correction: String?,
    selectedMoodId: String
): Float? {
    if (correction != null) {
        return when {
            correction == selectedMoodId -> 1f
            SoundprintMood.entries.none { it.id == selectedMoodId } &&
                legacyMoodLabelsForClapVibe(correction).contains(selectedMoodId) -> 1f
            else -> null
        }
    }
    val exactMood = SoundprintMood.entries.firstOrNull { it.id == selectedMoodId }
    if (exactMood != null) {
        return profile?.similarity(exactMood)
            ?.takeIf { it.isFinite() && it >= CLAP_MOOD_CONFIDENCE_THRESHOLD }
    }
    return profile?.scores?.asSequence()
        ?.filter { (vibeId, _) -> legacyMoodLabelsForClapVibe(vibeId).contains(selectedMoodId) }
        ?.map { (_, storedScore) -> (storedScore * 2f - 1f).coerceIn(-1f, 1f) }
        ?.filter { it.isFinite() && it >= CLAP_MOOD_CONFIDENCE_THRESHOLD }
        ?.maxOrNull()
}

enum class SmartField { PLAY_COUNT,LAST_PLAYED_DAYS_AGO,NEVER_PLAYED,SKIP_COUNT,USUAL_HOUR,DATE_ADDED,GENRE,ARTIST,ALBUM,FOLDER,YEAR,DURATION,FAVORITE,HAS_LYRICS,MOOD_LABEL,ENERGY,TEMPO }
enum class SmartOperator { EQ,NEQ,CONTAINS,NOT_CONTAINS,GT,GTE,LT,LTE }
enum class SmartJoin { AND,OR }
enum class SmartSortField { TITLE,ARTIST,ALBUM,PLAY_COUNT,LAST_PLAYED_DAYS_AGO,SKIP_COUNT,DURATION,DATE_ADDED,TEMPO,ENERGY }
data class SmartCondition(val id:String=UUID.randomUUID().toString(),val field:SmartField,val operator:SmartOperator,val value:String)
data class SmartConditionGroup(val id:String=UUID.randomUUID().toString(),val join:SmartJoin=SmartJoin.AND,val conditions:List<SmartCondition>)
data class NativeSmartPlaylist(
    val id:String=UUID.randomUUID().toString(),val name:String,val groupsJoin:SmartJoin=SmartJoin.AND,
    val groups:List<SmartConditionGroup>,val sortField:SmartSortField=SmartSortField.PLAY_COUNT,
    val ascending:Boolean=false,val limit:Int?=null,val preset:Boolean=false
)
data class SmartPlaylistContext(
    val tracks:List<MusicTrack>,val stats:Map<String,LibraryListeningStats>,
    val history:List<LibraryHistoryEvent> = emptyList(),
    val audioProfiles:Map<String,AudioRuleProfile> = emptyMap(),val now:Long=System.currentTimeMillis()
)

private const val RECYCLE_BIN_RETENTION_MS=30L*24L*60L*60L*1000L

private class LibraryManagementDatabase(context:Context):SQLiteOpenHelper(context.applicationContext,"soundprint_library_management.db",null,2) {
    private val backupTables = listOf(
        "history_events", "managed_playlists", "managed_playlist_tracks", "smart_playlists", "recycle_bin"
    )

    init { setWriteAheadLoggingEnabled(true) }

    override fun onCreate(db:SQLiteDatabase) {
        db.execSQL("CREATE TABLE history_events(id INTEGER PRIMARY KEY AUTOINCREMENT,track_id TEXT NOT NULL,event_type TEXT NOT NULL,timestamp INTEGER NOT NULL,position_ms INTEGER NOT NULL DEFAULT 0,duration_ms INTEGER NOT NULL DEFAULT 0,sync_id TEXT,owner_user_id TEXT,synced INTEGER NOT NULL DEFAULT 1)")
        db.execSQL("CREATE UNIQUE INDEX history_sync_id_idx ON history_events(sync_id) WHERE sync_id IS NOT NULL")
        db.execSQL("CREATE INDEX history_owner_sync_idx ON history_events(owner_user_id,synced)")
        db.execSQL("CREATE INDEX history_track_time_idx ON history_events(track_id,timestamp DESC)")
        db.execSQL("CREATE INDEX history_time_idx ON history_events(timestamp DESC)")
        db.execSQL("CREATE TABLE managed_playlists(id TEXT PRIMARY KEY,name TEXT NOT NULL,created_at INTEGER NOT NULL,updated_at INTEGER NOT NULL)")
        db.execSQL("CREATE TABLE managed_playlist_tracks(playlist_id TEXT NOT NULL,track_id TEXT NOT NULL,position INTEGER NOT NULL,PRIMARY KEY(playlist_id,track_id))")
        db.execSQL("CREATE INDEX managed_playlist_order_idx ON managed_playlist_tracks(playlist_id,position)")
        db.execSQL("CREATE TABLE smart_playlists(id TEXT PRIMARY KEY,name TEXT NOT NULL,definition_json TEXT NOT NULL,preset INTEGER NOT NULL DEFAULT 0,created_at INTEGER NOT NULL,updated_at INTEGER NOT NULL)")
        db.execSQL("CREATE TABLE recycle_bin(track_id TEXT PRIMARY KEY,removed_at INTEGER NOT NULL,reason TEXT NOT NULL)")
        db.execSQL("CREATE INDEX recycle_bin_time_idx ON recycle_bin(removed_at DESC)")
    }
    override fun onUpgrade(db:SQLiteDatabase,oldVersion:Int,newVersion:Int) {
        if (oldVersion < 2) {
            db.execSQL("ALTER TABLE history_events ADD COLUMN sync_id TEXT")
            db.execSQL("ALTER TABLE history_events ADD COLUMN owner_user_id TEXT")
            db.execSQL("ALTER TABLE history_events ADD COLUMN synced INTEGER NOT NULL DEFAULT 1")
            db.execSQL("CREATE UNIQUE INDEX history_sync_id_idx ON history_events(sync_id) WHERE sync_id IS NOT NULL")
            db.execSQL("CREATE INDEX history_owner_sync_idx ON history_events(owner_user_id,synced)")
        }
    }

    fun addHistory(trackId:String,type:HistoryEventType,positionMs:Long,durationMs:Long,timestamp:Long=System.currentTimeMillis(),ownerUserId:String?=null):String {
        val syncId=UUID.randomUUID().toString()
        writableDatabase.insertOrThrow("history_events",null,ContentValues().apply {
            put("track_id",trackId);put("event_type",type.name);put("timestamp",timestamp)
            put("position_ms",positionMs.coerceAtLeast(0));put("duration_ms",durationMs.coerceAtLeast(0))
            put("sync_id",syncId);put("owner_user_id",ownerUserId);put("synced",if(ownerUserId==null) 1 else 0)
        })
        return syncId
    }
    private fun readHistoryRow(c:android.database.Cursor)=LibraryHistoryEvent(
        c.getLong(c.getColumnIndexOrThrow("id")),c.getString(c.getColumnIndexOrThrow("track_id")),
        HistoryEventType.valueOf(c.getString(c.getColumnIndexOrThrow("event_type"))),
        c.getLong(c.getColumnIndexOrThrow("timestamp")),c.getLong(c.getColumnIndexOrThrow("position_ms")),
        c.getLong(c.getColumnIndexOrThrow("duration_ms")),c.getString(c.getColumnIndexOrThrow("sync_id")),
        c.getString(c.getColumnIndexOrThrow("owner_user_id")),c.getInt(c.getColumnIndexOrThrow("synced"))!=0
    )
    fun pendingHistory(userId:String,limit:Int=500):List<LibraryHistoryEvent> =
        readableDatabase.rawQuery("SELECT * FROM history_events WHERE owner_user_id=? AND synced=0 ORDER BY timestamp,id LIMIT ?",arrayOf(userId,limit.coerceIn(1,1000).toString())).use { c -> buildList { while(c.moveToNext()) add(readHistoryRow(c)) } }
    fun markHistorySynced(syncIds:List<String>) {
        if(syncIds.isEmpty()) return
        val db=writableDatabase;db.beginTransaction()
        try { syncIds.chunked(400).forEach { batch -> db.execSQL("UPDATE history_events SET synced=1 WHERE sync_id IN (${batch.joinToString(",") { "?" }})",batch.toTypedArray()) };db.setTransactionSuccessful() }
        finally { db.endTransaction() }
    }
    fun mergeRemoteHistory(event:LibraryHistoryEvent) {
        val syncId=event.syncId ?: return
        writableDatabase.insertWithOnConflict("history_events",null,ContentValues().apply {
            put("track_id",event.trackId);put("event_type",event.type.name);put("timestamp",event.timestamp)
            put("position_ms",event.positionMs.coerceAtLeast(0));put("duration_ms",event.durationMs.coerceAtLeast(0))
            put("sync_id",syncId);put("owner_user_id",event.ownerUserId);put("synced",1)
        },SQLiteDatabase.CONFLICT_IGNORE)
    }
    fun history(limit:Int=100,trackId:String?=null):List<LibraryHistoryEvent> {
        val sql=if(trackId==null) "SELECT * FROM history_events ORDER BY timestamp DESC,id DESC LIMIT ?" else "SELECT * FROM history_events WHERE track_id=? ORDER BY timestamp DESC,id DESC LIMIT ?"
        val args=if(trackId==null) arrayOf(limit.coerceIn(1,10000).toString()) else arrayOf(trackId,limit.coerceIn(1,10000).toString())
        return readableDatabase.rawQuery(sql,args).use { c -> buildList { while(c.moveToNext()) add(readHistoryRow(c)) } }
    }
    /** Whole history, oldest first, for recaps (history() is capped at 10,000 rows). */
    fun allHistory():List<LibraryHistoryEvent> =
        readableDatabase.rawQuery("SELECT * FROM history_events ORDER BY timestamp ASC,id ASC",null).use { c -> buildList { while(c.moveToNext()) add(readHistoryRow(c)) } }
    fun stats():Map<String,LibraryListeningStats> {
        val result=linkedMapOf<String,LibraryListeningStats>()
        readableDatabase.rawQuery("""SELECT track_id,SUM(CASE WHEN event_type='PLAY' THEN 1 ELSE 0 END),
            SUM(CASE WHEN event_type='SKIP' THEN 1 ELSE 0 END),
            MAX(CASE WHEN event_type='PLAY' THEN timestamp ELSE NULL END),
            SUM(CASE WHEN event_type='LISTEN' THEN position_ms ELSE 0 END)
            FROM history_events GROUP BY track_id""",null).use { c ->
            while(c.moveToNext()) { val id=c.getString(0);result[id]=LibraryListeningStats(id,c.getInt(1),c.getInt(2),if(c.isNull(3)) null else c.getLong(3),c.getLong(4)) }
        }
        return result
    }
    fun clearHistory() { writableDatabase.delete("history_events",null,null) }
    fun clearAllLibraryData() {
        val db=writableDatabase;db.beginTransaction()
        try {
            db.delete("managed_playlist_tracks",null,null)
            db.delete("managed_playlists",null,null)
            db.delete("smart_playlists",null,null)
            db.delete("history_events",null,null)
            db.delete("recycle_bin",null,null)
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }
    fun removeTrackReferences(trackId:String) {
        val db=writableDatabase;db.beginTransaction()
        try {
            db.delete("history_events","track_id=?",arrayOf(trackId))
            db.delete("managed_playlist_tracks","track_id=?",arrayOf(trackId))
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }

    fun createPlaylist(name:String,ids:List<String>):String {
        require(name.isNotBlank()) { "Playlist name cannot be empty." }
        val id=UUID.randomUUID().toString();val now=System.currentTimeMillis();val db=writableDatabase;db.beginTransaction()
        try {
            db.insertOrThrow("managed_playlists",null,ContentValues().apply { put("id",id);put("name",name.trim());put("created_at",now);put("updated_at",now) })
            insertPlaylistTracks(db,id,ids.distinct());db.setTransactionSuccessful()
        } finally { db.endTransaction() }
        return id
    }
    private fun insertPlaylistTracks(db:SQLiteDatabase,id:String,ids:List<String>) {
        ids.forEachIndexed { index,trackId -> db.insertWithOnConflict("managed_playlist_tracks",null,ContentValues().apply {
            put("playlist_id",id);put("track_id",trackId);put("position",index)
        },SQLiteDatabase.CONFLICT_IGNORE) }
    }
    fun playlists():List<ManagedPlaylist> = readableDatabase.rawQuery("SELECT id,name,created_at,updated_at FROM managed_playlists ORDER BY name COLLATE NOCASE",null).use { c ->
        buildList { while(c.moveToNext()) {
            val id=c.getString(0)
            val ids=readableDatabase.rawQuery("SELECT track_id FROM managed_playlist_tracks WHERE playlist_id=? ORDER BY position",arrayOf(id)).use { q -> buildList { while(q.moveToNext()) add(q.getString(0)) } }
            add(ManagedPlaylist(id,c.getString(1),ids,c.getLong(2),c.getLong(3)))
        } }
    }
    fun renamePlaylist(id:String,name:String) {
        require(name.isNotBlank()) { "Playlist name cannot be empty." }
        check(writableDatabase.update("managed_playlists",ContentValues().apply { put("name",name.trim());put("updated_at",System.currentTimeMillis()) },"id=?",arrayOf(id))==1) { "Playlist not found." }
    }
    fun deletePlaylist(id:String) { val db=writableDatabase;db.beginTransaction();try { db.delete("managed_playlist_tracks","playlist_id=?",arrayOf(id));db.delete("managed_playlists","id=?",arrayOf(id));db.setTransactionSuccessful() } finally { db.endTransaction() } }
    fun addToPlaylist(id:String,trackIds:List<String>) {
        val db=writableDatabase;db.beginTransaction()
        try {
            db.rawQuery("SELECT 1 FROM managed_playlists WHERE id=?",arrayOf(id)).use { check(it.moveToFirst()) { "Playlist not found." } }
            val existing=mutableSetOf<String>()
            db.rawQuery("SELECT track_id FROM managed_playlist_tracks WHERE playlist_id=?",arrayOf(id)).use { c -> while(c.moveToNext()) existing+=c.getString(0) }
            var position=db.rawQuery("SELECT COALESCE(MAX(position),-1)+1 FROM managed_playlist_tracks WHERE playlist_id=?",arrayOf(id)).use { if(it.moveToFirst()) it.getInt(0) else 0 }
            trackIds.distinct().filterNot { it in existing }.forEach { trackId -> db.insertOrThrow("managed_playlist_tracks",null,ContentValues().apply { put("playlist_id",id);put("track_id",trackId);put("position",position++) }) }
            db.execSQL("UPDATE managed_playlists SET updated_at=? WHERE id=?",arrayOf(System.currentTimeMillis(),id));db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }
    fun removeFromPlaylist(id:String,trackId:String) {
        val db=writableDatabase;db.beginTransaction()
        try { db.delete("managed_playlist_tracks","playlist_id=? AND track_id=?",arrayOf(id,trackId));normalizePositions(db,id);db.execSQL("UPDATE managed_playlists SET updated_at=? WHERE id=?",arrayOf(System.currentTimeMillis(),id));db.setTransactionSuccessful() }
        finally { db.endTransaction() }
    }
    /** Atomically move a song into one playlist and out of every other managed playlist. */
    fun moveTrackToPlaylist(id:String,trackId:String) {
        val db=writableDatabase;db.beginTransaction()
        try {
            db.rawQuery("SELECT 1 FROM managed_playlists WHERE id=?",arrayOf(id)).use { check(it.moveToFirst()) { "Playlist not found." } }
            db.delete("managed_playlist_tracks","track_id=? AND playlist_id<>?",arrayOf(trackId,id))
            val exists=db.rawQuery("SELECT 1 FROM managed_playlist_tracks WHERE playlist_id=? AND track_id=?",arrayOf(id,trackId)).use { it.moveToFirst() }
            if(!exists) {
                val position=db.rawQuery("SELECT COALESCE(MAX(position),-1)+1 FROM managed_playlist_tracks WHERE playlist_id=?",arrayOf(id)).use { if(it.moveToFirst()) it.getInt(0) else 0 }
                db.insertOrThrow("managed_playlist_tracks",null,ContentValues().apply { put("playlist_id",id);put("track_id",trackId);put("position",position) })
            }
            db.execSQL("UPDATE managed_playlists SET updated_at=? WHERE id=?",arrayOf(System.currentTimeMillis(),id))
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }
    fun reorderPlaylist(id:String,from:Int,to:Int) {
        val db=writableDatabase;db.beginTransaction()
        try {
            val ids=mutableListOf<String>();db.rawQuery("SELECT track_id FROM managed_playlist_tracks WHERE playlist_id=? ORDER BY position",arrayOf(id)).use { c -> while(c.moveToNext()) ids+=c.getString(0) }
            require(from in ids.indices && to in ids.indices) { "Playlist position is out of range." }
            val moved=ids.removeAt(from);ids.add(to,moved);db.delete("managed_playlist_tracks","playlist_id=?",arrayOf(id));insertPlaylistTracks(db,id,ids)
            db.execSQL("UPDATE managed_playlists SET updated_at=? WHERE id=?",arrayOf(System.currentTimeMillis(),id));db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }
    private fun normalizePositions(db:SQLiteDatabase,id:String) {
        val ids=mutableListOf<String>();db.rawQuery("SELECT track_id FROM managed_playlist_tracks WHERE playlist_id=? ORDER BY position",arrayOf(id)).use { c -> while(c.moveToNext()) ids+=c.getString(0) }
        db.delete("managed_playlist_tracks","playlist_id=?",arrayOf(id));insertPlaylistTracks(db,id,ids)
    }

    fun saveSmartPlaylist(playlist:NativeSmartPlaylist) {
        require(playlist.name.isNotBlank() && playlist.groups.isNotEmpty()) { "A smart playlist needs a name and at least one group." }
        require(playlist.groups.all { it.conditions.isNotEmpty() && it.conditions.all { c -> c.value.isNotBlank() } }) { "Every smart playlist condition needs a value." }
        val now=System.currentTimeMillis()
        writableDatabase.insertWithOnConflict("smart_playlists",null,ContentValues().apply {
            put("id",playlist.id);put("name",playlist.name.trim());put("definition_json",playlist.toJson().toString());put("preset",if(playlist.preset) 1 else 0);put("created_at",now);put("updated_at",now)
        },SQLiteDatabase.CONFLICT_REPLACE)
    }
    fun smartPlaylists():List<NativeSmartPlaylist> = readableDatabase.rawQuery("SELECT definition_json FROM smart_playlists ORDER BY name COLLATE NOCASE",null).use { c ->
        buildList {
            while (c.moveToNext()) {
                // A corrupt or partially-written definition must not abort loading every
                // saved smart playlist; skip the bad row instead of throwing.
                runCatching { JSONObject(c.getString(0)) }
                    .getOrNull()
                    ?.let { smartPlaylistFromJson(it) }
                    ?.let { add(it) }
            }
        }
    }
    fun deleteSmartPlaylist(id:String) { writableDatabase.delete("smart_playlists","id=? AND preset=0",arrayOf(id)) }

    fun exportBackupTables():JSONObject = JSONObject().apply {
        backupTables.forEach { table ->
            val rows = JSONArray()
            readableDatabase.rawQuery("SELECT * FROM $table", null).use { cursor ->
                while (cursor.moveToNext()) {
                    val row = JSONObject()
                    cursor.columnNames.forEachIndexed { index, name ->
                        val value: Any? = when (cursor.getType(index)) {
                            android.database.Cursor.FIELD_TYPE_NULL -> JSONObject.NULL
                            android.database.Cursor.FIELD_TYPE_INTEGER -> cursor.getLong(index)
                            android.database.Cursor.FIELD_TYPE_FLOAT -> cursor.getDouble(index)
                            else -> cursor.getString(index)
                        }
                        row.put(name, value ?: JSONObject.NULL)
                    }
                    rows.put(row)
                }
            }
            put(table, rows)
        }
    }

    fun restoreBackupTables(tables:JSONObject, replaceExisting:Boolean):Int {
        val db = writableDatabase
        var restored = 0
        db.beginTransaction()
        try {
            if (replaceExisting) backupTables.asReversed().forEach { db.delete(it, null, null) }
            backupTables.forEach { table ->
                val rows = tables.optJSONArray(table) ?: JSONArray()
                val knownColumns = mutableSetOf<String>()
                db.rawQuery("PRAGMA table_info($table)", null).use { cursor ->
                    while (cursor.moveToNext()) knownColumns += cursor.getString(cursor.getColumnIndexOrThrow("name"))
                }
                for (index in 0 until rows.length()) {
                    val row = rows.getJSONObject(index)
                    val values = ContentValues()
                    row.keys().forEach { key ->
                        if (key !in knownColumns) return@forEach
                        when (val value = row.opt(key)) {
                            null, JSONObject.NULL -> values.putNull(key)
                            is Boolean -> values.put(key, if (value) 1 else 0)
                            is Int -> values.put(key, value)
                            is Long -> values.put(key, value)
                            is Double -> values.put(key, value)
                            else -> values.put(key, value.toString())
                        }
                    }
                    check(db.insertWithOnConflict(table, null, values, SQLiteDatabase.CONFLICT_REPLACE) != -1L) {
                        "Could not restore row ${index + 1} from $table."
                    }
                    restored++
                }
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        return restored
    }

    fun addRecycleBinEntry(id:String,reason:String) {
        writableDatabase.insertWithOnConflict("recycle_bin",null,ContentValues().apply { put("track_id",id);put("removed_at",System.currentTimeMillis());put("reason",reason) },SQLiteDatabase.CONFLICT_REPLACE)
    }
    fun recycleBin():List<Triple<String,Long,String>> = readableDatabase.rawQuery("SELECT track_id,removed_at,reason FROM recycle_bin ORDER BY removed_at DESC",null).use { c ->
        buildList { while(c.moveToNext()) add(Triple(c.getString(0),c.getLong(1),c.getString(2))) }
    }
    fun removeRecycleBinEntry(id:String) { writableDatabase.delete("recycle_bin","track_id=?",arrayOf(id)) }
    fun clearRecycleBin() { writableDatabase.delete("recycle_bin",null,null) }
    fun purgeRecycleBin(cutoff:Long):List<String> {
        val ids=mutableListOf<String>();val db=writableDatabase;db.beginTransaction()
        try { db.rawQuery("SELECT track_id FROM recycle_bin WHERE removed_at<=?",arrayOf(cutoff.toString())).use { c -> while(c.moveToNext()) ids+=c.getString(0) };ids.forEach { db.delete("recycle_bin","track_id=?",arrayOf(it)) };db.setTransactionSuccessful() }
        finally { db.endTransaction() }
        return ids
    }
}

private fun NativeSmartPlaylist.toJson()=JSONObject().apply {
    put("id",id);put("name",name);put("groupsJoin",groupsJoin.name);put("sortField",sortField.name);put("ascending",ascending);put("limit",limit ?: JSONObject.NULL);put("preset",preset)
    put("groups",JSONArray().apply { groups.forEach { group -> put(JSONObject().apply {
        put("id",group.id);put("join",group.join.name);put("conditions",JSONArray().apply { group.conditions.forEach { c -> put(JSONObject().apply {
            put("id",c.id);put("field",c.field.name);put("operator",c.operator.name);put("value",c.value)
        }) } })
    }) } })
}
/**
 * Parses a saved smart-playlist definition without ever throwing on corrupt input.
 * Every enum and required field is validated individually: an invalid condition is
 * dropped, an invalid group is dropped, and a playlist missing its id/name or all
 * valid groups is skipped entirely. This keeps a hand-edited backup, a partial write,
 * or enum version skew from crashing smart-playlist loading.
 */
private fun smartPlaylistFromJson(json: JSONObject): NativeSmartPlaylist? {
    val id = json.optString("id") ?: return null
    if (id.isBlank()) return null
    val name = json.optString("name") ?: return null
    if (name.isBlank()) return null
    val groupsJoin = safeEnumValueOf(SmartJoin::class.java, json.optString("groupsJoin", "AND")) ?: SmartJoin.AND
    val sortField = safeEnumValueOf(SmartSortField::class.java, json.optString("sortField", "PLAY_COUNT")) ?: SmartSortField.PLAY_COUNT

    val groupArray = json.optJSONArray("groups") ?: JSONArray()
    val groups = mutableListOf<SmartConditionGroup>()
    for (i in 0 until groupArray.length()) {
        val group = runCatching { groupArray.getJSONObject(i) }.getOrNull() ?: continue
        val conditionsArray = group.optJSONArray("conditions") ?: JSONArray()
        val conditions = mutableListOf<SmartCondition>()
        for (j in 0 until conditionsArray.length()) {
            val c = runCatching { conditionsArray.getJSONObject(j) }.getOrNull() ?: continue
            val field = safeEnumValueOf(SmartField::class.java, c.optString("field")) ?: continue
            val operator = safeEnumValueOf(SmartOperator::class.java, c.optString("operator")) ?: continue
            val value = c.optString("value") ?: continue
            if (value.isBlank()) continue
            val conditionId = c.optString("id", UUID.randomUUID().toString()).takeIf { it.isNotBlank() } ?: UUID.randomUUID().toString()
            conditions += SmartCondition(conditionId, field, operator, value)
        }
        if (conditions.isEmpty()) continue
        val join = safeEnumValueOf(SmartJoin::class.java, group.optString("join", "AND")) ?: SmartJoin.AND
        val groupId = group.optString("id", UUID.randomUUID().toString()).takeIf { it.isNotBlank() } ?: UUID.randomUUID().toString()
        groups += SmartConditionGroup(groupId, join, conditions)
    }
    if (groups.isEmpty()) return null

    return NativeSmartPlaylist(
        id = id, name = name.trim(), groupsJoin = groupsJoin, groups = groups,
        sortField = sortField, ascending = json.optBoolean("ascending", false),
        limit = if (json.isNull("limit")) null else json.optInt("limit").takeIf { it > 0 },
        preset = json.optBoolean("preset", false)
    )
}

/** Safely parses an enum value, returning null instead of throwing on unknown input. */
private fun <T : Enum<T>> safeEnumValueOf(enumClass: Class<T>, value: String): T? =
    runCatching { Enum.valueOf(enumClass, value) }.getOrNull()

/** Complete native library-management logic. UI screens consume this API; this class has no Compose dependency. */
class MusicLibraryManager(context:Context) {
    private val appContext=context.applicationContext
    private val repository=MusicLibraryRepository.getInstance(appContext)
    private val state=LibraryManagementDatabase(appContext)
    private val clapPreferences=appContext.getSharedPreferences("soundprint_clap_scan",Context.MODE_PRIVATE)
    private val accountPreferences=appContext.getSharedPreferences("soundprint_account_security",Context.MODE_PRIVATE)
    private fun activeStatsUserId():String?=accountPreferences.getString("listening_stats_sync_user_id",null)?.takeIf { it.isNotBlank() }

    fun allSongs(query:String="",sort:TrackSort=TrackSort.TITLE,ascending:Boolean=true)=repository.tracks(query,sort,ascending)
    fun recentlyPlayed(limit:Int=50)=repository.recentlyPlayed(limit)
    fun song(id:String)=repository.track(id)
    suspend fun ensureArtwork(id:String):MusicTrack? {
        val previousArtwork = repository.track(id)?.artworkUri
        val loaded = repository.ensureArtwork(id)
        if (loaded?.artworkUri != previousArtwork) notifyArtworkChanged()
        return loaded
    }
    // Bumped whenever artwork is added or removed in bulk, so players showing a song that is already
    // playing can reload its cover immediately instead of waiting for the next track.
    private val artworkRevisionState=MutableStateFlow(0)
    val artworkRevision:StateFlow<Int> = artworkRevisionState.asStateFlow()
    private val metadataRevisionState=MutableStateFlow(0)
    val metadataRevision:StateFlow<Int> = metadataRevisionState.asStateFlow()
    private fun notifyMetadataChanged() { metadataRevisionState.value = metadataRevisionState.value + 1 }
    suspend fun setCustomArtworkEnabled(enabled:Boolean):Int {
        val changed=repository.setCustomArtworkEnabled(enabled)
        artworkRevisionState.value=artworkRevisionState.value+1
        return changed
    }
    fun notifyArtworkChanged() { artworkRevisionState.value=artworkRevisionState.value+1 }
    fun saveClapMoodProfile(track:MusicTrack,scores:Map<String,Float>,embedding:FloatArray) =
        repository.saveClapMoodProfile(track,CLAP_PROFILE_VERSION,scores,embedding)
    fun clapMoodProfile(track:MusicTrack):ClapMoodProfile? =
        repository.clapMoodProfile(track,CLAP_PROFILE_VERSION)
    fun clapAudioEmbedding(track:MusicTrack):FloatArray? =
        repository.clapAudioEmbedding(track,CLAP_MODEL_VERSION)
    fun clapAudioEmbeddings():Map<String,FloatArray> =
        repository.clapAudioEmbeddings(CLAP_MODEL_VERSION)
    fun forEachClapAudioEmbedding(action:(MusicTrack,FloatArray)->Unit):Int =
        repository.forEachClapAudioEmbedding(CLAP_MODEL_VERSION,action)
    fun clearClapMoodProfile(trackId:String) = repository.clearClapMoodProfile(trackId)
    fun clapMoodProfiles(tracks:List<MusicTrack> = repository.tracks()):Map<String,ClapMoodProfile> =
        tracks.mapNotNull { track -> repository.clapMoodProfile(track,CLAP_PROFILE_VERSION)?.let { track.id to it } }.toMap()
    fun clapAudioRuleProfiles(tracks:List<MusicTrack> = repository.tracks()):Map<String,AudioRuleProfile> {
        val result = clapMoodProfiles(tracks).mapValues { (_, profile) ->
            // CLAP2 stores every credible new-vibe similarity in (cosine + 1) / 2
            // form. Convert back to cosine before applying overlapping legacy mood labels.
            val scored = profile.scores.mapNotNull { (vibeId, storedScore) ->
                val similarity = (storedScore * 2f - 1f).coerceIn(-1f, 1f)
                val energyWeight = CLAP_VIBE_ENERGY[vibeId] ?: LEGACY_MOOD_ENERGY[vibeId]
                if (energyWeight == null || similarity < CLAP_MOOD_CONFIDENCE_THRESHOLD) null
                else Triple(vibeId, similarity, energyWeight)
            }
            val total = scored.sumOf { it.second.toDouble() }
            val energy = if (total > 1e-9) {
                scored.sumOf { it.second.toDouble() * it.third } / total * 100.0
            } else null
            val labels = scored.flatMap { (vibeId, _, _) ->
                CLAP_LEGACY_MOOD_LABELS[vibeId].orEmpty()
            }.toSet()
            val moodIds = scored.map { it.first }.toSet()
            val primaryVibe = scored.maxByOrNull { it.second }?.first
            val primaryLabel = primaryVibe?.let { CLAP_LEGACY_MOOD_LABELS[it]?.firstOrNull() ?: it }
            AudioRuleProfile(energy = energy, moodLabel = primaryLabel, moodLabels = labels, moodIds = moodIds)
        }.toMutableMap()

        val corrections = runCatching {
            val raw = clapPreferences.getString("mood_corrections", null) ?: return@runCatching emptyMap()
            val json = JSONObject(raw)
            json.keys().asSequence().associateWith { json.getString(it) }
        }.getOrDefault(emptyMap())
        corrections.forEach { (trackId, moodId) ->
            val labels = CLAP_LEGACY_MOOD_LABELS[moodId] ?: setOf(moodId)
            val energy = CLAP_VIBE_ENERGY[moodId] ?: LEGACY_MOOD_ENERGY[moodId]
            result[trackId] = AudioRuleProfile(
                energy = energy?.times(100.0),
                moodLabel = labels.firstOrNull() ?: moodId,
                moodLabels = labels,
                moodIds = setOf(moodId)
            )
        }
        return result
    }

    /**
     * Builds one consistent library snapshot for Smart Playlists. The same track list
     * is used to read CLAP profiles, avoiding a second whole-library query and keeping
     * mood IDs, legacy aliases, and track rows in sync for this evaluation pass.
     */
    fun smartPlaylistContext(tracks:List<MusicTrack> = repository.tracks()):SmartPlaylistContext {
        val historyEnabled = SoundprintListeningPreferences.historyEnabled(appContext)
        return SmartPlaylistContext(
            tracks = tracks,
            stats = listeningStats(),
            history = if (historyEnabled) listeningEvents(10000) else emptyList(),
            audioProfiles = clapAudioRuleProfiles(tracks)
        )
    }

    fun updateSongMetadata(id:String,title:String,artist:String,album:String,genre:String,year:Int?=null) {
        val current=repository.track(id) ?: throw IllegalArgumentException("Song not found.")
        repository.updateTrack(current.copy(
            title = title.trim(),
            artist = artist.trim(),
            album = album.trim(),
            genre = genre.trim(),
            year = year?.takeIf { it in 1000..2100 } ?: current.year
        ))
        notifyMetadataChanged()
    }

    private fun hasVerifiedProArtworkAccess(): Boolean =
        SoundprintProGate.hasVerifiedProAccess() &&
            appContext.getSharedPreferences("soundprint_playback_options", Context.MODE_PRIVATE)
                .getBoolean("pro_artwork_entitled", false)

    /** Save the complete editable tag set used by the shared song-info panel. */
    fun updateSongMetadata(updated:MusicTrack, updateTrackNumber:Boolean=false) {
        val current=repository.track(updated.id) ?: throw IllegalArgumentException("Song not found.")
        require(updated.title.isNotBlank()) { "A song title is required." }
        val artworkChanged = current.artworkUri != updated.artworkUri
        require(!artworkChanged || updated.artworkUri.isNullOrBlank() || hasVerifiedProArtworkAccess()) {
            "Custom artwork requires an active Pro plan."
        }
        repository.updateTrack(updated.copy(
            uri=current.uri,
            id=current.id,
            year=updated.year.takeIf { it in 1000..2100 } ?: 0,
            durationMs=current.durationMs,
            trackNumber=if (updateTrackNumber) updated.trackNumber else current.trackNumber,
            discNumber=current.discNumber,
            mimeType=current.mimeType,
            sizeBytes=current.sizeBytes,
            modifiedAt=current.modifiedAt,
            folder=current.folder,
            addedAt=current.addedAt,
            isFavorite=current.isFavorite,
            playCount=current.playCount,
            lastPlayedAt=current.lastPlayedAt,
            bitrate=current.bitrate,
            sampleRate=current.sampleRate,
            channelCount=current.channelCount,
            encoding=current.encoding,
            contentHash=current.contentHash,
            duplicateOf=current.duplicateOf,
            sourceUri=current.sourceUri,
            isAvailable=current.isAvailable,
            fileName=current.fileName
        ))
        if (artworkChanged) notifyArtworkChanged()
        notifyMetadataChanged()
    }
    /** Refresh file identity data after Audio Tag Editor rewrites the tag container. */
    fun addTaggedCopyToLibrary(track: MusicTrack) {
        require(track.uri.isNotBlank()) { "The saved copy has no file location." }
        require(repository.tracks().none { it.uri == track.uri }) { "This audio copy is already in your Soundprint library." }
        repository.upsert(track)
        notifyMetadataChanged()
    }
    fun updateAudioTagFileStats(id:String, sizeBytes:Long) {
        val current = repository.track(id) ?: return
        repository.updateTrack(current.copy(
            sizeBytes = sizeBytes.coerceAtLeast(0L),
            modifiedAt = System.currentTimeMillis(),
            contentHash = null
        ))
        notifyMetadataChanged()
    }

    fun updateSongsMetadata(ids:List<String>,title:String?=null,artist:String?=null,album:String?=null,genre:String?=null):Int =
        repository.updateSongsMetadata(ids,title,artist,album,genre)

    fun albums():List<LibraryAlbum> {
        // First isolate releases by album title. Within a release, Album Artist is the
        // canonical identity when present. If only one explicit Album Artist exists,
        // tracks with missing Album Artist tags inherit it (common on featured tracks).
        // If the release has no Album Artist tags, keep the track-artist fallback so
        // unrelated albums that happen to share a title are never merged.
        val byAlbum=repository.tracks().groupBy {
            it.album.trim().ifBlank { "Unknown album" }.lowercase(java.util.Locale.ROOT)
        }
        return byAlbum.values.flatMap { albumTracks ->
            val explicitArtists=albumTracks.map { it.albumArtist.trim() }
                .filter { it.isNotBlank() }
                .distinctBy { it.lowercase(java.util.Locale.ROOT) }
            val groups=albumTracks.groupBy { track ->
                val explicit=track.albumArtist.trim()
                when {
                    explicit.isNotBlank() -> explicit.lowercase(java.util.Locale.ROOT)
                    explicitArtists.size==1 -> explicitArtists.single().lowercase(java.util.Locale.ROOT)
                    else -> track.artist.trim().ifBlank { "Unknown artist" }.lowercase(java.util.Locale.ROOT)
                }
            }
            groups.values.map { group ->
                val ordered=group.sortedWith(
                    compareBy<MusicTrack> { if(it.discNumber>0) it.discNumber else Int.MAX_VALUE }
                        .thenBy { if(it.trackNumber>0) it.trackNumber else Int.MAX_VALUE }
                        .thenBy { it.title.lowercase(java.util.Locale.ROOT) }
                )
                val first=ordered.first()
                val displayArtist=first.albumArtist.trim().ifBlank {
                    if(explicitArtists.size==1) explicitArtists.single()
                    else first.artist.trim().ifBlank { "Unknown artist" }
                }
                val displayAlbum=first.album.trim().ifBlank { "Unknown album" }
                val id=displayAlbum.lowercase(java.util.Locale.ROOT)+"::"+displayArtist.lowercase(java.util.Locale.ROOT)
                LibraryAlbum(id,displayAlbum,displayArtist,ordered,ordered.firstNotNullOfOrNull { it.artworkUri },ordered.sumOf { it.durationMs })
            }
        }.sortedWith(compareBy<LibraryAlbum> { it.name.lowercase() }.thenBy { it.artist.lowercase() })
    }
    fun albumTracks(albumId:String)=albums().firstOrNull { it.id==albumId }?.tracks.orEmpty()
    fun artists():List<LibraryArtist> = repository.tracks().groupBy { it.artist.trim().ifBlank { "Unknown artist" } }
        .map { (name,tracks) -> LibraryArtist(name,tracks.sortedBy { it.title.lowercase() },tracks.map { it.album.lowercase() }.distinct().size) }.sortedBy { it.name.lowercase() }
    fun artistTracks(artist:String)=repository.tracks().filter { it.artist.equals(artist,true)||it.albumArtist.equals(artist,true) }
        .sortedWith(compareBy<MusicTrack> { it.album.lowercase() }.thenBy { it.discNumber }.thenBy { it.trackNumber })
    fun genres()=categories { it.genre }
    fun genreTracks(genre:String)=repository.tracks().filter { it.genre.equals(genre,true) }.sortedBy { it.title.lowercase() }
    fun folders()=categories { it.folder }
    fun folderTracks(folder:String)=repository.tracks().filter { it.folder==folder }.sortedBy { it.title.lowercase() }
    private fun categories(key:(MusicTrack)->String):List<LibraryCategory> = repository.tracks().groupBy { key(it).trim().ifBlank { "Unknown" } }
        .map { (name,tracks) -> LibraryCategory(name,tracks.sortedBy { it.title.lowercase() }) }.sortedBy { it.name.lowercase() }

    fun favorites()=repository.favorites()
    fun isFavorite(id:String)=repository.track(id)?.isFavorite==true
    fun toggleFavorite(id:String)=repository.toggleFavorite(id)

    private fun recordHistory(id:String,type:HistoryEventType,positionMs:Long,durationMs:Long) {
        if (!SoundprintListeningPreferences.historyEnabled(appContext)) return
        val owner=activeStatsUserId()
        state.addHistory(id,type,positionMs,durationMs,ownerUserId=owner)
        if(owner!=null) runCatching { ListeningStatsSync.enqueue(appContext,owner) }
    }
    fun recordPlay(id:String,positionMs:Long,durationMs:Long) {
        require(repository.track(id)!=null) { "Song not found." }
        if (!SoundprintListeningPreferences.historyEnabled(appContext)) return
        repository.markPlayed(id)
        recordHistory(id,HistoryEventType.PLAY,positionMs,durationMs)
    }
    fun recordSkip(id:String,positionMs:Long,durationMs:Long) {
        require(repository.track(id)!=null) { "Song not found." }
        recordHistory(id,HistoryEventType.SKIP,positionMs,durationMs)
    }
    fun recordListeningTime(id:String,listenedMs:Long,durationMs:Long) {
        if(listenedMs<=0L || !SoundprintListeningPreferences.historyEnabled(appContext)) return
        require(repository.track(id)!=null) { "Song not found." }
        recordHistory(id,HistoryEventType.LISTEN,listenedMs.coerceAtMost(durationMs.takeIf { it>0L } ?: listenedMs),durationMs)
    }
    fun pendingListeningEvents(userId:String,limit:Int=500)=state.pendingHistory(userId,limit)
    fun markListeningEventsSynced(syncIds:List<String>)=state.markHistorySynced(syncIds)
    fun mergeRemoteListeningEvent(event:LibraryHistoryEvent)=state.mergeRemoteHistory(event)
    fun listeningHistory(limit:Int=100):List<Pair<LibraryHistoryEvent,MusicTrack?>> = state.history(limit).map { it to repository.track(it.trackId) }.filter { it.second!=null }
    fun trackHistory(id:String,limit:Int=100)=state.history(limit,id)
    fun listeningStats()=state.stats()
    fun listeningEvents(limit:Int=10000)=state.history(limit.coerceIn(1,10000))
    fun allListeningEvents():List<LibraryHistoryEvent> = state.allHistory()
    fun clearListeningHistory() {
        val owner=activeStatsUserId()
        state.clearHistory();repository.tracks().forEach { repository.resetPlayStats(it.id) }
        if(owner!=null) {
            accountPreferences.edit().putBoolean("listening_stats_clear_cloud_$owner",true).apply()
            runCatching { ListeningStatsSync.enqueue(appContext,owner) }
        }
    }
    fun clearAllLibraryData() {
        repository.clearLibrary()
        state.clearAllLibraryData()
    }

    fun writeBackup(output:java.io.OutputStream) = repository.writeBackup(output, state.exportBackupTables())

    fun restoreBackup(input:java.io.InputStream, replaceExisting:Boolean=false):Int {
        val bytes = readLibraryBackup(input)
        val root = JSONObject(bytes.toString(Charsets.UTF_8))
        val restoredLibrary = repository.restoreBackup(root, replaceExisting)
        val restoredManagement = state.restoreBackupTables(root.optJSONObject("managementTables") ?: JSONObject(), replaceExisting)
        return restoredLibrary + restoredManagement
    }

    fun createPlaylist(name:String,trackIds:List<String> = emptyList()):String {
        require(trackIds.distinct().all { repository.track(it)!=null }) { "A selected song no longer exists in the library." }
        return state.createPlaylist(name,trackIds)
    }
    fun playlists()=state.playlists()
    fun renamePlaylist(id:String,name:String)=state.renamePlaylist(id,name)
    fun deletePlaylist(id:String)=state.deletePlaylist(id)
    fun addToPlaylist(id:String,trackIds:List<String>) {
        require(trackIds.all { repository.track(it)!=null }) { "A selected song no longer exists in the library." };state.addToPlaylist(id,trackIds)
    }
    fun removeFromPlaylist(id:String,trackId:String)=state.removeFromPlaylist(id,trackId)
    fun moveTrackToPlaylist(id:String,trackId:String) {
        require(repository.track(trackId)!=null) { "Song not found." }
        state.moveTrackToPlaylist(id,trackId)
    }
    fun reorderPlaylist(id:String,from:Int,to:Int)=state.reorderPlaylist(id,from,to)
    fun playlistTracks(id:String):List<MusicTrack> {
        val ids=state.playlists().firstOrNull { it.id==id }?.trackIds ?: return emptyList()
        val byId=repository.tracks().associateBy { it.id };return ids.mapNotNull { byId[it] }
    }

    fun saveSmartPlaylist(playlist:NativeSmartPlaylist)=state.saveSmartPlaylist(playlist)
    fun smartPlaylists()=nativeSmartPlaylistPresets()+state.smartPlaylists().filterNot { saved -> nativeSmartPlaylistPresets().any { it.id==saved.id } }
    fun deleteSmartPlaylist(id:String)=state.deleteSmartPlaylist(id)
    fun evaluateSmartPlaylist(id:String,profiles:Map<String,AudioRuleProfile> = emptyMap()):List<MusicTrack> {
        if (!SoundprintListeningPreferences.automaticPlaylistsEnabled(appContext)) return emptyList()
        val playlist=smartPlaylists().firstOrNull { it.id==id } ?: return emptyList()
        val snapshot = smartPlaylistContext()
        val context = if (profiles.isEmpty()) snapshot else snapshot.copy(audioProfiles = snapshot.audioProfiles + profiles)
        return evaluateNativeSmartPlaylist(playlist,context)
    }

    fun saveTwinSenseFingerprint(fingerprint:TwinSenseFingerprint)=repository.saveTwinSenseFingerprint(fingerprint)
    fun twinSenseFingerprint(trackId:String,size:Long,modifiedAt:Long)=repository.twinSenseFingerprint(trackId,size,modifiedAt)
    fun deleteTwinSenseFingerprint(trackId:String)=repository.deleteTwinSenseFingerprint(trackId)
    fun cachedTwinSenseAnalysis(key:String)=repository.cachedAnalysis(key)
    fun saveTwinSenseAnalysis(trackId:String,key:String,profileJson:String,size:Long,mime:String)=
        repository.saveTwinSenseAudioAnalysis(trackId,key,profileJson,size,mime)

    /**
     * Older TwinSense builds mirrored trash metadata into a second SQLite database.
     * Import those records once into the library database, which is now the single source
     * of truth for the hidden track and its Recycle Bin entry.
     */
    private fun migrateLegacyRecycleBinEntries() {
        state.recycleBin().forEach { (id,removedAt,reason) ->
            if (repository.track(id) != null) repository.ensureTwinSenseTrashEntry(id,removedAt,reason)
            state.removeRecycleBinEntry(id)
        }
    }

    fun moveToRecycleBin(id:String,reason:String="user") {
        require(repository.track(id)!=null) { "Song not found." }
        repository.moveToTwinSenseTrash(id,reason)
    }
    fun recycleBin():List<RecycleBinEntry> {
        migrateLegacyRecycleBinEntries()
        purgeExpiredRecycleBin()
        return repository.twinSenseTrashRecords().mapNotNull { (id,removed,reason) ->
            repository.track(id)?.let { RecycleBinEntry(it,removed,reason) }
        }
    }
    fun restoreFromRecycleBin(id:String) {
        migrateLegacyRecycleBinEntries()
        check(repository.twinSenseTrashRecords().any { it.first==id }) { "Recycle Bin item not found." }
        repository.restoreFromTwinSenseTrash(id)
        state.removeRecycleBinEntry(id)
    }
    /** Removes Soundprint's record only. The original audio file in Android storage is untouched. */
    fun permanentlyRemoveFromLibrary(id:String) {
        state.removeRecycleBinEntry(id)
        state.removeTrackReferences(id)
        repository.removeTrackRecord(id)
    }
    fun emptyRecycleBin() {
        migrateLegacyRecycleBinEntries()
        val removed=repository.emptyTwinSenseTrash()
        removed.forEach { state.removeTrackReferences(it) }
        state.clearRecycleBin()
    }
    fun purgeExpiredRecycleBin(now:Long=System.currentTimeMillis()):Int {
        migrateLegacyRecycleBinEntries()
        val expired=repository.purgeExpiredTwinSenseTrash(now-RECYCLE_BIN_RETENTION_MS)
        expired.forEach { state.removeTrackReferences(it) }
        state.clearRecycleBin()
        return expired.size
    }
    fun searchSongs(query:String,favoritesOnly:Boolean=false,sort:TrackSort=TrackSort.TITLE,ascending:Boolean=true)=
        repository.tracks(query,sort,ascending).filter { !favoritesOnly||it.isFavorite }

    companion object {
        private val holder = ContextScopedSingleton { MusicLibraryManager(it) }
        fun getInstance(context: Context): MusicLibraryManager = holder.get(context)
    }
}

fun evaluateNativeSmartPlaylist(playlist:NativeSmartPlaylist,context:SmartPlaylistContext):List<MusicTrack> {
    if(playlist.groups.isEmpty()||playlist.groups.any { it.conditions.isEmpty()||it.conditions.any { c -> c.value.isBlank() } }) return emptyList()
    val usualHours=context.history.filter { it.type==HistoryEventType.PLAY }.groupBy { it.trackId }.mapValues { (_,events) ->
        events.groupingBy { java.util.Calendar.getInstance().apply { timeInMillis=it.timestamp }.get(java.util.Calendar.HOUR_OF_DAY) }.eachCount().maxByOrNull { it.value }?.key ?: -1
    }
    fun value(track:MusicTrack,field:SmartField):Any? {
        val stats=context.stats[track.id];val profile=context.audioProfiles[track.id]
        return when(field) {
            SmartField.PLAY_COUNT -> stats?.plays ?: track.playCount
            SmartField.LAST_PLAYED_DAYS_AGO -> stats?.lastPlayedAt?.let { ((context.now-it)/86400000L).toInt() } ?: 999999
            SmartField.NEVER_PLAYED -> (stats?.plays ?: track.playCount)==0
            SmartField.SKIP_COUNT -> stats?.skips ?: 0
            SmartField.USUAL_HOUR -> usualHours[track.id] ?: -1
            SmartField.DATE_ADDED -> ((context.now-track.addedAt)/86400000L).toInt()
            SmartField.GENRE -> track.genre
            SmartField.ARTIST -> track.artist
            SmartField.ALBUM -> track.album
            SmartField.FOLDER -> track.folder
            SmartField.YEAR -> track.year
            SmartField.DURATION -> track.durationMs/1000.0
            SmartField.FAVORITE -> track.isFavorite
            SmartField.HAS_LYRICS -> profile?.hasLyrics
            SmartField.MOOD_LABEL -> profile?.let { (it.moodLabels + it.moodIds + listOfNotNull(it.moodLabel)).distinct() }.orEmpty()
            SmartField.ENERGY -> profile?.energy ?: 0.0
            SmartField.TEMPO -> profile?.tempo
        }
    }
    fun matches(actual:Any?,condition:SmartCondition):Boolean {
        if (actual == null) return false
        val expected=condition.value.trim()
        if (actual is Iterable<*>) {
            val values = actual.filterNotNull().map { it.toString() }
            return when (condition.operator) {
                SmartOperator.EQ -> values.any { it.equals(expected, true) }
                SmartOperator.NEQ -> values.none { it.equals(expected, true) }
                SmartOperator.CONTAINS -> values.any { it.contains(expected, true) }
                SmartOperator.NOT_CONTAINS -> values.none { it.contains(expected, true) }
                else -> false
            }
        }
        val numeric=expected.toDoubleOrNull()
        return when(condition.operator) {
            SmartOperator.EQ -> if(actual is Number) numeric!=null&&actual.toDouble()==numeric else actual.toString().equals(expected,true)
            SmartOperator.NEQ -> if(actual is Number) numeric==null||actual.toDouble()!=numeric else !actual.toString().equals(expected,true)
            SmartOperator.CONTAINS -> actual.toString().contains(expected,true)
            SmartOperator.NOT_CONTAINS -> !actual.toString().contains(expected,true)
            SmartOperator.GT -> actual is Number&&numeric!=null&&actual.toDouble()>numeric
            SmartOperator.GTE -> actual is Number&&numeric!=null&&actual.toDouble()>=numeric
            SmartOperator.LT -> actual is Number&&numeric!=null&&actual.toDouble()<numeric
            SmartOperator.LTE -> actual is Number&&numeric!=null&&actual.toDouble()<=numeric
        }
    }
    val filtered=context.tracks.filter { track ->
        val groups=playlist.groups.map { group ->
            val outcomes=group.conditions.map { matches(value(track,it.field),it) }
            if(group.join==SmartJoin.AND) outcomes.all { it } else outcomes.any { it }
        }
        if(playlist.groupsJoin==SmartJoin.AND) groups.all { it } else groups.any { it }
    }
    fun sortValue(track:MusicTrack):Any {
        val stats=context.stats[track.id];val profile=context.audioProfiles[track.id]
        return when(playlist.sortField) {
            SmartSortField.TITLE -> track.title
            SmartSortField.ARTIST -> track.artist
            SmartSortField.ALBUM -> track.album
            SmartSortField.PLAY_COUNT -> stats?.plays ?: track.playCount
            SmartSortField.LAST_PLAYED_DAYS_AGO -> stats?.lastPlayedAt?.let { context.now-it } ?: Long.MAX_VALUE
            SmartSortField.SKIP_COUNT -> stats?.skips ?: 0
            SmartSortField.DURATION -> track.durationMs
            SmartSortField.DATE_ADDED -> track.addedAt
            SmartSortField.TEMPO -> profile?.tempo ?: 0.0
            SmartSortField.ENERGY -> profile?.energy ?: 0.0
        }
    }
    val sorted=filtered.sortedWith { a,b ->
        val left=sortValue(a);val right=sortValue(b)
        val result=if(left is Number&&right is Number) left.toDouble().compareTo(right.toDouble()) else left.toString().compareTo(right.toString(),true)
        if(playlist.ascending) result else -result
    }
    return playlist.limit?.takeIf { it>0 }?.let { sorted.take(it) } ?: sorted
}

fun nativeSmartPlaylistPresets():List<NativeSmartPlaylist> = listOf(
    NativeSmartPlaylist(id="preset-night-drive",name="Night drive",preset=true,groupsJoin=SmartJoin.OR,groups=listOf(SmartConditionGroup(join=SmartJoin.OR,conditions=listOf(
        SmartCondition(field=SmartField.MOOD_LABEL,operator=SmartOperator.EQ,value="late-night"),
        SmartCondition(field=SmartField.MOOD_LABEL,operator=SmartOperator.EQ,value="chill")
    ))),sortField=SmartSortField.LAST_PLAYED_DAYS_AGO,ascending=true,limit=40),
    NativeSmartPlaylist(id="preset-workout",name="Workout",preset=true,groups=listOf(SmartConditionGroup(join=SmartJoin.OR,conditions=listOf(
        SmartCondition(field=SmartField.MOOD_LABEL,operator=SmartOperator.EQ,value="workout"),
        SmartCondition(field=SmartField.MOOD_LABEL,operator=SmartOperator.EQ,value="intense"),
        SmartCondition(field=SmartField.MOOD_LABEL,operator=SmartOperator.EQ,value="party"),
        SmartCondition(field=SmartField.MOOD_LABEL,operator=SmartOperator.EQ,value="upbeat")
    ))),sortField=SmartSortField.ENERGY,ascending=false,limit=60),
    NativeSmartPlaylist(id="preset-rediscover",name="Rediscover",preset=true,groups=listOf(SmartConditionGroup(conditions=listOf(
        SmartCondition(field=SmartField.PLAY_COUNT,operator=SmartOperator.LTE,value="2")
    ))),sortField=SmartSortField.LAST_PLAYED_DAYS_AGO,ascending=false,limit=50),
    NativeSmartPlaylist(id="preset-fresh",name="Fresh",preset=true,groups=listOf(SmartConditionGroup(conditions=listOf(
        SmartCondition(field=SmartField.DATE_ADDED,operator=SmartOperator.LTE,value="30")
    ))),sortField=SmartSortField.DATE_ADDED,ascending=false,limit=50),
    NativeSmartPlaylist(id="preset-heavy-rotation",name="Heavy rotation",preset=true,groups=listOf(SmartConditionGroup(conditions=listOf(
        SmartCondition(field=SmartField.PLAY_COUNT,operator=SmartOperator.GTE,value="5")
    ))),sortField=SmartSortField.PLAY_COUNT,ascending=false,limit=50)
)
