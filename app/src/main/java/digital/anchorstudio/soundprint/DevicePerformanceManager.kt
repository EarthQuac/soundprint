package digital.anchorstudio.soundprint

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.os.BatteryManager
import android.os.Build
import android.os.CpuHeadroomParams
import android.os.PowerManager
import android.os.SystemClock
import android.os.health.SystemHealthManager

/** Restrict immediately. Require sustained recovery before increasing resource use. */
internal class ScanCooldown(private val recoveryMs: Long) {
    private var level = 0
    private var recoverAt = 0L

    fun update(observed: Int, now: Long): Int {
        if (observed >= level || now >= recoverAt) {
            level = observed
            recoverAt = now + recoveryMs
        }
        return level
    }
}

/** Process-scoped and demand driven. No listeners, benchmarking passes or device identifiers. */
internal class DevicePerformanceManager private constructor(private val app: Context) {
    companion object {
        private val holder = ContextScopedSingleton(::DevicePerformanceManager)
        fun get(context: Context) = holder.get(context)
    }

    private val battery = app.getSystemService(BatteryManager::class.java)
    private val power = app.getSystemService(PowerManager::class.java)
    private val audio = app.getSystemService(AudioManager::class.java)
    private val activity = app.getSystemService(ActivityManager::class.java)
    private val options = app.getSharedPreferences("soundprint_playback_options", Context.MODE_PRIVATE)
    private val heat = ScanCooldown(20_000)
    private val pressure = ScanCooldown(15_000)
    private val contention = ScanCooldown(10_000)
    private val playback = ScanCooldown(5_000)
    private val lowBattery = ScanCooldown(30_000)
    private var cached: ClapLoad? = null
    private var lastRead = -1L
    private var nextHeadroom = 0L
    private var cpuAvailable: Float? = null

    // Informational only. Never used to select an algorithm or written into the profile.
    val processor = if (Build.VERSION.SDK_INT >= 31) Build.SOC_MODEL.takeUnless { it == Build.UNKNOWN } else null
    private val memory = ActivityManager.MemoryInfo()
    private val lowRam = runCatching { activity?.isLowRamDevice }.getOrNull() == true

    @Synchronized
    fun read(): ClapLoad {
        val now = SystemClock.elapsedRealtime()
        cached?.let { if (now - lastRead in 0..1499) return it }
        val plugged = runCatching { battery?.isCharging }.getOrNull() == true
        val percent = runCatching { battery?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) }
            .getOrNull()?.takeIf { it in 0..100 } ?: -1
        val thermal = runCatching {
            if (Build.VERSION.SDK_INT >= 29) power?.currentThermalStatus else null
        }.getOrNull() ?: runCatching {
            // Older devices only expose the battery temperature (tenths of a degree C).
            val temp = app.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
                ?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0
            when { temp >= 450 -> 3; temp >= 410 -> 2; temp >= 390 -> 1; else -> 0 }
        }.getOrDefault(0)
        if (Build.VERSION.SDK_INT >= 36 && now >= nextHeadroom) {
            nextHeadroom = now + 10_000
            cpuAvailable = runCatching {
                val manager = app.getSystemService(SystemHealthManager::class.java) ?: return@runCatching null
                nextHeadroom = now + maxOf(10_000L, manager.cpuHeadroomMinIntervalMillis)
                manager.getCpuHeadroom(CpuHeadroomParams.Builder().build()).takeIf { it in 0f..100f }
            }.getOrNull()
        }
        runCatching { activity?.getMemoryInfo(memory) }
        val limited = memory.lowMemory || (memory.availMem > 0 &&
            memory.availMem < maxOf(memory.threshold * 2, memory.totalMem / 10))
        val cores = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)
        val playing = runCatching { audio?.isMusicActive }.getOrNull() == true
        val load = ClapLoad(
            plugged, percent, heat.update(thermal.coerceIn(0, 6), now),
            runCatching { power?.isPowerSaveMode }.getOrNull() == true,
            playback.update(if (playing) 1 else 0, now) > 0, options.getBoolean("aura_mode_active", false),
            lowRam || cores <= 4 || memory.totalMem in 1..(3L shl 30), false,
            pressure.update(if (limited) 1 else 0, now) > 0,
            contention.update(if ((cpuAvailable ?: 100f) < 15f) 1 else 0, now) > 0, cores
        )
        val depleted = lowBattery.update(if (!plugged && percent in 0..19) 1 else 0, now) > 0
        lastRead = now
        return load.copy(recovering = depleted && !plugged && percent in 20..22)
            .also { cached = it }
    }

    fun profile(mode: ScanMode): ScanProfile {
        val load = read()
        // Coarse capacity class only. An OS or analysis revision starts fresh.
        val version = "2/${BuildConfig.VERSION_CODE}/${Build.VERSION.SDK_INT}/${load.smallDevice}/${mode.revision}"
        return ScanProfile.open(app, mode, version)
    }
}
