package digital.anchorstudio.soundprint

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.WorkInfo
import androidx.work.Data
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlin.coroutines.coroutineContext

internal object ClapMoodScanWork {
    const val WORK_NAME = "soundprint_clap_mood_scan"
    const val INPUT_SCAN_DEVICE = "scan_device"
    const val PROGRESS_STEP = "scan_step"
    const val PROGRESS_LIBRARY_PERCENT = "library_percent"
    const val INPUT_RETRY_FAILED_ONLY = "retry_failed_only"

    const val PROGRESS_STAGE = "stage"
    const val PROGRESS_MESSAGE = "message"
    const val PROGRESS_TITLE = "title"
    const val PROGRESS_TRACK_ID = "track_id"
    const val PROGRESS_COMPLETED = "completed"
    const val PROGRESS_TOTAL = "total"
    const val PROGRESS_FAILED = "failed"
    const val PROGRESS_PENDING = "pending"
    const val PROGRESS_MODEL_PERCENT = "model_percent"
    const val PROGRESS_RUNNING = "running"
    const val PROGRESS_LAST_COMPLETED_TRACK_ID = "last_completed_track_id"
    const val PROGRESS_SCAN_STARTED_AT = "scan_started_at"

    // Pre-install-time workers persisted this key on every report, including failed transfers.
    fun isLegacyModelStep(data: Data): Boolean =
        data.getString(PROGRESS_STEP) == ClapScanStep.MODEL.name && "model_download_required" in data.keyValueMap

    fun progressData(state: ClapLibraryScanState): Data = workDataOf(
        PROGRESS_STEP to state.step.name,
        INPUT_SCAN_DEVICE to state.scanDevice,
        INPUT_RETRY_FAILED_ONLY to state.retryFailedOnly,
        PROGRESS_LIBRARY_PERCENT to (state.libraryPercent ?: -1),
        PROGRESS_STAGE to state.stage,
        PROGRESS_MESSAGE to state.message,
        PROGRESS_TITLE to state.currentTitle,
        PROGRESS_TRACK_ID to state.currentTrackId,
        PROGRESS_COMPLETED to state.completed,
        PROGRESS_TOTAL to state.total,
        PROGRESS_FAILED to state.failed,
        PROGRESS_PENDING to state.pending,
        PROGRESS_MODEL_PERCENT to state.modelPercent,
        PROGRESS_RUNNING to state.running,
        PROGRESS_LAST_COMPLETED_TRACK_ID to state.lastCompletedTrackId,
        PROGRESS_SCAN_STARTED_AT to state.scanStartedAt
    )
}

internal fun shouldNotifyClapScanResult(state: WorkInfo.State, scanStartedAt: Long): Boolean =
    scanStartedAt > 0L && (state == WorkInfo.State.SUCCEEDED || state == WorkInfo.State.FAILED)

internal class ClapMoodScanNotifications(context: Context) {
    private val app = context.applicationContext

    init {
        SoundprintNotificationCenter.ensureChannel(
            app,
            CHANNEL_ID,
            "Offline mood scan",
            "Progress while SoundPrint analyses your music locally",
            android.app.NotificationManager.IMPORTANCE_LOW,
            silent = true
        )
        SoundprintNotificationCenter.ensureChannel(
            app,
            RESULT_CHANNEL_ID,
            "Mood scan results",
            "Results and errors when SoundPrint finishes analysing your music",
            android.app.NotificationManager.IMPORTANCE_DEFAULT
        )
    }

    fun complete(state: ClapLibraryScanState, workId: String) {
        if (SoundprintNotificationCenter.isAppForeground()) return
        markResultNotificationDelivered(workId)
        val title = if (state.failed > 0) "Mood results ready · ${state.failed} need attention" else "Mood results ready"
        val summary = if (state.failed > 0) {
            "${state.completed} songs analysed · ${state.failed} couldn't be scanned"
        } else {
            "${state.completed} songs are ready for mood discovery"
        }
        postResult(title, summary)
    }

