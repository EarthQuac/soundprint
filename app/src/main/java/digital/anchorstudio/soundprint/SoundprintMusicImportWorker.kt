package digital.anchorstudio.soundprint

import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import androidx.work.BackoffPolicy
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.first
import io.github.jan.supabase.auth.auth
import io.github.jan.supabase.auth.status.SessionStatus
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.random.Random

// Older requests only stored a boolean for the original five-second filter.
internal fun JSONObject.importCutoffSeconds(): Int =
    optInt("shortTrackCutoffSeconds", if (optBoolean("skipShortTracks", false)) 5 else 0)
        .takeIf { it in SHORT_TRACK_SECONDS } ?: 0

/**
 * Durable import queue. SAF grants are persisted before work is enqueued and
 * the request itself is stored on disk (WorkManager Data has a small size cap).
 */
object SoundprintMusicImportQueue {
    // WorkManager covers process restarts. This generation also catches imports that
    // start and finish between two checkpoints of an already-running mood scan.
    internal val generation = java.util.concurrent.atomic.AtomicLong()
    internal const val UNIQUE_WORK = "soundprint_music_import_queue"
    private const val INPUT_REQUEST_ID = "request_id"

    fun enqueueDevice(context: Context, useCustomArtwork: Boolean): UUID =
        enqueue(context, "device", emptyList(), useCustomArtwork)

    fun enqueueFolder(context: Context, treeUri: Uri, useCustomArtwork: Boolean = false): UUID =
        enqueue(context, "folder", listOf(treeUri), useCustomArtwork)

    fun enqueueFiles(context: Context, uris: List<Uri>, useCustomArtwork: Boolean = false): UUID {
        require(uris.isNotEmpty()) { "Choose at least one audio file." }
        return enqueue(context, "files", uris.distinctBy(Uri::toString), useCustomArtwork)
    }

    fun enqueueUrl(context: Context, url: String, useCustomArtwork: Boolean = false): UUID {
        val parsed = Uri.parse(url.trim())
        require(parsed.scheme.equals("https", ignoreCase = true) && !parsed.host.isNullOrBlank() && parsed.userInfo == null) {
            "Use a direct HTTPS link to a supported audio file."
        }
        return enqueue(context, "url", emptyList(), useCustomArtwork, parsed.toString())
    }

