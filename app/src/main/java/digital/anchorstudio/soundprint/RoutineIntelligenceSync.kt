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
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
internal data class CloudRoutineObservation(
    @SerialName("user_id") val userId: String,
    @SerialName("day") val day: Int,
    @SerialName("mood_id") val moodId: String,
    @SerialName("hour") val hour: Int,
    @SerialName("start_minute") val startMinute: Int,
    @SerialName("sessions") val sessions: Int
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
        val previous = prefs(app).getString(KEY_OWNER, null)?.takeIf { it.isNotBlank() }
        if (previous != null && previous != userId) {
            SoundprintRoutineStore.clearAll(app)
            prefs(app).edit().remove(KEY_CLOUD_HAS_ROWS).remove(KEY_LAST_SYNC).apply()
        }
        prefs(app).edit().putString(KEY_OWNER, userId).apply()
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
            .setConstraints(constraints())
            .build()
        WorkManager.getInstance(app).enqueueUniqueWork(WORK_SYNC, ExistingWorkPolicy.APPEND_OR_REPLACE, request)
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
        SoundprintRoutineStore.clearAll(app)
        val owner = prefs(app).getString(KEY_OWNER, null)?.takeIf { it.isNotBlank() } ?: return
        if (!prefs(app).getBoolean(KEY_CLOUD_HAS_ROWS, false) ||
            SoundprintSupabase.client.auth.currentUserOrNull()?.id != owner
        ) return
        val request = OneTimeWorkRequestBuilder<RoutineIntelligenceSyncWorker>()
            .setInputData(workDataOf(INPUT_ACTION to ACTION_DELETE, INPUT_USER_ID to owner))
            .setConstraints(constraints())
            .build()
        WorkManager.getInstance(app).enqueueUniqueWork(WORK_DELETE, ExistingWorkPolicy.APPEND_OR_REPLACE, request)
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

    internal fun markCloudEmpty(context: Context, userId: String) {
        if (userId.isBlank() ||
            SoundprintSupabase.client.auth.currentUserOrNull()?.id != userId ||
            prefs(context).getString(KEY_OWNER, null) != userId
        ) return
        prefs(context).edit().remove(KEY_CLOUD_HAS_ROWS).apply()
    }
}

