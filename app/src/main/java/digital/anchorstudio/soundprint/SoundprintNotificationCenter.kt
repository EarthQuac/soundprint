package digital.anchorstudio.soundprint

import android.Manifest
import android.app.Activity
import android.app.ActivityManager
import android.app.Notification
import android.content.pm.PackageManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationManagerCompat
import androidx.compose.ui.graphics.toArgb
import androidx.work.ForegroundInfo
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.Modifier
import java.util.UUID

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
internal fun SoundprintNotificationHost(modifier: Modifier = Modifier, showMix: Boolean = false) {
    // A suggestion yields to ordinary feedback and returns when the queue drains.
    val suggestion = if (showMix) pendingMixNotification() else null
    SoundprintToastHost(modifier, suggestion)
}

@Composable
private fun pendingMixNotification(): SoundprintToastMessage? {
    val context = LocalContext.current
    val prefs = remember(context) { SoundprintIntelligenceStore.preferences(context) }
    val key = SoundprintIntelligenceStore.PENDING_MIX
    var pending by remember(prefs) { mutableStateOf(prefs.getString(key, null)) }
    DisposableEffect(prefs) {
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { store, changed ->
            if (changed == null || changed == key) pending = store.getString(key, null)
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        pending = prefs.getString(key, null)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    val id = pending ?: return null
    val account = SoundprintProGate.cachedAccountId ?: return null
    if (account != SoundprintProAccess.currentUserId()) return null
    return remember(context, id, account) {
        val mix = SoundprintIntelligenceStore.get(context, id) ?: return@remember null
        val dismiss = { SoundprintIntelligenceStore.dismissPendingMix(context, id) }
        SoundprintToastMessage(
            id = -1L, kind = SoundprintToastKind.INFO, title = "${mix.title} · ${mix.trackIds.size} songs",
            description = mix.reason,
            actionLabel = "Open mix", onDismiss = dismiss,
            onAction = {
                dismiss()
                if (account == SoundprintProAccess.currentUserId() && SoundprintIntelligenceStore.get(context, id) != null) {
                    context.startActivity(recommendationIntent(context, id))
                }
            }
        )
    }
}

internal enum class ResultDestination(val action: String, val tab: Int) {
    IMPORT("com.anchorstudios.soundprint.IMPORT_RESULT", 1),
    MOOD_SCAN("com.anchorstudios.soundprint.MOOD_SCAN_RESULT", 4),
    TWIN_SENSE("com.anchorstudios.soundprint.TWIN_SENSE_RESULT", 1),
    NOW_PLAYING("com.anchorstudios.soundprint.NOW_PLAYING", 0)
}

internal class NotificationResultRequest(val destination: ResultDestination, val importWorkId: UUID?)

internal object SoundprintNotificationCenter {
    private const val IMPORT_WORK_ID = "import_work_id"

    private const val IMPORT_PERMISSION_HANDLED = "import_notification_permission_handled"

    /** Called on the main thread only for a confirmed, user-initiated music import. */
    internal fun requestOnFirstImport(activity: Activity, launch: (String) -> Unit) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        val preferences = activity.getSharedPreferences("soundprint_native_preferences", Context.MODE_PRIVATE)
        if (preferences.getBoolean(IMPORT_PERMISSION_HANDLED, false)) return
        // Record the attempt before launching so dismissal, denial and recreation all count.
        preferences.edit().putBoolean(IMPORT_PERMISSION_HANDLED, true).apply()
        val permission = Manifest.permission.POST_NOTIFICATIONS
        if (activity.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED ||
            activity.shouldShowRequestPermissionRationale(permission)) return // Denied in an earlier build.
        try {
            launch(permission)
        } catch (error: IllegalStateException) {
            Log.w(TAG, "Notification request unavailable. Import will continue.", error)
        }
    }

    internal fun isAppForeground(): Boolean {
        val state = ActivityManager.RunningAppProcessInfo()
        ActivityManager.getMyMemoryState(state)
        return state.importance == ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
    }

    internal fun playbackIntent(context: Context, lockScreenPlayer: Boolean): PendingIntent {
        if (!lockScreenPlayer) return resultIntent(context, ResultDestination.NOW_PLAYING, 4201)
        val intent = Intent(context, LockScreenPlayerActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        return PendingIntent.getActivity(
            context, 4201, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    internal fun resultIntent(
        context: Context,
        destination: ResultDestination,
        notificationId: Int,
        importWorkId: UUID? = null
    ): PendingIntent {
        val intent = Intent(context, MainActivity::class.java)
            .setAction(destination.action)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        if (importWorkId != null) intent.putExtra(IMPORT_WORK_ID, importWorkId.toString())
        return PendingIntent.getActivity(
            context, notificationId, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    internal fun consumeResultIntent(intent: Intent): NotificationResultRequest? {
        if (intent.data != null || intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return null
        val destination = ResultDestination.entries.firstOrNull { it.action == intent.action } ?: return null
        // MainActivity is exported. Accept only a navigation target and an optional ID.
        // Counts and messages come from the app's own WorkManager records.
        val workId = if (destination == ResultDestination.IMPORT) {
            intent.getStringExtra(IMPORT_WORK_ID)?.takeIf { it.length == 36 }?.let {
                runCatching { UUID.fromString(it) }.getOrNull()
            }
        } else null
        intent.action = Intent.ACTION_MAIN
        intent.removeExtra(IMPORT_WORK_ID)
        return NotificationResultRequest(destination, workId)
    }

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

    /** One replaceable result for the current Discover mood, Moment or filter. */
    fun moodFeedback(title: String, description: String? = null, error: Boolean = false) =
        SoundprintToast.showSelection(
            FeedbackSlot.Mood, if (error) SoundprintToastKind.ERROR else SoundprintToastKind.INFO, title, description
        )

    fun clearMoodFeedback() = SoundprintToast.clearSelection(FeedbackSlot.Mood)

    // A new step replaces the previous prompt. Local playback clears only account feedback.
    internal fun accountFeedback(notice: AccountNotice?) {
        if (notice == null) SoundprintToast.clearSelection(FeedbackSlot.Account)
        else SoundprintToast.showSelection(FeedbackSlot.Account, SoundprintToastKind.INFO, notice.text, null)
    }

    fun infoWithAction(title: String, description: String?, actionLabel: String, action: () -> Unit) =
        SoundprintToast.infoWithAction(title, description, actionLabel, action)

    fun loading(title: String, description: String? = null) =
        SoundprintToast.loading(title, description)

    fun dismiss() = SoundprintToast.dismiss()

    internal fun accentColor(context: Context): Int {
        val app = context.applicationContext
        val preferences = app
            .getSharedPreferences("soundprint_native_preferences", Context.MODE_PRIVATE)
        val mode = preferences.getString("theme", "dark") ?: "dark"
        val dark = when (mode) {
            "light" -> false
            "system" -> (app.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
            else -> true
        }
        val paletteName = preferences.getString("palette", "Lavender") ?: "Lavender"
        return palette(paletteName, dark).primary.toArgb()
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

    internal fun post(context: Context, notificationId: Int, notification: Notification): Boolean {
        val app = context.applicationContext
        return runCatching {
            val manager = NotificationManagerCompat.from(app)
            if (!manager.areNotificationsEnabled()) {
                Log.w(TAG, "Notifications are disabled by the user; notification $notificationId was not posted")
                return false
            }
            manager.notify(notificationId, notification)
            true
        }.onFailure { error ->
            Log.e(TAG, "Unable to post notification $notificationId", error)
        }.getOrDefault(false)
    }

    internal fun cancel(context: Context, notificationId: Int) {
        runCatching { NotificationManagerCompat.from(context.applicationContext).cancel(notificationId) }
            .onFailure { error -> Log.e(TAG, "Unable to cancel notification $notificationId", error) }
    }

    private const val TAG = "SoundprintNotifications"
}
