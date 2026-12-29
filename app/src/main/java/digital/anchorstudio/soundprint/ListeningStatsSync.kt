package digital.anchorstudio.soundprint

import android.content.Context
import android.util.Log
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import io.github.jan.supabase.auth.auth
import io.github.jan.supabase.postgrest.from
import io.github.jan.supabase.postgrest.query.Order
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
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
    private const val ACCOUNT_SECURITY_PREFS = "soundprint_account_security"
    private const val ACTIVE_USER_ID_KEY = "listening_stats_sync_user_id"
    private val resets = AtomicLong()
    internal val generation: Long get() = resets.get()

    internal fun requestReset(context: Context, owner: String) = updateReset(context, owner, requested = true)

    internal fun undoReset(context: Context, owner: String) = updateReset(context, owner, requested = false)

    private fun updateReset(context: Context, owner: String, requested: Boolean) {
        require(owner.isNotBlank())
        synchronized(SoundprintTimeAwareIntelligence.deliveryLock) {
            resets.incrementAndGet()
            val editor = context.applicationContext.getSharedPreferences(ACCOUNT_SECURITY_PREFS, Context.MODE_PRIVATE).edit()
            val key = "listening_stats_clear_cloud_$owner"
            if (requested) editor.putBoolean(key, true) else editor.remove(key)
            check(editor.commit()) { "Could not persist the history reset." }
        }
    }

    /**
     * Persist the account that owns newly recorded events. This never reassigns existing
     * local events: their owner is immutable, preventing account-switch history leakage.
     * Returns the previous owner so callers can cancel its queued work when appropriate.
     */
    @Synchronized
    internal fun persistActiveAccount(context: Context, userId: String?): String? {
        val preferences = context.applicationContext.getSharedPreferences(ACCOUNT_SECURITY_PREFS, Context.MODE_PRIVATE)
        val previous = preferences.getString(ACTIVE_USER_ID_KEY, null)?.takeIf { it.isNotBlank() }
        val normalized = userId?.takeIf { it.isNotBlank() }
        if (previous != normalized) {
            val editor = preferences.edit()
            if (normalized == null) editor.remove(ACTIVE_USER_ID_KEY)
            else editor.putString(ACTIVE_USER_ID_KEY, normalized)
            check(editor.commit()) { "Could not persist the listening-history account owner." }
        }
        return previous
    }

    /** The account that owns newly recorded events on this device, if any. */
    internal fun activeAccountId(context: Context): String? =
        context.applicationContext.getSharedPreferences(ACCOUNT_SECURITY_PREFS, Context.MODE_PRIVATE)
            .getString(ACTIVE_USER_ID_KEY, null)?.takeIf { it.isNotBlank() }

    fun onAuthenticatedAccount(context: Context, userId: String) {
        if (userId.isBlank()) return
        val previous = persistActiveAccount(context, userId)
        if (previous != null && previous != userId) cancel(context, previous)
        if (SoundprintListeningPreferences.historyEnabled(context) && SoundprintListeningPreferences.cloudSyncEnabled(context)) enqueue(context, userId)
        RoutineIntelligenceSync.onAuthenticatedAccount(context, userId)
    }

    fun onSignedOut(context: Context) {
        val previous = persistActiveAccount(context, null)
        if (previous != null) cancel(context, previous)
        RoutineIntelligenceSync.onSignedOut(context)
    }

    fun onHistoryPreferenceChanged(context: Context, enabled: Boolean) {
        val preferences = context.applicationContext.getSharedPreferences(ACCOUNT_SECURITY_PREFS, Context.MODE_PRIVATE)
        val userId = preferences.getString(ACTIVE_USER_ID_KEY, null)?.takeIf { it.isNotBlank() } ?: return
        if (enabled) enqueue(context, userId) else cancel(context, userId)
        RoutineIntelligenceSync.onPreferenceChanged(context, enabled && RoutineIntelligenceSync.syncPreferencesAllow(context))
    }

    fun onCloudSyncPreferenceChanged(context: Context, enabled: Boolean) {
        val preferences = context.applicationContext.getSharedPreferences(ACCOUNT_SECURITY_PREFS, Context.MODE_PRIVATE)
        val userId = preferences.getString(ACTIVE_USER_ID_KEY, null)?.takeIf { it.isNotBlank() } ?: return
        if (enabled && SoundprintListeningPreferences.historyEnabled(context)) enqueue(context, userId)
        else cancel(context, userId)
        RoutineIntelligenceSync.onPreferenceChanged(context, enabled && RoutineIntelligenceSync.syncPreferencesAllow(context))
    }

    // Never append one network job for every playback tick. A running job can have
    // one queued successor, so a final tick during the download is not dropped.
    private val queued = mutableMapOf<String, UUID>()

    @Synchronized
    internal fun releaseQueued(userId: String, requestId: UUID? = null) {
        if (requestId == null || queued[userId] == requestId) queued.remove(userId)
    }

    @Synchronized
    fun enqueue(context: Context, userId: String) {
        if (userId.isBlank() || userId != activeAccountId(context) || userId in queued ||
            !SoundprintListeningPreferences.historyEnabled(context) ||
            !SoundprintListeningPreferences.cloudSyncEnabled(context)) return
        val request = OneTimeWorkRequestBuilder<ListeningStatsSyncWorker>()
            .setInputData(workDataOf(ListeningStatsSyncWorker.INPUT_USER_ID to userId))
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, SyncWork.initialBackoffSeconds(), TimeUnit.SECONDS)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        val future = WorkManager.getInstance(context.applicationContext)
            .enqueueUniqueWork("$WORK_NAME_PREFIX$userId", ExistingWorkPolicy.APPEND_OR_REPLACE, request).result
        queued[userId] = request.id
        future.addListener({
            try {
                future.get()
            } catch (error: Exception) {
                releaseQueued(userId, request.id)
                if (error is InterruptedException) Thread.currentThread().interrupt()
                Log.w("ListeningStatsSync", "Could not enqueue history sync. Events remain local.")
            }
        }, { it.run() })
    }

    @Synchronized
    fun cancel(context: Context, userId: String) {
        if (userId.isBlank()) return
        releaseQueued(userId)
        WorkManager.getInstance(context.applicationContext)
            .cancelUniqueWork("$WORK_NAME_PREFIX$userId")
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
        ListeningStatsSync.releaseQueued(userId, id)
        if (!preferencesAllow(userId)) return Result.success()
        return try {
            SoundprintProAccess.awaitSessionResolved()
            val signedIn = SoundprintSupabase.client.auth.currentUserOrNull() ?: return failure(userId)
            if (signedIn.id != userId) return Result.success()
            SoundprintDataPrivacy.reconcile(applicationContext, userId)
            val manager = MusicLibraryManager.getInstance(applicationContext)
            val generation = synchronized(SoundprintTimeAwareIntelligence.deliveryLock) { ListeningStatsSync.generation }
            fun allowed() = generation == ListeningStatsSync.generation && preferencesAllow(userId) &&
                SoundprintSupabase.client.auth.currentUserOrNull()?.id == userId
            uploadPendingEvents(manager, userId, ::allowed)
            downloadRemoteEvents(manager, userId, ::allowed)
            Result.success()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            failure(userId, error)
        }
    }

    private fun failure(userId: String, error: Exception? = null): Result {
        // WorkManager fails the existing chain as well on terminal failure.
        if (!SyncWork.shouldRetry(runAttemptCount, error)) ListeningStatsSync.releaseQueued(userId)
        return SyncWork.failure(TAG, runAttemptCount, error)
    }

    private fun preferencesAllow(userId: String): Boolean =
        ListeningStatsSync.activeAccountId(applicationContext) == userId &&
            SoundprintListeningPreferences.historyEnabled(applicationContext) &&
            SoundprintListeningPreferences.cloudSyncEnabled(applicationContext)

    private suspend fun uploadPendingEvents(
        manager: MusicLibraryManager, userId: String, allowed: () -> Boolean
    ) {
        val client = SoundprintSupabase.client
        val preferences = applicationContext.getSharedPreferences(ACCOUNT_SECURITY_PREFS, Context.MODE_PRIVATE)
        val clearKey = "$CLEAR_CLOUD_KEY_PREFIX$userId"
        if (preferences.getBoolean(clearKey, false) && allowed()) {
            val deleted = SoundprintLimits.withNetwork {
                if (!allowed() || !preferences.getBoolean(clearKey, false)) return@withNetwork false
                client.from("listening_history").delete { filter { eq("user_id", userId) } }
                true
            }
            currentCoroutineContext().ensureActive()
            synchronized(SoundprintTimeAwareIntelligence.deliveryLock) {
                if (!deleted || !allowed()) return
                check(preferences.edit().remove(clearKey).commit()) { "Could not finish the history reset." }
            }
        }
        while (allowed()) {
            currentCoroutineContext().ensureActive()
            val pending = manager.pendingListeningEvents(userId, SoundprintLimits.BATCH_SIZE)
            if (pending.isEmpty()) return
            val records = pending.map { event ->
                val syncId = event.syncId
                check(event.ownerUserId == userId && !syncId.isNullOrBlank()) { "Invalid history owner or ID." }
                CloudListeningHistoryEvent(
                    syncId, userId, event.trackId, event.type.name, event.timestamp,
                    event.positionMs, event.durationMs
                )
            }
            val uploaded = SoundprintLimits.withNetwork {
                if (!allowed()) return@withNetwork false
                client.from("listening_history").upsert(records) { onConflict = "id" }
                true
            }
            currentCoroutineContext().ensureActive()
            synchronized(SoundprintTimeAwareIntelligence.deliveryLock) {
                if (!uploaded || !allowed()) return
                manager.markListeningEventsSynced(records.map { it.id })
            }
        }
    }

    /** Seek by immutable UUID, not offset: concurrent deletions cannot skip the next event. */
    private suspend fun downloadRemoteEvents(
        manager: MusicLibraryManager, userId: String, allowed: () -> Boolean
    ) {
        val client = SoundprintSupabase.client
        consumeSyncPages<CloudListeningHistoryEvent, String>(
            allowed = allowed,
            fetch = { after ->
                SoundprintLimits.withNetwork {
                    if (!allowed()) return@withNetwork emptyList<CloudListeningHistoryEvent>()
                    client.from("listening_history").select {
                        filter {
                            eq("user_id", userId)
                            if (after != null) gt("id", after)
                        }
                        order("id", Order.ASCENDING)
                        limit(SoundprintLimits.BATCH_SIZE.toLong())
                    }.decodeList<CloudListeningHistoryEvent>()
                }
            },
            cursor = { it.id }
        ) { rows ->
            val events = rows.map { row ->
                check(row.userId == userId && row.id.isNotBlank()) { "Invalid remote history owner or ID." }
                LibraryHistoryEvent(
                    0L, row.trackId, HistoryEventType.valueOf(row.eventType), row.timestamp, row.positionMs,
                    row.durationMs, row.id, row.userId, true
                )
            }
            synchronized(SoundprintTimeAwareIntelligence.deliveryLock) {
                if (allowed()) manager.mergeRemoteListeningEvents(events)
            }
        }
    }

    companion object {
        const val INPUT_USER_ID = "listening_stats_user_id"
        private const val ACCOUNT_SECURITY_PREFS = "soundprint_account_security"
        private const val CLEAR_CLOUD_KEY_PREFIX = "listening_stats_clear_cloud_"
        private const val TAG = "ListeningStatsSync"
    }
}
