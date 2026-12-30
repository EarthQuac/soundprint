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

    fun encode(p: TwinSenseScanProgress) = workDataOf(
        ADVANCED to p.advanced, TOTAL to p.scanTotal, "completed" to p.scanCompleted,
        "progress" to p.scanProgress, "scanned" to p.scanFinished, "comparing" to p.comparisonStarted,
        "preparing" to p.comparisonPreparing, "compared" to p.comparisonCompleted,
        "pairs" to p.comparisonTotal, "finished" to p.comparisonFinished,
        "reused" to p.fingerprintsReused, "failed" to p.failed
    )

    fun decode(data: Data) = TwinSenseScanProgress(
        advanced = data.getBoolean(ADVANCED, false), scanTotal = data.getInt(TOTAL, 0),
        scanCompleted = data.getInt("completed", 0), scanProgress = data.getDouble("progress", 0.0),
        scanFinished = data.getBoolean("scanned", false), comparisonStarted = data.getBoolean("comparing", false),
        comparisonPreparing = data.getBoolean("preparing", false), comparisonCompleted = data.getLong("compared", 0L),
        comparisonTotal = data.getLong("pairs", 0L), comparisonFinished = data.getBoolean("finished", false),
        fingerprintsReused = data.getInt("reused", 0), failed = data.getInt("failed", 0)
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
            p.comparisonPreparing -> "Preparing comparisons"
            comparing -> "Comparing tracks"
            else -> "Scanning songs"
        }
        val notification = builder(PROGRESS_CHANNEL, PROGRESS_ID)
            .setContentTitle(if (p.advanced) "TwinSense advanced scan" else "TwinSense basic scan")
            .setContentText(if (total > 0) "$label · $done of $total" else label)
            .setProgress(100, if (total > 0) (100.0 * done / total).toInt().coerceIn(0, 100) else 0, total <= 0)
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
        val initial = TwinSenseScanWork.decode(inputData)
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
            val result = coroutineScope {
                // Coalesce decoder callbacks before crossing WorkManager's database and Binder.
                val reporter = launch {
                    var previous: TwinSenseScanProgress? = null
                    var lastNotification = SystemClock.elapsedRealtime()
                    while (isActive) {
                        val snapshot = latest.get()
                        if (snapshot != previous) {
                            setProgress(TwinSenseScanWork.encode(snapshot))
                            val now = SystemClock.elapsedRealtime()
                            if (now - lastNotification >= 1000 || previous?.scanFinished != snapshot.scanFinished) {
                                setForeground(notifications.foreground(snapshot))
                                lastNotification = now
                            }
                            previous = snapshot
                        }
                        delay(200)
                    }
                }
                try {
                    if (initial.advanced) SoundprintLimits.withHeavyAudio { scanner.scan(true, latest::set) }
                    else scanner.scan(false, latest::set)
                } finally {
                    reporter.cancelAndJoin()
                }
            }
            currentCoroutineContext().ensureActive()
            // A tap on the notification can open the results before WorkManager emits SUCCEEDED.
            TwinSenseScanCompletion(app).publish(id)
            notifications.complete(result)
            Result.success(TwinSenseScanWork.encode(latest.get()))
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            currentCoroutineContext().ensureActive()
            val message = "Check storage and music access, then try again."
            notifications.failed(message)
            Result.failure(workDataOf(TwinSenseScanWork.ERROR to message))
        }
    }
}