    fun failed(message: String, workId: String) {
        if (SoundprintNotificationCenter.isAppForeground()) return
        markResultNotificationDelivered(workId)
        postResult("Mood scan couldn't finish", message.ifBlank { "SoundPrint couldn't analyse your music." })
    }

    private fun markResultNotificationDelivered(workId: String) {
        app.getSharedPreferences("soundprint_clap_scan", Context.MODE_PRIVATE)
            .edit().putString("last_scan_result_notification_work_id", workId).apply()
    }

    private fun postResult(title: String, summary: String) {
        val notification = NotificationCompat.Builder(app, RESULT_CHANNEL_ID)
            .setContentIntent(SoundprintNotificationCenter.resultIntent(
                app, ResultDestination.MOOD_SCAN, RESULT_NOTIFICATION_ID
            ))
            .setSmallIcon(R.drawable.ic_stat_notification)
            .setColor(SoundprintNotificationCenter.accentColor(app))
            .setContentTitle(title)
            .setContentText(summary)
            .setAutoCancel(true)
            .setOngoing(false)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .build()
        SoundprintNotificationCenter.post(app, RESULT_NOTIFICATION_ID, notification)
    }

    fun foregroundInfo(
        state: ClapLibraryScanState, workId: String, chargingOnly: Boolean, minutes: Long?
    ): ForegroundInfo {
        val preparing = state.step == ClapScanStep.MODEL
        val notification = NotificationCompat.Builder(app, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_notification)
            .setColor(SoundprintNotificationCenter.accentColor(app))
            .setContentTitle(when (state.step) {
                ClapScanStep.MODEL -> "Preparing mood scanner"
                ClapScanStep.ANALYSIS -> "Scanning your music"
                else -> "Preparing your library"
            })
            .setContentText(state.currentTitle.ifBlank { state.stage.ifBlank { "Preparing your library" } })
            .setSubText(when {
                minutes != null -> "About $minutes min remaining"
                else -> state.message.ifBlank { "Analysis stays on this device" }
            })
            .apply {
                if (!chargingOnly) {
                    val intent = Intent(app, ClapChargeReceiver::class.java)
                        .putExtra(ClapChargeReceiver.KEY, workId)
                    addAction(0, "Only while charging", PendingIntent.getBroadcast(
                        app, workId.hashCode(), intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                    ))
                }
            }
            .setProgress(
                100,
                if (preparing) state.modelPercent.coerceIn(0, 100) else state.percent,
                if (preparing) state.modelFraction == null else state.total <= 0
            )
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .build()
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else ForegroundInfo(NOTIFICATION_ID, notification)
    }

    fun dismiss() {
        SoundprintNotificationCenter.cancel(app, NOTIFICATION_ID)
    }

    private companion object {
        const val CHANNEL_ID = "soundprint_clap_mood_scan"
        const val NOTIFICATION_ID = 4110
        const val RESULT_NOTIFICATION_ID = 4111
        const val RESULT_CHANNEL_ID = "soundprint_clap_mood_scan_results"
    }
}

/**
 * WorkManager owns the scan lifetime. Every completed profile is committed immediately, so
 * process recreation simply resumes by skipping tracks whose source-bound profiles already exist.
 */
