package digital.anchorstudio.soundprint

import android.content.Context
import android.util.Log
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import io.github.jan.supabase.auth.auth
import io.github.jan.supabase.postgrest.from
import io.github.jan.supabase.postgrest.query.Order
import java.util.Locale
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
internal data class CloudRecommendationTrack(
    @SerialName("title") val title: String,
    @SerialName("artist") val artist: String,
    @SerialName("duration_ms") val durationMs: Long
)

@Serializable
internal data class CloudIntelligenceRecommendation(
    @SerialName("id") val id: String,
    @SerialName("user_id") val userId: String,
    @SerialName("mood_id") val moodId: String,
    @SerialName("title") val title: String,
    @SerialName("source") val source: String,
    @SerialName("reason") val reason: String,
    @SerialName("created_at_ms") val createdAtMs: Long,
    @SerialName("tracks") val tracks: List<CloudRecommendationTrack>
)

internal data class RecommendationLibraryTrack(
    val id: String,
    val title: String,
    val artist: String,
    val durationMs: Long
)

private val recommendationWhitespace = Regex("\\s+")

private fun recommendationTrackKey(title: String, artist: String): String =
    (title.trim().lowercase(Locale.ROOT) + "\u0000" + artist.trim().lowercase(Locale.ROOT))
        .replace(recommendationWhitespace, " ")

/**
 * Local track IDs are random per install, so cloud copies carry title/artist/duration and are
 * matched back to the songs that exist in this device's library.
 */
internal fun matchRecommendationTracks(
    references: List<CloudRecommendationTrack>,
    library: List<RecommendationLibraryTrack>
): List<String> {
    val byKey = library.groupBy { recommendationTrackKey(it.title, it.artist) }
    return references.mapNotNull { reference ->
        val candidates = byKey[recommendationTrackKey(reference.title, reference.artist)] ?: return@mapNotNull null
        val best = candidates.minByOrNull { abs(it.durationMs - reference.durationMs) } ?: return@mapNotNull null
        val durationsKnown = reference.durationMs > 0L && best.durationMs > 0L
        if (durationsKnown && abs(best.durationMs - reference.durationMs) > 3_000L) null else best.id
    }.distinct()
}

/**
 * Saves generated time-based and routine mixes to the signed-in account and restores them on
 * the same or another device. Runs only while signed in, Pro, cloud sync and music
 * recommendations are on; routine mixes additionally need history and routine learning.
 */
internal object IntelligenceRecommendationSync {
    private const val WORK_SYNC = "soundprint-intelligence-recommendations-sync"
    private const val WORK_DELETE = "soundprint-intelligence-recommendations-delete"
    private const val PREFS = "soundprint_intelligence_private"
    private const val KEY_OWNER = "cloud_sync_owner"
    internal const val KEY_CLOUD_HAS_ROWS = "cloud_has_rows"
    internal const val INPUT_ACTION = "intelligence_sync_action"
    internal const val ACTION_SYNC = "sync"
    internal const val ACTION_DELETE_ALL = "delete_all"
    internal const val ACTION_DELETE_ROUTINE = "delete_routine"

    private fun networkConstraints() =
        Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Switching accounts drops the previous account's local mixes so they never upload to the new one. */
    fun onAuthenticatedAccount(context: Context, userId: String) {
        if (userId.isBlank()) return
        val app = context.applicationContext
        val previous = prefs(app).getString(KEY_OWNER, null)?.takeIf { it.isNotBlank() }
        if (previous != null && previous != userId) {
            synchronized(SoundprintTimeAwareIntelligence.deliveryLock) {
                SoundprintIntelligenceStore.clearAll(app)
            }
            prefs(app).edit().remove(KEY_CLOUD_HAS_ROWS).apply()
        }
        prefs(app).edit().putString(KEY_OWNER, userId).apply()
        enqueueSync(app)
    }

    fun onSignedOut(context: Context) {
        val workManager = WorkManager.getInstance(context.applicationContext)
        workManager.cancelUniqueWork(WORK_SYNC)
        workManager.cancelUniqueWork(WORK_DELETE)
    }

