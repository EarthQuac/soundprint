package digital.anchorstudio.soundprint

import android.content.Context
import androidx.work.BackoffPolicy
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
import io.github.jan.supabase.postgrest.exception.PostgrestRestException
import io.github.jan.supabase.postgrest.query.Order
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
internal data class CloudRoutineObservation(
    @SerialName("user_id") val userId: String,
    @SerialName("day") val day: Int,
    @SerialName("mood_id") val moodId: String,
    @SerialName("hour") val hour: Int,
    @SerialName("start_minute") val startMinute: Int,
    @SerialName("sessions") val sessions: Int,
    @OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    @SerialName("privacy_epoch") val privacyEpoch: Long = 0L
)

/**
 * Saves what SoundPrint learned about the listener's routine (for example "workout music
 * around 4pm") to their account, so a new phone already knows it. The cloud copy holds moods,
 * days, hours and counts only, never songs. A new phone only recommends once its own library
 * has matching mood-scanned music; until then the routine simply waits.
 */
internal object RoutineIntelligenceSync {
    private const val WORK_SYNC = "soundprint-routine-intelligence-sync"
    private const val WORK_DELETE = "soundprint-routine-intelligence-delete"
    private const val PREFS = "soundprint_routine_intelligence"
    private const val KEY_OWNER = "sync_owner"
    private const val KEY_LAST_SYNC = "last_sync_at"
    internal const val KEY_CLOUD_HAS_ROWS = "cloud_has_rows"
    internal const val INPUT_ACTION = "routine_sync_action"
    internal const val INPUT_USER_ID = "routine_sync_user_id"
    internal const val INPUT_RESET = "routine_reset_id"
    internal const val ACTION_SYNC = "sync"
    internal const val ACTION_DELETE = "delete"
    private const val STALE_AFTER_MS = 6L * 60L * 60L * 1000L

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun constraints() = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

    internal fun syncPreferencesAllow(context: Context): Boolean =
        SoundprintListeningPreferences.cloudSyncEnabled(context) &&
            SoundprintListeningPreferences.historyEnabled(context) &&
            SoundprintListeningPreferences.routineLearningEnabled(context)

    /** Routines learned under another account never mix into this one. */
    fun onAuthenticatedAccount(context: Context, userId: String) {
        if (userId.isBlank()) return
        val app = context.applicationContext
        synchronized(SoundprintTimeAwareIntelligence.deliveryLock) {
            val previous = prefs(app).getString(KEY_OWNER, null)?.takeIf { it.isNotBlank() }
            if (previous != null && previous != userId) {
                WorkManager.getInstance(app).cancelUniqueWork(WORK_SYNC)
                WorkManager.getInstance(app).cancelUniqueWork(WORK_DELETE)
                SoundprintRoutineStore.clearAll(app)
                SoundprintTimeAwareIntelligence.clearPersonalRoutineRecommendations(app)
                prefs(app).edit().remove(KEY_CLOUD_HAS_ROWS).remove(KEY_LAST_SYNC).apply()
            }
            prefs(app).edit().putString(KEY_OWNER, userId).apply()
        }
        pendingReset(app, userId)?.let { enqueueDelete(app, userId, it) }
        enqueueSync(app)
    }

    fun onSignedOut(context: Context) {
        val manager = WorkManager.getInstance(context.applicationContext)
        manager.cancelUniqueWork(WORK_SYNC)
        manager.cancelUniqueWork(WORK_DELETE)
    }

    fun onPreferenceChanged(context: Context, allowed: Boolean) {
        if (allowed) enqueueSync(context)
        else WorkManager.getInstance(context.applicationContext).cancelUniqueWork(WORK_SYNC)
    }

