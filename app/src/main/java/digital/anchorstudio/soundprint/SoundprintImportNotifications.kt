package digital.anchorstudio.soundprint

import android.app.Notification
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Intent
import java.util.UUID
import android.content.Context
import android.content.pm.ServiceInfo
import androidx.core.app.NotificationCompat
import androidx.work.ForegroundInfo

/** Foreground-service notification for the durable WorkManager music importer. */
class SoundprintImportNotifications(context: Context, private val workId: UUID? = null) {
    private val app = context.applicationContext

    init {
        SoundprintNotificationCenter.ensureChannel(
            app,
            CHANNEL_ID,
            "Music import progress",
            "Quiet progress while Soundprint adds music to your library",
            android.app.NotificationManager.IMPORTANCE_LOW,
            silent = true
        )
        SoundprintNotificationCenter.ensureChannel(
            app,
            RESULT_CHANNEL_ID,
            "Music import updates",
            "Completion and error updates when Soundprint finishes importing music",
            android.app.NotificationManager.IMPORTANCE_DEFAULT
        )
    }

    fun foregroundInfo(label: String, total: Int, completed: Int, indeterminate: Boolean): ForegroundInfo {
        val notification = ongoingNotification(
            label,
            if (total > 0) "Preparing · $total left" else "Getting things ready",
            total,
            completed,
            indeterminate
        )
        return SoundprintNotificationCenter.foregroundInfo(
            SoundprintMusicImportQueue.NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        )
    }


    fun queued(type: String) {
        val label = if (type == "url") "Link import queued" else if (type == "folder") "Folder scan queued" else "Music import queued"
        post(ongoingNotification(label, "Waiting for Soundprint to start importing", 0, 0, true))
    }

    fun linkProgress(size: String, percent: Int, known: Boolean) {
        post(ongoingNotification("Downloading audio from link",
            if (known) "$size · $percent%" else size, if (known) 100 else 0, percent, !known))
    }

    fun linkIndexing() {
        post(ongoingNotification("Importing from link", "Adding song to library", 0, 0, true))
    }

    fun update(progress: LibraryScanProgress) {
        val total = progress.total
        val completed = progress.visited.coerceAtLeast(0)
        val finished = (progress.imported + progress.updated).coerceAtLeast(0)
        val left = (total - progress.visited).coerceAtLeast(0)
        val percent = if (total > 0) (progress.visited * 100 / total).coerceIn(0, 100) else 0
        val title = when (progress.stage) {
            "Scanning folders" -> "Finding music"
            "Importing tracks" -> progress.currentTitle.ifBlank { progress.sourceName.ifBlank { "Your music" } }
            else -> progress.stage
        }
        val summary = if (total <= 0) {
            progress.currentTitle.ifBlank { "Preparing your music library…" }
        } else {
            "$percent% · ✓ $finished added or updated · $left left" +
                if (progress.skipped > 0) " · ${progress.skipped} skipped" else ""
        }
        post(ongoingNotification(title, summary, total, completed, total <= 0))
    }

    fun complete(result: LibraryScanResult, workId: java.util.UUID? = null, linkTitle: String? = null) {
        // The in-app card already reports this while Soundprint is on screen.
        val state = android.app.ActivityManager.RunningAppProcessInfo()
        android.app.ActivityManager.getMyMemoryState(state)
        if (state.importance == android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND) {
            SoundprintNotificationCenter.cancel(app, COMPLETION_NOTIFICATION_ID)
            return
        }
        val done = result.imported + result.updated
        val noMusicFound = done == 0 && result.errors.isEmpty()
        val message = if (noMusicFound) "No music was found in the selected files or folder."
            else "✓ $done ${if (done == 1) "song" else "songs"} added"
        post(
            NotificationCompat.Builder(app, RESULT_CHANNEL_ID)
                .setContentIntent(SoundprintNotificationCenter.resultIntent(
                    app, ResultDestination.IMPORT, COMPLETION_NOTIFICATION_ID, workId
                ))
                .setSmallIcon(R.drawable.ic_stat_notification)
                .setColor(SoundprintNotificationCenter.accentColor(app))
                .setContentTitle(if (linkTitle != null) "Link import complete" else if (noMusicFound) "No music found" else "Music ready")
                .setContentText(linkTitle ?: message)
                .setStyle(NotificationCompat.BigTextStyle().bigText(linkTitle ?: message))
                .setSubText(if (noMusicFound) "Choose audio files or a folder containing music." else if (result.skipped > 0) "${result.skipped} files skipped" else "Your library is up to date")
                .setProgress(0, 0, false)
                .setOngoing(false)
                .setAutoCancel(true)
                .setCategory(NotificationCompat.CATEGORY_STATUS)
                .build(),
            COMPLETION_NOTIFICATION_ID
        )
    }

