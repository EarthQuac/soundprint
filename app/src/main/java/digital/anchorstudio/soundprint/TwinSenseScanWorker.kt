package digital.anchorstudio.soundprint

import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.WorkInfo
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference

internal object TwinSenseScanWork {
    const val NAME = "soundprint_twinsense_scan"
    const val ADVANCED = "advanced"
    const val ACCOUNT = "account"
    const val TOTAL = "total"
    const val ERROR = "error"
    const val CHARGING = "charging"
    const val SESSION = "scan_session"
    const val SESSION_TAG = "session:"

    fun encode(p: TwinSenseScanProgress) = p.timing.encode(workDataOf(
        ADVANCED to p.advanced, TOTAL to p.scanTotal, "completed" to p.scanCompleted,
        "progress" to p.scanProgress, "scanned" to p.scanFinished, "comparing" to p.comparisonStarted,
        "preparing" to p.comparisonPreparing, "compared" to p.comparisonCompleted,
        "pairs" to p.comparisonTotal, "finished" to p.comparisonFinished,
        "reused" to p.fingerprintsReused, "failed" to p.failed, "grouping" to p.grouping
    ))

    fun decode(data: Data) = TwinSenseScanProgress(
        advanced = data.getBoolean(ADVANCED, false), scanTotal = data.getInt(TOTAL, 0),
        scanCompleted = data.getInt("completed", 0), scanProgress = data.getDouble("progress", 0.0),
        scanFinished = data.getBoolean("scanned", false), comparisonStarted = data.getBoolean("comparing", false),
        comparisonPreparing = data.getBoolean("preparing", false), comparisonCompleted = data.getLong("compared", 0L),
        comparisonTotal = data.getLong("pairs", 0L), comparisonFinished = data.getBoolean("finished", false),
        fingerprintsReused = data.getInt("reused", 0), failed = data.getInt("failed", 0),
        grouping = data.getBoolean("grouping", false), timing = ScanProgressTime.decode(data)
    )
}

/** Unread results survive process death. Only WorkManager can confirm a successful run. */
internal class TwinSenseScanCompletion(context: Context) {
    private val preferences = context.getSharedPreferences(TwinSenseScanWork.NAME, Context.MODE_PRIVATE)
    private val unreadId get() = preferences.getString("unread_scan", null)

    fun publish(id: UUID) {
        preferences.edit().putString("unread_scan", id.toString()).apply()
    }

    fun pending(id: UUID, state: WorkInfo.State): Boolean =
        state == WorkInfo.State.SUCCEEDED && unreadId == id.toString()

    fun acknowledge(id: UUID? = null) {
        val unread = unreadId ?: return
        if (id == null || unread == id.toString()) preferences.edit().remove("unread_scan").apply()
    }
}

internal class TwinSenseScanNotifications(private val app: Context) {
    companion object {
        const val PROGRESS_ID = 4120
        const val RESULT_ID = 4121
        private const val PROGRESS_CHANNEL = "soundprint_twinsense_progress"
        private const val RESULT_CHANNEL = "soundprint_twinsense_results"
    }

    init {
        SoundprintNotificationCenter.ensureChannel(app, PROGRESS_CHANNEL, "TwinSense scan",
            "Progress while TwinSense checks your music", NotificationManager.IMPORTANCE_LOW, silent = true)
        SoundprintNotificationCenter.ensureChannel(app, RESULT_CHANNEL, "TwinSense results",
            "Completed duplicate scans and errors", NotificationManager.IMPORTANCE_DEFAULT)
    }

    private fun builder(channel: String, requestCode: Int) = NotificationCompat.Builder(app, channel)
        .setContentIntent(SoundprintNotificationCenter.resultIntent(app, ResultDestination.TWIN_SENSE, requestCode))
        .setSmallIcon(R.drawable.ic_stat_notification)
        .setColor(SoundprintNotificationCenter.accentColor(app))
        .setOnlyAlertOnce(true)