    fun enqueueSync(context: Context) {
        val app = context.applicationContext
        val ownerId = prefs(app).getString(KEY_OWNER, null)?.takeIf { it.isNotBlank() } ?: return
        if (!syncPreferencesAllow(app) || SoundprintProAccess.currentUserId() != ownerId) return
        val request = OneTimeWorkRequestBuilder<RoutineIntelligenceSyncWorker>()
            .setInputData(workDataOf(INPUT_ACTION to ACTION_SYNC, INPUT_USER_ID to ownerId))
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, SyncWork.initialBackoffSeconds(), TimeUnit.SECONDS)
            .setConstraints(constraints())
            .build()
        WorkManager.getInstance(app).enqueueUniqueWork(WORK_SYNC, ExistingWorkPolicy.KEEP, request)
    }

    /** Picks up routines learned on another phone without hitting the network on every check. */
    fun enqueueSyncIfStale(context: Context) {
        val app = context.applicationContext
        val last = prefs(app).getLong(KEY_LAST_SYNC, 0L)
        val now = System.currentTimeMillis()
        if (last <= 0L || now < last || now - last >= STALE_AFTER_MS) enqueueSync(app)
    }

    /** Erases learned routines on this phone and in the cloud (routine learning off, history cleared). */
    fun forgetEverything(context: Context) {
        val app = context.applicationContext
        synchronized(SoundprintTimeAwareIntelligence.deliveryLock) {
            val owner = prefs(app).getString(KEY_OWNER, null)?.takeIf { it.isNotBlank() }
            // Persist the deletion intent before clearing local state. A sign-out, offline
            // reset or process restart must not silently restore the very same cloud rows.
            val token = UUID.randomUUID().toString()
            if (owner != null && owner == ListeningStatsSync.activeAccountId(app)) {
                check(prefs(app).edit().putString(resetKey(owner), token).commit()) {
                    "Could not persist the routine reset."
                }
            }
            SoundprintRoutineStore.clearAll(app)
            if (owner == null || pendingReset(app, owner) != token) return
            WorkManager.getInstance(app).cancelUniqueWork(WORK_SYNC)
            enqueueDelete(app, owner, token)
        }
    }

    private fun resetKey(owner: String) = "pending_reset_$owner"

    internal fun pendingReset(context: Context, owner: String): String? =
        prefs(context).getString(resetKey(owner), null)

    private fun enqueueDelete(app: Context, owner: String, token: String) {
        val request = OneTimeWorkRequestBuilder<RoutineIntelligenceSyncWorker>()
            .setInputData(workDataOf(INPUT_ACTION to ACTION_DELETE, INPUT_USER_ID to owner, INPUT_RESET to token))
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, SyncWork.initialBackoffSeconds(), TimeUnit.SECONDS)
            .setConstraints(constraints())
            .build()
        WorkManager.getInstance(app).enqueueUniqueWork(WORK_DELETE, ExistingWorkPolicy.KEEP, request)
    }

    internal fun markSynced(context: Context, userId: String, hasRows: Boolean) {
        // A worker can finish after an account switch. Never let its completion timestamp
        // or cloud-presence bit become the next account's sync state.
        if (userId.isBlank() ||
            SoundprintSupabase.client.auth.currentUserOrNull()?.id != userId ||
            prefs(context).getString(KEY_OWNER, null) != userId
        ) return
        prefs(context).edit()
            .putLong(KEY_LAST_SYNC, System.currentTimeMillis())
            .putBoolean(KEY_CLOUD_HAS_ROWS, hasRows)
            .apply()
    }

    internal fun markCloudEmpty(context: Context, userId: String, token: String?) {
        synchronized(SoundprintTimeAwareIntelligence.deliveryLock) {
            if (userId.isBlank() || SoundprintSupabase.client.auth.currentUserOrNull()?.id != userId ||
                prefs(context).getString(KEY_OWNER, null) != userId || pendingReset(context, userId) != token
            ) return
            check(prefs(context).edit().remove(KEY_CLOUD_HAS_ROWS).remove(KEY_LAST_SYNC)
                .remove(resetKey(userId)).commit()) { "Could not finish the routine reset." }
        }
    }
}

