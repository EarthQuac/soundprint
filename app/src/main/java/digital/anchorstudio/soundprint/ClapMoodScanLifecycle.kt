package digital.anchorstudio.soundprint

import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.work.WorkManager
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** Durable pause state shared by the UI, worker, and boot receiver. */
internal object ClapMoodScanLifecycle {
    private const val PREFS = "soundprint_clap_scan"
    private const val KEY_USER_PAUSED = "clap_scan_user_paused"

    fun isPaused(context: Context): Boolean =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_USER_PAUSED, false)

    const val RESUME_CHARGING = "resume_charging_only"

    fun pause(context: Context, cancel: Boolean = false) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val keep = !cancel && (prefs.contains(ClapChargeReceiver.KEY) || prefs.getBoolean(RESUME_CHARGING, false))
        prefs.edit().putBoolean(KEY_USER_PAUSED, true).putBoolean(RESUME_CHARGING, keep)
            .remove(ClapChargeReceiver.KEY).remove(ClapChargeReceiver.ACTIVE).commit()
        SoundprintNotificationCenter.cancel(context, ClapMoodScanNotifications.WAITING_ID)
    }

    fun resume(context: Context) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_USER_PAUSED, false).remove(RESUME_CHARGING).commit()
    }
}

/** Cancel WorkManager's normal reboot restoration for the CLAP scoring job. */
class ClapMoodScanBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        ClapMoodScanLifecycle.pause(context)
        val pending = goAsync()
        thread(name = "soundprint-clap-boot-pause") {
            try {
                WorkManager.getInstance(context.applicationContext)
                    .cancelUniqueWork(ClapMoodScanWork.WORK_NAME)
                    .result.get(15, TimeUnit.SECONDS)
                context.getSystemService(NotificationManager::class.java)?.cancel(4110)
            } catch (_: Exception) {
                // Worker checks the persisted pause flag before starting as a second guard.
            } finally {
                pending.finish()
            }
        }
    }
}