class ClapMoodScanWorker(
    context: Context,
    parameters: WorkerParameters
) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        // A queued pre-upgrade player download must never become a library scan.
        if (inputData.getBoolean("module_only", false)) {
            return Result.success(ClapMoodScanWork.progressData(ClapLibraryScanState()))
        }
        if (ClapMoodScanLifecycle.isPaused(applicationContext)) {
            return Result.success(
                ClapMoodScanWork.progressData(
                    ClapLibraryScanState(
                        stage = "Paused",
                        message = "Scan paused after device restart. Resume it from Discover when ready."
                    )
                )
            )
        }
        val resources = ClapScanResources(applicationContext, id.toString())
        val scanner = ClapLibraryScanner(
            applicationContext,
            MusicLibraryManager.getInstance(applicationContext),
            notifyOnScanResults = false
        )
        scanner.resources = resources
        val notifications = ClapMoodScanNotifications(applicationContext)
        // Keep the progress reporter as a child of doWork: WorkManager cancellation
        // must stop progress collection immediately, not only during finally cleanup.
        val reporterScope = CoroutineScope(coroutineContext)
        val reporter = reporterScope.launch {
            scanner.state.collect { state ->
                if (isStopped || ClapMoodScanLifecycle.isPaused(applicationContext)) return@collect
                setProgress(ClapMoodScanWork.progressData(state))
                if (!isStopped && state.running) {
                    setForeground(notifications.foregroundInfo(
                        state, id.toString(), resources.chargingOnly, scanner.etaMinutes
                    ))
                }
            }
        }

        val telemetrySpan = SoundprintTelemetry.startSpan("clap.analyze")
        return try {
            scanner.startScanInProcess(
                scanDevice = inputData.getBoolean(ClapMoodScanWork.INPUT_SCAN_DEVICE, false),
                retryFailedOnly = inputData.getBoolean(ClapMoodScanWork.INPUT_RETRY_FAILED_ONLY, false)
            )
            scanner.awaitScanCompletion()
            val state = scanner.state.value
            if (scanner.deferred) {
                // Release the codec, ONNX session and foreground service while waiting.
                // Updating the same request keeps its retry mode, tags and explicit pause semantics.
                if (resources.chargingOnly) withContext(kotlinx.coroutines.Dispatchers.IO) {
                    val request = androidx.work.OneTimeWorkRequestBuilder<ClapMoodScanWorker>()
                        .setId(id).setInputData(inputData)
                        .setConstraints(androidx.work.Constraints.Builder().setRequiresCharging(true).build())
                        .setBackoffCriteria(androidx.work.BackoffPolicy.LINEAR, 30, java.util.concurrent.TimeUnit.SECONDS)
                        .apply { this@ClapMoodScanWorker.tags.forEach { addTag(it) } }
                        .build()
                    androidx.work.WorkManager.getInstance(applicationContext).updateWork(request).get()
                }
                return Result.retry()
            }
            val output = ClapMoodScanWork.progressData(state)
            if (state.scanStartedAt > 0L && state.stage !in setOf("Paused", "New music")) {
                if (state.stage == "Error") notifications.failed(state.message, id.toString())
                else notifications.complete(state, id.toString())
                SoundprintTimeAwareIntelligence.evaluateAfterLibraryScan(applicationContext)
            }
            if (state.stage == "Error") {
                Result.failure(
                    Data.Builder()
                        .putAll(ClapMoodScanWork.progressData(state))
                        .putString("error", state.message.ifBlank { "The offline mood scan could not finish." })
                        .build()
                )
            } else {
                Result.success(output)
            }
        } catch (cancelled: CancellationException) {
            // The scanner owns a separate scope; explicitly cancel and join it before
            // WorkManager considers this worker stopped.
            withContext(NonCancellable) { scanner.cancelScanAndJoin() }
            throw cancelled
        } catch (error: Exception) {
            telemetrySpan?.recordException(error)
            telemetrySpan?.setStatus(io.opentelemetry.api.trace.StatusCode.ERROR)
            if (scanner.state.value.scanStartedAt > 0L) notifications.failed(error.message.orEmpty().moodScanText(), id.toString())
            Result.failure(
                Data.Builder()
                    .putAll(ClapMoodScanWork.progressData(scanner.state.value))
                    .putString("error", error.message?.moodScanText() ?: "The offline mood scan could not finish.")
                    .build()
            )
        } finally {
            withContext(NonCancellable) {
                reporter.cancelAndJoin()
                scanner.close()
                notifications.dismiss()
                telemetrySpan?.end()
            }
        }
    }
}
