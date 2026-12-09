package digital.anchorstudio.soundprint

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import java.io.File
import org.json.JSONObject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal data class PrimeQueueTrackStatus(
    val state: String = "not_prepared",
    val percent: Int = 0,
    val stage: String = "",
    val error: String? = null
)

internal data class PrimeQueueSummary(
    val ready: Int = 0,
    val processing: Int = 0,
    val queued: Int = 0,
    val failed: Int = 0
) {
    val total: Int get() = ready + processing + queued + failed
}

internal object PrimeLibraryQueue {
    private const val PREFS = "soundprint_prime_library"
    private const val KEY_AUTOMATIC = "automatic_enabled"
    private const val KEY_STATUSES = "track_statuses"
    const val UNIQUE_WORK = "soundprint_prime_library_preparation"

    fun isAutomaticEnabled(context: Context): Boolean =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_AUTOMATIC, false)

    fun setAutomaticEnabled(context: Context, enabled: Boolean) {
        val app = context.applicationContext
        app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_AUTOMATIC, enabled).apply()
        if (enabled) enqueueAll(app) else WorkManager.getInstance(app).cancelUniqueWork(UNIQUE_WORK)
    }

    fun enqueueAll(context: Context) = enqueue(context, null)

    fun enqueueTrack(context: Context, trackId: String) {
        if (isAutomaticEnabled(context)) enqueueAll(context) else enqueue(context, trackId)
    }

    private fun enqueue(context: Context, trackId: String?) {
        val app = context.applicationContext
        val request = OneTimeWorkRequestBuilder<PrimeLibraryPreparationWorker>()
            .setInputData(if (trackId == null) workDataOf() else workDataOf(PrimeLibraryPreparationWorker.KEY_TRACK_ID to trackId))
            .addTag("soundprint-prime-library")
            .build()
        WorkManager.getInstance(app).enqueueUniqueWork(
            UNIQUE_WORK,
            ExistingWorkPolicy.APPEND_OR_REPLACE,
            request
        )
    }

    fun statuses(context: Context): Map<String, PrimeQueueTrackStatus> {
        val raw = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_STATUSES, null) ?: return emptyMap()
        return runCatching {
            val all = JSONObject(raw)
            buildMap {
                val keys = all.keys()
                while (keys.hasNext()) {
                    val id = keys.next()
                    val item = all.optJSONObject(id) ?: continue
                    put(id, PrimeQueueTrackStatus(
                        state = item.optString("state", "not_prepared"),
                        percent = item.optInt("percent", 0).coerceIn(0, 100),
                        stage = item.optString("stage", ""),
                        error = item.optString("error").takeIf { it.isNotBlank() && it != "null" }
                    ))
                }
            }
        }.getOrDefault(emptyMap())
    }

    fun status(context: Context, trackId: String): PrimeQueueTrackStatus =
        statuses(context)[trackId] ?: PrimeQueueTrackStatus()

    fun summary(context: Context): PrimeQueueSummary {
        val values = statuses(context).values
        return PrimeQueueSummary(
            ready = values.count { it.state == "ready" },
            processing = values.count { it.state == "processing" },
            queued = values.count { it.state == "queued" || it.state == "paused" },
            failed = values.count { it.state == "failed" }
        )
    }

    internal fun markQueued(context: Context, tracks: List<MusicTrack>) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val root = runCatching { JSONObject(prefs.getString(KEY_STATUSES, null) ?: "{}") }
            .getOrDefault(JSONObject())
        tracks.forEach { track ->
            root.put(track.id, JSONObject()
                .put("state", "queued")
                .put("percent", 0)
                .put("stage", "Waiting in Prime queue")
                .put("error", JSONObject.NULL)
                .put("updatedAt", System.currentTimeMillis()))
        }
        prefs.edit().putString(KEY_STATUSES, root.toString()).apply()
    }

    internal fun updateStatus(
        context: Context,
        trackId: String,
        state: String,
        percent: Int = 0,
        stage: String = "",
        error: String? = null
    ) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val root = runCatching { JSONObject(prefs.getString(KEY_STATUSES, null) ?: "{}") }
            .getOrDefault(JSONObject())
        root.put(trackId, JSONObject()
            .put("state", state)
            .put("percent", percent.coerceIn(0, 100))
            .put("stage", stage)
            .put("error", error ?: JSONObject.NULL)
            .put("updatedAt", System.currentTimeMillis()))
        prefs.edit().putString(KEY_STATUSES, root.toString()).apply()
    }

    internal fun markReady(context: Context, track: MusicTrack) {
        updateStatus(context, track.id, "ready", 100, "Vocals and beats are ready")
    }
}

