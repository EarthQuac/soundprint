package digital.anchorstudio.soundprint

import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.MutableStateFlow
import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import androidx.core.database.sqlite.transaction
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
    "work_out" to setOf("workout", "upbeat"),
    "feel_good" to setOf("happy", "upbeat"),
    "energize" to setOf("party", "upbeat"),
    "wind_down" to setOf("chill", "peaceful"),
    "focus" to setOf("focus"),
    "sleep" to setOf("sleep", "peaceful"),
    "morning_run" to setOf("workout", "upbeat"),
    "after_work" to setOf("chill", "peaceful"),
    "rainy_night_drive" to setOf("late-night", "driving"),
    "night_walking" to setOf("late-night", "driving"),
    "road_trip" to setOf("driving", "upbeat"),
    "studying" to setOf("focus"),
    "winding_down" to setOf("chill", "peaceful"),
    "sad_melancholy" to setOf("sad", "melancholy"),
    "workout" to setOf("workout"),
    "driving" to setOf("driving"),
    "chill" to setOf("chill"),
    "party" to setOf("party", "upbeat"),
    "hype" to setOf("intense", "confident"),
    "upbeat" to setOf("upbeat"),
    "happy" to setOf("happy"),
    "sad" to setOf("sad"),
    "romantic" to setOf("romantic"),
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
    "work_out" to .96, "feel_good" to .75, "energize" to .95,
    "romantic" to .35, "focus" to .28, "sleep" to .05,
    "morning_run" to .84, "after_work" to .38, "rainy_night_drive" to .24,
    "night_walking" to .48, "road_trip" to .78, "hype" to .98,
    "studying" to .24, "winding_down" to .22,
    "peaceful" to .12, "sad_melancholy" to .14, "party" to .94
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
    if (selectedMoodId == "instrumental") return clapInstrumentalScore(profile)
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

private class LibraryManagementDatabase(context:Context):SQLiteOpenHelper(context.applicationContext,"soundprint_library_management.db",null,4) {
    private val backupTables = listOf(
        "history_events", "managed_playlists", "managed_playlist_tracks", "smart_playlists", "recycle_bin",
        "rediscovery_sessions", "rediscovery_session_tracks", "rediscovery_daily_state", "rediscovery_meta"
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
        createRediscoverySchema(db)
        createHistoryIndexes(db)
    }
    override fun onUpgrade(db:SQLiteDatabase,oldVersion:Int,newVersion:Int) {
        if (oldVersion < 2) {
            db.execSQL("ALTER TABLE history_events ADD COLUMN sync_id TEXT")
            db.execSQL("ALTER TABLE history_events ADD COLUMN owner_user_id TEXT")
            db.execSQL("ALTER TABLE history_events ADD COLUMN synced INTEGER NOT NULL DEFAULT 1")
            db.execSQL("CREATE UNIQUE INDEX history_sync_id_idx ON history_events(sync_id) WHERE sync_id IS NOT NULL")
            db.execSQL("CREATE INDEX history_owner_sync_idx ON history_events(owner_user_id,synced)")
        }
        if (oldVersion < 3) createRediscoverySchema(db)
        if (oldVersion < 4) createHistoryIndexes(db)
    }

    private fun createHistoryIndexes(db:SQLiteDatabase) {
        db.execSQL("CREATE INDEX IF NOT EXISTS history_routine_idx ON history_events(track_id,timestamp,id) WHERE event_type='LISTEN'")
        db.execSQL("CREATE INDEX IF NOT EXISTS history_page_idx ON history_events(timestamp DESC,id DESC)")
        db.execSQL("CREATE INDEX IF NOT EXISTS managed_membership_idx ON managed_playlist_tracks(track_id)")
        db.execSQL("CREATE INDEX IF NOT EXISTS rediscovery_track_idx ON rediscovery_session_tracks(track_id)")
    }

