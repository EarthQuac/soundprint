package digital.anchorstudio.soundprint

import android.app.ActivityManager
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.work.BackoffPolicy
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.util.PriorityQueue
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.TimeUnit
import org.json.JSONArray
import org.json.JSONObject

private const val MAX_PRIVATE_RECOMMENDATION_TRACKS = 40

internal data class SoundprintPrivateRecommendation(
    val id: String,
    val title: String,
    val moodId: String,
    val trackIds: List<String>,
    val createdAt: Long,
    val source: String,
    val reason: String
)

/** Sharing one access check keeps direct notification launches independent of MainActivity. */
internal suspend fun resolveIntelligenceAccess(context: Context): Boolean {
    SoundprintProGate.restoreCached(context)
    val session = SoundprintProAccess.awaitSessionResolved()
    if (session is io.github.jan.supabase.auth.status.SessionStatus.NotAuthenticated) {
        SoundprintProGate.updateEntitlement(false)
        return false
    }
    if (SoundprintProGate.hasVerifiedProAccess()) return true
    if (SoundprintProAccess.hasSession()) {
        SoundprintProGate.updateEntitlement(SoundprintProAccess.refresh())
    }
    check(SoundprintProGate.isResolved) { "Waiting for account access." }
    return SoundprintProGate.hasVerifiedProAccess()
}

internal fun recommendationIntent(context: Context, id: String): Intent =
    Intent(context, SoundprintIntelligenceRecommendationActivity::class.java)
        // Android compares PendingIntents without extras. Give each mix its own identity.
        .setData(android.net.Uri.Builder().scheme("soundprint").authority("mix").appendPath(id).build())
        .putExtra(SoundprintIntelligenceRecommendationActivity.EXTRA_RECOMMENDATION_ID, id)
        .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)

/** Private intelligence presets never enter managed_playlists unless the user explicitly saves one. */
internal object SoundprintIntelligenceStore {
    private const val PREFS = "soundprint_intelligence_private"
    private const val KEY_RECOMMENDATIONS = "recommendations_v1"

    const val DELIVERED_IDS = "delivered_nudge_ids"
    const val PENDING_MIX = "pending_foreground_mix"

