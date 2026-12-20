package digital.anchorstudio.soundprint

import android.app.ActivityManager
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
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

/** Private intelligence presets never enter managed_playlists unless the user explicitly saves one. */
internal object SoundprintIntelligenceStore {
    private const val PREFS = "soundprint_intelligence_private"
    private const val KEY_RECOMMENDATIONS = "recommendations_v1"

    private fun preferences(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun save(context: Context, recommendation: SoundprintPrivateRecommendation): Boolean {
        val prefs = preferences(context)
        val existing = runCatching {
            JSONArray(prefs.getString(KEY_RECOMMENDATIONS, "[]") ?: "[]")
        }.getOrDefault(JSONArray())
        val next = JSONArray()
        next.put(recommendation.toJson())
        for (index in 0 until existing.length()) {
            val item = existing.optJSONObject(index) ?: continue
            if (item.optString("id") != recommendation.id &&
                isPrivateRecommendationFresh(item.optLong("createdAt", 0L), System.currentTimeMillis()) &&
                next.length() < 20
            ) next.put(item)
        }
        return prefs.edit().putString(KEY_RECOMMENDATIONS, next.toString()).commit()
    }

    fun get(context: Context, id: String): SoundprintPrivateRecommendation? {
        if (!SoundprintProGate.isResolved || !SoundprintProGate.hasPro) return null
        if (!SoundprintListeningPreferences.musicRecommendationsEnabled(context)) return null
        val array = runCatching {
            JSONArray(preferences(context).getString(KEY_RECOMMENDATIONS, "[]") ?: "[]")
        }.getOrDefault(JSONArray())
        val now = System.currentTimeMillis()
        for (index in 0 until array.length()) {
            val item = array.optJSONObject(index) ?: continue
            if (item.optString("id") != id) continue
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
                require(source != "PERSONAL_ROUTINE" || SoundprintListeningPreferences.historyEnabled(context)) {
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
        return null
    }

    /** Every currently valid recommendation (empty while Pro or music recommendations are off). */
    fun list(context: Context): List<SoundprintPrivateRecommendation> {
        val array = runCatching {
            JSONArray(preferences(context).getString(KEY_RECOMMENDATIONS, "[]") ?: "[]")
        }.getOrDefault(JSONArray())
        return (0 until array.length())
            .mapNotNull { array.optJSONObject(it)?.optString("id")?.takeIf { id -> id.isNotBlank() } }
            .mapNotNull { get(context, it) }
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

    fun clearAll(context: Context) {
        preferences(context).edit().remove(KEY_RECOMMENDATIONS).commit()
    }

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
        prefs.edit().putString(KEY_RECOMMENDATIONS, retained.toString()).commit()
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
    in 5..9 -> listOf("energize", "hype", "feel_good")
    in 10..15 -> listOf("studying", "focus", "feel_good", "energize")
    in 16..20 -> listOf("after_work", "romantic", "winding_down", "peaceful")
    else -> listOf("sleep", "peaceful", "night_walking", "romantic")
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
        if (!SoundprintListeningPreferences.musicRecommendationsEnabled(app)) {
            workManager.cancelUniqueWork(PERIODIC_WORK)
            workManager.cancelUniqueWork(EVALUATION_WORK)
            return
        }
        val request = PeriodicWorkRequestBuilder<SoundprintIntelligenceWorker>(15, TimeUnit.MINUTES).build()
        workManager.enqueueUniquePeriodicWork(PERIODIC_WORK, ExistingPeriodicWorkPolicy.KEEP, request)
    }

    fun cancelPendingNotification(context: Context) {
        SoundprintNotificationCenter.cancel(context, 4520)
    }

    fun clearPrivateRecommendations(context: Context) {
        SoundprintIntelligenceStore.clearAll(context)
        val prefs = context.applicationContext.getSharedPreferences("soundprint_intelligence_private", Context.MODE_PRIVATE)
        prefs.edit().remove("last_nudge_day").remove("last_nudge_id").remove("last_nudge_at").remove("last_evaluation_at").commit()
        SoundprintNotificationCenter.cancel(context, 4520)
        IntelligenceRecommendationSync.enqueueDelete(context, routineOnly = false)
    }

    fun clearPersonalRoutineRecommendations(context: Context) {
        IntelligenceRecommendationSync.enqueueDelete(context, routineOnly = true)
        if (SoundprintIntelligenceStore.clearPersonalRoutineRecommendations(context)) {
            val prefs = context.applicationContext.getSharedPreferences("soundprint_intelligence_private", Context.MODE_PRIVATE)
            prefs.edit().remove("last_nudge_day").remove("last_nudge_id").remove("last_nudge_at").commit()
            SoundprintNotificationCenter.cancel(context, 4520)
        }
    }

    fun evaluateAfterLibraryScan(context: Context) {
        val request = OneTimeWorkRequestBuilder<SoundprintIntelligenceWorker>()
            .setInputData(workDataOf(INPUT_FORCE_EVALUATION to true))
            .setInitialDelay(1, TimeUnit.MINUTES)
            .build()
        WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(
            EVALUATION_WORK, ExistingWorkPolicy.REPLACE, request
        )
    }
}

class SoundprintIntelligenceWorker(
    context: Context,
    parameters: WorkerParameters
) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        val app = applicationContext
        // WorkManager can start this worker after process death without MainActivity having run.
        SoundprintProGate.restoreCached(app)
        val prefs = app.getSharedPreferences("soundprint_intelligence_private", Context.MODE_PRIVATE)
        if (!SoundprintProGate.isResolved) {
            if (!SoundprintProAccess.hasSession()) {
                SoundprintProGate.updateEntitlement(false)
            } else {
                val status = runCatching { SoundprintProAccess.refresh() }.getOrNull()
                    ?: return Result.retry()
                SoundprintProGate.updateEntitlement(status.hasPro, status.canWriteSoundprintArtworkToFile)
            }
        }
        if (!SoundprintProGate.hasPro) {
            SoundprintTimeAwareIntelligence.clearPrivateRecommendations(app)
            return Result.success()
        }
        if (!SoundprintListeningPreferences.musicRecommendationsEnabled(app)) {
            SoundprintTimeAwareIntelligence.clearPrivateRecommendations(app)
            return Result.success()
        }

        val queue = PlaybackQueueStore(app).read()
        val queueAge = System.currentTimeMillis() - queue.savedAtMs
        if (queue.wasPlaying && queue.savedAtMs > 0L && queueAge < PLAYBACK_ACTIVE_GRACE_MS) return Result.success()

        val foregroundAtStart = isAppForeground(app)
        val notificationsEnabled = SoundprintListeningPreferences.recommendationNotificationsEnabled(app)
        if (!foregroundAtStart && notificationsEnabled) {
            ensureNotificationChannel(app)
            if (!canPostSystemNotification(app)) return Result.success()
        }

        val now = System.currentTimeMillis()
        val day = SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).format(Date(now))
        if (shouldThrottleIntelligenceNudge(prefs.getLong("last_nudge_at", 0L), now, prefs.getString("last_nudge_day", null), day)) return Result.success()
        val forceEvaluation = inputData.getBoolean(SoundprintTimeAwareIntelligence.INPUT_FORCE_EVALUATION, false)
        if (!shouldRunIntelligenceEvaluation(prefs.getLong("last_evaluation_at", 0L), now, forceEvaluation)) return Result.success()
        fun noRecommendation(): Result {
            prefs.edit().putLong("last_evaluation_at", now).apply()
            return Result.success()
        }

        val manager = MusicLibraryManager.getInstance(app)
        val tracks = manager.allSongs().filter { it.uri.isNotBlank() }
        if (tracks.isEmpty()) return noRecommendation()
        val trackById = tracks.associateBy { it.id }
        val profiles = tracks.mapNotNull { track ->
            manager.clapMoodProfile(track)?.let { track.id to it }
        }.toMap()
        val corrections = readMoodCorrections(app).filterKeys { id -> trackById.containsKey(id) }
        if (profiles.isEmpty() && corrections.isEmpty()) return noRecommendation()

        val calendar = Calendar.getInstance()
        calendar.timeInMillis = now
        val currentHour = calendar.get(Calendar.HOUR_OF_DAY)
        val routineEnabled = SoundprintListeningPreferences.historyEnabled(app) &&
            SoundprintListeningPreferences.routineLearningEnabled(app) &&
            SoundprintListeningPreferences.routineRecommendationsEnabled(app)
        val routineCandidate = if (routineEnabled) learnedRoutineMood(manager, profiles, corrections, currentHour, now) else null
        val routine = routineCandidate?.takeIf { candidate ->
            val expectedMinute = learnedRoutineMinuteOfDay(manager, profiles, corrections, candidate, currentHour, now)
            expectedMinute != null && routineLeadTimeWindowMatches(
                now,
                expectedMinute,
                SoundprintListeningPreferences.routineLeadTimeMinutes(app)
            )
        }
        // Do not let a generic clock-based suggestion consume the daily notification slot
        // while a learned routine is waiting for its configured lead-time window.
        if (routineCandidate != null && routine == null) return noRecommendation()
        val routineMatches = routine?.let { rankedMatches(it, tracks, profiles, corrections) }.orEmpty()
        val chosen = if (routine != null && routineMatches.size >= MIN_MATCHES) {
            Triple(routine, routineMatches, "PERSONAL_ROUTINE")
        } else {
            val timeCandidates = timeBasedVibeIds(currentHour).mapNotNull { id ->
                val candidate = SoundprintMood.entries.firstOrNull { it.id == id } ?: return@mapNotNull null
                val matches = rankedMatches(candidate, tracks, profiles, corrections)
                if (matches.size < MIN_MATCHES) null else candidate to matches
            }.maxByOrNull { (_, matches) ->
                matches.take(12).map { it.second }.average() + (matches.size.coerceAtMost(30) * 0.002)
            } ?: return noRecommendation()
            Triple(timeCandidates.first, timeCandidates.second, "TIME_BASED")
        }

        val mood = chosen.first
        val recommendationId = UUID.randomUUID().toString()
        val timeLabel = when (currentHour) {
            in 5..9 -> "the morning"
            in 10..15 -> "the day"
            in 16..20 -> "this evening"
            else -> "late night"
        }
        val reason = if (chosen.third == "PERSONAL_ROUTINE") {
            "You often play " + routineMusicLabel(mood) + " around this time."
        } else {
            "It's " + timeLabel + ", and these songs fit the moment."
        }
        val recommendation = SoundprintPrivateRecommendation(
            id = recommendationId,
            title = mixTitle(mood),
            moodId = mood.id,
            trackIds = chosen.second.map { it.first.id }.distinct(),
            createdAt = now,
            source = chosen.third,
            reason = reason
        )
        if (recommendation.trackIds.size < MIN_MATCHES || recommendation.trackIds.any { it !in trackById }) return noRecommendation()

        // The periodic check and post-scan check are separate WorkManager jobs. Serialize
        // their final delivery so they cannot race and emit two nudges for the same local day.
        synchronized(SoundprintTimeAwareIntelligence.deliveryLock) {
            // Re-check mutable privacy and library state after ranking. Settings or the library
            // may have changed while CLAP profiles and listening history were being evaluated.
            if (!SoundprintProGate.isResolved || !SoundprintProGate.hasPro ||
                !SoundprintListeningPreferences.musicRecommendationsEnabled(app)) {
                SoundprintTimeAwareIntelligence.clearPrivateRecommendations(app)
                return Result.success()
            }
            if (chosen.third == "PERSONAL_ROUTINE") {
                val stillEnabled = SoundprintListeningPreferences.historyEnabled(app) &&
                    SoundprintListeningPreferences.routineLearningEnabled(app) &&
                    SoundprintListeningPreferences.routineRecommendationsEnabled(app)
                val stillSupported = stillEnabled &&
                    learnedRoutineMood(manager, profiles, corrections, currentHour, now)?.id == mood.id
                if (!stillSupported) {
                    SoundprintTimeAwareIntelligence.clearPersonalRoutineRecommendations(app)
                    return noRecommendation()
                }
            }
            val currentTrackIds = manager.allSongs().map { it.id }.toSet()
            if (recommendation.trackIds.any { it !in currentTrackIds }) return noRecommendation()
            if (shouldThrottleIntelligenceNudge(prefs.getLong("last_nudge_at", 0L), now, prefs.getString("last_nudge_day", null), day)) return Result.success()
            if (!SoundprintIntelligenceStore.save(app, recommendation)) return Result.success()
            IntelligenceRecommendationSync.enqueueSync(app)
            val delivered = if (!SoundprintListeningPreferences.recommendationNotificationsEnabled(app)) {
                false
            } else if (isAppForeground(app)) {
                val openIntent = Intent(app, SoundprintIntelligenceRecommendationActivity::class.java)
                    .putExtra(SoundprintIntelligenceRecommendationActivity.EXTRA_RECOMMENDATION_ID, recommendation.id)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                SoundprintNotificationCenter.infoWithAction(
                    notificationTitle(recommendation.moodId),
                    "${recommendation.trackIds.size} songs are ready. ${recommendation.reason}",
                    "Open mix"
                ) { app.startActivity(openIntent) }
                true
            } else {
                postRecommendationNotification(app, recommendation, recommendation.trackIds.size)
            }
            prefs.edit().putLong("last_evaluation_at", now).apply()
            if (delivered) {
                prefs.edit()
                    .putString("last_nudge_day", day)
                    .putString("last_nudge_id", recommendationId)
                    .putLong("last_nudge_at", now)
                    .commit()
            }
        }
        return Result.success()
    }