    private fun createRediscoverySchema(db:SQLiteDatabase) {
        db.execSQL("""CREATE TABLE IF NOT EXISTS rediscovery_sessions(
            id TEXT PRIMARY KEY, track_ids_json TEXT NOT NULL, mood_labels_json TEXT NOT NULL,
            created_at INTEGER NOT NULL, shown_at INTEGER, started_at INTEGER,
            completed_at INTEGER, dismissed_at INTEGER, preview_mode INTEGER NOT NULL DEFAULT 0)""")
        db.execSQL("CREATE INDEX IF NOT EXISTS rediscovery_sessions_created_idx ON rediscovery_sessions(created_at DESC)")
        db.execSQL("""CREATE TABLE IF NOT EXISTS rediscovery_session_tracks(
            session_id TEXT NOT NULL, track_id TEXT NOT NULL, listened_ms INTEGER NOT NULL DEFAULT 0,
            counted INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(session_id,track_id))""")
        db.execSQL("""CREATE TABLE IF NOT EXISTS rediscovery_daily_state(
            day_key TEXT PRIMARY KEY, session_id TEXT NOT NULL, shown_at INTEGER NOT NULL, dismissed_at INTEGER)""")
        db.execSQL("CREATE TABLE IF NOT EXISTS rediscovery_meta(meta_key TEXT PRIMARY KEY, meta_value INTEGER NOT NULL)")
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
    fun pendingHistory(userId:String,limit:Int=SoundprintLimits.BATCH_SIZE):List<LibraryHistoryEvent> =
        readableDatabase.rawQuery("SELECT * FROM history_events WHERE owner_user_id=? AND synced=0 ORDER BY timestamp,id LIMIT ?",arrayOf(userId,limit.coerceIn(1,SoundprintLimits.MAX_BATCH_SIZE).toString())).use { c -> buildList { while(c.moveToNext()) add(readHistoryRow(c)) } }
    fun markHistorySynced(syncIds:List<String>) {
        if(syncIds.isEmpty()) return
        val db=writableDatabase;db.beginTransaction()
        try { syncIds.asSequence().chunked(SoundprintLimits.BATCH_SIZE).forEach { batch -> db.execSQL("UPDATE history_events SET synced=1 WHERE sync_id IN (${batch.joinToString(",") { "?" }})",batch.toTypedArray()) };db.setTransactionSuccessful() }
        finally { db.endTransaction() }
    }
    fun markHistoryPending(userId:String) {
        writableDatabase.execSQL("UPDATE history_events SET synced=0 WHERE owner_user_id=?",arrayOf(userId))
    }
    fun mergeRemoteHistory(event:LibraryHistoryEvent) = mergeRemoteHistory(listOf(event))
    fun mergeRemoteHistory(events:List<LibraryHistoryEvent>) {
        val valid = events.filter { !it.syncId.isNullOrBlank() }
        if (valid.isEmpty()) return
        val db = writableDatabase
        db.beginTransaction()
        try {
            valid.forEach { event ->
                db.insertWithOnConflict("history_events",null,ContentValues().apply {
                    put("track_id",event.trackId);put("event_type",event.type.name);put("timestamp",event.timestamp)
                    put("position_ms",event.positionMs.coerceAtLeast(0));put("duration_ms",event.durationMs.coerceAtLeast(0))
                    put("sync_id",event.syncId);put("owner_user_id",event.ownerUserId);put("synced",1)
                },SQLiteDatabase.CONFLICT_IGNORE)
            }
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }
    fun historyPage(before: LibraryHistoryEvent?, limit: Int, trackId: String? = null): List<LibraryHistoryEvent> {
        val args = mutableListOf<String>()
        val where = buildString {
            if (trackId != null) {
                append(" AND track_id=?")
                args += trackId
            }
            if (before != null) {
                append(" AND timestamp<=? AND (timestamp<? OR id<?)")
                args += before.timestamp.toString()
                args += before.timestamp.toString()
                args += before.id.toString()
            }
        }
        args += limit.coerceIn(1, SoundprintLimits.MAX_BATCH_SIZE).toString()
        return readableDatabase.rawQuery(
            "SELECT * FROM history_events WHERE 1=1$where ORDER BY timestamp DESC,id DESC LIMIT ?",
            args.toTypedArray()
        ).use { c -> buildList { while(c.moveToNext()) add(readHistoryRow(c)) } }
    }

    /** Rows for just one active song batch, oldest first within each track. */
    fun routineListeningPage(
        trackIds: List<String>, since: Long, until: Long, after: LibraryHistoryEvent?, limit: Int
    ): List<LibraryHistoryEvent> {
        if (trackIds.isEmpty()) return emptyList()
        require(trackIds.size <= SoundprintLimits.MAX_BATCH_SIZE)
        val marks = trackIds.joinToString(",") { "?" }
        val args = trackIds.toMutableList()
        args += since.toString()
        args += until.toString()
        val seek = if (after == null) "" else {
            args += after.trackId
            args += after.trackId
            args += after.timestamp.toString()
            args += after.timestamp.toString()
            args += after.id.toString()
            " AND track_id>=? AND (track_id>? OR timestamp>? OR (timestamp=? AND id>?))"
        }
        args += limit.coerceIn(1, SoundprintLimits.MAX_BATCH_SIZE).toString()
        return readableDatabase.rawQuery(
            """SELECT * FROM history_events
               WHERE event_type='LISTEN' AND track_id IN ($marks)
                 AND timestamp BETWEEN ? AND ?$seek
               ORDER BY track_id,timestamp,id LIMIT ?""",
            args.toTypedArray()
        ).use { c -> buildList { while(c.moveToNext()) add(readHistoryRow(c)) } }
    }

    /** Legacy list consumers can request more than one page without silently losing records. */
    fun history(limit:Int=SoundprintLimits.BATCH_SIZE,trackId:String?=null):List<LibraryHistoryEvent> = buildList {
        var remaining = limit.coerceAtLeast(1)
        var before: LibraryHistoryEvent? = null
        while (remaining > 0) {
            val size = minOf(remaining, SoundprintLimits.BATCH_SIZE)
            val page = historyPage(before, size, trackId)
            addAll(page)
            if (page.size < size) break
            before = page.last()
            remaining -= page.size
        }
    }
    /** Recaps require the complete timeline, oldest first. */
    fun allHistory():List<LibraryHistoryEvent> = history(Int.MAX_VALUE).asReversed()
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
    private fun readRediscoverySession(c:android.database.Cursor):RediscoverySession {
        val trackJson = JSONArray(c.getString(c.getColumnIndexOrThrow("track_ids_json")))
        val moodJson = JSONArray(c.getString(c.getColumnIndexOrThrow("mood_labels_json")))
        val tracks = (0 until trackJson.length()).map { trackJson.getString(it) }
        val moods = (0 until moodJson.length()).map { moodJson.getString(it) }
        fun nullableLong(column:String):Long? {
            val index = c.getColumnIndexOrThrow(column)
            return if (c.isNull(index)) null else c.getLong(index)
        }
        return RediscoverySession(
            id = c.getString(c.getColumnIndexOrThrow("id")),
            trackIds = tracks,
            moodLabels = moods,
            createdAt = c.getLong(c.getColumnIndexOrThrow("created_at")),
            shownAt = nullableLong("shown_at"),
            startedAt = nullableLong("started_at"),
            completedAt = nullableLong("completed_at"),
            dismissedAt = nullableLong("dismissed_at"),
            previewMode = c.getInt(c.getColumnIndexOrThrow("preview_mode")) != 0
        )
    }

    fun rediscoverySession(id:String):RediscoverySession? =
        readableDatabase.rawQuery("SELECT * FROM rediscovery_sessions WHERE id=?",arrayOf(id))
            .use { if (it.moveToFirst()) readRediscoverySession(it) else null }

    fun getOrCreateRediscoverySession(trackIds:List<String>,moodLabels:List<String>,previewMode:Boolean,now:Long):RediscoverySession? {
        val ids = trackIds.distinct()
        val latest = readableDatabase.rawQuery(
            "SELECT * FROM rediscovery_sessions ORDER BY created_at DESC LIMIT 1",null
        ).use { if (it.moveToFirst()) readRediscoverySession(it) else null }
        // A production mix is reusable only until the calendar day it first appeared ends.
        // Unshown sessions may wait for a lucky day; debug preview sessions can be reused freely.
        val latestIsCurrent = latest != null && latest.completedAt == null &&
            (previewMode || latest.shownAt == null || rediscoveryDayKey(latest.shownAt) == rediscoveryDayKey(now))
        if (latest != null && latestIsCurrent && latest.startedAt != null) {
            // Keep an in-progress mix's membership/progress for the rest of its display day,
            // even after its songs acquire recent timestamps.
            return latest
        }
        if (ids.size < SoundprintRediscoveryEngine.MINIMUM_TRACKS) return null
        val encodedIds = JSONArray(ids).toString()
        if (latest != null && latestIsCurrent && latest.trackIds == ids) {
            writableDatabase.update(
                "rediscovery_sessions",
                ContentValues().apply { put("mood_labels_json",JSONArray(moodLabels.distinct()).toString()) },
                "id=?",arrayOf(latest.id)
            )
            return rediscoverySession(latest.id)
        }
        val id = UUID.randomUUID().toString()
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.insertOrThrow("rediscovery_sessions",null,ContentValues().apply {
                put("id",id);put("track_ids_json",encodedIds)
                put("mood_labels_json",JSONArray(moodLabels.distinct()).toString())
                put("created_at",now);put("preview_mode",if(previewMode) 1 else 0)
            })
            ids.forEach { trackId ->
                db.insertOrThrow("rediscovery_session_tracks",null,ContentValues().apply {
                    put("session_id",id);put("track_id",trackId)
                })
            }
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
        return rediscoverySession(id)
    }

    private fun rediscoveryDayKey(now:Long):String =
        java.text.SimpleDateFormat("yyyy-MM-dd",java.util.Locale.ROOT)
            .format(java.util.Date(now))

    private fun rediscoveryLuckyDay(day:String):Boolean =
        java.util.Random(day.hashCode().toLong() * 31L + 7L).nextInt(100) < 35

    /** The mix already on Home today (not dismissed or finished), so it stays all day even if the library changes. */
    fun rediscoverySessionShownToday(now:Long):RediscoverySession? {
        val sessionId = readableDatabase.rawQuery(
            "SELECT session_id FROM rediscovery_daily_state WHERE day_key=? AND dismissed_at IS NULL",
            arrayOf(rediscoveryDayKey(now))
        ).use { if (it.moveToFirst()) it.getString(0) else null } ?: return null
        return rediscoverySession(sessionId)?.takeIf { it.completedAt == null }
    }

    fun markRediscoveryShown(sessionId:String,now:Long,previewMode:Boolean):Boolean {
        val session = rediscoverySession(sessionId) ?: return false
        if (session.completedAt != null) return false
        val day = rediscoveryDayKey(now)
        // The first display day is the session's only production day. Debug builds can preview
        // repeatedly, but persisted preview flags from an older design build never bypass expiry.
        val firstShown = session.shownAt
        if (firstShown != null && !previewMode && rediscoveryDayKey(firstShown) != day) return false
        // A mix that has never been shown only appears on some days, picked pseudo-randomly per
        // calendar day (about one day in three) so it surfaces now and then, not on every launch.
        if (firstShown == null && !previewMode && !rediscoveryLuckyDay(day)) return false
        val db = writableDatabase
        val daily = db.rawQuery(
            "SELECT session_id,dismissed_at FROM rediscovery_daily_state WHERE day_key=?",arrayOf(day)
        ).use { c -> if (c.moveToFirst()) c.getString(0) to (if(c.isNull(1)) null else c.getLong(1)) else null }
        if (daily != null) {
            if (daily.second != null) return false
            return daily.first == sessionId
        }
        db.insertOrThrow("rediscovery_daily_state",null,ContentValues().apply {
            put("day_key",day);put("session_id",sessionId);put("shown_at",now)
        })
        db.update("rediscovery_sessions",ContentValues().apply {
            put("shown_at",now);putNull("dismissed_at")
        },"id=?",arrayOf(sessionId))
        return true
    }

    fun dismissRediscovery(sessionId:String,now:Long) {
        val day = rediscoveryDayKey(now)
        val db = writableDatabase
        db.insertWithOnConflict("rediscovery_daily_state",null,ContentValues().apply {
            put("day_key",day);put("session_id",sessionId);put("shown_at",now);put("dismissed_at",now)
        },SQLiteDatabase.CONFLICT_REPLACE)
        db.update("rediscovery_sessions",ContentValues().apply { put("dismissed_at",now) },"id=?",arrayOf(sessionId))
    }

    fun startRediscovery(sessionId:String,now:Long) {
        writableDatabase.update("rediscovery_sessions",ContentValues().apply {
            put("started_at",now);putNull("dismissed_at")
        },"id=? AND completed_at IS NULL",arrayOf(sessionId))
    }

    fun recordRediscoveryListening(trackId:String,listenedMs:Long,durationMs:Long,now:Long):Boolean {
        if (listenedMs <= 0L) return false
        val db = writableDatabase
        val active = db.rawQuery(
            "SELECT id FROM rediscovery_sessions WHERE started_at IS NOT NULL AND completed_at IS NULL AND dismissed_at IS NULL ORDER BY created_at DESC LIMIT 1",null
        ).use { if (it.moveToFirst()) it.getString(0) else null } ?: return false
        val progress = db.rawQuery(
            "SELECT listened_ms,counted FROM rediscovery_session_tracks WHERE session_id=? AND track_id=?",
            arrayOf(active,trackId)
        ).use { if (it.moveToFirst()) it.getLong(0) to (it.getInt(1) != 0) else null } ?: return false
        if (progress.second) return false
        val totalListened = progress.first + listenedMs
        val threshold = SoundprintRediscoveryEngine.meaningfulListenThreshold(durationMs)
        val counted = totalListened >= threshold
        db.update("rediscovery_session_tracks",ContentValues().apply {
            put("listened_ms",totalListened);put("counted",if(counted) 1 else 0)
        },"session_id=? AND track_id=?",arrayOf(active,trackId))
        if (!counted) return false
        val trackCount = db.rawQuery(
            "SELECT COUNT(*) FROM rediscovery_session_tracks WHERE session_id=?",arrayOf(active)
        ).use { if(it.moveToFirst()) it.getInt(0) else 0 }
        val countedCount = db.rawQuery(
            "SELECT COUNT(*) FROM rediscovery_session_tracks WHERE session_id=? AND counted=1",arrayOf(active)
        ).use { if(it.moveToFirst()) it.getInt(0) else 0 }
        if (countedCount >= SoundprintRediscoveryEngine.completionTarget(trackCount)) {
            db.update("rediscovery_sessions",ContentValues().apply { put("completed_at",now) },"id=?",arrayOf(active))
            return true
        }
        return false
    }

    fun lastLibraryImportAt():Long =
        readableDatabase.rawQuery("SELECT meta_value FROM rediscovery_meta WHERE meta_key='last_library_import_at'",null)
            .use { if(it.moveToFirst()) it.getLong(0) else 0L }

    fun markLibraryImported(now:Long) {
        writableDatabase.insertWithOnConflict("rediscovery_meta",null,ContentValues().apply {
            put("meta_key","last_library_import_at");put("meta_value",now)
        },SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun hasLibraryDataToClear(): Boolean = backupTables.any { table ->
        readableDatabase.rawQuery("SELECT 1 FROM $table LIMIT 1", null).use { it.moveToFirst() }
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
            db.delete("rediscovery_session_tracks",null,null)
            db.delete("rediscovery_sessions",null,null)
            db.delete("rediscovery_daily_state",null,null)
            db.delete("rediscovery_meta",null,null)
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }
    fun removeTrackReferences(trackId:String) = removeTrackReferences(listOf(trackId))
    fun removeTrackReferences(trackIds:List<String>) {
        if (trackIds.isEmpty()) return
        val db=writableDatabase;db.beginTransaction()
        try {
            trackIds.asSequence().chunked(SoundprintLimits.BATCH_SIZE).forEach { batch ->
                val selection = "track_id IN (${batch.joinToString(",") { "?" }})"
                val args = batch.toTypedArray()
                db.delete("history_events",selection,args)
                db.delete("managed_playlist_tracks",selection,args)
                db.delete("rediscovery_session_tracks",selection,args)
            }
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
    fun playlists():List<ManagedPlaylist> {
        data class PlaylistRows(val name:String,val createdAt:Long,val updatedAt:Long,val trackIds:MutableList<String>)
        val grouped=LinkedHashMap<String,PlaylistRows>()
        readableDatabase.rawQuery(
            """SELECT p.id,p.name,p.created_at,p.updated_at,pt.track_id
               FROM managed_playlists p
               LEFT JOIN managed_playlist_tracks pt ON pt.playlist_id=p.id
               ORDER BY p.name COLLATE NOCASE,pt.position""",null
        ).use { cursor ->
            while(cursor.moveToNext()) {
                val id=cursor.getString(0)
                val row=grouped.getOrPut(id) { PlaylistRows(cursor.getString(1),cursor.getLong(2),cursor.getLong(3),mutableListOf()) }
                if(!cursor.isNull(4)) row.trackIds+=cursor.getString(4)
            }
        }
        return grouped.map { (id,row) -> ManagedPlaylist(id,row.name,row.trackIds,row.createdAt,row.updatedAt) }
    }
    fun renamePlaylist(id:String,name:String) {
        require(name.isNotBlank()) { "Playlist name cannot be empty." }
        check(writableDatabase.update("managed_playlists",ContentValues().apply { put("name",name.trim());put("updated_at",System.currentTimeMillis()) },"id=?",arrayOf(id))==1) { "Playlist not found." }
    }
    fun restorePlaylist(playlist:ManagedPlaylist) {
        val db=writableDatabase;db.beginTransaction()
        try {
            db.insertWithOnConflict("managed_playlists",null,ContentValues().apply {
                put("id",playlist.id);put("name",playlist.name);put("created_at",playlist.createdAt);put("updated_at",playlist.updatedAt)
            },SQLiteDatabase.CONFLICT_REPLACE)
            db.delete("managed_playlist_tracks","playlist_id=?",arrayOf(playlist.id))
            insertPlaylistTracks(db,playlist.id,playlist.trackIds)
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }
    fun playlistMemberships(trackId:String):Map<String,Int> =
        readableDatabase.rawQuery("SELECT playlist_id,position FROM managed_playlist_tracks WHERE track_id=?",arrayOf(trackId)).use { c ->
            buildMap { while(c.moveToNext()) put(c.getString(0),c.getInt(1)) }
        }
    fun restorePlaylistMemberships(trackId:String,memberships:Map<String,Int>) {
        val db=writableDatabase;db.beginTransaction()
        try {
            db.delete("managed_playlist_tracks","track_id=?",arrayOf(trackId))
            val existingPlaylists=if(memberships.isEmpty()) emptySet() else {
                memberships.keys.asSequence().chunked(SoundprintLimits.BATCH_SIZE).flatMap { batch ->
                    val placeholders=batch.joinToString(",") { "?" }
                    db.rawQuery("SELECT id FROM managed_playlists WHERE id IN ($placeholders)",batch.toTypedArray()).use { cursor ->
                        buildList { while(cursor.moveToNext()) add(cursor.getString(0)) }
                    }
                }.toSet()
            }
            memberships.forEach { (playlistId,position) ->
                if(playlistId in existingPlaylists) {
                    db.execSQL("UPDATE managed_playlist_tracks SET position=position+1 WHERE playlist_id=? AND position>=?",arrayOf(playlistId,position.coerceAtLeast(0)))
                    db.insertOrThrow("managed_playlist_tracks",null,ContentValues().apply {
                        put("playlist_id",playlistId);put("track_id",trackId);put("position",position.coerceAtLeast(0))
                    })
                }
            }
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }
    fun deletePlaylist(id:String) { val db=writableDatabase;db.beginTransaction();try { db.delete("managed_playlist_tracks","playlist_id=?",arrayOf(id));db.delete("managed_playlists","id=?",arrayOf(id));db.setTransactionSuccessful() } finally { db.endTransaction() } }
    fun addToPlaylist(id:String,trackIds:List<String>): List<String> {
        val db=writableDatabase;db.beginTransaction()
        try {
            db.rawQuery("SELECT 1 FROM managed_playlists WHERE id=?",arrayOf(id)).use { check(it.moveToFirst()) { "Playlist not found." } }
            val existing=mutableSetOf<String>()
            db.rawQuery("SELECT track_id FROM managed_playlist_tracks WHERE playlist_id=?",arrayOf(id)).use { c -> while(c.moveToNext()) existing+=c.getString(0) }
            var position=db.rawQuery("SELECT COALESCE(MAX(position),-1)+1 FROM managed_playlist_tracks WHERE playlist_id=?",arrayOf(id)).use { if(it.moveToFirst()) it.getInt(0) else 0 }
            val added = trackIds.distinct().filterNot { it in existing }
            added.forEach { trackId -> db.insertOrThrow("managed_playlist_tracks",null,ContentValues().apply { put("playlist_id",id);put("track_id",trackId);put("position",position++) }) }
            db.execSQL("UPDATE managed_playlists SET updated_at=? WHERE id=?",arrayOf(System.currentTimeMillis(),id));db.setTransactionSuccessful()
            return added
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

    fun writeBackupTables(writer:java.io.Writer, scope:LibraryBackupScope, recycled:Set<String>) =
        readableDatabase.writeLibraryTables(writer,backupTables,scope,recycled)

    fun restoreBackupTables(tables:JSONObject, replaceExisting:Boolean, internalUndo:Boolean = false):Int {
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
                    if (table == "history_events") {
                        require(row.getString("event_type") in HistoryEventType.entries.map { it.name }) {
                            "Backup contains an invalid history event."
                        }
                        if (!internalUndo) {
                            // A file cannot authorize background uploads for any account.
                            values.put("synced",1)
                        }
                        if (!replaceExisting && !row.isNull("sync_id") && row.getString("sync_id").isNotBlank()) {
                            // Row IDs are local, whereas sync IDs identify the same event across devices.
                            values.remove("id")
                            if (db.insertWithOnConflict(table,null,values,SQLiteDatabase.CONFLICT_IGNORE) != -1L) restored++
                            continue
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
        val ids=mutableListOf<String>()
        val db=writableDatabase
        db.beginTransaction()
        try {
            db.rawQuery("SELECT track_id FROM recycle_bin WHERE removed_at<=?",arrayOf(cutoff.toString())).use { cursor ->
                while(cursor.moveToNext()) ids+=cursor.getString(0)
            }
            db.delete("recycle_bin","removed_at<=?",arrayOf(cutoff.toString()))
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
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
    enumClass.enumConstants?.firstOrNull { it.name == value }

/** Complete native library-management logic. UI screens consume this API; this class has no Compose dependency. */
class MusicLibraryManager(context:Context) {
    private val appContext=context.applicationContext
    private val repository=MusicLibraryRepository.getInstance(appContext)
    private val state=LibraryManagementDatabase(appContext)
    private val clapPreferences=appContext.getSharedPreferences("soundprint_clap_scan",Context.MODE_PRIVATE)
    private val accountPreferences=appContext.getSharedPreferences("soundprint_account_security",Context.MODE_PRIVATE)
    private val rediscoveryRevisionState=MutableStateFlow(0)
    val rediscoveryRevision:StateFlow<Int> = rediscoveryRevisionState.asStateFlow()
    private fun activeStatsUserId():String?=accountPreferences.getString("listening_stats_sync_user_id",null)?.takeIf { it.isNotBlank() }

    fun allSongs(query:String="",sort:TrackSort=TrackSort.TITLE,ascending:Boolean=true)=repository.tracks(query,sort,ascending)
    fun tracksByIds(ids:List<String>) = repository.tracksByIds(ids)
    fun activeTracksByIds(ids:List<String>) = repository.activeTracksByIds(ids)
    fun trackPage(afterId:String? = null, limit:Int = SoundprintLimits.BATCH_SIZE) = repository.trackPage(afterId,limit)
    fun trackCount():Int = repository.count()
    fun recentlyPlayed(limit:Int=50)=repository.recentlyPlayed(limit)
    fun song(id:String)=repository.track(id)
    suspend fun ensureArtwork(id:String):MusicTrack? = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        val previousArtwork = repository.track(id)?.artworkUri
        val loaded = repository.ensureArtwork(id)
        if (loaded?.artworkUri != previousArtwork) notifyArtworkChanged()
        loaded
    }
    // Bumped whenever artwork is added or removed in bulk, so players showing a song that is already
    // playing can reload its cover immediately instead of waiting for the next track.
    private val artworkRevisionState=MutableStateFlow(0)
    val artworkRevision:StateFlow<Int> = artworkRevisionState.asStateFlow()
    private val metadataRevisionState=MutableStateFlow(0)
    val metadataRevision:StateFlow<Int> = metadataRevisionState.asStateFlow()
    private val historyRevisionState=MutableStateFlow(0)
    val historyRevision:StateFlow<Int> = historyRevisionState.asStateFlow()
    private fun notifyMetadataChanged() { metadataRevisionState.value = metadataRevisionState.value + 1 }
    private fun notifyHistoryChanged() { historyRevisionState.value = historyRevisionState.value + 1 }
    private val artworkChangeMutex = kotlinx.coroutines.sync.Mutex()
    // Settings uses the app scope to survive tab changes. Keep the actual owner cancellable
    // and serialize mutations so switching Custom artwork off and on cannot interleave.
    suspend fun setCustomArtworkEnabled(
        enabled: Boolean,
        onProgress: ((LibraryScanProgress) -> Unit)? = null
    ): Int =
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            val changed = artworkChangeMutex.withLock {
                repository.setCustomArtworkEnabled(enabled, ::notifyArtworkChanged, onProgress)
            }
            artworkRevisionState.value=artworkRevisionState.value+1
            changed
        }
    suspend fun migrateBundledArtworkUris():Int =
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            val changed = artworkChangeMutex.withLock { repository.migrateBundledArtworkUris() }
            if (changed > 0) artworkRevisionState.value=artworkRevisionState.value+1
            changed
        }
    suspend fun repairMissingArtwork():Int =
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            val changed = artworkChangeMutex.withLock { repository.repairMissingArtwork() }
            if (changed > 0) artworkRevisionState.value=artworkRevisionState.value+1
            changed
        }
    fun notifyArtworkChanged() { artworkRevisionState.value=artworkRevisionState.value+1 }
    fun notifyLibraryImported(now:Long=System.currentTimeMillis()) {
        state.markLibraryImported(now)
        notifyArtworkChanged()
        notifyMetadataChanged()
    }
    fun lastLibraryImportAt():Long = state.lastLibraryImportAt()
    internal fun getOrCreateRediscoverySession(trackIds:List<String>,moodLabels:List<String>,previewMode:Boolean,now:Long=System.currentTimeMillis()) =
        state.getOrCreateRediscoverySession(trackIds,moodLabels,previewMode,now)
    internal fun rediscoverySession(id:String) = state.rediscoverySession(id)
    fun markRediscoveryShown(id:String,now:Long=System.currentTimeMillis(),previewMode:Boolean=SoundprintRediscoveryEngine.PREVIEW_MODE) =
        state.markRediscoveryShown(id,now,previewMode)
    internal fun rediscoverySessionShownToday(now:Long=System.currentTimeMillis()) = state.rediscoverySessionShownToday(now)
    fun dismissRediscovery(id:String,now:Long=System.currentTimeMillis()) = state.dismissRediscovery(id,now)
    fun startRediscovery(id:String,now:Long=System.currentTimeMillis()) = state.startRediscovery(id,now)
    fun rediscoveryMoodLabels(tracks:List<MusicTrack>):List<String> {
        val corrections = runCatching {
            val raw = clapPreferences.getString("mood_corrections",null) ?: return@runCatching emptyMap()
            val json = JSONObject(raw)
            json.keys().asSequence().associateWith { json.getString(it) }
        }.getOrDefault(emptyMap())
        return tracks.asSequence().chunked(SoundprintLimits.BATCH_SIZE).flatMap { batch ->
            val profiles = clapMoodProfiles(batch)
            batch.mapNotNull { track ->
                val moodId = corrections[track.id] ?: profiles[track.id]?.primaryMood?.id
                SoundprintMood.entries.firstOrNull { it.id == moodId }?.title
            }
        }.distinct().take(4).toList()
    }
    private val clapProfileRevisionState = MutableStateFlow(0)
    internal val clapProfileRevision = clapProfileRevisionState.asStateFlow()

    fun saveClapMoodProfile(track:MusicTrack,scores:Map<String,Float>,embedding:FloatArray, evidence:ClapTrackEvidence? = null) {
        repository.saveClapMoodProfile(track,CLAP_PROFILE_VERSION,scores,embedding,CLAP_MODEL_VERSION,evidence)
        clapProfileRevisionState.update { it + 1 }
    }
    fun clapMoodProfile(track:MusicTrack):ClapMoodProfile? =
        repository.clapMoodProfile(track,CLAP_PROFILE_VERSION)
    fun clapAudioEmbedding(track:MusicTrack):FloatArray? =
        repository.clapAudioEmbedding(track,CLAP_MODEL_VERSION)
    fun clapAudioEmbeddings(tracks:List<MusicTrack>):Map<String,FloatArray> =
        repository.clapAudioEmbeddings(tracks,CLAP_MODEL_VERSION)
    // A pooled vector cannot reconstruct the strongest vocal contrast. Reclassification
    // requires both pieces from a source-matched full-song scan.
    internal fun cachedClapAudio(tracks: List<MusicTrack>): Map<String, Pair<FloatArray, ClapTrackEvidence>> {
        val vectors = clapAudioEmbeddings(tracks)
        if (vectors.isEmpty()) return emptyMap()
        val profiles = repository.clapMoodProfiles(tracks, CLAP_FULL_SONG_PROFILE)
        return buildMap {
            for ((id, vector) in vectors) {
                val evidence = profiles[id]?.evidence ?: continue
                put(id, vector to evidence)
            }
        }
    }
    fun clapAudioEmbeddings():Map<String,FloatArray> =
        repository.clapAudioEmbeddings(CLAP_MODEL_VERSION)
    fun clapAudioEmbeddingTrackIds():Set<String> =
        repository.clapAudioEmbeddingTrackIds(CLAP_MODEL_VERSION)
    fun forEachClapAudioEmbedding(action:(MusicTrack,FloatArray)->Unit):Int =
        repository.forEachClapAudioEmbedding(CLAP_MODEL_VERSION,action)
    fun forEachClapMoodProfile(action:(MusicTrack,ClapMoodProfile)->Unit):Int =
        repository.forEachClapMoodProfile(CLAP_PROFILE_VERSION,action)
    fun clearClapMoodProfile(trackId:String) = clearClapMoodProfiles(listOf(trackId))
    fun clearClapMoodProfiles(trackIds:List<String>) {
        repository.clearClapMoodProfiles(trackIds)
        clapProfileRevisionState.update { it + 1 }
    }
    fun clapMoodProfiles(tracks:List<MusicTrack>):Map<String,ClapMoodProfile> =
        repository.clapMoodProfiles(tracks,CLAP_PROFILE_VERSION)
    fun clapMoodProfiles():Map<String,ClapMoodProfile> = buildMap {
        forEachClapMoodProfile { track, profile -> put(track.id, profile) }
    }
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
            }.toMutableSet()
            if (clapSoundsInstrumental(profile)) labels += "instrumental"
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
                moodLabels = if (result[trackId]?.moodLabels?.contains("instrumental") == true)
                    labels + "instrumental" else labels,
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
        SoundprintProGate.hasVerifiedProAccess() && SoundprintProGate.hasVerifiedArtworkWriteAccess()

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
        require(repository.trackByUri(track.uri) == null) { "This audio copy is already in your Soundprint library." }
        repository.upsert(track)
        notifyMetadataChanged()
        notifyArtworkChanged()
    }
    fun removeTaggedCopyFromLibrary(id: String) {
        state.removeTrackReferences(id)
        repository.removeTrackRecord(id)
        notifyMetadataChanged()
        notifyArtworkChanged()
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

    fun updateSongsMetadata(ids:List<String>,title:String?=null,artist:String?=null,album:String?=null,genre:String?=null):Int {
        val changed = repository.updateSongsMetadata(ids,title,artist,album,genre)
        if (changed > 0) notifyMetadataChanged()
        return changed
    }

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
    fun toggleFavorite(id:String):Boolean {
        val favorite = repository.toggleFavorite(id)
        notifyMetadataChanged()
        return favorite
    }

    private fun recordHistory(id:String,type:HistoryEventType,positionMs:Long,durationMs:Long) {
        if (!SoundprintListeningPreferences.historyEnabled(appContext)) return
        val owner=activeStatsUserId()
        state.addHistory(id,type,positionMs,durationMs,ownerUserId=owner)
        notifyHistoryChanged()
        if(owner!=null) runCatching { ListeningStatsSync.enqueue(appContext,owner) }
    }
    fun recordPlay(id:String,positionMs:Long,durationMs:Long) {
        require(repository.track(id)!=null) { "Song not found." }
        if (!SoundprintListeningPreferences.historyEnabled(appContext)) return
        repository.markPlayed(id)
        notifyMetadataChanged()
        recordHistory(id,HistoryEventType.PLAY,positionMs,durationMs)
    }
    fun recordSkip(id:String,positionMs:Long,durationMs:Long) {
        require(repository.track(id)!=null) { "Song not found." }
        recordHistory(id,HistoryEventType.SKIP,positionMs,durationMs)
    }
    fun recordListeningTime(id:String,listenedMs:Long,durationMs:Long) {
        if(listenedMs<=0L || !SoundprintListeningPreferences.historyEnabled(appContext)) return
        require(repository.track(id)!=null) { "Song not found." }
        val bounded = listenedMs.coerceAtMost(durationMs.takeIf { it>0L } ?: listenedMs)
        recordHistory(id,HistoryEventType.LISTEN,bounded,durationMs)
        if (state.recordRediscoveryListening(id,bounded,durationMs,System.currentTimeMillis())) {
            rediscoveryRevisionState.value = rediscoveryRevisionState.value + 1
        }
    }
    fun pendingListeningEvents(userId:String,limit:Int=SoundprintLimits.BATCH_SIZE)=state.pendingHistory(userId,limit)
    fun markListeningEventsSynced(syncIds:List<String>)=state.markHistorySynced(syncIds)
    fun mergeRemoteListeningEvent(event:LibraryHistoryEvent) = mergeRemoteListeningEvents(listOf(event))
    fun mergeRemoteListeningEvents(events:List<LibraryHistoryEvent>) {
        if (events.isEmpty()) return
        state.mergeRemoteHistory(events)
        notifyHistoryChanged()
    }
    fun listeningHistory(limit:Int=100):List<Pair<LibraryHistoryEvent,MusicTrack?>> = state.history(limit).let { events ->
        val byId=repository.tracksByIds(events.map { it.trackId })
        events.map { it to byId[it.trackId] }.filter { it.second!=null }
    }
    fun trackHistory(id:String,limit:Int=100)=state.history(limit,id)
    fun listeningStats()=state.stats()
    fun listeningEvents(limit:Int=10000)=state.history(limit)
    fun listeningEventPage(before:LibraryHistoryEvent? = null,limit:Int=SoundprintLimits.BATCH_SIZE) =
        state.historyPage(before,limit)
    fun routineListeningPage(
        trackIds: List<String>, since: Long, until: Long, after: LibraryHistoryEvent? = null,
        limit: Int = SoundprintLimits.BATCH_SIZE
    ) = state.routineListeningPage(trackIds,since,until,after,limit)
    fun allListeningEvents():List<LibraryHistoryEvent> = state.allHistory()
    internal fun eraseHistoryThrough(owner: String?, through: Long) {
        synchronized(SoundprintTimeAwareIntelligence.deliveryLock) {
            val db = state.writableDatabase
            repository.inLibraryTransaction {
                db.transaction {
                    val removed = if (owner == null) delete("history_events", "owner_user_id IS NULL", null)
                    else delete("history_events", "owner_user_id=? AND timestamp<=?", arrayOf(owner, through.toString()))
                    if (removed > 0) repository.rebuildPlayStats(db)
                }
            }
            notifyHistoryChanged()
            notifyMetadataChanged()
        }
    }

    internal fun eraseDeviceChoices(choices: Set<PrivacyCategory>) {
        synchronized(SoundprintTimeAwareIntelligence.deliveryLock) {
            if (PrivacyCategory.OFFLINE in choices) eraseHistoryThrough(null, Long.MAX_VALUE)
            repository.inLibraryTransaction {
                state.writableDatabase.transaction {
                    if (PrivacyCategory.PLAYLISTS in choices) {
                        delete("managed_playlist_tracks", null, null)
                        delete("managed_playlists", null, null)
                    }
                    if (PrivacyCategory.SMART in choices) delete("smart_playlists", "preset=0", null)
                    repository.eraseLibraryChoices(choices)
                }
            }
            if (PrivacyCategory.CORRECTIONS in choices) check(clapPreferences.edit().remove("mood_corrections").commit())
            if (PrivacyCategory.ANALYSIS in choices || PrivacyCategory.CORRECTIONS in choices) {
                clapProfileRevisionState.update { it + 1 }
            }
            notifyMetadataChanged()
        }
    }

    fun clearListeningHistory() {
        synchronized(SoundprintTimeAwareIntelligence.deliveryLock) {
            val owner=activeStatsUserId()
            SoundprintTimeAwareIntelligence.clearPersonalRoutineRecommendations(appContext)
            RoutineIntelligenceSync.forgetEverything(appContext)
            state.clearHistory();repository.resetAllPlayStats()
            notifyMetadataChanged()
            notifyHistoryChanged()
            if(owner!=null) {
                ListeningStatsSync.requestReset(appContext, owner)
                runCatching { ListeningStatsSync.enqueue(appContext,owner) }
            }
        }
    }
    fun restoreListeningHistoryUndoBackup(input:java.io.InputStream) {
        val root = JSONObject(readLibraryBackup(input).toString(Charsets.UTF_8))
        val tables = root.optJSONObject("tables") ?: JSONObject()
        val management = root.optJSONObject("managementTables") ?: JSONObject()
        synchronized(SoundprintTimeAwareIntelligence.deliveryLock) {
            // Restore only the event rows and play counters cleared by Clear History.
            // Song metadata, playlists, sources, favourites and unrelated library records are untouched.
            repository.inLibraryTransaction {
                state.writableDatabase.transaction {
                    repository.restoreListeningStatsUndoRows(tables.optJSONArray("tracks") ?: JSONArray())
                    state.restoreBackupTables(management, replaceExisting = false, internalUndo = true)
                }
            }
            notifyMetadataChanged()
            notifyHistoryChanged()
            val owner = activeStatsUserId() ?: return
            state.markHistoryPending(owner)
            ListeningStatsSync.undoReset(appContext, owner)
            runCatching { ListeningStatsSync.enqueue(appContext, owner) }
        }
    }
    fun hasLibraryDataToClear(): Boolean =
        repository.hasLibraryDataToClear() || state.hasLibraryDataToClear()

    fun clearAllLibraryData() {
        synchronized(SoundprintTimeAwareIntelligence.deliveryLock) {
            SoundprintTimeAwareIntelligence.clearPrivateRecommendations(appContext)
            repository.clearLibrary()
            state.clearAllLibraryData()
            notifyMetadataChanged()
            notifyArtworkChanged()
        }
    }

    fun writeBackup(output:java.io.OutputStream) = streamBackup(output,LibraryBackupScope.EXPORT)
    internal fun streamBackup(
        output:java.io.OutputStream, scope:LibraryBackupScope, recycled:Set<String> = emptySet()
    ) = repository.streamBackup(output,scope,recycled) { writer -> state.writeBackupTables(writer,scope,recycled) }

    private fun restoreBackupInternal(input:java.io.InputStream, replaceExisting:Boolean, preserveAvailability:Boolean):Int {
        val bytes = readLibraryBackup(input)
        val root = JSONObject(bytes.toString(Charsets.UTF_8))
        return synchronized(SoundprintTimeAwareIntelligence.deliveryLock) {
            // Keep both writes provisional until every table has validated. The databases
            // remain separate files, so their final commits cannot be crash-atomic.
            val restored = repository.inLibraryTransaction {
                state.writableDatabase.transaction {
                    val count = repository.restoreBackup(root, replaceExisting, preserveAvailability)
                    count + state.restoreBackupTables(
                        root.optJSONObject("managementTables") ?: JSONObject(), replaceExisting, internalUndo = preserveAvailability
                    )
                }
            }
            if (replaceExisting) SoundprintTimeAwareIntelligence.clearPrivateRecommendations(appContext)
            if (restored > 0 || replaceExisting) {
                notifyMetadataChanged()
                notifyArtworkChanged()
                notifyHistoryChanged()
            }
            restored
        }
    }
    fun restoreBackup(input:java.io.InputStream, replaceExisting:Boolean=false):Int =
        restoreBackupInternal(input, replaceExisting, preserveAvailability = false)
    /** Restore a just-captured in-app snapshot without marking previously available tracks missing. */
    fun restoreUndoBackup(input:java.io.InputStream):Int =
        restoreBackupInternal(input, replaceExisting = true, preserveAvailability = true)

    /** Merge back only the deleted Recycle Bin records; unrelated library rows are untouched. */
    fun restoreRecycleBinUndoBackup(input:java.io.InputStream):Int =
        restoreBackupInternal(input, replaceExisting = false, preserveAvailability = true)

    fun createPlaylist(name:String,trackIds:List<String> = emptyList()):String {
        val distinctIds=trackIds.distinct()
        require(repository.tracksByIds(distinctIds).size==distinctIds.size) { "A selected song no longer exists in the library." }
        val id = state.createPlaylist(name,trackIds)
        notifyMetadataChanged()
        return id
    }
    fun playlists()=state.playlists()
    fun restorePlaylist(playlist:ManagedPlaylist) {
        state.restorePlaylist(playlist)
        notifyMetadataChanged()
    }
    fun playlistMemberships(trackId:String)=state.playlistMemberships(trackId)
    fun restorePlaylistMemberships(trackId:String,memberships:Map<String,Int>) {
        state.restorePlaylistMemberships(trackId,memberships)
        notifyMetadataChanged()
    }
    fun renamePlaylist(id:String,name:String) { state.renamePlaylist(id,name); notifyMetadataChanged() }
    fun deletePlaylist(id:String) { state.deletePlaylist(id); notifyMetadataChanged() }
    fun addToPlaylist(id:String,trackIds:List<String>): List<String> {
        val distinctIds=trackIds.distinct()
        require(repository.tracksByIds(distinctIds).size==distinctIds.size) { "A selected song no longer exists in the library." }
        val added = state.addToPlaylist(id,distinctIds)
        if (added.isNotEmpty()) notifyMetadataChanged()
        return added
    }
    fun removeFromPlaylist(id:String,trackId:String) { state.removeFromPlaylist(id,trackId); notifyMetadataChanged() }
    fun moveTrackToPlaylist(id:String,trackId:String) {
        require(repository.track(trackId)!=null) { "Song not found." }
        state.moveTrackToPlaylist(id,trackId)
        notifyMetadataChanged()
    }
    fun reorderPlaylist(id:String,from:Int,to:Int) { state.reorderPlaylist(id,from,to); notifyMetadataChanged() }
    fun playlistTracks(id:String):List<MusicTrack> {
        val ids=state.playlists().firstOrNull { it.id==id }?.trackIds ?: return emptyList()
        val byId=repository.tracksByIds(ids);return ids.mapNotNull { byId[it] }
    }

    fun saveSmartPlaylist(playlist:NativeSmartPlaylist) { state.saveSmartPlaylist(playlist); notifyMetadataChanged() }
    fun smartPlaylists()=nativeSmartPlaylistPresets()+state.smartPlaylists().filterNot { saved -> nativeSmartPlaylistPresets().any { it.id==saved.id } }
    fun deleteSmartPlaylist(id:String) { state.deleteSmartPlaylist(id); notifyMetadataChanged() }
    fun evaluateSmartPlaylist(id:String,profiles:Map<String,AudioRuleProfile> = emptyMap()):List<MusicTrack> {
        if (!SoundprintListeningPreferences.automaticPlaylistsEnabled(appContext)) return emptyList()
        val playlist=smartPlaylists().firstOrNull { it.id==id } ?: return emptyList()
        val snapshot = smartPlaylistContext()
        val context = if (profiles.isEmpty()) snapshot else snapshot.copy(audioProfiles = snapshot.audioProfiles + profiles)
        return evaluateSmartPlaylistResults(
            SoundprintListeningPreferences.automaticPlaylistsEnabled(appContext),
            listOf(playlist),
            context
        )[id].orEmpty()
    }
    fun evaluateSmartPlaylists(context:SmartPlaylistContext):Map<String,List<MusicTrack>> =
        evaluateSmartPlaylistResults(
            SoundprintListeningPreferences.automaticPlaylistsEnabled(appContext),
            smartPlaylists(),
            context
        )

    fun saveTwinSenseFingerprint(fingerprint:TwinSenseFingerprint)=repository.saveTwinSenseFingerprint(fingerprint)
    fun twinSenseFingerprint(trackId:String,size:Long,modifiedAt:Long)=repository.twinSenseFingerprint(trackId,size,modifiedAt)
    fun deleteTwinSenseFingerprint(trackId:String)=repository.deleteTwinSenseFingerprint(trackId)
    fun cachedTwinSenseAnalysis(key:String)=repository.cachedAnalysis(key)
    fun twinSenseFingerprints(tracks:List<MusicTrack>) = repository.twinSenseFingerprints(tracks)
    fun cachedTwinSenseAnalyses(keys:List<String>) = repository.cachedAnalyses(keys)
    fun deleteTwinSenseFingerprints(trackIds:List<String>) = repository.deleteTwinSenseFingerprints(trackIds)
    fun saveTwinSenseAnalysis(trackId:String,key:String,profileJson:String,size:Long,mime:String)=
        repository.saveTwinSenseAudioAnalysis(trackId,key,profileJson,size,mime)

    /**
     * Older TwinSense builds mirrored trash metadata into a second SQLite database.
     * Import those records once into the library database, which is now the single source
     * of truth for the hidden track and its Recycle Bin entry.
     */
    private fun migrateLegacyRecycleBinEntries() {
        val legacy=state.recycleBin()
        if (legacy.isEmpty()) return
        val existing=repository.tracksByIds(legacy.map { it.first })
        legacy.forEach { (id,removedAt,reason) ->
            if (id in existing) repository.ensureTwinSenseTrashEntry(id,removedAt,reason)
            state.removeRecycleBinEntry(id)
        }
    }

    fun moveToRecycleBin(id:String,reason:String="user") {
        require(repository.track(id)!=null) { "Song not found." }
        repository.moveToTwinSenseTrash(id,reason)
        notifyMetadataChanged()
    }
    fun recycleBin():List<RecycleBinEntry> {
        migrateLegacyRecycleBinEntries()
        purgeExpiredRecycleBin()
        val records=repository.twinSenseTrashRecords()
        val byId=repository.tracksByIds(records.map { it.first })
        return records.mapNotNull { (id,removed,reason) ->
            byId[id]?.let { RecycleBinEntry(it,removed,reason) }
        }
    }
    fun restoreFromRecycleBin(id:String) {
        migrateLegacyRecycleBinEntries()
        check(repository.isInTrash(id)) { "Recycle Bin item not found." }
        repository.restoreFromTwinSenseTrash(id)
        state.removeRecycleBinEntry(id)
        notifyMetadataChanged()
    }
    /** Removes Soundprint's record only. The original audio file in Android storage is untouched. */
    fun permanentlyRemoveFromLibrary(id:String) {
        state.removeRecycleBinEntry(id)
        state.removeTrackReferences(id)
        repository.removeTrackRecord(id)
        notifyMetadataChanged()
        notifyArtworkChanged()
    }
    fun emptyRecycleBin() {
        migrateLegacyRecycleBinEntries()
        val removed=repository.emptyTwinSenseTrash()
        state.removeTrackReferences(removed)
        state.clearRecycleBin()
        if (removed.isNotEmpty()) { notifyMetadataChanged(); notifyArtworkChanged() }
    }
    fun purgeExpiredRecycleBin(now:Long=System.currentTimeMillis()):Int {
        migrateLegacyRecycleBinEntries()
        val expired=repository.purgeExpiredTwinSenseTrash(now-RECYCLE_BIN_RETENTION_MS)
        state.removeTrackReferences(expired)
        state.clearRecycleBin()
        if (expired.isNotEmpty()) { notifyMetadataChanged(); notifyArtworkChanged() }
        return expired.size
    }
    fun searchSongs(query:String,favoritesOnly:Boolean=false,sort:TrackSort=TrackSort.TITLE,ascending:Boolean=true)=
        repository.tracks(query,sort,ascending).filter { !favoritesOnly||it.isFavorite }

    companion object {
        private val holder = ContextScopedSingleton { MusicLibraryManager(it) }
        fun getInstance(context: Context): MusicLibraryManager = holder.get(context)
    }
}

internal fun evaluateSmartPlaylistResults(
    automaticPlaylistsEnabled:Boolean,
    playlists:List<NativeSmartPlaylist>,
    context:SmartPlaylistContext
):Map<String,List<MusicTrack>> {
    if (!automaticPlaylistsEnabled) return playlists.associate { it.id to emptyList() }
    return playlists.associate { it.id to evaluateNativeSmartPlaylist(it, context) }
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
    NativeSmartPlaylist(id="preset-night-drive",name="Night drive",preset=true,groups=listOf(SmartConditionGroup(conditions=listOf(
        SmartCondition(field=SmartField.MOOD_LABEL,operator=SmartOperator.EQ,value="rainy_night_drive")
    ))),sortField=SmartSortField.ENERGY,ascending=false),
    NativeSmartPlaylist(id="preset-workout",name="Workout",preset=true,groups=listOf(SmartConditionGroup(conditions=listOf(
        SmartCondition(field=SmartField.MOOD_LABEL,operator=SmartOperator.EQ,value="work_out")
    ))),sortField=SmartSortField.ENERGY,ascending=false),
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