    fun preferences(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    @Synchronized
    fun save(context: Context, recommendation: SoundprintPrivateRecommendation): Boolean {
        val prefs = preferences(context)
        val existing = runCatching {
            JSONArray(prefs.getString(KEY_RECOMMENDATIONS, "[]") ?: "[]")
        }.getOrDefault(JSONArray())
        val next = JSONArray()
        if (recommendation.id.isBlank() || recommendation.trackIds.isEmpty() ||
            recommendation.trackIds.size > MAX_PRIVATE_RECOMMENDATION_TRACKS) return false
        val owner = SoundprintProGate.cachedAccountId
        val entry = recommendation.toJson().put("accountId", owner)
        val now = System.currentTimeMillis()
        next.put(entry)
        for (index in 0 until existing.length()) {
            val item = existing.optJSONObject(index) ?: continue
            if (item.optString("id") == recommendation.id) {
                // Re-delivery must never change an existing notification's ordered playlist.
                return item.optString("accountId") == owner.orEmpty() &&
                    item.optString("title") == recommendation.title &&
                    item.optLong("createdAt") == recommendation.createdAt &&
                    item.optString("moodId") == recommendation.moodId &&
                    item.optString("source") == recommendation.source &&
                    item.optJSONArray("trackIds")?.toString() == entry.getJSONArray("trackIds").toString()
            }
            if (isPrivateRecommendationFresh(item.optLong("createdAt", 0L), now) &&
                // At most 36 deliveries in the full 30-day window with a 20-hour cooldown.
                next.length() < 40
            ) next.put(item)
        }
        return prefs.edit().putString(KEY_RECOMMENDATIONS, next.toString()).commit()
    }

    fun get(context: Context, id: String): SoundprintPrivateRecommendation? {
        if (!SoundprintProGate.hasVerifiedProAccess()) return null
        if (!SoundprintListeningPreferences.musicRecommendationsEnabled(context)) return null
        return decode(
            preferences(context).getString(KEY_RECOMMENDATIONS, "[]") ?: "[]", id,
            SoundprintProGate.cachedAccountId, System.currentTimeMillis(),
            SoundprintListeningPreferences.historyEnabled(context) &&
                SoundprintListeningPreferences.routineLearningEnabled(context) &&
                SoundprintListeningPreferences.routineRecommendationsEnabled(context)
        )
    }

    internal fun decode(json: String, id: String, account: String?, now: Long, allowRoutine: Boolean): SoundprintPrivateRecommendation? {
        val array = runCatching { JSONArray(json) }.getOrNull() ?: return null
        for (index in 0 until array.length()) {
            val item = array.optJSONObject(index) ?: continue
            if (item.optString("id") == id) return decodeItem(item, account, now, allowRoutine)
        }
        return null
    }

    // Only successfully posted snapshots count. The previous app stored just the latest ID.
    fun recentDeliveries(context: Context, account: String?, now: Long, allowRoutine: Boolean): List<SoundprintPrivateRecommendation> {
        val prefs = preferences(context)
        val ids = prefs.getStringSet(DELIVERED_IDS, null).orEmpty()
        val latest = prefs.getString("last_nudge_id", null)
        val array = runCatching { JSONArray(prefs.getString(KEY_RECOMMENDATIONS, "[]") ?: "[]") }
            .getOrNull() ?: return emptyList()
        return (0 until array.length()).mapNotNull { index ->
            val item = array.optJSONObject(index) ?: return@mapNotNull null
            val id = item.optString("id")
            if (id != latest && id !in ids) return@mapNotNull null
            if (item.optString("accountId") != account.orEmpty()) return@mapNotNull null
            decodeItem(item, account, now, allowRoutine)
        }
    }

    private fun decodeItem(item: JSONObject, account: String?, now: Long, allowRoutine: Boolean): SoundprintPrivateRecommendation? {
        if (item.has("accountId") && item.optString("accountId") != account) return null
        return runCatching {
            val createdAt = item.getLong("createdAt")
            require(isPrivateRecommendationFresh(createdAt, now)) { "This recommendation has expired." }
            val moodId = item.getString("moodId")
            require(SoundprintMood.entries.any { it.id == moodId }) { "This recommendation contains an unknown mood." }
            val ids = item.getJSONArray("trackIds")
            val trackIds = (0 until ids.length())
                .map { ids.optString(it) }
                .filter { it.isNotBlank() }
                .distinct()
                .take(MAX_PRIVATE_RECOMMENDATION_TRACKS)
            require(trackIds.isNotEmpty()) { "This recommendation has no songs." }
            val source = item.optString("source", "TIME_BASED")
            require(source == "TIME_BASED" || source == "PERSONAL_ROUTINE") { "This recommendation has an unknown source." }
            require(source != "PERSONAL_ROUTINE" || allowRoutine) {
                "Personal routine recommendations are disabled."
            }
            SoundprintPrivateRecommendation(
                id = item.getString("id"),
                title = item.getString("title").take(100),
                moodId = moodId,
                trackIds = trackIds,
                createdAt = createdAt,
                source = source,
                reason = item.optString("reason").take(240)
            )
        }.getOrNull()
    }

    fun savedPlaylistId(context: Context, recommendationId: String): String? {
        val array = runCatching {
            JSONArray(preferences(context).getString(KEY_RECOMMENDATIONS, "[]") ?: "[]")
        }.getOrDefault(JSONArray())
        for (index in 0 until array.length()) {
            val item = array.optJSONObject(index) ?: continue
            if (item.optString("id") == recommendationId) {
                return item.optString("savedPlaylistId").takeIf { it.isNotBlank() && it != "null" }
            }
        }
        return null
    }

    @Synchronized
    fun clearSaved(context: Context, recommendationId: String): Boolean {
        val prefs = preferences(context)
        val array = runCatching {
            JSONArray(prefs.getString(KEY_RECOMMENDATIONS, "[]") ?: "[]")
        }.getOrDefault(JSONArray())
        for (index in 0 until array.length()) {
            val item = array.optJSONObject(index) ?: continue
            if (item.optString("id") == recommendationId) {
                item.remove("savedPlaylistId")
                return prefs.edit().putString(KEY_RECOMMENDATIONS, array.toString()).commit()
            }
        }
        return false
    }

    @Synchronized
    fun markSaved(context: Context, recommendationId: String, playlistId: String): Boolean {
        if (playlistId.isBlank()) return false
        val prefs = preferences(context)
        val array = runCatching {
            JSONArray(prefs.getString(KEY_RECOMMENDATIONS, "[]") ?: "[]")
        }.getOrDefault(JSONArray())
        for (index in 0 until array.length()) {
            val item = array.optJSONObject(index) ?: continue
            if (item.optString("id") == recommendationId) {
                val existing = item.optString("savedPlaylistId")
                if (existing.isNotBlank() && existing != "null") return existing == playlistId
                item.put("savedPlaylistId", playlistId)
                return prefs.edit().putString(KEY_RECOMMENDATIONS, array.toString()).commit()
            }
        }
        return false
    }

    @Synchronized
    fun clearAll(context: Context) {
        preferences(context).edit().remove(KEY_RECOMMENDATIONS).remove(DELIVERED_IDS).remove(PENDING_MIX).commit()
    }

    fun dismissPendingMix(context: Context, id: String) {
        synchronized(SoundprintTimeAwareIntelligence.deliveryLock) {
            val prefs = preferences(context)
            if (prefs.getString(PENDING_MIX, null) == id) prefs.edit().remove(PENDING_MIX).apply()
        }
    }

    @Synchronized
    fun clearPersonalRoutineRecommendations(context: Context): Boolean {
        val prefs = preferences(context)
        val currentId = prefs.getString("last_nudge_id", null)
        val existing = runCatching {
            JSONArray(prefs.getString(KEY_RECOMMENDATIONS, "[]") ?: "[]")
        }.getOrDefault(JSONArray())
        val retained = JSONArray()
        var removedCurrent = false
        for (index in 0 until existing.length()) {
            val item = existing.optJSONObject(index) ?: continue
            if (item.optString("source") == "PERSONAL_ROUTINE") {
                if (item.optString("id") == currentId) removedCurrent = true
            } else {
                retained.put(item)
            }
        }
        val retainedIds = (0 until retained.length()).map { retained.getJSONObject(it).optString("id") }.toSet()
        prefs.edit().putString(KEY_RECOMMENDATIONS, retained.toString())
            .putStringSet(DELIVERED_IDS, prefs.getStringSet(DELIVERED_IDS, null).orEmpty().intersect(retainedIds))
            .commit()
        return removedCurrent
    }

    private fun SoundprintPrivateRecommendation.toJson() = JSONObject().apply {
        put("id", id)
        put("title", title)
        put("moodId", moodId)
        put("trackIds", JSONArray(trackIds))
        put("createdAt", createdAt)
        put("source", source)
        put("reason", reason)
    }
}

/**
 * Clock-only suggestions must never infer exercise from the time of day.
 * Workout and morning-run moods are reserved for a learned PERSONAL_ROUTINE.
 */
internal fun timeBasedVibeIds(hour: Int): List<String> = when (hour.coerceIn(0, 23)) {
    in 5..9 -> listOf("energize", "hype", "feel_good", "peaceful", "focus")
    in 10..15 -> listOf("studying", "focus", "feel_good", "energize", "peaceful")
    in 16..20 -> listOf("after_work", "romantic", "winding_down", "peaceful", "feel_good")
    else -> listOf("sleep", "peaceful", "night_walking", "romantic", "winding_down")
}

/** Choices start in preference order. Use every eligible choice before repeating any. */
internal fun leastRecentMixChoice(choices: List<String>, newestFirst: List<String>): String? =
    choices.maxByOrNull { choice ->
        newestFirst.indexOf(choice).let { if (it < 0) Int.MAX_VALUE else it }
    }

internal fun mixNotificationReason(
    moodId: String,
    hour: Int,
    routineLabel: String?,
    recentReasons: List<String>
): String {
    val choices = if (routineLabel != null) {
        listOf(
            "You often play $routineLabel around now.",
            "Back to your usual $routineLabel?",
            "You tend to reach for $routineLabel at this hour.",
            "In the mood for $routineLabel again?",
            "Time for another round of $routineLabel?"
        )
    } else {
        val moodLines = when (moodId) {
            "feel_good" -> listOf("A few songs to put a smile on your face.", "How about a little lift?", "Turn up the good mood.")
            "energize" -> listOf("Put a little spring in your step.", "Need a second wind?", "Pick up the pace with these tracks.")
            "hype" -> listOf("Ready to turn it up?", "Big beats, right from the first track.", "Bring a little extra energy.")
            "focus" -> listOf("Give one thing your full attention.", "Settle in and find your rhythm.", "A little less noise, a little more focus.")
            "studying" -> listOf("A soundtrack for the next chapter.", "Opening the books?", "Keep the music going while you read.")
            "after_work" -> listOf("Leave the workday behind.", "Clocking off?", "Switch from work mode to play.")
            "romantic" -> listOf("Set the mood with a love song.", "Something a little sweeter?", "Make room for romance.")
            "peaceful" -> listOf("Take a quiet minute.", "A softer sound for a slower moment.", "Take a breath between tracks.")
            "winding_down" -> listOf("Let the day fade out.", "Ease into a slower rhythm.", "Ready to take it down a notch?")
            "night_walking" -> listOf("A soundtrack for the streets after dark.", "Out for a moonlit stroll?", "Find a rhythm for the night.")
            "sleep" -> listOf("Soft sounds to drift off to.", "Ready to call it a night?", "Close your eyes and settle in.")
            else -> emptyList()
        }
        val clockLines = when (hour) {
            in 5..9 -> listOf("Start your morning with a song.", "What does today sound like?", "Your morning soundtrack is ready.")
            in 10..15 -> listOf("Take a music break.", "Give the day a different rhythm.", "A few picks to carry you through the day.")
            in 16..20 -> listOf("What’s playing this evening?", "Give your evening a soundtrack.", "A little music as the day winds down.")
            else -> listOf("Still up for a few songs?", "Something for the late hours.", "Your library after dark.")
        }
        moodLines + clockLines
    }
    return leastRecentMixChoice(choices, recentReasons) ?: choices.first()
}

internal fun hasStrongRoutineEvidence(distinctDays: Int, plays: Int, share: Float): Boolean =
    distinctDays >= 3 && plays >= 4 && distinctDays <= plays && share.isFinite() && share in 0.30f..1f

internal fun isPrivateRecommendationFresh(createdAt: Long, now: Long): Boolean =
    createdAt > 0L && createdAt <= now + 5L * 60L * 1000L && now - createdAt <= 30L * 24L * 60L * 60L * 1000L

internal fun shouldThrottleIntelligenceNudge(lastNudgeAt: Long, now: Long, lastNudgeDay: String?, today: String): Boolean =
    lastNudgeDay == today || (lastNudgeAt > 0L && (now < lastNudgeAt || now - lastNudgeAt < 20L * 60L * 60L * 1000L))

internal fun shouldRunIntelligenceEvaluation(lastEvaluationAt: Long, now: Long, force: Boolean): Boolean =
    force || lastEvaluationAt <= 0L || now < lastEvaluationAt || now - lastEvaluationAt >= 10L * 60L * 1000L

/** Match a learned routine's configured lead time, accounting for periodic-worker jitter. */
internal fun routineLeadTimeWindowMatches(now: Long, routineMinuteOfDay: Int, leadMinutes: Int, toleranceMinutes: Int = 8): Boolean {
    val calendar = Calendar.getInstance().apply { timeInMillis = now }
    val currentMinute = calendar.get(Calendar.HOUR_OF_DAY) * 60 + calendar.get(Calendar.MINUTE)
    val targetMinute = Math.floorMod(routineMinuteOfDay - leadMinutes.coerceIn(5, 30), 1440)
    val rawDistance = kotlin.math.abs(currentMinute - targetMinute)
    return minOf(rawDistance, 1440 - rawDistance) <= toleranceMinutes.coerceIn(1, 15)
}

/** Named intelligence layers: clock context proposes; observed listening habits personalize. */
internal object SoundprintTimeAwareIntelligence {
    const val ENABLED_KEY = "time_aware_intelligence_enabled"
    private const val PERIODIC_WORK = "soundprint_time_aware_intelligence"
    private const val EVALUATION_WORK = "soundprint_time_aware_intelligence_once"
    const val INPUT_FORCE_EVALUATION = "force_intelligence_evaluation"
    internal val deliveryLock = Any()