    private fun learnedRoutineMood(
        manager: MusicLibraryManager,
        profiles: Map<String, ClapMoodProfile>,
        corrections: Map<String, String>,
        currentHour: Int,
        now: Long
    ): SoundprintMood? {
        val since = now - 28L * 24L * 60L * 60L * 1000L
        val listeningEvents = manager.listeningEvents(10000)
            .filter { it.type == HistoryEventType.LISTEN && it.timestamp in since..now }
            .filter { event ->
                val c = Calendar.getInstance().apply { timeInMillis = event.timestamp }
                val distance = kotlin.math.abs(c.get(Calendar.HOUR_OF_DAY) - currentHour)
                minOf(distance, 24 - distance) <= 1
            }
        // Aggregate listening-time samples into one track/day session. A quick tap or skip
        // cannot teach a routine; a song must receive at least 30 seconds of actual listening.
        val sessions = listeningEvents.groupBy { event ->
            val c = Calendar.getInstance().apply { timeInMillis = event.timestamp }
            event.trackId to (c.get(Calendar.YEAR) * 1000 + c.get(Calendar.DAY_OF_YEAR))
        }
        val samples = sessions.mapNotNull { (session, events) ->
            if (events.sumOf { it.positionMs.coerceAtLeast(0L) } < MIN_ROUTINE_LISTEN_MS) return@mapNotNull null
            val correctedMood = corrections[session.first]?.let { id -> SoundprintMood.entries.firstOrNull { it.id == id } }
            val profile = profiles[session.first]
            val mood = correctedMood ?: profile?.let { currentProfile ->
                SoundprintMood.entries
                    .mapNotNull { candidate -> currentProfile.similarity(candidate)?.let { candidate to it } }
                    .filter { it.second >= CLAP_MOOD_CONFIDENCE_THRESHOLD }
                    .maxByOrNull { it.second }?.first
            } ?: return@mapNotNull null
            mood to session.second
        }
        if (samples.isEmpty()) return null
        val ranked = samples.groupBy { it.first }.mapValues { (_, values) ->
            values.size to values.map { it.second }.distinct().size
        }.filterValues { (plays, days) ->
            hasStrongRoutineEvidence(days, plays, plays.toFloat() / samples.size.toFloat())
        }
        return ranked.maxByOrNull { (_, counts) ->
            counts.first.toFloat() / samples.size.toFloat() + counts.second * 0.01f
        }?.key
    }

