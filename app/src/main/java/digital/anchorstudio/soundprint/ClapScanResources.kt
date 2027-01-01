package digital.anchorstudio.soundprint

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.SystemClock
import android.content.SharedPreferences
import androidx.work.WorkManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.transformLatest

/** The notification option belongs only to this WorkRequest, including its retries. */
class ClapChargeReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getStringExtra(KEY) ?: return
        val prefs = context.getSharedPreferences("soundprint_clap_scan", Context.MODE_PRIVATE)
        // A stale notification must never cancel or change a later scan.
        val active = prefs.getString(ACTIVE, null)
        if (active != null && active != id) return
        if (intent.action == CANCEL) {
            if (active != id) return
            val uuid = runCatching { java.util.UUID.fromString(id) }.getOrNull() ?: return
            ClapMoodScanLifecycle.pause(context, cancel = true)
            WorkManager.getInstance(context).cancelWorkById(uuid)
            return
        }
        prefs.edit().putString(KEY, id).apply()
    }

    companion object {
        internal const val KEY = "charge_only_work_id"
        internal const val ACTIVE = "active_mood_notification_work_id"
        internal const val CANCEL = "com.anchorstudios.soundprint.CANCEL_MOOD_SCAN"
    }
}

internal const val CHARGE_DELAY_MS = 5 * 60_000L

internal data class ClapPower(
    val plugged: Boolean,
    val scheduledId: String?,
    val minutesLeft: Int = 0,
    val connectedAtMs: Long? = null
) {
    fun waiting(id: String) = scheduledId == id && (!plugged || minutesLeft > 0)
    fun canCancel(id: String) = plugged || scheduledId == id
    fun action(id: String) = if (canCancel(id)) "Cancel" else "Continue while charging"
    val detail: String get() = when {
        !plugged -> "Plug in your phone. Scanning will resume automatically after 5 minutes of charging."
        minutesLeft == 1 -> "Charger connected. Resuming automatically in about 1 minute."
        else -> "Charger connected. Resuming automatically in about $minutesLeft minutes."
    }
}

internal fun chargeMinutesLeft(elapsed: Long): Int =
    ((CHARGE_DELAY_MS - elapsed.coerceIn(0L, CHARGE_DELAY_MS) + 59_999L) / 60_000L).toInt()

// A worker may subscribe minutes after the cable was plugged in. Keep the observed
// connection time across new jobs, retries and changes to the other scanner's ID.
internal fun Flow<ClapPower>.forChargingScan(id: String): Flow<ClapPower> =
    map { it.copy(scheduledId = id, minutesLeft = 0) }.withChargeCountdown()

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
internal fun Flow<ClapPower>.withChargeCountdown(): Flow<ClapPower> =
    this.distinctUntilChanged().transformLatest<ClapPower, ClapPower> { power ->
        val start = power.connectedAtMs ?: SystemClock.elapsedRealtime()
        while (true) {
            val elapsed = SystemClock.elapsedRealtime() - start
            val minutes = if (power.plugged && power.scheduledId != null) chargeMinutesLeft(elapsed) else 0
            emit(power.copy(minutesLeft = minutes))
            if (minutes == 0) break
            delay(60_000L - elapsed % 60_000L)
        }
    }

// One monotonic clock shared by Discover and the worker. Battery-level broadcasts do
// not reset it. Disconnecting cancels the countdown, even on a quick replug.
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
private val scanPower = ContextScopedSingleton { app ->
    val prefs = app.getSharedPreferences("soundprint_clap_scan", Context.MODE_PRIVATE)
    callbackFlow<ClapPower> {
        var connectedAtMs: Long? = null
        fun publish() {
            trySend(ClapPower(connectedAtMs != null, prefs.getString(ClapChargeReceiver.KEY, null),
                connectedAtMs = connectedAtMs))
        }
        fun observe(plugged: Boolean) {
            connectedAtMs = if (plugged) connectedAtMs ?: SystemClock.elapsedRealtime() else null
            publish()
        }
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                observe(when (intent.action) {
                    Intent.ACTION_POWER_CONNECTED -> true
                    Intent.ACTION_POWER_DISCONNECTED -> false
                    else -> intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
                })
            }
        }
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == ClapChargeReceiver.KEY || key == null) publish()
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        val sticky = app.registerReceiver(receiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED).apply {
            addAction(Intent.ACTION_POWER_CONNECTED)
            addAction(Intent.ACTION_POWER_DISCONNECTED)
        })
        observe(if (sticky != null) sticky.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
            else app.getSystemService(BatteryManager::class.java)?.isCharging == true)
        awaitClose {
            app.unregisterReceiver(receiver)
            prefs.unregisterOnSharedPreferenceChangeListener(listener)
        }
    }.withChargeCountdown().shareIn(CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
        SharingStarted.Eagerly, replay = 1)
}

internal fun scanPowerFlow(context: Context) = scanPower.get(context)

internal class ClapScanResources(private val app: Context, val workId: String) {
    val device = DevicePerformanceManager.get(app)
    private val prefs = app.getSharedPreferences("soundprint_clap_scan", Context.MODE_PRIVATE)
    val chargingOnly get() = prefs.getString(ClapChargeReceiver.KEY, null) == workId

    @Volatile var chargeReady = false
    @Volatile private var importGeneration = SoundprintMusicImportQueue.generation.get()

    // This worker can wake after a charging wait with no Activity attached.
    suspend fun checkImportQueue() {
        importGeneration = SoundprintMusicImportQueue.generation.get()
        val work = WorkManager.getInstance(app)
            .getWorkInfosForUniqueWorkFlow(SoundprintMusicImportQueue.UNIQUE_WORK).first()
        if (work.any { !it.state.isFinished }) throw ClapDeferred(ScanCondition.QUEUED.name)
        checkImportGeneration()
    }

    fun checkImportGeneration() {
        if (importGeneration != SoundprintMusicImportQueue.generation.get()) {
            throw ClapDeferred(ScanCondition.QUEUED.name)
        }
    }

    fun read(): ClapLoad {
        val load = device.read()
        return if (chargingOnly) load.copy(chargingOnly = true, charging = chargeReady) else load
    }

    fun allowed(): ClapLoad {
        if (chargingOnly && !chargeReady) throw ClapDeferred(ScanCondition.CHARGE.name)
        checkImportGeneration()
        return read().also { load -> load.hold?.let { throw ClapDeferred(it) } }
    }
}