    fun schedule(context: Context) {
        val app = context.applicationContext
        val workManager = WorkManager.getInstance(app)
        if (!SoundprintListeningPreferences.musicRecommendationsEnabled(app) && !SoundprintListeningPreferences.canLearnRoutines(app)) {
            workManager.cancelUniqueWork(PERIODIC_WORK)
            workManager.cancelUniqueWork(EVALUATION_WORK)
            return
        }
        val request = PeriodicWorkRequestBuilder<SoundprintIntelligenceWorker>(15, TimeUnit.MINUTES)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, SyncWork.initialBackoffSeconds(), TimeUnit.SECONDS)
            .build()
        workManager.enqueueUniquePeriodicWork(PERIODIC_WORK, ExistingPeriodicWorkPolicy.KEEP, request)
    }

    fun cancelPendingNotification(context: Context) {
        SoundprintIntelligenceStore.preferences(context).edit().remove(SoundprintIntelligenceStore.PENDING_MIX).apply()
        SoundprintNotificationCenter.cancel(context, 4520)
    }

    fun clearPrivateRecommendations(context: Context) {
        SoundprintIntelligenceStore.clearAll(context)
        val prefs = SoundprintIntelligenceStore.preferences(context)
        prefs.edit().remove("last_nudge_day").remove("last_nudge_id").remove("last_nudge_at").remove("last_evaluation_at").commit()
        cancelPendingNotification(context)
    }