    private fun learnedRoutineMinuteOfDay(
        manager: MusicLibraryManager,
        profiles: Map<String, ClapMoodProfile>,
        corrections: Map<String, String>,
        mood: SoundprintMood,
        currentHour: Int,
        now: Long
    ): Int? {
        val since = now - 28L * 24L * 60L * 60L * 1000L
        val events = manager.listeningEvents(10000).filter { event ->
            if (event.type != HistoryEventType.LISTEN || event.timestamp !in since..now) return@filter false
            val calendar = Calendar.getInstance().apply { timeInMillis = event.timestamp }
            val distance = kotlin.math.abs(calendar.get(Calendar.HOUR_OF_DAY) - currentHour)
            minOf(distance, 24 - distance) <= 1
        }

        // Learn the start of the routine for each day, not the average timestamp of every
        // listening sample (which would drift toward the middle of a long playlist).
        val dailyStarts = events.groupBy { event ->
            Calendar.getInstance().apply { timeInMillis = event.timestamp }.let {
                it.get(Calendar.YEAR) * 1000 + it.get(Calendar.DAY_OF_YEAR)
            }
        }.mapNotNull dayLoop@{ (_, dayEvents) ->
            val firstMatchingStart = dayEvents.groupBy { it.trackId }.mapNotNull sessionLoop@{ (trackId, samples) ->
                if (samples.sumOf { it.positionMs.coerceAtLeast(0L) } < MIN_ROUTINE_LISTEN_MS) return@sessionLoop null
                val corrected = corrections[trackId]
                val profile = profiles[trackId]
                val sessionMood = corrected?.let { id -> SoundprintMood.entries.firstOrNull { it.id == id } }
                    ?: profile?.let { currentProfile ->
                        SoundprintMood.entries.mapNotNull { candidate ->
                            currentProfile.similarity(candidate)?.let { candidate to it }
                        }.filter { it.second >= CLAP_MOOD_CONFIDENCE_THRESHOLD }.maxByOrNull { it.second }?.first
                    }
                if (sessionMood?.id != mood.id) return@sessionLoop null
                samples.minOfOrNull { it.timestamp }
            }.minOrNull() ?: return@dayLoop null

            Calendar.getInstance().apply { timeInMillis = firstMatchingStart }.let {
                it.get(Calendar.HOUR_OF_DAY) * 60 + it.get(Calendar.MINUTE)
            }
        }
        if (dailyStarts.size < 3) return null
        val radians = dailyStarts.map { it / 1440.0 * 2.0 * Math.PI }
        val x = radians.map { Math.cos(it) }.average()
        val y = radians.map { Math.sin(it) }.average()
        if (!x.isFinite() || !y.isFinite() || (kotlin.math.abs(x) + kotlin.math.abs(y)) < 0.0001) return null
        val angle = Math.atan2(y, x)
        return Math.floorMod((angle / (2.0 * Math.PI) * 1440.0).toInt(), 1440)
    }

