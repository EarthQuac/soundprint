package digital.anchorstudio.soundprint

import android.app.ActivityManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.content.SharedPreferences
import androidx.work.WorkManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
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
            ClapMoodScanLifecycle.pause(context)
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

internal data class ClapPower(val plugged: Boolean, val scheduledId: String?, val minutesLeft: Int = 0) {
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

// One monotonic clock shared by Discover and the worker. Battery-level broadcasts do
// not reset it. Disconnecting cancels the countdown, even on a quick replug.
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
private val scanPower = ContextScopedSingleton { app ->
    val prefs = app.getSharedPreferences("soundprint_clap_scan", Context.MODE_PRIVATE)
    callbackFlow<ClapPower> {
        var plugged = false
        fun publish() {
            trySend(ClapPower(plugged, prefs.getString(ClapChargeReceiver.KEY, null)))
        }
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                plugged = when (intent.action) {
                    Intent.ACTION_POWER_CONNECTED -> true
                    Intent.ACTION_POWER_DISCONNECTED -> false
                    else -> intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
                }
                publish()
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
        plugged = (sticky?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0 ||
            app.getSystemService(BatteryManager::class.java)?.isCharging == true
        publish()
        awaitClose {
            app.unregisterReceiver(receiver)
            prefs.unregisterOnSharedPreferenceChangeListener(listener)
        }
    }.distinctUntilChanged().transformLatest<ClapPower, ClapPower> { power ->
        val start = SystemClock.elapsedRealtime()
        while (true) {
            val elapsed = SystemClock.elapsedRealtime() - start
            val minutes = if (power.plugged && power.scheduledId != null) chargeMinutesLeft(elapsed) else 0
            emit(power.copy(minutesLeft = minutes))
            if (minutes == 0) break
            delay(60_000L - elapsed % 60_000L)
        }
    }.shareIn(CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
        SharingStarted.WhileSubscribed(stopTimeoutMillis = 0, replayExpirationMillis = 0), replay = 1)
}

internal fun scanPowerFlow(context: Context) = scanPower.get(context)

internal class ClapScanResources(private val app: Context, val workId: String) {
    private val battery = app.getSystemService(BatteryManager::class.java)
    private val power = app.getSystemService(PowerManager::class.java)
    private val audio = app.getSystemService(AudioManager::class.java)
    private val options = app.getSharedPreferences("soundprint_playback_options", Context.MODE_PRIVATE)
    private val prefs = app.getSharedPreferences("soundprint_clap_scan", Context.MODE_PRIVATE)
    private val small = Runtime.getRuntime().availableProcessors() <= 4 ||
        app.getSystemService(ActivityManager::class.java)?.isLowRamDevice == true
    private var lastRead = -1L
    private var cached: ClapLoad? = null
    val chargingOnly get() = prefs.getString(ClapChargeReceiver.KEY, null) == workId

    @Volatile var chargeReady = false

    fun read(): ClapLoad {
        val now = SystemClock.elapsedRealtime()
        val previous = cached
        if (previous != null && now - lastRead < 750 && previous.chargingOnly == chargingOnly) return previous
        val thermal = if (Build.VERSION.SDK_INT >= 29) power?.currentThermalStatus ?: 0 else {
            // Older releases expose battery temperature, not SoC thermal status.
            val temp = app.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
                ?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0
            when { temp >= 450 -> 3; temp >= 410 -> 2; else -> 0 }
        }
        return ClapLoad(
            if (chargingOnly) chargeReady else battery?.isCharging == true,
            battery?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1,
            thermal, power?.isPowerSaveMode == true, audio?.isMusicActive == true,
            options.getBoolean("aura_mode_active", false), small, chargingOnly
        ).also { cached = it; lastRead = now }
    }

    fun allowed(): ClapLoad {
        if (chargingOnly && !chargeReady) throw ClapDeferred("Paused until charging")
        return read().also { load -> load.hold?.let { throw ClapDeferred(it) } }
    }
}