    @Synchronized
    private fun enqueue(context: Context, type: String, uris: List<Uri>, useCustomArtwork: Boolean, sourceUrl: String? = null): UUID {
        val app = context.applicationContext
        val manager = WorkManager.getInstance(app)
        uris.forEach { uri ->
            require(uri.scheme == "content" && !uri.authority.isNullOrBlank()) { "Choose a document or media file." }
            if (uri.authority != MediaStore.AUTHORITY &&
                app.contentResolver.persistedUriPermissions.none { it.uri == uri && it.isReadPermission }) {
                // A temporary grant cannot guarantee access after process death.
                app.contentResolver.takePersistableUriPermission(uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        }

        val id = UUID.randomUUID()
        val directory = File(app.filesDir, "music-import-requests").apply { mkdirs() }
        val destination = File(directory, "$id.json")
        val temporary = File(directory, "$id.json.tmp")
        // Never persist a caller-supplied Pro flag unless this process has a
        // currently verified Pro entitlement. The worker independently rechecks it.
        val authorizedCustomArtwork = useCustomArtwork &&
            SoundprintProAccess.hasSession() &&
            SoundprintProGate.hasVerifiedProAccess()
        val artworkAccountId = if (authorizedCustomArtwork) SoundprintProAccess.currentUserId() else null
        val normalizedUris = uris.map { it.toString() }
        val cutoffSeconds = SoundprintImportPreferences.importCutoffSeconds(app)
        // A rapid double tap (or UI retry) for the same still-pending selection should
        // reuse its durable request instead of downloading/importing it twice.
        directory.listFiles { file -> file.isFile && file.extension == "json" }
            ?.forEach { pendingFile ->
                val pendingId = pendingFile.nameWithoutExtension
                if (runCatching { UUID.fromString(pendingId) }.isFailure) {
                    pendingFile.delete()
                    return@forEach
                }
                val marker = File(directory, "$pendingId.queued")
                val queuedId = if (marker.isFile) marker.readText() else ""
                // Legacy markers contain "queued" instead of a WorkManager UUID.
                // Allow them to finish; new requests also check terminal cancellation.
                if (queuedId != "queued") {
                    val work = if (queuedId.isBlank()) null else manager.getWorkInfoById(UUID.fromString(queuedId)).get()
                    if (work == null || work.state.isFinished) {
                        pendingFile.delete()
                        marker.delete()
                        File(directory, "$pendingId.outputs").deleteRecursively()
                        return@forEach
                    }
                }
                val matches = runCatching {
                    val pending = JSONObject(pendingFile.readText(Charsets.UTF_8))
                    val pendingUris = pending.optJSONArray("uris")
                    val pendingUriValues = buildList {
                        if (pendingUris != null) {
                            for (index in 0 until pendingUris.length()) add(pendingUris.optString(index))
                        }
                    }
                    pending.optString("type") == type &&
                        pending.importCutoffSeconds() == cutoffSeconds &&
                        pending.optBoolean("useCustomArtwork", false) == (authorizedCustomArtwork && !artworkAccountId.isNullOrBlank()) &&
                        pending.optString("artworkAccountId") == (artworkAccountId ?: "null") &&
                        pending.optString("sourceUrl") == (sourceUrl ?: "null") &&
                        pendingUriValues == normalizedUris
                }.getOrDefault(false)
                if (matches) return UUID.fromString(pendingId)
            }
        val payload = JSONObject()
            .put("type", type)
            .put("shortTrackCutoffSeconds", cutoffSeconds)
            .put("useCustomArtwork", authorizedCustomArtwork && !artworkAccountId.isNullOrBlank())
            .put("artworkAccountId", artworkAccountId ?: JSONObject.NULL)
            .put("sourceUrl", sourceUrl ?: JSONObject.NULL)
            .put("uris", JSONArray().apply { uris.forEach { put(it.toString()) } })
        // A second selection is appended behind the active worker. Do not replace
        // the active notification (and its controls) with one for blocked work.
        val showQueued = manager.getWorkInfosForUniqueWork(UNIQUE_WORK).get().none { !it.state.isFinished }
        val marker = File(directory, "$id.queued")
        val request = OneTimeWorkRequestBuilder<SoundprintMusicImportWorker>()
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, Random.nextLong(15L, 31L), TimeUnit.SECONDS)
            .setInputData(workDataOf(INPUT_REQUEST_ID to id.toString()))
            .addTag(UNIQUE_WORK)
            .addTag("import_time:" + System.currentTimeMillis())
            .apply {
                if (type == "url") addTag(LINK_TAG)
                if (type == "device") addTag(DEVICE_TAG)
            }
            .build()
        val notifications = SoundprintImportNotifications(app, request.id)
        try {
            temporary.outputStream().use {
                it.write(payload.toString().toByteArray(Charsets.UTF_8))
                it.fd.sync()
            }
            check(temporary.renameTo(destination)) { "Could not save the music import request." }
            marker.writeText(request.id.toString(), Charsets.UTF_8)
            if (showQueued) notifications.queued(type)
            // Only report queued after WorkManager has durably accepted the work.
            manager.enqueueUniqueWork(UNIQUE_WORK, ExistingWorkPolicy.APPEND_OR_REPLACE, request).result.get()
        } catch (error: Exception) {
            temporary.delete()
            destination.delete()
            marker.delete()
            if (showQueued) notifications.dismiss()
            MusicImportControl.clear(app, request.id)
            notifications.failed("Soundprint couldn't queue this music import.")
            throw error
        }
        return id
    }

    internal fun requestFile(context: Context, id: String): File =
        File(File(context.applicationContext.filesDir, "music-import-requests"), "$id.json")

    internal const val NOTIFICATION_ID = 4107
    internal const val INPUT_ID = INPUT_REQUEST_ID
    internal const val DEVICE_TAG = "soundprint_device_import"
    internal const val LINK_TAG = "soundprint_link_import"
    internal const val PROGRESS_STAGE = "progress_stage"
    internal const val PROGRESS_TITLE = "progress_title"
    internal const val PROGRESS_TOTAL = "progress_total"
    internal const val PROGRESS_VISITED = "progress_visited"
    internal const val PROGRESS_IMPORTED = "progress_imported"
    internal const val PROGRESS_UPDATED = "progress_updated"
    internal const val PROGRESS_SKIPPED = "progress_skipped"
    internal const val PROGRESS_ERRORS = "progress_errors"
}

class SoundprintMusicImportWorker(
    context: Context,
    parameters: WorkerParameters
) : CoroutineWorker(context, parameters) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        SoundprintMusicImportQueue.generation.incrementAndGet()
        val notifications = SoundprintImportNotifications(applicationContext, id)
        val gate = MusicImportControl.gate(applicationContext, id, notifications::paused, notifications::resuming)
        withContext(gate) { runImport(notifications, gate) }
    }

    private suspend fun runImport(notifications: SoundprintImportNotifications, gate: ImportGate): Result {
        // Workers may be the first process component after a reboot; restore the durable grant.
        SoundprintProGate.restoreCached(applicationContext)
        val requestId = inputData.getString(SoundprintMusicImportQueue.INPUT_ID)
            ?: return Result.failure()
        if (runCatching { UUID.fromString(requestId).toString() }.getOrNull() != requestId) return Result.failure()
        val requestFile = SoundprintMusicImportQueue.requestFile(applicationContext, requestId)
        val checkpointDir = File(requestFile.parentFile, "$requestId.outputs")
        fun finishRequest() {
            requestFile.delete()
            File(requestFile.parentFile, "$requestId.queued").delete()
            checkpointDir.deleteRecursively()
            MusicImportControl.clear(applicationContext, id)
        }
        var link: LinkAudioImport? = null
        val telemetrySpan = SoundprintTelemetry.startSpan("library.import")

        return try {
            if (!requestFile.isFile) {
                throw IllegalStateException("The saved import request is missing. Please select the music again.")
            }
            val payload = JSONObject(requestFile.readText(Charsets.UTF_8))
            val type = payload.getString("type")
            setForeground(notifications.foregroundInfo(
                when (type) {
                    "url" -> "Connecting to audio link"
                    "device" -> "Finding music on device"
                    "folder" -> "Scanning selected folder"
                    else -> "Preparing selected audio"
                },
                0,
                0,
                true
            ))

            setProgress(workDataOf(
                SoundprintMusicImportQueue.PROGRESS_STAGE to if (type == "device") "Scanning device" else "Preparing",
                SoundprintMusicImportQueue.PROGRESS_TITLE to if (type == "url") "Connecting to audio link" else "Getting your music ready",
                SoundprintMusicImportQueue.PROGRESS_TOTAL to 0,
                SoundprintMusicImportQueue.PROGRESS_VISITED to 0,
                SoundprintMusicImportQueue.PROGRESS_IMPORTED to 0,
                SoundprintMusicImportQueue.PROGRESS_UPDATED to 0,
                SoundprintMusicImportQueue.PROGRESS_SKIPPED to 0,
                SoundprintMusicImportQueue.PROGRESS_ERRORS to 0
            ))
            // A retry or process restart must honor an explicit pause before doing any work.
            awaitImportBoundary()
            // Import jobs can outlive the screen that queued them. Revalidate against the
            // entitlement service before granting generated artwork to a background import.
            val artworkAccountId = payload.optString("artworkAccountId")
                .takeIf { it.isNotBlank() && it != "null" }
            val requestedCustomArtwork = payload.optBoolean("useCustomArtwork", false) &&
                !artworkAccountId.isNullOrBlank() &&
                SoundprintProAccess.currentUserId() == artworkAccountId
            val proArtworkEntitled = if (requestedCustomArtwork) {
                val sessionState = SoundprintSupabase.client.auth.sessionStatus.first {
                    it !is SessionStatus.Initializing
                }
                val verified = if (sessionState is SessionStatus.RefreshFailure) {
                    // Auth refresh failure is not a revocation; use the account-bound cached grant.
                    SoundprintProGate.hasVerifiedProAccess()
                } else if (sessionState is SessionStatus.NotAuthenticated) {
                    SoundprintProGate.updateEntitlement(false)
                    false
                } else {
                    runCatching {
                        if (!SoundprintProAccess.hasSession()) {
                            SoundprintProGate.hasVerifiedProAccess()
                        } else {
                            val verifiedStatus = SoundprintProAccess.refresh()
                            if (verifiedStatus.accountId != artworkAccountId ||
                                SoundprintProAccess.currentUserId() != artworkAccountId
                            ) {
                                false
                            } else {
                                SoundprintProGate.updateEntitlement(verifiedStatus)
                                verifiedStatus.hasPro
                            }
                        }
                    }.getOrElse {
                        if (it is CancellationException) throw it
                        // A timeout/offline failure must not erase a previously verified permission.
                        SoundprintProGate.hasVerifiedProAccess()
                    }
                }
                verified
            } else false
            val useCustomArtwork = requestedCustomArtwork && proArtworkEntitled &&
                SoundprintProAccess.currentUserId() == artworkAccountId
            val urisJson = payload.getJSONArray("uris")
            val uris = buildList {
                for (index in 0 until urisJson.length()) add(Uri.parse(urisJson.getString(index)))
            }
            val sourceUrl = payload.optString("sourceUrl").takeIf { it.isNotBlank() && it != "null" }
            require(type == "device" || uris.isNotEmpty() || (type == "url" && sourceUrl != null)) { "The import request contains no files." }

            awaitImportBoundary()
            val repository = MusicLibraryRepository.getInstance(applicationContext)
            val publishProgress: (LibraryScanProgress) -> Unit = { progress ->
                notifications.update(progress)
                setProgressAsync(workDataOf(
                    SoundprintMusicImportQueue.PROGRESS_STAGE to progress.stage,
                    SoundprintMusicImportQueue.PROGRESS_TITLE to progress.currentTitle.take(256),
                    SoundprintMusicImportQueue.PROGRESS_TOTAL to progress.total,
                    SoundprintMusicImportQueue.PROGRESS_VISITED to progress.visited,
                    SoundprintMusicImportQueue.PROGRESS_IMPORTED to progress.imported,
                    SoundprintMusicImportQueue.PROGRESS_UPDATED to progress.updated,
                    SoundprintMusicImportQueue.PROGRESS_SKIPPED to progress.skipped,
                    SoundprintMusicImportQueue.PROGRESS_ERRORS to progress.errors
                ))
            }
            // Snapshot the setting in the durable request; old queued jobs keep their behavior.
            val cutoffSeconds = payload.importCutoffSeconds()
            var linkTitle: String? = null
            val result = when (type) {
                "device" -> repository.importDeviceAndSavedMusic(cutoffSeconds, useCustomArtwork, publishProgress)
                "folder" -> repository.importTree(uris.single(), useCustomArtwork, cutoffSeconds, publishProgress)
                "files" -> repository.importQueuedFiles(uris, useCustomArtwork, checkpointDir, cutoffSeconds, publishProgress)
                "url" -> {
                    val importer = LinkAudioImport(applicationContext, ImportMediaCheckpoint(checkpointDir, 0))
                    link = importer
                    var lastReport = -500L
                    val (indexed, title) = importer.run(
                        requireNotNull(sourceUrl), repository, useCustomArtwork, {
                            gate.checkCancelled()
                            isStopped
                        },
                        report = { bytes, size ->
                            val now = android.os.SystemClock.elapsedRealtime()
                            if (now - lastReport >= 350L || bytes == size) {
                                lastReport = now
                                val known = size > 0
                                val percent = if (known) (100L * bytes / size).coerceIn(0L, 100L).toInt() else 0
                                val detail = android.text.format.Formatter.formatShortFileSize(applicationContext, bytes)
                                notifications.linkProgress(detail, percent, known)
                                setProgressAsync(workDataOf(
                                    SoundprintMusicImportQueue.PROGRESS_STAGE to "Downloading",
                                    SoundprintMusicImportQueue.PROGRESS_TITLE to detail,
                                    SoundprintMusicImportQueue.PROGRESS_TOTAL to if (known) 100 else 0,
                                    SoundprintMusicImportQueue.PROGRESS_VISITED to percent
                                ))
                            }
                        },
                        indexing = {
                            awaitImportBoundary()
                            notifications.linkIndexing()
                            setProgress(workDataOf(SoundprintMusicImportQueue.PROGRESS_STAGE to "Indexing link"))
                        }
                    )
                    linkTitle = title.take(150)
                    indexed
                }
                else -> throw IllegalArgumentException("Unknown music import type.")
            }
            currentCoroutineContext().ensureActive()
            if (result.errorCount > 0 && result.imported + result.updated == 0) {
                throw IllegalStateException("No selected songs could be imported.")
            }
            if (result.imported > 0 || result.updated > 0) {
                // The import worker writes directly through the repository, so explicitly
                // notify the in-process player screens that track artwork may have changed.
                MusicLibraryManager.getInstance(applicationContext).notifyLibraryImported()
            }
            notifications.complete(result, id, linkTitle)
            finishRequest()
            Result.success(
                Data.Builder()
                    .putString("link_title", linkTitle)
                    .putInt("imported", result.imported)
                    .putInt("updated", result.updated)
                    .putInt("skipped", result.skipped)
                    .putInt("errors", result.errorCount)
                    .build()
            )
        } catch (cancelled: ImportCancelled) {
            currentCoroutineContext().ensureActive()
            finishRequest()
            notifications.dismiss()
            MusicLibraryManager.getInstance(applicationContext).notifyArtworkChanged()
            // WorkManager propagates cancellation/failure to all dependent requests.
            // Consume just this item, preserving previously imported tracks and queued jobs.
            Result.success(workDataOf("cancelled" to true))
        } catch (cancelled: CancellationException) {
            // WorkManager owns cancellation and will remove its foreground notification.
            notifications.dismiss()
            throw cancelled
        } catch (error: Exception) {
            currentCoroutineContext().ensureActive()
            // Provider messages and download failures can include signed URLs, file
            // names and paths. Do not place them in telemetry, WorkManager or alerts.
            telemetrySpan?.setStatus(io.opentelemetry.api.trace.StatusCode.ERROR)
            val transient = error is RetryableDownload || error is java.net.SocketException ||
                error is java.net.SocketTimeoutException || error is java.net.UnknownHostException
            if (transient && runAttemptCount < 2) {
                Result.retry()
            } else {
                finishRequest()
                val reason = when {
                    SoundprintMusicImportQueue.LINK_TAG in tags -> linkFailure(error,
                        link?.failure ?: "Could not start the link import. Reopen SoundPrint and try again.")
                    error is SecurityException && SoundprintMusicImportQueue.DEVICE_TAG in tags -> "Allow music access and scan the device again."
                    error is SecurityException -> "Music access was lost. Select the file or folder again."
                    transient -> "Download interrupted. Check your connection and try again."
                    else -> "Music import failed. Check the selected audio, archive limits and available space."
                }
                notifications.failed(reason, id)
                Result.failure(workDataOf("error" to reason))
            }
        } finally {
            telemetrySpan?.end()
        }
    }
}