    fun clearPersonalRoutineRecommendations(context: Context) {
        if (SoundprintIntelligenceStore.clearPersonalRoutineRecommendations(context)) {
            val prefs = SoundprintIntelligenceStore.preferences(context)
            prefs.edit().remove("last_nudge_day").remove("last_nudge_id").remove("last_nudge_at").commit()
            cancelPendingNotification(context)
        }
    }

    fun evaluateAfterLibraryScan(context: Context) {
        val request = OneTimeWorkRequestBuilder<SoundprintIntelligenceWorker>()
            .setInputData(workDataOf(INPUT_FORCE_EVALUATION to true))
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, SyncWork.initialBackoffSeconds(), TimeUnit.SECONDS)
            .setInitialDelay(1, TimeUnit.MINUTES)
            .build()
        WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(
            EVALUATION_WORK, ExistingWorkPolicy.REPLACE, request
        )
    }
}

/** Keep only the same top 40 tracks the private mix can contain, across every page. */
internal class RecommendationRanking {
    private val bestFirst = compareByDescending<Pair<MusicTrack, Float>> { it.second }
        .thenBy(String.CASE_INSENSITIVE_ORDER) { it.first.title }
        .thenBy { it.first.id }
    private val matches = PriorityQueue(MAX_PRIVATE_RECOMMENDATION_TRACKS, bestFirst.reversed())