internal class PrimeLibraryPreparationWorker(
    context: Context,
    parameters: WorkerParameters
) : CoroutineWorker(context, parameters) {
    private val app = context.applicationContext

    override suspend fun doWork(): Result {
        val requestedTrackId = inputData.getString(KEY_TRACK_ID)?.takeIf { it.isNotBlank() }
        if (requestedTrackId == null && !PrimeLibraryQueue.isAutomaticEnabled(app)) return Result.success()

        var currentTrack: MusicTrack? = null
        var completed = 0
        var failed = 0
        return try {
            setForeground(foreground("Preparing Prime", "Checking access and library", 0, 0, 0, true))
            if (!SoundprintProGate.hasVerifiedProAccess()) {
                val access = SoundprintProAccess.refresh()
                if (!access.hasPro) return Result.failure(workDataOf(KEY_ERROR to "Prime requires verified Soundprint Pro access."))
            }

            val tracks = withContext(Dispatchers.IO) {
                val library = MusicLibraryRepository.getInstance(app)
                val all = library.tracks(availableOnly = true)
                if (requestedTrackId == null) all else all.filter { it.id == requestedTrackId }
            }.filter { it.durationMs >= 1_000L }

            if (tracks.isEmpty()) return Result.success(workDataOf(KEY_READY to 0, KEY_FAILED to 0))

            val cachedIds = withContext(Dispatchers.IO) { tracks.filter { PrimeRepository.cached(app, it) != null }.map { it.id }.toSet() }
            tracks.filter { it.id !in cachedIds }.let { PrimeLibraryQueue.markQueued(app, it) }
            if (cachedIds.size == tracks.size) {
                tracks.forEach { PrimeLibraryQueue.markReady(app, it) }
                postCompletion(tracks.size, 0)
                return Result.success(workDataOf(KEY_READY to tracks.size, KEY_FAILED to 0, KEY_TOTAL to tracks.size))
            }
            setForeground(foreground("Preparing your music", "Installing on-device models", 0, 0, tracks.size, true))

            val models = PrimeModelInstaller.ensureInstalled(app) { stage, percent ->
                setProgress(workDataOf(
                    KEY_STAGE to stage,
                    KEY_COMPLETED to completed,
                    KEY_TOTAL to tracks.size,
                    KEY_PROGRESS to percent
                ))
                setForeground(foreground("Preparing your music", stage, completed, tracks.size, 0, true))
            }

            for ((index, track) in tracks.withIndex()) {
                currentTrack = track
                if (isStopped) throw CancellationException("Prime queue was stopped")
                val cached = withContext(Dispatchers.IO) { PrimeRepository.cached(app, track) }
                if (cached != null) {
                    PrimeLibraryQueue.markReady(app, track)
                    completed++
                    publish(index, tracks.size, completed, failed, track, 100, "Already prepared")
                    continue
                }

                if (!PrimeRepository.hasEnoughStorage(app, track.durationMs, true)) {
                    PrimeLibraryQueue.updateStatus(app, track.id, "failed", 0, "Not enough storage", "Free up storage and retry this song.")
                    failed++
                    publish(index, tracks.size, completed, failed, track, 100, "Not enough storage")
                    continue
                }

                PrimeLibraryQueue.updateStatus(app, track.id, "processing", 0, "Starting separation")
                val stems = PrimeRepository.files(app, track.id)
                stems.vocals.parentFile?.mkdirs()
                val started = SystemClock.elapsedRealtime()
                try {
                    PrimeSpleeterEngine.separate(app, Uri.parse(track.uri), track.durationMs, models, stems) { stage, percent ->
                        PrimeLibraryQueue.updateStatus(app, track.id, "processing", percent, stage)
                        publish(index, tracks.size, completed, failed, track, percent, stage)
                    }
                    withContext(Dispatchers.IO) {
                        PrimeRepository.writeMetadata(app, track.id, track.modifiedAt, track.sizeBytes, track.durationMs)
                    }
                    PrimeLibraryQueue.markReady(app, track)
                    completed++
                    android.util.Log.i(TAG, "Prepared " + track.id + " in " + (SystemClock.elapsedRealtime() - started) + "ms")
                    publish(index, tracks.size, completed, failed, track, 100, "Ready")
                } catch (cancelled: CancellationException) {
                    stems.vocals.delete()
                    stems.accompaniment.delete()
                    File(stems.vocals.parentFile, "metadata.json").delete()
                    PrimeLibraryQueue.updateStatus(
                        app, track.id,
                        if (PrimeLibraryQueue.isAutomaticEnabled(app)) "queued" else "paused",
                        0, "Waiting to resume"
                    )
                    throw cancelled
                } catch (error: Exception) {
                    stems.vocals.delete()
                    stems.accompaniment.delete()
                    File(stems.vocals.parentFile, "metadata.json").delete()
                    PrimeLibraryQueue.updateStatus(app, track.id, "failed", 0, "Separation failed", error.message ?: "Could not separate this song.")
                    failed++
                    android.util.Log.e(TAG, "Prime failed for " + track.id, error)
                    publish(index, tracks.size, completed, failed, track, 100, "Failed")
                }
            }

            setProgress(workDataOf(KEY_COMPLETED to completed, KEY_TOTAL to tracks.size, KEY_FAILED to failed, KEY_PROGRESS to 100))
            postCompletion(completed, failed)
            Result.success(workDataOf(KEY_READY to completed, KEY_FAILED to failed, KEY_TOTAL to tracks.size))
        } catch (cancelled: CancellationException) {
            withContext(Dispatchers.IO) {
                val statuses = PrimeLibraryQueue.statuses(app)
                MusicLibraryRepository.getInstance(app).tracks(availableOnly = true).forEach { song ->
                    val state = statuses[song.id]?.state
                    if (state == "queued" || state == "processing") {
                        PrimeLibraryQueue.updateStatus(app, song.id, "paused", 0, "Paused")
                    }
                }
            }
            throw cancelled
        } catch (error: Exception) {
            android.util.Log.e(TAG, "Prime library preparation failed", error)
            withContext(Dispatchers.IO) {
                val statuses = PrimeLibraryQueue.statuses(app)
                MusicLibraryRepository.getInstance(app).tracks(availableOnly = true).forEach { song ->
                    val state = statuses[song.id]?.state
                    if (state == "queued" || state == "processing") {
                        PrimeLibraryQueue.updateStatus(app, song.id, "failed", 0, "Preparation failed", error.message)
                    }
                }
            }
            Result.failure(workDataOf(KEY_ERROR to (error.message ?: "Prime could not prepare your music.")))
        }
    }

    private suspend fun publish(
        position: Int,
        total: Int,
        completed: Int,
        failed: Int,
        track: MusicTrack,
        trackPercent: Int,
        stage: String
    ) {
        val overall = (((position.coerceAtMost(total)).toFloat() + trackPercent.coerceIn(0, 100) / 100f) / total * 1000f)
            .toInt().coerceIn(0, 1000)
        setProgress(workDataOf(
            KEY_CURRENT_TRACK_ID to track.id,
            KEY_CURRENT_TITLE to track.title,
            KEY_CURRENT_ARTIST to track.artist,
            KEY_STAGE to stage,
            KEY_COMPLETED to completed,
            KEY_FAILED to failed,
            KEY_TOTAL to total,
            KEY_PROGRESS to overall / 10
        ))
        setForeground(foreground(
            "Prime · " + minOf(position + 1, total) + " of " + total,
            track.title + " · " + stage,
            completed,
            total,
            overall,
            false
        ))
    }

    private fun foreground(
        title: String,
        detail: String,
        completed: Int,
        total: Int,
        progress: Int,
        indeterminate: Boolean
    ): ForegroundInfo {
        val channel = "soundprint_prime_library"
        SoundprintNotificationCenter.ensureChannel(
            app, channel, "Prime preparation",
            "Quiet progress updates while Prime prepares vocals and beats", NotificationManager.IMPORTANCE_LOW, silent = true
        )
        val openApp = PendingIntent.getActivity(
            app, 74022,
            Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(app, channel)
            .setSmallIcon(R.drawable.ic_notification_soundprint)
            .setColor(SoundprintNotificationCenter.accentColor(app))
            .setContentTitle(title)
            .setContentText(detail)
            .setSubText(completed.toString() + " of " + total + " songs ready")
            .setContentIntent(openApp)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setOngoing(true)
            .setShowWhen(false)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setProgress(1000, progress.coerceIn(0, 1000), indeterminate)
            .build()
        return SoundprintNotificationCenter.foregroundInfo(
            NOTIFICATION_ID,
            notification,
            android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        )
    }

    private fun postCompletion(ready: Int, failed: Int) {
        val channel = "soundprint_prime_library"
        SoundprintNotificationCenter.ensureChannel(
            app, channel, "Prime preparation",
            "Prime library preparation results", NotificationManager.IMPORTANCE_LOW, silent = true
        )
        val title = if (failed == 0) "Prime separation completed" else "Prime preparation finished"
        val message = if (failed == 0) {
            ready.toString() + (if (ready == 1) " song is ready. Vocals and beats controls are available." else " songs are ready. Vocals and beats controls are available.")
        } else {
            ready.toString() + " ready · " + failed + (if (failed == 1) " song needs attention. Open Prime to retry." else " songs need attention. Open Prime to retry.")
        }
        val openApp = PendingIntent.getActivity(
            app, 74023,
            Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(app, channel)
            .setSmallIcon(R.drawable.ic_notification_soundprint)
            .setColor(SoundprintNotificationCenter.accentColor(app))
            .setContentTitle(title)
            .setContentText(message)
            .setContentIntent(openApp)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setShowWhen(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
        SoundprintNotificationCenter.post(app, COMPLETION_NOTIFICATION_ID, notification)
    }

    companion object {
        const val KEY_TRACK_ID = "track_id"
        const val KEY_CURRENT_TRACK_ID = "current_track_id"
        const val KEY_CURRENT_TITLE = "current_title"
        const val KEY_CURRENT_ARTIST = "current_artist"
        const val KEY_STAGE = "stage"
        const val KEY_PROGRESS = "progress"
        const val KEY_COMPLETED = "completed"
        const val KEY_TOTAL = "total"
        const val KEY_FAILED = "failed"
        const val KEY_READY = "ready"
        const val KEY_ERROR = "error"
        private const val TAG = "PrimeLibraryWorker"
        private const val NOTIFICATION_ID = 74022
        private const val COMPLETION_NOTIFICATION_ID = 74023
    }
}