    private fun rankedMatches(
        mood: SoundprintMood,
        tracks: List<MusicTrack>,
        profiles: Map<String, ClapMoodProfile>,
        corrections: Map<String, String>
    ): List<Pair<MusicTrack, Float>> = tracks.mapNotNull { track ->
        val profile = profiles[track.id]
        val correction = corrections[track.id]
        val score = clapMoodMatchScore(profile, correction, mood.id) ?: return@mapNotNull null
        if (!score.isFinite() || score < CLAP_MOOD_CONFIDENCE_THRESHOLD) null else track to score
    }.sortedByDescending { it.second }.take(MAX_RECOMMENDATION_TRACKS)

    private fun postRecommendationNotification(
        context: Context,
        recommendation: SoundprintPrivateRecommendation,
        count: Int
    ): Boolean {
        ensureNotificationChannel(context)
        val intent = Intent(context, SoundprintIntelligenceRecommendationActivity::class.java)
            .putExtra(SoundprintIntelligenceRecommendationActivity.EXTRA_RECOMMENDATION_ID, recommendation.id)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val pendingIntent = PendingIntent.getActivity(
            context,
            recommendation.id.hashCode(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val title = notificationTitle(recommendation.moodId)
        if (!canPostSystemNotification(context)) return false
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_notification)
            .setColor(SoundprintNotificationCenter.accentColor(context))
            .setContentTitle(title)
            .setContentText(recommendation.reason + " " + count + " songs are ready.")
            .setStyle(NotificationCompat.BigTextStyle().bigText(
                recommendation.reason + " " + count + " songs from your library are ready. Tap to explore your " + recommendation.title + "."
            ))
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

    private fun notificationTitle(moodId: String): String = when (moodId) {
        "morning_run" -> "Going on a morning run?"
        "studying" -> "Time to focus?"
        "after_work" -> "Unwinding after work?"
        "sleep" -> "Winding down for the night?"
        "work_out" -> "Ready to get moving?"
        "hype" -> "Need a little more energy?"
        "party" -> "Making plans tonight?"
        "road_trip" -> "Hitting the road?"
        "night_walking" -> "Going for a night walk?"
        "rainy_night_drive" -> "A rainy-night drive?"
        else -> "Music for this moment?"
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
            val channel = context.getSystemService(NotificationManager::class.java).getNotificationChannel(CHANNEL_ID)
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
        const val MIN_ROUTINE_LISTEN_MS = 30_000L
        const val MAX_RECOMMENDATION_TRACKS = 40
        const val CHANNEL_ID = "soundprint_time_aware_nudges"
        const val NOTIFICATION_ID = 4520
    }
}