internal class RoutineIntelligenceSyncWorker(
    context: Context,
    params: WorkerParameters
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val owner = inputData.getString(RoutineIntelligenceSync.INPUT_USER_ID)
            ?.takeIf { it.isNotBlank() } ?: return Result.failure()
        val action = inputData.getString(RoutineIntelligenceSync.INPUT_ACTION)
        if (action != RoutineIntelligenceSync.ACTION_SYNC && action != RoutineIntelligenceSync.ACTION_DELETE) {
            return Result.failure()
        }
        return try {
            // The delete and sync jobs have separate WorkManager names and may overlap.
            transferLock.withLock {
                SoundprintProAccess.awaitSessionResolved()
                val signedIn = SoundprintProAccess.currentUserId() ?: return failure()
                if (signedIn != owner || !currentOwner(owner)) return Result.success()
                SoundprintDataPrivacy.reconcile(applicationContext, owner)
                val pending = RoutineIntelligenceSync.pendingReset(applicationContext, owner)
                // Legacy deletion work predates the durable marker. Honor it once.
                val legacyDelete = action == RoutineIntelligenceSync.ACTION_DELETE &&
                    inputData.getString(RoutineIntelligenceSync.INPUT_RESET) == null
                if (pending != null || legacyDelete) {
                    deleteCloudCopy(owner, pending)
                }
                if (action == RoutineIntelligenceSync.ACTION_DELETE) Result.success()
                else sync(owner)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            failure(error)
        }
    }

    private fun failure(error: Exception? = null) = SyncWork.failure(TAG, runAttemptCount, error)

    private fun currentOwner(userId: String): Boolean =
        SoundprintProAccess.currentUserId() == userId &&
            ListeningStatsSync.activeAccountId(applicationContext) == userId &&
            applicationContext.getSharedPreferences("soundprint_routine_intelligence", Context.MODE_PRIVATE)
                .getString("sync_owner", null) == userId

    private suspend fun deleteCloudCopy(owner: String, token: String?) {
        val deleted = SoundprintLimits.withNetwork {
            if (!currentOwner(owner)) return@withNetwork false
            SoundprintSupabase.client.from(TABLE).delete {
                filter { eq("user_id", owner) }
            }
            true
        }
        currentCoroutineContext().ensureActive()
        if (deleted) RoutineIntelligenceSync.markCloudEmpty(applicationContext, owner, token)
    }

    private suspend fun sync(owner: String): Result {
        val app = applicationContext
        val generation = SoundprintRoutineStore.generation
        val epoch = SoundprintDataPrivacy.boundary(app, owner, "routines")
        fun allowed() = generation == SoundprintRoutineStore.generation && currentOwner(owner) &&
            RoutineIntelligenceSync.syncPreferencesAllow(app) && RoutineIntelligenceSync.pendingReset(app, owner) == null
        if (!allowed()) return Result.success()
        SoundprintProGate.restoreCached(app)
        if (!SoundprintProGate.isResolved) {
            val status = try {
                SoundprintProAccess.refresh()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                return failure(error)
            }
            if (!allowed()) return Result.success()
            SoundprintProGate.updateEntitlement(status)
        }
        if (!SoundprintProGate.hasPro) return Result.success()

        val client = SoundprintSupabase.client
        val now = System.currentTimeMillis()
        val cutoffDay = routineEpochDay(now) - ROUTINE_WINDOW_DAYS

        // A complete keyset over the existing primary key. Limit the domain before decoding:
        // 30 days (28-day window, today and tomorrow), 17 supported moods, 24 hours.
        // Other moods within this time window stay untouched on the server.
        val supported = SoundprintMood.entries.map { it.id }
        val remote = linkedMapOf<String, RoutineObservation>()
        consumeSyncPages<CloudRoutineObservation, CloudRoutineObservation>(
            allowed = ::allowed,
            fetch = { after ->
                SoundprintLimits.withNetwork {
                    if (!allowed()) return@withNetwork emptyList<CloudRoutineObservation>()
                    client.from(TABLE).select {
                        filter {
                            eq("user_id", owner)
                            gte("day", cutoffDay)
                            lte("day", cutoffDay + ROUTINE_WINDOW_DAYS + 1)
                            isIn("mood_id", supported)
                            if (after != null) or {
                                gt("day", after.day)
                                and {
                                    eq("day", after.day)
                                    gt("mood_id", after.moodId)
                                }
                                and {
                                    eq("day", after.day)
                                    eq("mood_id", after.moodId)
                                    gt("hour", after.hour)
                                }
                            }
                        }
                        order("day", Order.ASCENDING)
                        order("mood_id", Order.ASCENDING)
                        order("hour", Order.ASCENDING)
                        limit(SoundprintLimits.BATCH_SIZE.toLong())
                    }.decodeList<CloudRoutineObservation>()
                }
            },
            cursor = { it }
        ) { page ->
            for (row in page) {
                val item = RoutineObservation(row.day, row.moodId, row.hour, row.startMinute, row.sessions)
                check(row.userId == owner && item.isValid() && row.moodId in supported &&
                    row.day in cutoffDay..(cutoffDay + ROUTINE_WINDOW_DAYS + 1)) { "Invalid remote routine." }
                check(remote.put(item.key, item) == null) { "Duplicate remote routine." }
            }
        }
        val remoteChanged = synchronized(SoundprintTimeAwareIntelligence.deliveryLock) {
            if (!allowed()) return Result.success()
            SoundprintRoutineStore.replaceRemote(app, remote.values.toList())
        }

        // 2. Save: what this phone learned under this account, merged so nothing is lost.
        val upload = mergeRoutineObservations(SoundprintRoutineStore.owned(app), remote.values)
            .let { pruneRoutineObservations(it, now) }
            .filter { remote[it.key] != it }
        upload.asSequence().chunked(SoundprintLimits.BATCH_SIZE).forEach { chunk ->
            if (!allowed()) return Result.success()
            try {
                SoundprintLimits.withNetwork<Unit> {
                    if (!allowed()) return@withNetwork
                    client.from(TABLE).upsert(
                        chunk.map { CloudRoutineObservation(owner, it.day, it.moodId, it.hour, it.startMinute, it.sessions, epoch) }
                    ) { onConflict = "user_id,day,mood_id,hour" }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                // The server enforces Pro on writes. If it rejects ours, ask it for the real status: confirmed
                // Free drops the stale local grant, while a failed check keeps it and retries later.
                if (!isEntitlementRejection(error)) throw error
                val status = try {
                    SoundprintProAccess.refresh()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (refreshError: Exception) {
                    return failure(refreshError)
                }
                if (!allowed()) return Result.success()
                SoundprintProGate.updateEntitlement(status)
                if (!status.hasPro) return Result.success()
                throw error
            }
        }
        SoundprintLimits.withNetwork<Unit> {
            if (!allowed()) return@withNetwork
            client.from(TABLE).delete {
                filter {
                    eq("user_id", owner)
                    lt("day", cutoffDay)
                }
            }
        }
        currentCoroutineContext().ensureActive()
        synchronized(SoundprintTimeAwareIntelligence.deliveryLock) {
            if (!allowed()) return Result.success()
            RoutineIntelligenceSync.markSynced(app, owner, hasRows = remote.isNotEmpty() || upload.isNotEmpty())
        }
        // A restored routine may now be due; let the recommendation worker re-evaluate.
        if (remoteChanged) SoundprintTimeAwareIntelligence.evaluateAfterLibraryScan(app)
        return Result.success()
    }

    private fun isEntitlementRejection(error: Throwable): Boolean =
        error is PostgrestRestException && (error.code == "42501" ||
            error.error.contains("row-level security", ignoreCase = true))

    private companion object {
        const val TABLE = "routine_observations"
        const val TAG = "RoutineSync"
        val transferLock = Mutex()
    }
}