    fun onCloudSyncPreferenceChanged(context: Context, enabled: Boolean) {
        if (enabled) enqueueSync(context)
        else WorkManager.getInstance(context.applicationContext).cancelUniqueWork(WORK_SYNC)
    }

    fun enqueueSync(context: Context) {
        val app = context.applicationContext
        if (!SoundprintListeningPreferences.cloudSyncEnabled(app) ||
            !SoundprintListeningPreferences.musicRecommendationsEnabled(app) ||
            !SoundprintProAccess.hasSession()
        ) return
        val request = OneTimeWorkRequestBuilder<IntelligenceRecommendationSyncWorker>()
            .setInputData(workDataOf(INPUT_ACTION to ACTION_SYNC))
            .setConstraints(networkConstraints())
            .build()
        WorkManager.getInstance(app).enqueueUniqueWork(WORK_SYNC, ExistingWorkPolicy.APPEND_OR_REPLACE, request)
    }

    /** Removes cloud copies when the user turns recommendations off, loses Pro, or resets the library. */
    fun enqueueDelete(context: Context, routineOnly: Boolean) {
        val app = context.applicationContext
        if (!prefs(app).getBoolean(KEY_CLOUD_HAS_ROWS, false) || !SoundprintProAccess.hasSession()) return
        val request = OneTimeWorkRequestBuilder<IntelligenceRecommendationSyncWorker>()
            .setInputData(workDataOf(INPUT_ACTION to if (routineOnly) ACTION_DELETE_ROUTINE else ACTION_DELETE_ALL))
            .setConstraints(networkConstraints())
            .build()
        WorkManager.getInstance(app).enqueueUniqueWork(WORK_DELETE, ExistingWorkPolicy.APPEND_OR_REPLACE, request)
    }
}

