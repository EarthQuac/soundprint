package digital.anchorstudio.soundprint

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.core.app.NotificationManagerCompat
import androidx.work.ForegroundInfo
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

/**
 * The single notification entry point for Soundprint.
 *
 * In-app feedback is rendered by SoundprintToastHost; Android system notifications
 * (such as durable background import progress/results) are dispatched through the
 * same center so palette, channel creation, permission handling and error logging
 * stay consistent. Feature-specific notification builders remain responsible for
 * their own meaningful content and progress data.
 */
@Composable
internal fun SoundprintNotificationHost(modifier: Modifier = Modifier) {
    SoundprintToastHost(modifier)
}

internal object SoundprintNotificationCenter {
    fun success(title: String, description: String? = null) =
        SoundprintToast.success(title, description)

    fun successWithAction(title: String, actionLabel: String, action: () -> Unit) =
        SoundprintToast.successWithAction(title, actionLabel, action)

    fun error(title: String, description: String? = null) =
        SoundprintToast.error(title, description)

    fun warning(title: String, description: String? = null) =
        SoundprintToast.warning(title, description)

    fun info(title: String, description: String? = null) =
        SoundprintToast.info(title, description)

    fun loading(title: String, description: String? = null) =
        SoundprintToast.loading(title, description)

    fun dismiss() = SoundprintToast.dismiss()

    internal fun accentColor(context: Context): Int {
        val app = context.applicationContext
        val brandColor = ContextCompat.getColor(app, R.color.brand_color)
        val palette = app
            .getSharedPreferences("soundprint_native_preferences", Context.MODE_PRIVATE)
            .getString("palette", "Lavender")
        return when (palette) {
            "Amber" -> 0xFFFC9E47.toInt()
            "Blue", "Blue & white" -> 0xFF59AAF8.toInt()
            "Emerald" -> 0xFF5ACA94.toInt()
            "Mono" -> 0xFFE8E8E8.toInt()
            "Aurora" -> 0xFF63E0D2.toInt()
            "Sakura" -> 0xFFF29AB8.toInt()
            "Vesper" -> 0xFFD9F36A.toInt()
            else -> brandColor
        }
    }

    internal fun ensureChannel(
        context: Context,
        channelId: String,
        name: String,
        description: String,
        importance: Int,
        silent: Boolean = false
    ) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val app = context.applicationContext
        val channel = NotificationChannel(channelId, name, importance).apply {
            this.description = description
            if (silent) {
                setSound(null, null)
                enableVibration(false)
                enableLights(false)
            }
        }
        app.getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    /**
     * WorkManager must dispatch foreground-service notifications through setForeground().
     * Centralize the ForegroundInfo construction here so feature workers still use the shared
     * notification owner; WorkManager itself removes the foreground notification on completion.
     */
    internal fun foregroundInfo(
        notificationId: Int,
        notification: Notification,
        serviceType: Int? = null
    ): ForegroundInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && serviceType != null) {
        ForegroundInfo(notificationId, notification, serviceType)
    } else {
        ForegroundInfo(notificationId, notification)
    }

    internal fun post(context: Context, notificationId: Int, notification: Notification) {
        val app = context.applicationContext
        runCatching {
            val manager = NotificationManagerCompat.from(app)
            if (!manager.areNotificationsEnabled()) {
                Log.w(TAG, "Notifications are disabled by the user; notification $notificationId was not posted")
                return
            }
            manager.notify(notificationId, notification)
        }.onFailure { error ->
            Log.e(TAG, "Unable to post notification $notificationId", error)
        }
    }

    internal fun cancel(context: Context, notificationId: Int) {
        runCatching { NotificationManagerCompat.from(context.applicationContext).cancel(notificationId) }
            .onFailure { error -> Log.e(TAG, "Unable to cancel notification $notificationId", error) }
    }

    private const val TAG = "SoundprintNotifications"
}