    fun failed(message: String, workId: java.util.UUID? = null) {
        post(
            NotificationCompat.Builder(app, RESULT_CHANNEL_ID)
                .setContentIntent(SoundprintNotificationCenter.resultIntent(
                    app, ResultDestination.IMPORT, COMPLETION_NOTIFICATION_ID, workId
                ))
                .setSmallIcon(R.drawable.ic_stat_notification)
                .setColor(SoundprintNotificationCenter.accentColor(app))
                .setContentTitle("Music import stopped")
                .setContentText(message.ifBlank { "Soundprint couldn't finish importing your music." })
                .setStyle(NotificationCompat.BigTextStyle().bigText(message.ifBlank { "Soundprint couldn't finish importing your music." }))
                .setAutoCancel(true)
                .setOngoing(false)
                .build(),
            COMPLETION_NOTIFICATION_ID
        )
    }

    fun dismiss() {
        SoundprintNotificationCenter.cancel(app, SoundprintMusicImportQueue.NOTIFICATION_ID)
    }

    fun paused() {
        post(ongoingNotification("Import on hold", "Tap ▶ to continue", 0, 0, false))
    }

    fun resuming() {
        post(ongoingNotification("Continuing music import", "Getting your music ready", 0, 0, true))
    }

    private fun ongoingNotification(
        title: String,
        summary: String,
        total: Int,
        completed: Int,
        indeterminate: Boolean
    ): Notification =
        NotificationCompat.Builder(app, CHANNEL_ID)
            // Live imports use the shared progress banner, never a completed-result card.
            .setContentIntent(SoundprintNotificationCenter.resultIntent(
                app, ResultDestination.IMPORT, SoundprintMusicImportQueue.NOTIFICATION_ID
            ))
            .setSmallIcon(R.drawable.ic_stat_notification)
            .setColor(SoundprintNotificationCenter.accentColor(app))
            .setContentTitle("Adding music")
            .setContentText(title)
            .setStyle(NotificationCompat.BigTextStyle().bigText("$title\n$summary"))
            .setSubText(summary)
            .setProgress(total.coerceAtLeast(0), completed.coerceAtLeast(0), indeterminate)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .apply {
                val id = workId ?: return@apply
                val command = MusicImportControl.current(app, id)
                if (command == ImportCommand.CANCEL) return@apply
                // Android 7+ normally shows only the action title. Keep it icon-only there too.
                if (command == ImportCommand.PAUSE) {
                    addAction(SoundprintIcons.Play, "▶︎", actionIntent(id, ImportCommand.RUN))
                } else {
                    addAction(SoundprintIcons.Pause, "⏸︎", actionIntent(id, ImportCommand.PAUSE))
                }
                addAction(SoundprintIcons.X, "✕", actionIntent(id, ImportCommand.CANCEL))
            }
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .build()

    private fun actionIntent(id: UUID, command: ImportCommand): PendingIntent {
        val intent = Intent(app, ImportActionReceiver::class.java)
            .setAction(command.name)
            .setData(android.net.Uri.parse("soundprint-import://work/$id"))
        return PendingIntent.getBroadcast(app, 0, intent, PendingIntent.FLAG_IMMUTABLE)
    }

    private fun post(notification: Notification, id: Int = SoundprintMusicImportQueue.NOTIFICATION_ID) {
        SoundprintNotificationCenter.post(app, id, notification)
    }

    private companion object {
        const val CHANNEL_ID = "soundprint_music_import"
        const val RESULT_CHANNEL_ID = "soundprint_music_import_updates"
        const val COMPLETION_NOTIFICATION_ID = 4108
    }
}

/** The notification body opens the app. Only these explicit, private actions change work. */
class ImportActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val command = ImportCommand.entries.firstOrNull { it.name == intent.action } ?: return
        val id = intent.data?.lastPathSegment?.let { runCatching { UUID.fromString(it) }.getOrNull() } ?: return
        MusicImportControl.set(context, id, command)
    }
}
