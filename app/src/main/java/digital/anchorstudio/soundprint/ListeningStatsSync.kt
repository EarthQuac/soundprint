package digital.anchorstudio.soundprint

import android.content.Context
import android.util.Log
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import io.github.jan.supabase.auth.auth
import io.github.jan.supabase.postgrest.from
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
internal data class CloudListeningHistoryEvent(
    @SerialName("id") val id: String,
    @SerialName("user_id") val userId: String,
    @SerialName("track_id") val trackId: String,
    @SerialName("event_type") val eventType: String,
    @SerialName("timestamp") val timestamp: Long,
    @SerialName("position_ms") val positionMs: Long,
    @SerialName("duration_ms") val durationMs: Long
)

/**
 * Enqueues and cancels per-user WorkManager jobs that sync listening history between the
 * local library and the cloud. Jobs require a network connection and are unique per user
 * ([enqueueUniqueWork] with [ExistingWorkPolicy.APPEND_OR_REPLACE]).
 */
internal object ListeningStatsSync {
    private const val WORK_NAME_PREFIX = "soundprint-listening-stats-"

    fun enqueue(context: Context, userId: String) {
        if (userId.isBlank()) return
        val request = OneTimeWorkRequestBuilder<ListeningStatsSyncWorker>()
            .setInputData(workDataOf(ListeningStatsSyncWorker.INPUT_USER_ID to userId))
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .build()
            )
            .build()
        WorkManager.getInstance(context.applicationContext)
            .enqueueUniqueWork("${WORK_NAME_PREFIX}$userId", ExistingWorkPolicy.APPEND_OR_REPLACE, request)
    }

    fun cancel(context: Context, userId: String) {
        if (userId.isBlank()) return
        WorkManager.getInstance(context.applicationContext)
            .cancelUniqueWork("${WORK_NAME_PREFIX}$userId")
    }
}

/**
 * Background worker for bidirectional listening-history sync.
 *
 * On each run:
 * 1. Optionally wipes the cloud table for the current user when a local reset was requested.
 * 2. Uploads pending local events to the cloud in batches and marks them synced.
 * 3. Downloads remote pages and merges them into the local library.
 *
 * Every step is idempotent, so WorkManager may safely retry a partially failed run.
 */
internal class ListeningStatsSyncWorker(
    context: Context,
    params: androidx.work.WorkerParameters
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val userId = inputData.getString(INPUT_USER_ID)?.takeIf { it.isNotBlank() } ?: return Result.failure()
        if (!SoundprintListeningPreferences.historyEnabled(applicationContext)) return Result.success()

        return try {
            syncListeningStats(userId)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Log.w(TAG, "Listening statistics sync failed for user $userId; WorkManager will retry.", error)
            Result.retry()
        }
    }

    /**
     * Runs one full sync cycle for [userId] and returns its outcome.
     *
     * Returns [Result.retry] when the device is not signed in (WorkManager backs off and retries),
     * or [Result.success] when the signed-in account does not own [userId] or the cycle completes.
     * Network failures throw so [doWork] can log and request a retry.
     */
    private suspend fun syncListeningStats(userId: String): Result {
        val client = SoundprintSupabase.client
        val signedIn = client.auth.currentUserOrNull() ?: return Result.retry()
        if (signedIn.id != userId) return Result.success()

        val manager = MusicLibraryManager.getInstance(applicationContext)
        uploadPendingEvents(manager, userId)
        downloadRemoteEvents(manager, userId)
        return Result.success()
    }

    /**
     * Deletes the user's cloud history when a local reset is pending, then uploads all pending
     * local events in batches and marks each batch synced after a successful upsert.
     */
    private suspend fun uploadPendingEvents(manager: MusicLibraryManager, userId: String) {
        val client = SoundprintSupabase.client
        val preferences = applicationContext.getSharedPreferences(ACCOUNT_SECURITY_PREFS, Context.MODE_PRIVATE)
        val clearKey = "$CLEAR_CLOUD_KEY_PREFIX$userId"
        if (preferences.getBoolean(clearKey, false)) {
            client.from("listening_history").delete { filter { eq("user_id", userId) } }
            preferences.edit().remove(clearKey).apply()
        }

        while (true) {
            val pending = manager.pendingListeningEvents(userId, UPLOAD_FETCH_LIMIT)
            if (pending.isEmpty()) break
            pending.chunked(UPLOAD_BATCH_SIZE).forEach { batch ->
                val records = batch.mapNotNull { event ->
                    event.syncId?.let { id ->
                        CloudListeningHistoryEvent(
                            id, userId, event.trackId, event.type.name, event.timestamp,
                            event.positionMs, event.durationMs
                        )
                    }
                }
                if (records.isNotEmpty()) {
                    client.from("listening_history").upsert(records) { onConflict = "id" }
                    manager.markListeningEventsSynced(records.map { it.id })
                }
            }
            if (pending.size < UPLOAD_FETCH_LIMIT) break
        }
    }

    /**
     * Downloads remote history pages for [userId] and merges each row into the local library,
     * skipping rows whose event type cannot be parsed.
     */
    private suspend fun downloadRemoteEvents(manager: MusicLibraryManager, userId: String) {
        val client = SoundprintSupabase.client
        var offset = 0
        while (true) {
            val rows = client.from("listening_history").select {
                filter { eq("user_id", userId) }
                range(offset.toLong()..(offset + PAGE_SIZE - 1).toLong())
            }.decodeList<CloudListeningHistoryEvent>()
            if (rows.isEmpty()) break
            rows.forEach { row ->
                val type = runCatching { HistoryEventType.valueOf(row.eventType) }.getOrNull() ?: return@forEach
                manager.mergeRemoteListeningEvent(
                    LibraryHistoryEvent(
                        0L, row.trackId, type, row.timestamp, row.positionMs, row.durationMs,
                        row.id, row.userId, true
                    )
                )
            }
            if (rows.size < PAGE_SIZE) break
            offset += rows.size
        }
    }

    companion object {
        const val INPUT_USER_ID = "listening_stats_user_id"
        private const val PAGE_SIZE = 500
        private const val UPLOAD_FETCH_LIMIT = 1000
        private const val UPLOAD_BATCH_SIZE = 200
        private const val ACCOUNT_SECURITY_PREFS = "soundprint_account_security"
        private const val CLEAR_CLOUD_KEY_PREFIX = "listening_stats_clear_cloud_"
        private const val TAG = "ListeningStatsSync"
    }
}