    fun foreground(p: TwinSenseScanProgress): androidx.work.ForegroundInfo {
        val comparing = p.comparisonStarted
        val total = if (comparing) p.comparisonTotal else p.scanTotal.toLong()
        val done = if (comparing) p.comparisonCompleted else p.scanCompleted.toLong()
        val label = when {
            p.grouping -> app.getString(R.string.scan_grouping)
            p.comparisonPreparing -> "Preparing comparisons"
            comparing -> "Comparing tracks"
            else -> "Scanning songs"
        }
        val detail = buildString {
            append(app.scanCounts(p.scanCompleted, p.scanTotal, p.percent))
            if (comparing) {
                append("\n$label")
                if (total > 0 && !p.grouping) append(" · $done / $total · ${p.pairPercent}%")
            }
            append("\n").append(app.scanTimingLabel(p.timing))
        }
        val notification = builder(PROGRESS_CHANNEL, PROGRESS_ID)
            .setContentTitle(if (p.advanced) "TwinSense advanced scan" else "TwinSense basic scan")
            .setContentText(detail)
            .setStyle(NotificationCompat.BigTextStyle().bigText(detail))
            .setProgress(100, if (comparing) p.pairPercent else p.percent, total <= 0 || p.grouping)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setOngoing(true).build()
        return SoundprintNotificationCenter.foregroundInfo(PROGRESS_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
    }

    fun complete(result: TwinSenseScanResult) {
        val summary = buildString {
            append("${result.tracksScanned} scanned · ${result.duplicateLabel()}")
            val alternatives = result.matchCount - result.duplicateCount
            if (alternatives > 0) append(" · ${result.alternativeLabel()}")
            if (result.failed > 0) append(" · ${result.failed} skipped")
        }
        deliver("TwinSense scan finished", summary, failed = false)
    }

    fun failed(message: String) = deliver("TwinSense scan couldn’t finish", message, failed = true)

    private fun deliver(title: String, summary: String, failed: Boolean) {
        if (SoundprintNotificationCenter.isAppForeground()) {
            if (failed) SoundprintNotificationCenter.error(title, summary)
            else SoundprintNotificationCenter.success(title, summary)
            return
        }
        val notification = builder(RESULT_CHANNEL, RESULT_ID)
            .setContentTitle(title).setContentText(summary)
            .setStyle(NotificationCompat.BigTextStyle().bigText(summary))
            .setAutoCancel(true).setOngoing(false)
            .setCategory(NotificationCompat.CATEGORY_STATUS).build()
        SoundprintNotificationCenter.post(app, RESULT_ID, notification)
    }
}

/** One durable owner for both scan modes. The existing scanner publishes results atomically in SQLite. */
class TwinSenseScanWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        val app = applicationContext
        val notifications = TwinSenseScanNotifications(app)
        val session = inputData.getString(TwinSenseScanWork.SESSION) ?: id.toString()
        val preferences = app.getSharedPreferences(TwinSenseScanWork.NAME, Context.MODE_PRIVATE)
        if (preferences.getString("paused_session", null) == session) return Result.retry()
        val chargingOnly = inputData.getBoolean(TwinSenseScanWork.CHARGING, false)
        val checkpoint = ScanCheckpoint(app, TwinSenseScanWork.NAME)
        val initial = TwinSenseScanWork.decode(checkpoint.restore(session).takeIf {
            it.keyValueMap.isNotEmpty()
        } ?: inputData).copy(
            advanced = inputData.getBoolean(TwinSenseScanWork.ADVANCED, false),
            timing = ScanProgressTime(if (chargingOnly) ScanCondition.CHARGE else ScanCondition.QUEUED)
        )
        val latest = AtomicReference(initial)
        return try {
            setForeground(notifications.foreground(initial))
            if (initial.advanced) {
                SoundprintProGate.restoreCached(app)
                SoundprintProAccess.awaitSessionResolved()
                if (!SoundprintProGate.hasVerifiedProAccess() ||
                    SoundprintProGate.cachedAccountId != inputData.getString(TwinSenseScanWork.ACCOUNT)) {
                    val message = "Verify Pro access to run an advanced scan."
                    notifications.failed(message)
                    return Result.failure(workDataOf(TwinSenseScanWork.ERROR to message))
                }
            }
            val scanner = TwinSenseScanner(app, MusicLibraryManager.getInstance(app))
            suspend fun runScan() = coroutineScope {
                // Coalesce decoder callbacks before crossing WorkManager's database and Binder.
                val reporter = launch {
                    var previous: TwinSenseScanProgress? = null
                    var lastNotification = SystemClock.elapsedRealtime()
                    while (isActive) {
                        val snapshot = latest.get()
                        val now = SystemClock.elapsedRealtime()
                        if (snapshot != previous || now - lastNotification >= 30_000) {
                            val data = TwinSenseScanWork.encode(snapshot)
                            if (snapshot != previous) setProgress(data)
                            if (now - lastNotification >= 1000 || previous?.scanFinished != snapshot.scanFinished ||
                                previous?.timing?.condition != snapshot.timing.condition || previous?.grouping != snapshot.grouping) {
                                checkpoint.save(session, data)
                                setForeground(notifications.foreground(snapshot))
                                lastNotification = now
                            }
                            previous = snapshot
                        }
                        delay(200)
                    }
                }
                try {
                    if (initial.advanced) SoundprintLimits.withHeavyAudio {
                        scanner.scan(true, session, chargingOnly, latest::set)
                    } else scanner.scan(false, session, chargingOnly, latest::set)
                } finally {
                    reporter.cancelAndJoin()
                }
            }
            val result = if (!chargingOnly) runScan() else coroutineScope {
                // Wait outside the audio permit. Keep observing during the scan so a brief
                // disconnect cannot be missed between two fingerprint operations.
                val ready = CompletableDeferred<Unit>()
                val monitor = launch {
                    scanPowerFlow(app).map { ClapPower(it.plugged, session) }
                        .withChargeCountdown().collect { power ->
                            if (!power.plugged) throw ClapDeferred(ScanCondition.CHARGE.name)
                            if (power.minutesLeft == 0) {
                                ready.complete(Unit)
                            } else {
                                val waiting = initial.copy(timing = ScanProgressTime(
                                    ScanCondition.CHARGE, chargeMinutes = power.minutesLeft))
                                latest.set(waiting)
                                setProgress(TwinSenseScanWork.encode(waiting))
                                setForeground(notifications.foreground(waiting))
                            }
                        }
                }
                try {
                    ready.await()
                    latest.set(initial.copy(timing = ScanProgressTime(ScanCondition.QUEUED)))
                    runScan()
                } finally {
                    monitor.cancelAndJoin()
                }
            }
            currentCoroutineContext().ensureActive()
            // A tap on the notification can open the results before WorkManager emits SUCCEEDED.
            TwinSenseScanCompletion(app).publish(id)
            checkpoint.clear()
            notifications.complete(result)
            Result.success(TwinSenseScanWork.encode(latest.get()))
        } catch (cancel: CancellationException) {
            checkpoint.save(session, TwinSenseScanWork.encode(latest.get().copy(timing = ScanProgressTime(ScanCondition.QUEUED))))
            throw cancel
        } catch (hold: ClapDeferred) {
            currentCoroutineContext().ensureActive()
            val waiting = latest.get().copy(timing = ScanProgressTime(hold.condition))
            val data = TwinSenseScanWork.encode(waiting)
            checkpoint.save(session, data)
            setProgress(data)
            setForeground(notifications.foreground(waiting))
            Result.retry()
        } catch (_: java.io.IOException) {
            currentCoroutineContext().ensureActive()
            if (runAttemptCount < 3) Result.retry() else {
                val message = "Check storage and music access, then try again."
                notifications.failed(message)
                Result.failure(workDataOf(TwinSenseScanWork.ERROR to message))
            }
        } catch (_: Exception) {
            currentCoroutineContext().ensureActive()
            val message = "Check storage and music access, then try again."
            notifications.failed(message)
            Result.failure(workDataOf(TwinSenseScanWork.ERROR to message))
        }
    }
}