internal class IntelligenceRecommendationSyncWorker(
    context: Context,
    params: WorkerParameters
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result = try {
        when (inputData.getString(IntelligenceRecommendationSync.INPUT_ACTION)) {
            IntelligenceRecommendationSync.ACTION_DELETE_ALL -> deleteCloudCopies(routineOnly = false)
            IntelligenceRecommendationSync.ACTION_DELETE_ROUTINE -> deleteCloudCopies(routineOnly = true)
            else -> sync()
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        Log.w(TAG, "Recommendation sync failed; WorkManager will retry.", error)
        Result.retry()
    }

    private fun prefs() = applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun stillAllowed(userId: String): Boolean =
        SoundprintListeningPreferences.cloudSyncEnabled(applicationContext) &&
            SoundprintListeningPreferences.musicRecommendationsEnabled(applicationContext) &&
            SoundprintSupabase.client.auth.currentUserOrNull()?.id == userId

    private fun routineAllowed(): Boolean =
        SoundprintListeningPreferences.historyEnabled(applicationContext) &&
            SoundprintListeningPreferences.routineLearningEnabled(applicationContext) &&
            SoundprintListeningPreferences.routineRecommendationsEnabled(applicationContext)

    private suspend fun deleteCloudCopies(routineOnly: Boolean): Result {
        val user = SoundprintSupabase.client.auth.currentUserOrNull() ?: return Result.retry()
        SoundprintSupabase.client.from(TABLE).delete {
            filter {
                eq("user_id", user.id)
                if (routineOnly) eq("source", "PERSONAL_ROUTINE")
            }
        }
        if (!routineOnly) prefs().edit().remove(IntelligenceRecommendationSync.KEY_CLOUD_HAS_ROWS).apply()
        return Result.success()
    }

    private suspend fun sync(): Result {
        val app = applicationContext
        if (!SoundprintListeningPreferences.cloudSyncEnabled(app) ||
            !SoundprintListeningPreferences.musicRecommendationsEnabled(app)
        ) return Result.success()
        val user = SoundprintSupabase.client.auth.currentUserOrNull() ?: return Result.retry()
        SoundprintProGate.restoreCached(app)
        if (!SoundprintProGate.isResolved) {
            val status = runCatching { SoundprintProAccess.refresh() }.getOrNull() ?: return Result.retry()
            SoundprintProGate.updateEntitlement(status.hasPro, status.canWriteSoundprintArtworkToFile)
        }
        if (!SoundprintProGate.hasPro) return Result.success()

        val library = MusicLibraryManager.getInstance(app).allSongs().filter { it.uri.isNotBlank() }
        upload(user.id, library)
        if (stillAllowed(user.id)) download(user.id, library)
        return Result.success()
    }

    private suspend fun upload(userId: String, library: List<MusicTrack>) {
        val byId = library.associateBy { it.id }
        val allowRoutine = routineAllowed()
        val rows = SoundprintIntelligenceStore.list(applicationContext).mapNotNull { recommendation ->
            if (recommendation.source == "PERSONAL_ROUTINE" && !allowRoutine) return@mapNotNull null
            val tracks = recommendation.trackIds.mapNotNull { byId[it] }.map {
                CloudRecommendationTrack(it.title.take(300), it.artist.take(300), it.durationMs.coerceAtLeast(0L))
            }
            if (tracks.size < MIN_TRACKS) return@mapNotNull null
            CloudIntelligenceRecommendation(
                recommendation.id, userId, recommendation.moodId, recommendation.title,
                recommendation.source, recommendation.reason, recommendation.createdAt, tracks
            )
        }
        val client = SoundprintSupabase.client
        if (rows.isNotEmpty() && stillAllowed(userId)) {
            client.from(TABLE).upsert(rows) { onConflict = "id" }
            prefs().edit().putBoolean(IntelligenceRecommendationSync.KEY_CLOUD_HAS_ROWS, true).apply()
        }
        if (stillAllowed(userId)) {
            val cutoff = System.currentTimeMillis() - FRESH_WINDOW_MS
            client.from(TABLE).delete {
                filter {
                    eq("user_id", userId)
                    lt("created_at_ms", cutoff)
                }
            }
        }
    }

    private suspend fun download(userId: String, library: List<MusicTrack>) {
        val now = System.currentTimeMillis()
        val rows = SoundprintSupabase.client.from(TABLE).select {
            filter {
                eq("user_id", userId)
                gte("created_at_ms", now - FRESH_WINDOW_MS)
            }
            order("created_at_ms", Order.DESCENDING)
            limit(MAX_ROWS)
        }.decodeList<CloudIntelligenceRecommendation>()
        if (rows.isEmpty()) return

        val localIds = SoundprintIntelligenceStore.list(applicationContext).map { it.id }.toSet()
        val libraryTracks = library.map { RecommendationLibraryTrack(it.id, it.title, it.artist, it.durationMs) }
        val allowRoutine = routineAllowed()
        val knownMoods = SoundprintMood.entries.map { it.id }.toSet()
        // Oldest first, so the newest restored mix ends up first in the local list.
        rows.filter { it.id !in localIds }.sortedBy { it.createdAtMs }.forEach { row ->
            if (!stillAllowed(userId)) return
            if (row.source != "TIME_BASED" && row.source != "PERSONAL_ROUTINE") return@forEach
            if (row.source == "PERSONAL_ROUTINE" && !allowRoutine) return@forEach
            if (row.moodId !in knownMoods || !isPrivateRecommendationFresh(row.createdAtMs, now)) return@forEach
            val trackIds = matchRecommendationTracks(row.tracks, libraryTracks).take(MAX_TRACKS)
            if (trackIds.size < MIN_TRACKS) return@forEach
            synchronized(SoundprintTimeAwareIntelligence.deliveryLock) {
                if (SoundprintListeningPreferences.musicRecommendationsEnabled(applicationContext)) {
                    SoundprintIntelligenceStore.save(
                        applicationContext,
                        SoundprintPrivateRecommendation(
                            id = row.id,
                            title = row.title.take(100),
                            moodId = row.moodId,
                            trackIds = trackIds,
                            createdAt = row.createdAtMs,
                            source = row.source,
                            reason = row.reason.take(240)
                        )
                    )
                }
            }
        }
    }

    private companion object {
        const val TABLE = "intelligence_recommendations"
        const val PREFS = "soundprint_intelligence_private"
        const val TAG = "RecommendationSync"
        const val MIN_TRACKS = 4
        const val MAX_TRACKS = 40
        const val MAX_ROWS = 20L
        const val FRESH_WINDOW_MS = 30L * 24L * 60L * 60L * 1000L
    }
}
