package digital.anchorstudio.soundprint

import android.content.Context
import java.util.Calendar
import java.util.concurrent.atomic.AtomicLong
import java.util.TimeZone
import org.json.JSONArray
import org.json.JSONObject

internal const val ROUTINE_WINDOW_DAYS = 28
private const val DAY_MS = 24L * 60L * 60L * 1000L

/**
 * One learned listening moment, independent of any device or song: on [day] (local epoch day)
 * the listener started [sessions] song sessions of mood [moodId] during [hour], the first at
 * [startMinute]. It holds no track IDs, titles or artists, so it can be restored on a new phone.
 */
internal data class RoutineObservation(
    val day: Int,
    val moodId: String,
    val hour: Int,
    val startMinute: Int,
    val sessions: Int
) {
    val key: String get() = "$day:$moodId:$hour"
    fun isValid(): Boolean = moodId.isNotBlank() && moodId.length <= 64 && startMinute in 0..1439 &&
        hour == startMinute / 60 && sessions in 1..500 && day >= 0
}

internal fun routineEpochDay(timestampMs: Long, zone: TimeZone = TimeZone.getDefault()): Int =
    Math.floorDiv(timestampMs + zone.getOffset(timestampMs), DAY_MS).toInt()

private fun routineMinuteOfDay(timestampMs: Long, zone: TimeZone): Int =
    Calendar.getInstance(zone).apply { timeInMillis = timestampMs }.let {
        it.get(Calendar.HOUR_OF_DAY) * 60 + it.get(Calendar.MINUTE)
    }

private fun routineHourDistance(a: Int, b: Int): Int {
    val distance = kotlin.math.abs(a - b)
    return minOf(distance, 24 - distance)
}

/** Union by key: earliest start and highest session count win, so merging is order-independent. */
internal fun mergeRoutineObservations(vararg sources: Collection<RoutineObservation>): List<RoutineObservation> {
    val merged = LinkedHashMap<String, RoutineObservation>()
    sources.forEach { source ->
        source.forEach { observation ->
            val existing = merged[observation.key]
            merged[observation.key] = if (existing == null) observation else existing.copy(
                startMinute = minOf(existing.startMinute, observation.startMinute),
                sessions = maxOf(existing.sessions, observation.sessions)
            )
        }
    }
    return merged.values.toList()
}

internal fun pruneRoutineObservations(
    observations: List<RoutineObservation>,
    nowMs: Long,
    zone: TimeZone = TimeZone.getDefault()
): List<RoutineObservation> {
    val today = routineEpochDay(nowMs, zone)
    return observations.filter { it.isValid() && it.day >= today - ROUTINE_WINDOW_DAYS && it.day <= today + 1 }
}

/**
 * Consume each track's samples consecutively. Keep at most one track's 28-day hourly
 * buckets plus the final day/mood/hour summaries. Splitting an hour between SQLite
 * pages must not split the 30-second threshold or change the earliest start.
 */
internal class RoutineObservationAccumulator(
    private val nowMs: Long,
    private val ownerUserId: String? = null,
    private val minListenMs: Long = 30_000L,
    private val zone: TimeZone = TimeZone.getDefault()
) {
    val since = nowMs - ROUTINE_WINDOW_DAYS * DAY_MS
    private class Sample(var timestamp: Long, var listened: Long = 0L)
    private val hours = mutableMapOf<Pair<Int, Int>, Sample>()
    private val observations = linkedMapOf<String, RoutineObservation>()
    private var trackId: String? = null
    private var moodId: String? = null

    fun accept(event: LibraryHistoryEvent, mood: String) {
        if (event.type != HistoryEventType.LISTEN || event.timestamp !in since..nowMs ||
            (ownerUserId != null && event.ownerUserId != ownerUserId)) return
        if (event.trackId != trackId) {
            finishTrack()
            trackId = event.trackId
            moodId = mood
        }
        val day = routineEpochDay(event.timestamp, zone)
        val hour = routineMinuteOfDay(event.timestamp, zone) / 60
        val sample = hours.getOrPut(day to hour) { Sample(event.timestamp) }
        sample.timestamp = minOf(sample.timestamp, event.timestamp)
        // Only the threshold matters. Avoid overflow from an unusually large imported duration.
        sample.listened += event.positionMs.coerceIn(0L, minListenMs - sample.listened)
    }

    private fun finishTrack() {
        val mood = moodId ?: return
        hours.forEach { (key, sample) ->
            if (sample.listened < minListenMs) return@forEach
            val minute = routineMinuteOfDay(sample.timestamp, zone)
            val item = RoutineObservation(key.first, mood, key.second, minute, 1)
            val previous = observations[item.key]
            observations[item.key] = if (previous == null) item else item.copy(
                startMinute = minOf(previous.startMinute, minute),
                // This is the existing on-device and Postgres observation format.
                sessions = (previous.sessions + 1).coerceAtMost(500)
            )
        }
        hours.clear()
    }

    fun result(): List<RoutineObservation> {
        finishTrack()
        return observations.values.toList()
    }
}

/** Compatibility adapter for callers that already have an unordered in-memory event list. */
internal fun deriveRoutineObservations(
    events: List<LibraryHistoryEvent>,
    moodIdForTrack: (String) -> String?,
    nowMs: Long,
    minListenMs: Long = 30_000L,
    ownerUserId: String? = null,
    zone: TimeZone = TimeZone.getDefault()
): List<RoutineObservation> {
    val learner = RoutineObservationAccumulator(nowMs, ownerUserId, minListenMs, zone)
    events.sortedBy { it.trackId }.forEach { event ->
        moodIdForTrack(event.trackId)?.let { learner.accept(event, it) }
    }
    return learner.result()
}

