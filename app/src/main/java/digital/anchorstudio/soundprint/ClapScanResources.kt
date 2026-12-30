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

/** The notification option belongs only to this WorkRequest, including its retries. */
class ClapChargeReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getStringExtra(KEY) ?: return
        context.getSharedPreferences("soundprint_clap_scan", Context.MODE_PRIVATE)
            .edit().putString(KEY, id).apply()
    }

    companion object { internal const val KEY = "charge_only_work_id" }
}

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
            battery?.isCharging == true,
            battery?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1,
            thermal, power?.isPowerSaveMode == true, audio?.isMusicActive == true,
            options.getBoolean("aura_mode_active", false), small, chargingOnly
        ).also { cached = it; lastRead = now }
    }

    fun allowed(): ClapLoad = read().also { load -> load.hold?.let { throw ClapDeferred(it) } }
}