internal class RoutineIntelligenceSyncWorker(
    context: Context,
    params: WorkerParameters
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result = try {
        if (inputData.getString(RoutineIntelligenceSync.INPUT_ACTION) == RoutineIntelligenceSync.ACTION_DELETE) deleteCloudCopy()
        else sync()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        Log.w(TAG, "Routine intelligence sync failed; WorkManager will retry.", error)
        Result.retry()
    }

    private fun stillAllowed(userId: String): Boolean =
        RoutineIntelligenceSync.syncPreferencesAllow(applicationContext) &&
            SoundprintSupabase.client.auth.currentUserOrNull()?.id == userId &&
            applicationContext.getSharedPreferences("soundprint_routine_intelligence", Context.MODE_PRIVATE)
                .getString("sync_owner", null) == userId

    private suspend fun deleteCloudCopy(): Result {
        // Bind destructive work to the account that requested it. Never infer the target
        // from whichever account happens to be active when WorkManager eventually runs.
        val targetUserId = inputData.getString(RoutineIntelligenceSync.INPUT_USER_ID)
            ?.takeIf { it.isNotBlank() } ?: return Result.failure()
        val signedInUserId = SoundprintSupabase.client.auth.currentUserOrNull()?.id
            ?: return Result.retry()
        if (signedInUserId != targetUserId) return Result.success()

        SoundprintSupabase.client.from(TABLE).delete {
            filter { eq("user_id", targetUserId) }
        }
        // A sign-out/account switch during the request must not mutate the new account's
        // local sync metadata.
        if (SoundprintSupabase.client.auth.currentUserOrNull()?.id == targetUserId &&
            applicationContext.getSharedPreferences("soundprint_routine_intelligence", Context.MODE_PRIVATE)
                .getString("sync_owner", null) == targetUserId
        ) {
            RoutineIntelligenceSync.markCloudEmpty(applicationContext, targetUserId)
        }
        return Result.success()
    }

    private suspend fun sync(): Result {
        val app = applicationContext
        if (!RoutineIntelligenceSync.syncPreferencesAllow(app)) return Result.success()
        val targetUserId = inputData.getString(RoutineIntelligenceSync.INPUT_USER_ID)
            ?.takeIf { it.isNotBlank() } ?: return Result.failure()
        val user = SoundprintSupabase.client.auth.currentUserOrNull() ?: return Result.retry()
        if (user.id != targetUserId || !stillAllowed(targetUserId)) return Result.success()
        SoundprintProGate.restoreCached(app)
        if (!SoundprintProGate.isResolved) {
            val status = try {
                SoundprintProAccess.refresh()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            } ?: return Result.retry()
            SoundprintProGate.updateEntitlement(status)
        }
        if (!SoundprintProGate.hasPro) return Result.success()

        val client = SoundprintSupabase.client
        val now = System.currentTimeMillis()
        val cutoffDay = routineEpochDay(now) - ROUTINE_WINDOW_DAYS

        // 1. Restore: everything this account has learned, from any phone.
        val remote = mutableListOf<RoutineObservation>()
        var offset = 0
        while (stillAllowed(user.id)) {
            val rows = client.from(TABLE).select {
                filter {
                    eq("user_id", user.id)
                    gte("day", cutoffDay)
                }
                range(offset.toLong()..(offset + PAGE_SIZE - 1).toLong())
            }.decodeList<CloudRoutineObservation>()
            rows.forEach { remote += RoutineObservation(it.day, it.moodId, it.hour, it.startMinute, it.sessions) }
            if (rows.size < PAGE_SIZE) break
            offset += rows.size
        }
        if (!stillAllowed(user.id)) return Result.success()
        val validRemote = pruneRoutineObservations(remote, now)
        val remoteChanged = SoundprintRoutineStore.replaceRemote(app, validRemote)

        // 2. Save: what this phone learned under this account, merged so nothing is lost.
        val cloudByKey = validRemote.associateBy { it.key }
        val upload = mergeRoutineObservations(SoundprintRoutineStore.owned(app), validRemote)
            .let { pruneRoutineObservations(it, now) }
            .filter { cloudByKey[it.key] != it }
        upload.chunked(UPLOAD_BATCH).forEach { chunk ->
            if (!stillAllowed(user.id)) return Result.success()
            try {
                client.from(TABLE).upsert(
                    chunk.map { CloudRoutineObservation(user.id, it.day, it.moodId, it.hour, it.startMinute, it.sessions) }
                ) { onConflict = "user_id,day,mood_id,hour" }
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
                } catch (_: Exception) {
                    null
                } ?: return Result.retry()
                SoundprintProGate.updateEntitlement(status)
                if (!status.hasPro) return Result.success()
                throw error
            }
        }
        if (stillAllowed(user.id)) {
            client.from(TABLE).delete {
                filter {
                    eq("user_id", user.id)
                    lt("day", cutoffDay)
                }
            }
        }
        RoutineIntelligenceSync.markSynced(app, user.id, hasRows = validRemote.isNotEmpty() || upload.isNotEmpty())
        // A restored routine may now be due; let the recommendation worker re-evaluate.
        if (remoteChanged) SoundprintTimeAwareIntelligence.evaluateAfterLibraryScan(app)
        return Result.success()
    }

    /** Postgres/PostgREST report a Row Level Security rejection as SQLSTATE 42501 / "row-level security". */
    private fun isEntitlementRejection(error: Throwable): Boolean {
        val text = generateSequence(error) { it.cause }.mapNotNull { it.message }.joinToString(" ").lowercase()
        return "row-level security" in text || "42501" in text
    }

    private companion object {
        const val TABLE = "routine_observations"
        const val TAG = "RoutineSync"
        const val PAGE_SIZE = 1000
        const val UPLOAD_BATCH = 200
    }
}