// Local timing evidence only. A later scan reclassifies the original history;
// this value must never be ranked as a mood or uploaded.
internal const val TIMING_ONLY = "local_timing_only"

/** The mood the listener reliably plays around [currentHour] (+/- 1h), if the evidence is strong. */
internal fun routineMoodForHour(observations: List<RoutineObservation>, currentHour: Int): String? {
    val window = observations.filter { it.moodId != TIMING_ONLY && routineHourDistance(it.hour, currentHour) <= 1 }
    val total = window.sumOf { it.sessions }
    if (total <= 0) return null
    val ranked = window.groupBy { it.moodId }.mapValues { (_, items) ->
        items.sumOf { it.sessions } to items.map { it.day }.distinct().size
    }.filterValues { (plays, days) ->
        hasStrongRoutineEvidence(days, plays, plays.toFloat() / total.toFloat())
    }
    return ranked.maxByOrNull { (_, counts) ->
        counts.first.toFloat() / total.toFloat() + counts.second * 0.01f
    }?.key
}

/** Circular-mean start time (minute of day) of the routine, from each day's earliest start. */
internal fun routineStartMinuteOfDay(observations: List<RoutineObservation>, moodId: String, currentHour: Int): Int? {
    val dailyStarts = observations
        .filter { it.moodId == moodId && routineHourDistance(it.hour, currentHour) <= 1 }
        .groupBy { it.day }
        .map { (_, items) -> items.minOf { it.startMinute } }
    if (dailyStarts.size < 3) return null
    val radians = dailyStarts.map { it / 1440.0 * 2.0 * Math.PI }
    val x = radians.map { Math.cos(it) }.average()
    val y = radians.map { Math.sin(it) }.average()
    if (!x.isFinite() || !y.isFinite() || (kotlin.math.abs(x) + kotlin.math.abs(y)) < 0.0001) return null
    val angle = Math.atan2(y, x)
    return Math.floorMod((angle / (2.0 * Math.PI) * 1440.0).toInt(), 1440)
}

/**
 * Learned routines kept on the device. [local] is learned from this phone's history,
 * [owned] is the part of it recorded under the signed-in account (the only part ever uploaded),
 * and [remote] is the account's cloud copy restored from any device.
 */
internal object SoundprintRoutineStore {
    private const val PREFS = "soundprint_routine_intelligence"
    private const val KEY_LOCAL = "local_v1"
    private const val KEY_OWNED = "owned_v1"
    private const val KEY_REMOTE = "remote_v1"
    // Captured only by running jobs. New processes always start with a fresh read of disk.
    private val resets = AtomicLong()
    val generation: Long get() = resets.get()

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun read(context: Context, key: String): List<RoutineObservation> {
        val array = runCatching { JSONArray(prefs(context).getString(key, "[]") ?: "[]") }.getOrDefault(JSONArray())
        return (0 until array.length()).mapNotNull { index ->
            val item = array.optJSONObject(index) ?: return@mapNotNull null
            RoutineObservation(
                item.optInt("d", -1), item.optString("m"), item.optInt("h", -1),
                item.optInt("s", -1), item.optInt("n", 0)
            ).takeIf { it.isValid() }
        }
    }

    /** Returns true when the stored value changed. */
    private fun replace(context: Context, key: String, observations: List<RoutineObservation>): Boolean {
        val sorted = observations.filter { it.isValid() }.sortedWith(compareBy({ it.day }, { it.moodId }, { it.hour }))
        if (sorted == read(context, key)) return false
        val array = JSONArray()
        sorted.forEach {
            array.put(JSONObject().put("d", it.day).put("m", it.moodId).put("h", it.hour).put("s", it.startMinute).put("n", it.sessions))
        }
        check(prefs(context).edit().putString(key, array.toString()).commit()) {
            "Could not persist routine observations."
        }
        return true
    }

    fun local(context: Context) = read(context, KEY_LOCAL)
    fun owned(context: Context) = read(context, KEY_OWNED)
    fun remote(context: Context) = read(context, KEY_REMOTE)
    // Returns null when an in-flight scan lost permission to publish.
    fun publishLearning(
        context: Context, expectedGeneration: Long, owner: String?,
        local: RoutineObservationAccumulator, owned: RoutineObservationAccumulator?
    ): Boolean? = synchronized(SoundprintTimeAwareIntelligence.deliveryLock) {
        if (expectedGeneration != generation || owner != ListeningStatsSync.activeAccountId(context) ||
            !SoundprintListeningPreferences.canLearnRoutines(context)) return@synchronized null
        replaceLocal(context, local.result())
        replaceOwned(context, owned?.result().orEmpty().filterNot { it.moodId == TIMING_ONLY })
    }

    fun replaceLocal(context: Context, observations: List<RoutineObservation>) = replace(context, KEY_LOCAL, observations)
    fun replaceOwned(context: Context, observations: List<RoutineObservation>) = replace(context, KEY_OWNED, observations)
    fun replaceRemote(context: Context, observations: List<RoutineObservation>) = replace(context, KEY_REMOTE, observations)

    /** What recommendations learn from: this phone's own history plus the account's cloud copy. */
    fun effective(context: Context, nowMs: Long): List<RoutineObservation> =
        pruneRoutineObservations(mergeRoutineObservations(local(context), remote(context)), nowMs)

    fun clearAll(context: Context) = synchronized(SoundprintTimeAwareIntelligence.deliveryLock) {
        resets.incrementAndGet()
        check(prefs(context).edit().remove(KEY_LOCAL).remove(KEY_OWNED).remove(KEY_REMOTE).commit()) {
            "Could not clear routine observations."
        }
    }
}