    fun offer(track: MusicTrack, score: Float) {
        if (!score.isFinite() || score < CLAP_MOOD_CONFIDENCE_THRESHOLD) return
        val item = track to score
        if (matches.size == MAX_PRIVATE_RECOMMENDATION_TRACKS) {
            if (bestFirst.compare(item, matches.peek()) >= 0) return
            matches.poll()
        }
        matches.add(item)
    }

    fun ranked(): List<Pair<MusicTrack, Float>> = matches.sortedWith(bestFirst)
}

class SoundprintIntelligenceWorker(
    context: Context,
    parameters: WorkerParameters
) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        val app = applicationContext
        val prefs = SoundprintIntelligenceStore.preferences(app)
        val learningEnabled = SoundprintListeningPreferences.canLearnRoutines(app)
        val owner = ListeningStatsSync.activeAccountId(app)
        val generation = SoundprintRoutineStore.generation
        val pro = try {
            resolveIntelligenceAccess(app)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            if (!learningEnabled) return SyncWork.failure("IntelligenceWorker", runAttemptCount, error)
            false // Offline learning does not depend on a server response.
        }
        val account = SoundprintProGate.cachedAccountId
        val now = System.currentTimeMillis()
        val day = SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).format(Date(now))

        val canSuggest = pro && SoundprintListeningPreferences.musicRecommendationsEnabled(app) &&
            SoundprintListeningPreferences.recommendationNotificationsEnabled(app) &&
            !shouldThrottleIntelligenceNudge(prefs.getLong("last_nudge_at", 0L), now, prefs.getString("last_nudge_day", null), day)
        if (!learningEnabled && !canSuggest) return Result.success()
        val forceEvaluation = inputData.getBoolean(SoundprintTimeAwareIntelligence.INPUT_FORCE_EVALUATION, false)
        if (!shouldRunIntelligenceEvaluation(prefs.getLong("last_evaluation_at", 0L), now, forceEvaluation)) return Result.success()
        fun noRecommendation(): Result {
            prefs.edit().putLong("last_evaluation_at", now).apply()
            return Result.success()
        }

        val manager = MusicLibraryManager.getInstance(app)
        val calendar = Calendar.getInstance()
        calendar.timeInMillis = now
        val currentHour = calendar.get(Calendar.HOUR_OF_DAY)
        val routineEnabled = learningEnabled && SoundprintListeningPreferences.routineRecommendationsEnabled(app)
        val local = if (learningEnabled) RoutineObservationAccumulator(now) else null
        val owned = if (learningEnabled && owner != null) RoutineObservationAccumulator(now, owner) else null
        val rankings = if (canSuggest) SoundprintMood.entries.associateWith { RecommendationRanking() } else emptyMap()
        val hasCandidates = SoundprintLimits.withScanWorker {
            collectMatches(manager, rankings, local, owned, owner, now)
        }
        currentCoroutineContext().ensureActive()
        if (!hasCandidates) return noRecommendation()
        // Never republish stale observations after a reset, account switch or privacy change.
        val routineObservations = if (local != null) {
            synchronized(SoundprintTimeAwareIntelligence.deliveryLock) {
                val changed = SoundprintRoutineStore.publishLearning(app, generation, owner, local, owned)
                    ?: return noRecommendation()
                if (!pro || !SoundprintProGate.hasVerifiedProAccess() ||
                    account != SoundprintProGate.cachedAccountId || account != owner) return noRecommendation()
                if (changed) RoutineIntelligenceSync.enqueueSync(app) else RoutineIntelligenceSync.enqueueSyncIfStale(app)
                if (!canSuggest || !routineEnabled) emptyList() else SoundprintRoutineStore.effective(app, now)
            }
        } else {
            emptyList()
        }
        if (!canSuggest || !SoundprintProGate.hasVerifiedProAccess() ||
            account != SoundprintProGate.cachedAccountId) return noRecommendation()
        val queue = PlaybackQueueStore(app).read()
        if (queue.wasPlaying && queue.savedAtMs > 0L && now - queue.savedAtMs < PLAYBACK_ACTIVE_GRACE_MS) return noRecommendation()
        if (!isAppForeground(app)) {
            ensureNotificationChannel(app)
            if (!canPostSystemNotification(app)) return noRecommendation()
        }
        val routineCandidate = if (routineEnabled) learnedRoutineMood(routineObservations, currentHour) else null
        val routine = routineCandidate?.takeIf { candidate ->
            val expectedMinute = routineStartMinuteOfDay(routineObservations, candidate.id, currentHour)
            expectedMinute != null && routineLeadTimeWindowMatches(
                now,
                expectedMinute,
                SoundprintListeningPreferences.routineLeadTimeMinutes(app)
            )
        }
        // Do not let a generic clock-based suggestion consume the daily notification slot
        // while a learned routine is waiting for its configured lead-time window.
        if (routineCandidate != null && routine == null) return noRecommendation()
        val routineMatches = routine?.let { rankings.getValue(it).ranked() }.orEmpty()
        // The routine is due but this library has no matching mood-scanned music (for example
        // a new phone before its scan finishes): stay quiet and keep the routine until it does.
        if (routine != null && routineMatches.size < MIN_MATCHES) return noRecommendation()
        val recent = SoundprintIntelligenceStore.recentDeliveries(app, account, now, routineEnabled)
        val chosen = if (routine != null && routineMatches.size >= MIN_MATCHES) {
            Triple(routine, routineMatches, "PERSONAL_ROUTINE")
        } else {
            val timeCandidates = timeBasedVibeIds(currentHour).mapNotNull { id ->
                val candidate = SoundprintMood.entries.firstOrNull { it.id == id } ?: return@mapNotNull null
                val matches = rankings.getValue(candidate).ranked()
                if (matches.size < MIN_MATCHES) null else candidate to matches
            }.sortedByDescending { (_, matches) ->
                matches.take(12).map { it.second }.average() + (matches.size.coerceAtMost(30) * 0.002)
            }
            val moodId = leastRecentMixChoice(timeCandidates.map { it.first.id }, recent.map { it.moodId })
                ?: return noRecommendation()
            val (selected, matches) = timeCandidates.first { it.first.id == moodId }
            Triple(selected, matches, "TIME_BASED")
        }

        val mood = chosen.first
        val recommendationId = UUID.randomUUID().toString()
        val reason = mixNotificationReason(
            mood.id, currentHour, routine?.let { routineMusicLabel(it) }, recent.map { it.reason }
        )
        val recommendation = SoundprintPrivateRecommendation(
            id = recommendationId,
            title = mixTitle(mood),
            moodId = mood.id,
            trackIds = chosen.second.map { it.first.id }.distinct(),
            createdAt = now,
            source = chosen.third,
            reason = reason
        )
        if (recommendation.trackIds.size < MIN_MATCHES) return noRecommendation()
        currentCoroutineContext().ensureActive()

        // The periodic check and post-scan check are separate WorkManager jobs. Serialize
        // their final delivery so they cannot race and emit two nudges for the same local day.
        synchronized(SoundprintTimeAwareIntelligence.deliveryLock) {
            // Re-check mutable privacy and library state after ranking. Settings or the library
            // may have changed while CLAP profiles and listening history were being evaluated.
            if (!SoundprintProGate.hasVerifiedProAccess() || account != SoundprintProGate.cachedAccountId) return Result.success()
            if (!SoundprintListeningPreferences.musicRecommendationsEnabled(app)) {
                SoundprintTimeAwareIntelligence.clearPrivateRecommendations(app)
                return Result.success()
            }
            if (owner != ListeningStatsSync.activeAccountId(app) ||
                generation != SoundprintRoutineStore.generation) return noRecommendation()
            if (chosen.third == "PERSONAL_ROUTINE") {
                val stillEnabled = SoundprintListeningPreferences.historyEnabled(app) &&
                    SoundprintListeningPreferences.routineLearningEnabled(app) &&
                    SoundprintListeningPreferences.routineRecommendationsEnabled(app)
                val stillSupported = stillEnabled &&
                    learnedRoutineMood(SoundprintRoutineStore.effective(app, now), currentHour)?.id == mood.id
                if (!stillSupported) {
                    if (!stillEnabled) SoundprintTimeAwareIntelligence.clearPersonalRoutineRecommendations(app)
                    return noRecommendation()
                }
            }
            val currentTracks = manager.activeTracksByIds(recommendation.trackIds)
            if (recommendation.trackIds.any { currentTracks[it]?.uri.isNullOrBlank() }) return noRecommendation()
            if (shouldThrottleIntelligenceNudge(prefs.getLong("last_nudge_at", 0L), now, prefs.getString("last_nudge_day", null), day)) return Result.success()
            if (!SoundprintListeningPreferences.recommendationNotificationsEnabled(app)) return noRecommendation()
            if (!SoundprintIntelligenceStore.save(app, recommendation)) return Result.failure()
            val delivered = if (isAppForeground(app)) {
                // Only the ID is persistent. The host resolves the account-bound snapshot.
                prefs.edit().putString(SoundprintIntelligenceStore.PENDING_MIX, recommendation.id).commit()
            } else {
                prefs.edit().remove(SoundprintIntelligenceStore.PENDING_MIX).apply()
                postRecommendationNotification(app, recommendation, recommendation.trackIds.size)
            }
            prefs.edit().putLong("last_evaluation_at", now).apply()
            if (delivered) {
                prefs.edit()
                    .putString("last_nudge_day", day)
                    .putString("last_nudge_id", recommendationId)
                    .putStringSet(SoundprintIntelligenceStore.DELIVERED_IDS, recent.map { it.id }.toSet() + recommendationId)
                    .putLong("last_nudge_at", now)
                    .commit()
            }
        }
        return Result.success()
    }

    private fun learnedRoutineMood(observations: List<RoutineObservation>, currentHour: Int): SoundprintMood? =
        routineMoodForHour(observations, currentHour)?.let { id -> SoundprintMood.entries.firstOrNull { it.id == id } }

    private fun moodIdForTrack(
        trackId: String,
        profiles: Map<String, ClapMoodProfile>,
        corrections: Map<String, String>
    ): String? {
        corrections[trackId]?.let { id -> SoundprintMood.entries.firstOrNull { it.id == id }?.let { return it.id } }
        val profile = profiles[trackId] ?: return null
        return SoundprintMood.entries
            .mapNotNull { candidate -> profile.similarity(candidate)?.let { candidate to it } }
            .filter { it.second >= CLAP_MOOD_CONFIDENCE_THRESHOLD }
            .maxByOrNull { it.second }?.first?.id
    }

    /** Score and learn in one pass. Neither the library nor its raw history is collected. */
    private suspend fun collectMatches(
        manager: MusicLibraryManager,
        rankings: Map<SoundprintMood, RecommendationRanking>,
        local: RoutineObservationAccumulator?,
        owned: RoutineObservationAccumulator?,
        ownerId: String?,
        now: Long
    ): Boolean {
        val since = ownerId?.let { SoundprintDataPrivacy.boundary(applicationContext, it, "routines") } ?: 0L
        val corrections = readMoodCorrections(applicationContext)
        var afterId: String? = null
        var hasCandidates = false
        while (true) {
            currentCoroutineContext().ensureActive()
            val page = manager.trackPage(afterId)
            if (page.isEmpty()) return hasCandidates
            afterId = page.last().id
            val tracks = page.filter { it.uri.isNotBlank() }
            val profiles = manager.clapMoodProfiles(tracks)
            val moods = mutableMapOf<String, String>()
            for (track in tracks) {
                val profile = profiles[track.id]
                val correction = corrections[track.id]
                if (local == null && profile == null && correction == null) continue
                hasCandidates = true
                rankings.forEach { (mood, ranking) ->
                    clapMoodMatchScore(profile, correction, mood.id)?.let { ranking.offer(track, it) }
                }
                if (local != null) moods[track.id] = moodIdForTrack(track.id, profiles, corrections) ?: TIMING_ONLY
            }
            if (local == null || moods.isEmpty()) continue
            val ids = moods.keys.toList()
            var afterEvent: LibraryHistoryEvent? = null
            while (true) {
                currentCoroutineContext().ensureActive()
                val rows = manager.routineListeningPage(ids, maxOf(local.since, since + 1), now, afterEvent)
                if (rows.isEmpty()) break
                rows.forEach { row ->
                    val mood = moods.getValue(row.trackId)
                    if (row.ownerUserId == null || row.ownerUserId == ownerId) local.accept(row, mood)
                    if (mood != TIMING_ONLY) owned?.accept(row, mood)
                }
                afterEvent = rows.last()
            }
        }
    }

    private fun postRecommendationNotification(
        context: Context,
        recommendation: SoundprintPrivateRecommendation,
        count: Int
    ): Boolean {
        ensureNotificationChannel(context)
        val intent = recommendationIntent(context, recommendation.id)
        val pendingIntent = PendingIntent.getActivity(
            context,
            recommendation.id.hashCode(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        if (!canPostSystemNotification(context)) return false
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_notification)
            .setColor(SoundprintNotificationCenter.accentColor(context))
            .setContentTitle("${recommendation.title} · $count songs")
            .setContentText(recommendation.reason)
            .setStyle(NotificationCompat.BigTextStyle().bigText(recommendation.reason))
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_EVENT)
            .build()
        return SoundprintNotificationCenter.post(context, NOTIFICATION_ID, notification)
    }

    private fun mixTitle(mood: SoundprintMood): String = when (mood.id) {
        "morning_run" -> "Morning Run Mix"
        "work_out" -> "Workout Mix"
        "feel_good" -> "Feel-Good Mix"
        "energize" -> "Energize Mix"
        "romantic" -> "Romantic Mix"
        "focus" -> "Focus Mix"
        "sleep" -> "Sleep Mix"
        "peaceful" -> "Peaceful Mix"
        "sad_melancholy" -> "Sad Mix"
        "party" -> "Party Mix"
        "hype" -> "Hype Mix"
        "after_work" -> "After Work Mix"
        "rainy_night_drive" -> "Rainy Night Drive Mix"
        "night_walking" -> "Night Walk Mix"
        "road_trip" -> "On the Road Mix"
        "studying" -> "Study Mix"
        "winding_down" -> "Winding Down Mix"
        else -> mood.title + " Mix"
    }

    private fun routineMusicLabel(mood: SoundprintMood): String = when (mood.id) {
        "morning_run" -> "morning-run music"
        "work_out" -> "workout music"
        "feel_good" -> "feel-good music"
        "energize" -> "energizing music"
        "romantic" -> "romantic music"
        "focus" -> "focus music"
        "sleep" -> "sleep music"
        "peaceful" -> "peaceful music"
        "sad_melancholy" -> "sad music"
        "party" -> "party music"
        "hype" -> "hype music"
        "after_work" -> "after-work music"
        "rainy_night_drive" -> "rainy-night drive music"
        "night_walking" -> "night-walk music"
        "road_trip" -> "road-trip music"
        "studying" -> "study music"
        "winding_down" -> "winding-down music"
        else -> mood.title.lowercase(Locale.ROOT) + " music"
    }

    private fun ensureNotificationChannel(context: Context) {
        SoundprintNotificationCenter.ensureChannel(
            context,
            CHANNEL_ID,
            "Music nudges",
            "Personalized music suggestions from SoundPrint intelligence",
            NotificationManager.IMPORTANCE_DEFAULT
        )
    }

    private fun canPostSystemNotification(context: Context): Boolean {
        val manager = androidx.core.app.NotificationManagerCompat.from(context)
        if (!manager.areNotificationsEnabled()) return false
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
            val service = context.getSystemService(NotificationManager::class.java) ?: return false
            val channel = service.getNotificationChannel(CHANNEL_ID)
            if (channel != null && channel.importance == NotificationManager.IMPORTANCE_NONE) return false
        }
        return true
    }

    private fun readMoodCorrections(context: Context): Map<String, String> = runCatching {
        val raw = context.getSharedPreferences("soundprint_clap_scan", Context.MODE_PRIVATE)
            .getString("mood_corrections", null) ?: return emptyMap()
        val json = JSONObject(raw)
        json.keys().asSequence().mapNotNull { key ->
            val moodId = json.optString(key)
            if (SoundprintMood.entries.any { it.id == moodId }) key to moodId else null
        }.toMap()
    }.getOrDefault(emptyMap())

    private fun isAppForeground(context: Context): Boolean {
        val state = ActivityManager.RunningAppProcessInfo()
        ActivityManager.getMyMemoryState(state)
        return state.importance == ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND ||
            state.importance == ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE
    }

    private companion object {
        const val MIN_MATCHES = 4
        const val PLAYBACK_ACTIVE_GRACE_MS = 2L * 60L * 1000L
        const val CHANNEL_ID = "soundprint_time_aware_nudges"
        const val NOTIFICATION_ID = 4520
    }
}
