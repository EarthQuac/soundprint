package digital.anchorstudio.soundprint

import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.horizontalScroll
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.fadeOut
import androidx.compose.animation.fadeIn
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.expandVertically
import androidx.compose.animation.AnimatedVisibility
import android.content.Context
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkInfo
import androidx.work.workDataOf
import org.json.JSONObject

data class ClapLibraryScanState(
    val running: Boolean = false,
    val downloadingModel: Boolean = false,
    val modelDownloadRequired: Boolean = false,
    val modelDownloadBytes: Long? = null,
    val modelPercent: Int = 0,
    val completed: Int = 0,
    val total: Int = 0,
    val failed: Int = 0,
    val pending: Int = 0,
    val moodRevision: Int = 0,
    val currentTitle: String = "",
    val currentTrackId: String? = null,
    val lastCompletedTrackId: String? = null,
    val stage: String = "",
    val message: String = "",
    val failureMessages: Map<String,String> = emptyMap(),
    val lastScanAt: Long = 0L,
    val scanStartedAt: Long = 0L
) {
    val percent: Int get() = if (total <= 0) 0 else ((completed + failed) * 100 / total).coerceIn(0,100)
}

/**
 * One sequential scanner shared by Discover and Settings. Each completed track
 * is committed immediately; cancelling or process death never discards work.
 */
class ClapLibraryScanner(
    context: Context,
    private val library: MusicLibraryManager,
    private val notifyOnScanResults: Boolean = true
) : AutoCloseable {
    private val app = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val modelManager = ClapModelManager(app)
    private val preferences = app.getSharedPreferences("soundprint_clap_scan", Context.MODE_PRIVATE)
    private val mutableState = MutableStateFlow(ClapLibraryScanState(

        lastCompletedTrackId = preferences.getString("last_scanned_track_id", null),
        lastScanAt = preferences.getLong("last_scan_at", 0L)
    ))
    val state: StateFlow<ClapLibraryScanState> = mutableState
    private var scanJob: Job? = null
    private var pendingScanMode: Boolean? = null

    private val failures = ClapScanFailures(MusicLibraryDatabase.getInstance(app))
    private var summaryJob: Job? = null

    private data class Plan(var total: Int = 0, var done: Int = 0, var failed: Int = 0,
                            var requested: Int = 0, var needsAudio: Boolean = false)

    // Two passes keep only one page alive. Recheck cache entries when consuming work so
    // corrections and completed checkpoints survive interruptions and retries.
    private suspend fun visitPages(retry: Boolean, visit: suspend (List<MusicTrack>, Int, Int, Int) -> Unit) {
        val corrections = moodCorrections()
        var cursor: String? = null
        while (true) {
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            val page = library.trackPage(cursor)
            if (page.isEmpty()) break
            cursor = page.last().id
            val cached = library.clapMoodProfiles(page)
            val failed = failures.forTracks(page.map { it.id })
            val unfinished = page.filterNot { it.id in corrections || it.id in cached }
            val stale = failed.keys.filter { it in corrections || it in cached }
            failures.remove(stale)
            val requested = unfinished.filter { (it.id in failed) == retry }
            visit(requested, page.size, page.size - unfinished.size, failed.size - stale.size)
        }
    }

    private suspend fun plan(retry: Boolean, checkAudio: Boolean): Plan {
        failures.migrate(preferences)
        val plan = Plan()
        visitPages(retry) { requested, total, done, failed ->
            plan.total += total
            plan.done += done
            plan.failed += failed
            plan.requested += requested.size
            if (checkAudio && !plan.needsAudio && requested.isNotEmpty()) {
                plan.needsAudio = library.clapAudioEmbeddings(requested).size < requested.size
            }
        }
        return plan
    }

    internal suspend fun failurePage(offset: Int) = withContext(Dispatchers.IO) { failures.page(offset) }

    @Synchronized
    fun refreshSummary() {
        if (mutableState.value.running) return
        summaryJob?.cancel()
        summaryJob = scope.launch {
            val summary = SoundprintLimits.withScanWorker { plan(false, false) }
            val page = failures.page(0)
            ensureActive()
            val state = mutableState.value
            if (!state.running) mutableState.compareAndSet(state, state.copy(
                completed = summary.done, total = summary.total, failed = summary.failed,
                pending = summary.requested,
                lastCompletedTrackId = preferences.getString("last_scanned_track_id", null),
                failureMessages = page,
                lastScanAt = preferences.getLong("last_scan_at", 0L)
            ))
        }
    }

    init {
        // Remove the retired optional mood-bookmark setting; it is not part of Discover.
        preferences.edit().remove("saved_moods").apply()
        if (notifyOnScanResults) scope.launch {
            WorkManager.getInstance(app).getWorkInfosForUniqueWorkFlow(ClapMoodScanWork.WORK_NAME).collect { workInfos ->
                val active = workInfos.lastOrNull { !it.state.isFinished }
                if (active != null && isPausedByUser()) {
                    WorkManager.getInstance(app).cancelUniqueWork(ClapMoodScanWork.WORK_NAME)
                    mutableState.value = mutableState.value.copy(
                        running = false, downloadingModel = false, currentTitle = "", currentTrackId = null,
                        stage = "Paused",
                        message = "Scan paused. Completed profiles are saved and will be reused when you resume."
                    )
                } else if (active != null) {
                    val data = active.progress
                    val stage = data.getString(ClapMoodScanWork.PROGRESS_STAGE)
                        ?: if (active.state == WorkInfo.State.ENQUEUED) "Queued" else "Preparing"
                    val fallbackRunning = stage.isNotBlank() && stage !in setOf(
                        "Queued", "Preparing", "Model download required", "Ready", "Paused", "Error"
                    )
                    mutableState.value = mutableState.value.copy(
                        running = data.getBoolean(ClapMoodScanWork.PROGRESS_RUNNING, fallbackRunning),
                        downloadingModel = data.getBoolean(
                            ClapMoodScanWork.PROGRESS_DOWNLOADING_MODEL,
                            stage == "Downloading offline model"
                        ),
                        modelDownloadRequired = data.getBoolean(ClapMoodScanWork.PROGRESS_MODEL_REQUIRED, false),
                        modelDownloadBytes = data.getLong(ClapMoodScanWork.PROGRESS_MODEL_DOWNLOAD_BYTES, -1L)
                            .takeIf { it > 0L },
                        modelPercent = data.getInt(ClapMoodScanWork.PROGRESS_MODEL_PERCENT, 0),
                        scanStartedAt = data.getLong(ClapMoodScanWork.PROGRESS_SCAN_STARTED_AT, 0L),
                        completed = data.getInt(ClapMoodScanWork.PROGRESS_COMPLETED, mutableState.value.completed),
                        total = data.getInt(ClapMoodScanWork.PROGRESS_TOTAL, mutableState.value.total),
                        failed = data.getInt(ClapMoodScanWork.PROGRESS_FAILED, mutableState.value.failed),
                        pending = data.getInt(ClapMoodScanWork.PROGRESS_PENDING, mutableState.value.pending),
                        currentTitle = data.getString(ClapMoodScanWork.PROGRESS_TITLE).orEmpty(),
                        currentTrackId = data.getString(ClapMoodScanWork.PROGRESS_TRACK_ID),
                        lastCompletedTrackId = data.getString(ClapMoodScanWork.PROGRESS_LAST_COMPLETED_TRACK_ID)
                            ?: mutableState.value.lastCompletedTrackId,
                        stage = stage,
                        message = data.getString(ClapMoodScanWork.PROGRESS_MESSAGE).orEmpty()
                    )
                } else if (workInfos.isNotEmpty()) {
                    val latest = workInfos.last()
                    val output = latest.outputData
                    when (latest.state) {
                        WorkInfo.State.SUCCEEDED -> {
                            mutableState.value = mutableState.value.copy(
                                running = false,
                                downloadingModel = false,
                                modelDownloadRequired = output.getBoolean(ClapMoodScanWork.OUTPUT_MODEL_REQUIRED, false),
                                scanStartedAt = output.getLong(ClapMoodScanWork.PROGRESS_SCAN_STARTED_AT, latest.progress.getLong(ClapMoodScanWork.PROGRESS_SCAN_STARTED_AT, 0L)),
                                completed = output.getInt(ClapMoodScanWork.PROGRESS_COMPLETED, mutableState.value.completed),
                                total = output.getInt(ClapMoodScanWork.PROGRESS_TOTAL, mutableState.value.total),
                                failed = output.getInt(ClapMoodScanWork.PROGRESS_FAILED, mutableState.value.failed),
                                pending = output.getInt(ClapMoodScanWork.PROGRESS_PENDING, 0),
                                currentTitle = "",
                                currentTrackId = null,
                                lastCompletedTrackId = output.getString(ClapMoodScanWork.PROGRESS_LAST_COMPLETED_TRACK_ID)
                                    ?: mutableState.value.lastCompletedTrackId,
                                stage = output.getString(ClapMoodScanWork.PROGRESS_STAGE).orEmpty(),
                                message = output.getString(ClapMoodScanWork.PROGRESS_MESSAGE).orEmpty()
                            )
                            notifyScanResultOnce(latest, mutableState.value)
                            refreshSummary()
                        }
                        WorkInfo.State.FAILED -> {
                            mutableState.value = mutableState.value.copy(
                                running = false, downloadingModel = false, currentTitle = "", currentTrackId = null,
                                scanStartedAt = output.getLong(ClapMoodScanWork.PROGRESS_SCAN_STARTED_AT, latest.progress.getLong(ClapMoodScanWork.PROGRESS_SCAN_STARTED_AT, mutableState.value.scanStartedAt)),
                                stage = "Error",
                                message = output.getString("error") ?: "The background mood scan could not finish."
                            )
                            notifyScanResultOnce(latest, mutableState.value)
                        }
                        WorkInfo.State.CANCELLED -> mutableState.value = mutableState.value.copy(
                            running = false, downloadingModel = false, currentTitle = "", currentTrackId = null,
                            scanStartedAt = latest.progress.getLong(ClapMoodScanWork.PROGRESS_SCAN_STARTED_AT, mutableState.value.scanStartedAt),
                            stage = "Paused",
                            message = "Scan paused. Completed profiles are saved and will be reused next time."
                        )
                        else -> Unit
                    }
                }
            }
        }
    }

    private fun notifyScanResultOnce(workInfo: WorkInfo, result: ClapLibraryScanState) {
        if (!notifyOnScanResults) return
        val startedAt = result.scanStartedAt.takeIf { it > 0L }
            ?: workInfo.outputData.getLong(ClapMoodScanWork.PROGRESS_SCAN_STARTED_AT, 0L).takeIf { it > 0L }
            ?: workInfo.progress.getLong(ClapMoodScanWork.PROGRESS_SCAN_STARTED_AT, 0L)
        if (!shouldNotifyClapScanResult(workInfo.state, startedAt)) return
        val workId = workInfo.id.toString()
        if (preferences.getString("last_scan_result_notification_work_id", null) == workId) return
        preferences.edit().putString("last_scan_result_notification_work_id", workId).apply()
        val processState = android.app.ActivityManager.RunningAppProcessInfo()
        android.app.ActivityManager.getMyMemoryState(processState)
        if (processState.importance != android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND) return
        when {
            workInfo.state == WorkInfo.State.FAILED -> SoundprintNotificationCenter.error(
                "Mood scan couldn't finish", result.message.ifBlank { "Soundprint couldn't analyse your music." }
            )
            result.failed > 0 -> SoundprintNotificationCenter.error(
                "Mood results ready · ${result.failed} need attention",
                "${result.completed} songs are ready. Tap Rescan to retry the remaining songs."
            )
            else -> SoundprintNotificationCenter.success(
                "Mood results ready",
                "${result.completed} songs are ready for mood discovery."
            )
        }
    }

    private fun markScanned(): Long {
        val now = System.currentTimeMillis()
        preferences.edit().putLong("last_scan_at", now).apply()
        return now
    }

    fun autoScanEnabled(): Boolean = preferences.getBoolean("background_scan_enabled", false)

    fun isPausedByUser(): Boolean = ClapMoodScanLifecycle.isPaused(app)

    fun setAutoScanEnabled(enabled: Boolean) {
        preferences.edit().putBoolean("background_scan_enabled", enabled).apply()
        if (
            enabled &&
            SoundprintListeningPreferences.musicRecommendationsEnabled(app) &&
            SoundprintListeningPreferences.backgroundActivityEnabled(app)
        ) startScan() else pause()
    }

    @Synchronized
    fun startScan(retryFailedOnly: Boolean = false, allowModelDownload: Boolean = false) {
        val wasPaused = isPausedByUser()
        ClapMoodScanLifecycle.resume(app)
        enqueueScan(retryFailedOnly, allowModelDownload, if (wasPaused) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP)
    }

    /** Automatic triggers must never override a user's explicit pause. */
    @Synchronized
    fun startScanAutomatically() {
        if (isPausedByUser()) return
        enqueueScan(retryFailedOnly = false, allowModelDownload = false, policy = ExistingWorkPolicy.KEEP)
    }

    private fun enqueueScan(
        retryFailedOnly: Boolean,
        allowModelDownload: Boolean,
        policy: ExistingWorkPolicy
    ) {
        if (!SoundprintListeningPreferences.musicRecommendationsEnabled(app)) {
            mutableState.value = mutableState.value.copy(message = "Music recommendations are disabled in Settings.")
            return
        }
        val request = OneTimeWorkRequestBuilder<ClapMoodScanWorker>()
            .setInputData(workDataOf(
                ClapMoodScanWork.INPUT_RETRY_FAILED_ONLY to retryFailedOnly,
                ClapMoodScanWork.INPUT_ALLOW_MODEL_DOWNLOAD to allowModelDownload
            ))
            .addTag(ClapMoodScanWork.WORK_NAME)
            .build()
        WorkManager.getInstance(app).enqueueUniqueWork(ClapMoodScanWork.WORK_NAME, policy, request)
        mutableState.value = mutableState.value.copy(
            running = false,
            modelDownloadRequired = false,
            scanStartedAt = 0L,
            stage = "Queued",
            message = "Checking whether new songs need the offline model."
        )
    }

    @Synchronized
    internal fun startScanInProcess(retryFailedOnly: Boolean = false, allowModelDownload: Boolean = false) {
        if (!SoundprintListeningPreferences.musicRecommendationsEnabled(app)) {
            mutableState.value = mutableState.value.copy(message = "Music recommendations are disabled in Settings.")
            return
        }
        if (scanJob?.isCompleted == false) {
            pendingScanMode = pendingScanMode?.let { it && retryFailedOnly } ?: retryFailedOnly
            return
        }
        val job = scope.launch(start = CoroutineStart.LAZY) {
            var engine: ClapOnnxEngine? = null
            try {
                val plan = SoundprintLimits.withScanWorker { plan(retryFailedOnly, true) }
                var done = plan.done
                var pending = plan.requested
                var failed = plan.failed
                val total = plan.total
                var errors = failures.page(0)
                if (pending == 0) {
                    mutableState.value = mutableState.value.copy(
                        running = false, downloadingModel = false, modelDownloadRequired = false,
                        completed = done, total = total, failed = failed, pending = 0,
                        failureMessages = errors, currentTitle = "", currentTrackId = null,
                        scanStartedAt = 0L,
                        stage = "Ready",
                        message = when {
                            total == 0 -> "Your library has no tracks to analyse."
                            retryFailedOnly -> "There are no failed tracks to retry."
                            failed > 0 -> "No new tracks are pending. Retry the failed tracks to try them again."
                            else -> "All tracks have saved CLAP profiles or manual mood assignments."
                        }
                    )
                    return@launch
                }

                // Cached audio vectors can be reclassified against updated vibe descriptions
                // without downloading the ONNX model or decoding the source audio again.
                if (plan.needsAudio && !modelManager.isInstalled() && !allowModelDownload) {
                    val downloadBytes = modelManager.downloadSizeBytes()
                    mutableState.value = mutableState.value.copy(
                        running = false, downloadingModel = false, modelDownloadRequired = true,
                        modelDownloadBytes = downloadBytes,
                        completed = done, total = total, failed = failed, pending = pending,
                        failureMessages = errors, currentTitle = "", currentTrackId = null,
                        stage = "Model download required",
                        message = "Download the one-time CLAP2 model pack to analyse new audio. Cached songs can be reclassified offline."
                    )
                    return@launch
                }

                mutableState.value = ClapLibraryScanState(
                    running = true, completed = done, total = total, failed = failed,
                    lastCompletedTrackId = preferences.getString("last_scanned_track_id", null),
                    lastScanAt = preferences.getLong("last_scan_at", 0L),
                    pending = pending, failureMessages = errors,
                    scanStartedAt = System.currentTimeMillis(),
                    stage = "Preparing", message = "Preparing offline music intelligence…"
                )
                val activeEngine = ClapOnnxEngine(app)
                engine = activeEngine
                if (plan.needsAudio) {
                    activeEngine.prepare { progress ->
                        mutableState.value = mutableState.value.copy(
                            downloadingModel = true, modelPercent = progress.percent,
                            stage = "Downloading offline model",
                            message = "Downloading the CLAP2 model from Google Play · " + progress.currentAsset
                        )
                    }
                }
                mutableState.value = mutableState.value.copy(
                    downloadingModel = false, stage = "Scanning your library",
                    message = if (!plan.needsAudio) "Refreshing vibe matches from cached audio embeddings."
                    else "CLAP is analysing new audio on this device."
                )
                visitPages(retryFailedOnly) { requested, _, _, _ ->
                    val embeddings = library.clapAudioEmbeddings(requested)
                    requested.forEach { track ->
                    SoundprintLimits.withScanWorker {
                    if (retryFailedOnly) failed = (failed - 1).coerceAtLeast(0)
                    kotlinx.coroutines.currentCoroutineContext().ensureActive()
                    mutableState.value = mutableState.value.copy(
                        currentTitle = track.title, currentTrackId = track.id,
                        stage = "Decoding audio", message = "Analysing " + track.title
                    )
                    try {
                        val cachedEmbedding = embeddings[track.id]
                        val analysis = if (cachedEmbedding != null) {
                            mutableState.value = mutableState.value.copy(
                                stage = "Refreshing vibe matches",
                                message = "Reclassifying " + track.title + " with the latest vibe descriptions"
                            )
                            activeEngine.classify(cachedEmbedding)
                        } else {
                            SoundprintLimits.withDecoder { activeEngine.analyse(track) {
                                mutableState.value = mutableState.value.copy(
                                    stage = "Scoring with CLAP",
                                    message = "Scoring the audio mood for " + track.title
                                )
                            } }
                        }
                        kotlinx.coroutines.currentCoroutineContext().ensureActive()
                        mutableState.value = mutableState.value.copy(
                            stage = "Saving mood profile",
                            message = "Saving the mood profile for " + track.title
                        )
                        library.saveClapMoodProfile(track, analysis.scores, analysis.embedding)
                        if (retryFailedOnly) {
                            failures.remove(listOf(track.id))
                            errors = errors - track.id
                        }
                        done++
                    } catch (cancel: CancellationException) {
                        throw cancel
                    } catch (error: Exception) {
                        val detail = if (error is SecurityException) "Audio access denied." else "CLAP could not analyse this audio."
                        failures.record(track.id, detail)
                        failed++
                        if (errors.size < SoundprintLimits.BATCH_SIZE || track.id in errors) errors = errors + (track.id to detail)
                    }
                    pending = (pending - 1).coerceAtLeast(0)
                    preferences.edit().putString("last_scanned_track_id", track.id).apply()
                    mutableState.value = mutableState.value.copy(
                        completed = done, total = total, failed = failed, pending = pending,
                        failureMessages = errors, currentTitle = track.title,
                        currentTrackId = null, lastCompletedTrackId = track.id,
                        stage = "Scanning your library",
                        message = "Processed " + track.title
                    )
                }
                    }
                }
                errors = failures.page(0)
                mutableState.value = mutableState.value.copy(
                    running = false, downloadingModel = false, completed = done,
                    total = total, failed = failed, pending = 0,
                    failureMessages = errors, currentTitle = "", currentTrackId = null,
                    lastScanAt = markScanned(),
                    stage = if (failed == 0) "Ready" else "Retry needed",
                    message = if (failed == 0) "Your library is ready for offline mood discovery." else "Scan finished. Some tracks need another attempt."
                )
            } catch (cancel: CancellationException) {
                mutableState.value = mutableState.value.copy(
                    running = false, downloadingModel = false, modelDownloadRequired = !modelManager.isInstalled(), currentTitle = "", currentTrackId = null,
                    stage = "Paused",
                    message = "Scan paused. Completed profiles are saved and will be reused next time."
                )
                throw cancel
            } catch (error: Exception) {
                mutableState.value = mutableState.value.copy(
                    running = false, downloadingModel = false, modelDownloadRequired = !modelManager.isInstalled(), currentTitle = "", currentTrackId = null,
                    stage = "Error",
                    message = error.message ?: "CLAP could not be prepared on this device."
                )
            } finally {
                engine?.close()
                val nextScan = synchronized(this@ClapLibraryScanner) {
                    scanJob = null
                    val queued = pendingScanMode
                    pendingScanMode = null
                    queued
                }
                if (nextScan != null) startScanInProcess(nextScan)
            }
        }
        scanJob = job
        job.start()
    }

    internal suspend fun awaitScanCompletion() {
        val activeJob = synchronized(this) { scanJob }
        activeJob?.join()
    }

    /** WorkManager cancellation must reach the scanner's separately-owned scope. */
    internal suspend fun cancelScanAndJoin() {
        val activeJob = synchronized(this) {
            pendingScanMode = null
            scanJob
        }
        activeJob?.cancelAndJoin()
        scope.cancel()
    }

    @Synchronized
    fun pause() {
        pendingScanMode = null
        ClapMoodScanLifecycle.pause(app)
        scanJob?.cancel()
        WorkManager.getInstance(app).cancelUniqueWork(ClapMoodScanWork.WORK_NAME)
        mutableState.value = mutableState.value.copy(
            running = false,
            downloadingModel = false,
            currentTitle = "",
            currentTrackId = null,
            stage = "Paused",
            message = "Scan paused. Completed profiles are saved and will be reused when you resume."
        )
    }

    suspend fun clearLibraryState() {
        pause()
        val activeJob = synchronized(this) {
            pendingScanMode = null
            scanJob
        }
        activeJob?.cancelAndJoin()
        withContext(Dispatchers.IO) { failures.clear() }
        preferences.edit().remove("mood_corrections").remove("failures").remove("last_scanned_track_id").remove("last_scan_at").apply()
        mutableState.value = ClapLibraryScanState()
    }

    fun retryFailed() = startScan(retryFailedOnly = true)

    fun modelInstalled(): Boolean = modelManager.isInstalled()

    fun moodCorrections(): Map<String,String> = runCatching {
        val raw = preferences.getString("mood_corrections", null) ?: return emptyMap()
        val json = JSONObject(raw)
        val stored = json.keys().asSequence().associateWith { json.getString(it) }
        // Drop corrections that referenced retired catalogue entries. Only the 17 curated
        // mood/moment IDs remain valid after the CLAP profile-version migration.
        val current = stored.filterValues { moodId -> SoundprintMood.entries.any { it.id == moodId } }
        if (current.size != stored.size) {
            preferences.edit().putString("mood_corrections", JSONObject(current as Map<*, *>).toString()).apply()
        }
        current
    }.getOrDefault(emptyMap())

    fun saveMoodCorrection(trackId: String, moodId: String) {
        require(SoundprintMood.entries.any { it.id == moodId })
        val updated = moodCorrections().toMutableMap()
        updated[trackId] = moodId
        preferences.edit().putString("mood_corrections", JSONObject(updated as Map<*, *>).toString()).apply()
        mutableState.value = mutableState.value.copy(moodRevision = mutableState.value.moodRevision + 1)
        scope.launch {
            failures.remove(listOf(trackId))
            refreshSummary()
        }
    }

    fun removeMoodCorrection(trackId: String) {
        val updated = moodCorrections().toMutableMap()
        updated.remove(trackId)
        preferences.edit().putString("mood_corrections", JSONObject(updated as Map<*, *>).toString()).apply()
        mutableState.value = mutableState.value.copy(moodRevision = mutableState.value.moodRevision + 1)
    }

    override fun close() {
        // Closing a screen only detaches its observer. WorkManager owns the durable scan.
        // The worker closes its own scanner instance after the work completes or is cancelled.
        scanJob?.cancel()
        scope.cancel()
    }
}

/**
 * Individual artwork restored from the original Discover screen and extended
 * for the 17 curated CLAP2 moods and moments. Visual mapping only.
 */
private fun moodIcon(mood: SoundprintMood): Int = when (mood.id) {
    "work_out" -> SoundprintIcons.Dumbbell
    "feel_good" -> SoundprintIcons.Smile
    "energize" -> SoundprintIcons.Zap
    "romantic" -> SoundprintIcons.Rose
    "focus" -> SoundprintIcons.Brain
    "sleep" -> SoundprintIcons.MoonStar
    "peaceful" -> SoundprintIcons.Cloud
    "sad_melancholy" -> SoundprintIcons.Frown
    "party" -> SoundprintIcons.PartyPopper
    "hype" -> SoundprintIcons.Flame
    "morning_run" -> SoundprintIcons.Sunrise
    "after_work" -> SoundprintIcons.Briefcase
    "rainy_night_drive" -> SoundprintIcons.CarFront
    "night_walking" -> SoundprintIcons.Footprints
    "road_trip" -> SoundprintIcons.MapPin
    "studying" -> SoundprintIcons.BookOpenText
    "winding_down" -> SoundprintIcons.Sunset
    else -> SoundprintIcons.Music2
}

private fun discoverChoiceIcon(id: String): Int = when (id) {
    "work_out" -> SoundprintIcons.Dumbbell
    "feel_good" -> SoundprintIcons.Smile
    "energize" -> SoundprintIcons.Zap
    "romantic" -> SoundprintIcons.Rose
    "focus" -> SoundprintIcons.Brain
    "sleep" -> SoundprintIcons.MoonStar
    "peaceful" -> SoundprintIcons.Cloud
    "sad_melancholy" -> SoundprintIcons.Frown
    "party" -> SoundprintIcons.PartyPopper
    "hype" -> SoundprintIcons.Flame
    "morning_run" -> SoundprintIcons.Sunrise
    "after_work" -> SoundprintIcons.Briefcase
    "rainy_night_drive" -> SoundprintIcons.CarFront
    "night_walking" -> SoundprintIcons.Footprints
    "road_trip" -> SoundprintIcons.MapPin
    "studying" -> SoundprintIcons.BookOpenText
    "winding_down" -> SoundprintIcons.Sunset
    else -> SoundprintIcons.Music2
}

@Composable
private fun ScanStatusMark(kind: String) {
    val color = when (kind) {
        "success" -> soundprintSuccessColor()
        "error" -> MaterialTheme.colorScheme.error
        else -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.62f)
    }
    Box(
        Modifier.size(18.dp)
            .clip(CircleShape)
            .background(if (kind == "pending") Color.Transparent else color.copy(alpha = 0.14f)),
        contentAlignment = Alignment.Center
    ) {
        when (kind) {
            "success" -> SoundprintIcon(SoundprintIcons.Check, null, Modifier.size(12.dp), tint = color)
            "error" -> SoundprintIcon(SoundprintIcons.X, null, Modifier.size(12.dp), tint = color)
            else -> Box(Modifier.size(4.dp).clip(CircleShape).background(color))
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ClapDiscoverScreen(
    libraryManager: MusicLibraryManager,
    scanner: ClapLibraryScanner,
    playback: SoundprintPlaybackConnection,
    appScope: CoroutineScope,
    onBack: () -> Unit
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var musicRecommendationsEnabled by remember { mutableStateOf(SoundprintListeningPreferences.musicRecommendationsEnabled(context)) }
    var backgroundActivityEnabled by remember { mutableStateOf(SoundprintListeningPreferences.backgroundActivityEnabled(context)) }
    DisposableEffect(context) {
        val prefs = SoundprintListeningPreferences.preferences(context)
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            when (key) {
                SoundprintListeningPreferences.KEY_MUSIC_RECOMMENDATIONS_ENABLED ->
                    musicRecommendationsEnabled = SoundprintListeningPreferences.musicRecommendationsEnabled(context)
                SoundprintListeningPreferences.KEY_BACKGROUND_ACTIVITY_ENABLED ->
                    backgroundActivityEnabled = SoundprintListeningPreferences.backgroundActivityEnabled(context)
            }
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    if (!musicRecommendationsEnabled) {
        Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.Center) {
            Text("Music recommendations are off", fontSize = 20.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
            Text(
                "Turn them on in Settings → Listening & personalization to use Discover. Soundprint will not scan your library for mood recommendations while this is off.",
                Modifier.padding(top = 10.dp),
                fontSize = 13.sp,
                lineHeight = 19.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        return
    }
    if (!SoundprintProGate.hasPro) {
        ProFeatureLockedScreen("Discover music for your mood", "Explore your library through personalized mood and activity matching.")
        return
    }
    val vibeCatalog = remember(context) { ClapVibeCatalog(context) }
    val scan by scanner.state.collectAsState()
    androidx.compose.runtime.LaunchedEffect(Unit) { scanner.refreshSummary() }
    var tracks by remember { mutableStateOf(emptyList<MusicTrack>()) }
    var profiles by remember { mutableStateOf(emptyMap<String,ClapMoodProfile>()) }
    var libraryLoaded by remember { mutableStateOf(false) }
    LaunchedEffect(libraryManager, scanner) {
        var knownTrackIds = emptySet<String>()
        var firstLoad = true
        libraryManager.metadataRevision.collect {
            val refreshedTracks = withContext(Dispatchers.IO) { libraryManager.allSongs() }
            val currentIds = refreshedTracks.map { it.id }.toSet()
            val changedIds = currentIds - knownTrackIds
            if (firstLoad) {
                val savedProfiles = withContext(Dispatchers.IO) {
                    libraryManager.clapMoodProfiles(refreshedTracks)
                }
                profiles = savedProfiles
                firstLoad = false
                libraryLoaded = true
            } else if (changedIds.isNotEmpty()) {
                val newProfiles = withContext(Dispatchers.IO) {
                    libraryManager.clapMoodProfiles(refreshedTracks.filter { it.id in changedIds })
                }
                profiles = profiles.filterKeys { it in currentIds } + newProfiles
                // Newly imported songs join the same sequential scan only while background
                // activity is allowed; manual scans remain available from Discover.
                if (currentIds != knownTrackIds && backgroundActivityEnabled) scanner.startScanAutomatically()
            } else {
                profiles = profiles.filterKeys { it in currentIds }
                if (currentIds != knownTrackIds && SoundprintListeningPreferences.backgroundActivityEnabled(context)) scanner.startScanAutomatically()
            }
            tracks = refreshedTracks
            knownTrackIds = currentIds
        }
    }
    androidx.compose.runtime.LaunchedEffect(scan.lastCompletedTrackId) {
        val id = scan.lastCompletedTrackId ?: return@LaunchedEffect
        val profile = withContext(Dispatchers.IO) {
            libraryManager.song(id)?.let { libraryManager.clapMoodProfile(it) }
        }
        if (profile != null) profiles = profiles + (id to profile)
    }
    androidx.compose.runtime.LaunchedEffect(libraryLoaded, tracks.size, scan.running, scan.pending, scan.stage, backgroundActivityEnabled) {
        // Resume only genuinely pending work. Failed tracks stay available for manual
        // correction or an explicit retry instead of causing an automatic retry loop.
        if (libraryLoaded && tracks.isNotEmpty() && scan.pending > 0 && !scan.running && scan.stage != "Queued" && scan.stage != "Error" && scan.stage != "Paused" && !scan.modelDownloadRequired &&
            backgroundActivityEnabled && !scanner.isPausedByUser()
        ) {
            scanner.startScanAutomatically()
        }
    }
    var corrections by remember { mutableStateOf(scanner.moodCorrections()) }
    val discoverPrefs = remember(context) { context.getSharedPreferences("soundprint_clap_scan", Context.MODE_PRIVATE) }
    val allChoices = remember { discoverMainMoods + discoverMoments }
    var selectedId by remember {
        mutableStateOf(
            discoverPrefs.getString("discover_selected", "feel_good")
                ?.takeIf { saved -> saved.isNotBlank() && allChoices.any { it.id == saved } }
        )
    }
    var instrumentalOnly by remember { mutableStateOf(discoverPrefs.getBoolean("discover_instrumental", false)) }
    var moodTapAction by remember {
        mutableStateOf(if (discoverPrefs.getString("discover_mood_tap_action", "panel") == "play") "play" else "panel")
    }
    val selectedChoice = allChoices.firstOrNull { it.id == selectedId }
    val activeShuffleContextKey = "discover_shuffle_${selectedId ?: "instrumental"}"
    var matchCount by remember { mutableStateOf(0) }
    var announceCount by remember { mutableStateOf(false) }
    var moodTapMenuExpanded by remember { mutableStateOf(false) }
    var moodActionsOpen by remember { mutableStateOf(false) }
    var pendingMoodPlayId by remember { mutableStateOf<String?>(null) }
    var moodPlaylistSaving by remember { mutableStateOf(false) }
    var pendingMoodPlaylistSave by remember { mutableStateOf<Pair<String, List<String>>?>(null) }
    var vibeBlenderExpanded by remember { mutableStateOf(false) }
    var scanSongsExpanded by remember { mutableStateOf(false) }
    var editingTrack by remember { mutableStateOf<MusicTrack?>(null) }
    var insightTrackId by remember { mutableStateOf<String?>(null) }
    var allMatchedTracks by remember { mutableStateOf(emptyList<MusicTrack>()) }
    var rankedMatches by remember { mutableStateOf(emptyList<Pair<MusicTrack, Float>>()) }
    var matchPage by remember(selectedId, instrumentalOnly) { mutableStateOf(0) }
    val pageStart = (matchPage * 30).coerceAtMost((rankedMatches.size - 1).coerceAtLeast(0) / 30 * 30)
    val recommendations = rankedMatches.subList(pageStart, minOf(pageStart + 30, rankedMatches.size))
    var recommendationError by remember { mutableStateOf<String?>(null) }
    var recommendationsLoading by remember { mutableStateOf(false) }
    val trackSnapshotKey = tracks

    // Profiles retain every credible vibe score, so discovery reuses the compact saved
    // profile instead of loading every large audio embedding into memory per selection.
    LaunchedEffect(selectedId, instrumentalOnly, trackSnapshotKey, corrections, scan.running, scan.stage, scan.modelDownloadRequired, pendingMoodPlayId) {
        val choice = selectedChoice
        val instrumental = instrumentalOnly
        if (choice == null && !instrumental) {
            rankedMatches = emptyList()
            allMatchedTracks = emptyList()
            matchCount = 0
            recommendationsLoading = false
            recommendationError = null
            pendingMoodPlayId = null
            moodActionsOpen = false
            return@LaunchedEffect
        }
        run {
            val songSnapshot = tracks
            val correctionSnapshot = corrections
            rankedMatches = emptyList()
            allMatchedTracks = emptyList()
            matchCount = 0
            recommendationsLoading = true
            recommendationError = null
            try {
                val profileSnapshot = profiles
                val ranked = withContext(Dispatchers.Default) {
                    songSnapshot.mapNotNull { track ->
                        val profile = profileSnapshot[track.id]
                        val correction = correctionSnapshot[track.id]
                        if (instrumental && !clapSoundsInstrumental(profile, correction)) return@mapNotNull null
                        val score = choice?.score(profile, correction)
                            ?: if (choice == null) clapInstrumentalScore(profile, correction) else null
                        score?.let { track to it }
                    }.sortedByDescending { it.second }
                }
                matchCount = ranked.size
                allMatchedTracks = ranked.map { it.first }
                rankedMatches = ranked
                val scanSettled = !scan.running && (
                    scan.pending <= 0 || scan.modelDownloadRequired || scan.stage == "Error" || scan.stage == "Paused"
                )
                if (choice != null && pendingMoodPlayId == choice.id && scanSettled) {
                    if (ranked.isNotEmpty()) {
                        if (SoundprintProGate.hasVerifiedProAccess()) playback.playTracks(ranked.map { it.first }, shuffleContextKey = activeShuffleContextKey)
                        else SoundprintProGate.require("Discover music for your mood")
                    } else {
                        SoundprintNotificationCenter.info(
                            "No matches yet",
                            "No scanned songs currently match ${choice.title}."
                        )
                    }
                    pendingMoodPlayId = null
                }
                if (announceCount) {
                    announceCount = false
                    if (ranked.isNotEmpty()) {
                        SoundprintNotificationCenter.info(
                            "${ranked.size} ${if (ranked.size == 1) "song matches" else "songs match"} ${choice?.title ?: "Instrumental only"}",
                            if (instrumental && choice != null) "Instrumental only" else null
                        )
                    }
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Exception) {
                rankedMatches = emptyList()
                allMatchedTracks = emptyList()
                if (choice != null && pendingMoodPlayId == choice.id) {
                    pendingMoodPlayId = null
                    SoundprintNotificationCenter.error("Couldn't play this mood", error.message ?: "The selected vibe could not be matched.")
                }
                recommendationError = error.message ?: "The selected vibe could not be matched."
            } finally {
                recommendationsLoading = false
            }
        }
    }

    val selectChoice: (String) -> Unit = { id ->
        announceCount = false
        if (selectedId == id) {
            selectedId = null
            discoverPrefs.edit().putString("discover_selected", "").apply()
            pendingMoodPlayId = null
            moodActionsOpen = false
        } else {
            selectedId = id
            discoverPrefs.edit().putString("discover_selected", id).apply()
            if (moodTapAction == "play") {
                moodActionsOpen = false
                pendingMoodPlayId = id
            } else {
                pendingMoodPlayId = null
                moodActionsOpen = true
            }
            if (!scan.running && scan.pending > 0) scanner.startScanAutomatically()
        }
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 18.dp, vertical = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.weight(1f)) {
                Text("Discover", fontSize = 18.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.3).sp, color = MaterialTheme.colorScheme.onSurface)
                Text("Your library, in a different light", modifier = Modifier.padding(top = 2.dp), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            VibeBlenderEntry(onClick = { vibeBlenderExpanded = !vibeBlenderExpanded })
        }
        VibeBlenderPanel(
            context = context,
            libraryManager = libraryManager,
            playback = playback,
            scanPending = scan.pending,
            expanded = vibeBlenderExpanded,
            onClose = { vibeBlenderExpanded = false }
        )
        Row(
            Modifier.fillMaxWidth().padding(top = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("Mood tap", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.weight(1f))
            Box {
                TextButton(onClick = { moodTapMenuExpanded = true }) {
                    Text(if (moodTapAction == "play") "Play immediately" else "Open mood panel", fontSize = 11.sp)
                    SoundprintDropdownArrow(
                        expanded = moodTapMenuExpanded,
                        modifier = Modifier.padding(start = 6.dp),
                        description = "Choose what tapping a mood does"
                    )
                }
                SoundprintDropdownMenu(
                    expanded = moodTapMenuExpanded,
                    onDismissRequest = { moodTapMenuExpanded = false },
                    width = 220.dp
                ) {
                    SoundprintMenuItem(
                        "Open mood panel",
                        icon = if (moodTapAction == "panel") SoundprintIcons.Check else null
                    ) {
                        moodTapAction = "panel"
                        discoverPrefs.edit().putString("discover_mood_tap_action", "panel").apply()
                        moodTapMenuExpanded = false
                    }
                    SoundprintMenuItem(
                        "Play immediately",
                        icon = if (moodTapAction == "play") SoundprintIcons.Check else SoundprintIcons.Play
                    ) {
                        moodTapAction = "play"
                        discoverPrefs.edit().putString("discover_mood_tap_action", "play").apply()
                        moodTapMenuExpanded = false
                    }
                }
            }
        }
        Column(Modifier.fillMaxWidth().padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            discoverMainMoods.chunked(3).forEach { pair ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    pair.forEach { mood ->
                        SoundprintMoodTile(
                            title = mood.title,
                            icon = discoverChoiceIcon(mood.id),
                            selected = mood.id == selectedId,
                            onClick = { selectChoice(mood.id) },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }
        }
        Text(
            "Moments",
            modifier = Modifier.padding(top = 18.dp, bottom = 8.dp),
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(7.dp)) {
            discoverMoments.forEach { moment ->
                SoundprintMomentRow(
                    title = moment.title,
                    description = moment.description,
                    icon = discoverChoiceIcon(moment.id),
                    selected = moment.id == selectedId,
                    onClick = { selectChoice(moment.id) }
                )
            }
        }
        Row(
            Modifier.fillMaxWidth()
                .padding(top = 14.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(
                    if (instrumentalOnly) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.72f)
                    else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.42f)
                )
                .border(
                    width = if (instrumentalOnly) 1.5.dp else 1.dp,
                    color = if (instrumentalOnly) MaterialTheme.colorScheme.primary.copy(alpha = 0.8f)
                    else MaterialTheme.colorScheme.outlineVariant,
                    shape = RoundedCornerShape(16.dp)
                )
                .padding(horizontal = 13.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            SoundprintIcon(
                SoundprintIcons.MicOff,
                null,
                Modifier.size(22.dp),
                tint = if (instrumentalOnly) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
            )
            Column(Modifier.weight(1f).padding(start = 11.dp)) {
                Text("Instrumental only", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
                Text(
                    if (instrumentalOnly) "Showing instrumental music across your whole library"
                    else "Filter out songs with vocals",
                    modifier = Modifier.padding(top = 2.dp),
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            SoundprintSwitch(
                checked = instrumentalOnly,
                onCheckedChange = { value ->
                    instrumentalOnly = value
                    announceCount = true
                    discoverPrefs.edit().putBoolean("discover_instrumental", value).apply()
                }
            )
        }
        if (tracks.isNotEmpty()) {
            val statusKind = when {
                scan.running -> "running"
                scan.failed > 0 || scan.stage == "Error" -> "error"
                scan.pending > 0 -> "pending"
                else -> "success"
            }
            val statusText = when {
                scan.running && scan.downloadingModel -> "Downloading model · ${scan.modelPercent}%"
                scan.running && scan.stage == "Preparing" -> "Checking model availability"
                scan.running -> "Scanning · ${(scan.completed + scan.failed).coerceAtMost(scan.total)} of ${scan.total} songs"
                scan.modelDownloadRequired -> "Model download required · ${scan.pending} songs waiting"
                scan.stage == "Paused" -> "Scan paused · ${scan.pending} songs waiting"
                scan.failed > 0 -> "${scan.failed} ${if (scan.failed == 1) "song" else "songs"} couldn't be scanned"
                scan.pending > 0 -> "${scan.pending} ${if (scan.pending == 1) "song" else "songs"} waiting to be scanned"
                scan.lastScanAt > 0L -> {
                    val age = System.currentTimeMillis() - scan.lastScanAt
                    val ago = if (age < 60_000L) "just now" else android.text.format.DateUtils.getRelativeTimeSpanString(
                        scan.lastScanAt, System.currentTimeMillis(), android.text.format.DateUtils.MINUTE_IN_MILLIS
                    ).toString().replaceFirstChar { it.lowercase() }
                    "Last scanned $ago · ${tracks.size} songs"
                }
                else -> "Not scanned yet · ${tracks.size} songs"
            }
            Row(Modifier.fillMaxWidth().padding(top = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                if (statusKind == "running") {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                } else {
                    ScanStatusMark(statusKind)
                }
                Text(
                    statusText,
                    modifier = Modifier.weight(1f).padding(start = 10.dp),
                    fontSize = 12.sp,
                    color = if (statusKind == "error") MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
                )
                TextButton(onClick = {
                    when {
                        scan.running -> scanner.pause()
                        scan.failed > 0 && scan.stage != "Paused" -> scanner.retryFailed()
                        else -> scanner.startScan()
                    }
                }) {
                    Text(when {
                        scan.running -> "Pause"
                        scan.stage == "Paused" -> "Resume"
                        else -> "Rescan"
                    })
                }
            }
        }
        if (tracks.isNotEmpty() && (scan.running || scan.pending > 0 || scan.failed > 0)) {
            val processed = (scan.completed + scan.failed).coerceAtMost(scan.total)
            val waitingCount = (scan.pending - if (scan.currentTrackId != null) 1 else 0).coerceAtLeast(0)
            val progress = if (scan.total > 0) processed.toFloat() / scan.total.toFloat() else 0f
            val animatedProgress by animateFloatAsState(
                targetValue = progress,
                animationSpec = tween(durationMillis = 650),
                label = "discover-scan-progress"
            )
            val percent = if (scan.total > 0) (processed * 100 / scan.total).coerceIn(0, 100) else 0
            Column(
                Modifier.fillMaxWidth()
                    .padding(top = 4.dp, bottom = 22.dp)
                    .clip(RoundedCornerShape(18.dp))
                    .background(MaterialTheme.colorScheme.surface)
                    
                    .padding(14.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("LIBRARY SCAN", fontSize = 10.sp, letterSpacing = 1.35.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                        Text(
                            when {
                                scan.modelDownloadRequired -> "Download the model to continue"
                                scan.running && scan.currentTitle.isNotBlank() -> "Analysing your songs"
                                scan.running && scan.stage == "Preparing" -> "Checking model availability"
                                scan.running -> "Preparing your library"
                                scan.failed > 0 -> "Needs attention"
                                percent == 100 -> "Your library is ready"
                                else -> "Ready to discover"
                            },
                            modifier = Modifier.padding(top = 4.dp),
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                    Text(
                        "$percent%",
                        fontSize = 23.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (scan.failed > 0 && !scan.running) MaterialTheme.colorScheme.error else soundprintSuccessColor()
                    )
                }
                LinearProgressIndicator(
                    progress = { animatedProgress },
                    modifier = Modifier.fillMaxWidth().padding(top = 12.dp).height(7.dp).clip(CircleShape),
                    color = if (scan.running) MaterialTheme.colorScheme.primary else soundprintSuccessColor(),
                    trackColor = MaterialTheme.colorScheme.surfaceVariant, drawStopIndicator = {}
                )
                Row(
                    Modifier.fillMaxWidth().padding(top = 11.dp),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("${scan.completed} scanned", fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = soundprintSuccessColor())
                    Text("$waitingCount waiting", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (scan.failed > 0) Text("${scan.failed} failed", fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.error)
                }
                if (scan.currentTrackId != null || scan.message.isNotBlank()) {
                    Text(
                        scan.currentTitle.takeIf { it.isNotBlank() }?.let { "Now scanning · $it" }
                            ?: scan.message,
                        modifier = Modifier.padding(top = 9.dp),
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(Modifier.height(10.dp))
                Row(
                    Modifier.fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .clickable { scanSongsExpanded = !scanSongsExpanded }
                        .padding(vertical = 9.dp, horizontal = 2.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            "SONGS IN PROGRESS",
                            fontSize = 9.sp,
                            letterSpacing = 1.2.sp,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            "${tracks.size} songs · ${waitingCount} waiting · ${scan.completed} scanned",
                            modifier = Modifier.padding(top = 3.dp),
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                    SoundprintDropdownArrow(scanSongsExpanded, description = if (scanSongsExpanded) "Hide songs" else "Show songs")
                }
                AnimatedVisibility(
                    visible = scanSongsExpanded,
                    enter = expandVertically(tween(240, easing = FastOutSlowInEasing)) + fadeIn(tween(180)),
                    exit = shrinkVertically(tween(200, easing = FastOutSlowInEasing)) + fadeOut(tween(140))
                ) {
                    Column(
                        Modifier.fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.28f))
                            .padding(horizontal = 10.dp, vertical = 4.dp)
                    ) {
                        tracks.forEach { track ->
                            val isComplete = profiles.containsKey(track.id) || corrections.containsKey(track.id)
                            val failure = scan.failureMessages[track.id]
                            val isCurrent = scan.currentTrackId == track.id
                            Row(
                                Modifier.fillMaxWidth().padding(vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                when {
                                    failure != null -> ScanStatusMark(kind = "error")
                                    isComplete -> ScanStatusMark(kind = "success")
                                    isCurrent -> CircularProgressIndicator(
                                        Modifier.size(17.dp),
                                        color = MaterialTheme.colorScheme.primary,
                                        strokeWidth = 2.dp
                                    )
                                    else -> ScanStatusMark(kind = "pending")
                                }
                                Column(Modifier.weight(1f).padding(start = 10.dp)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(
                                            track.title,
                                            modifier = Modifier.weight(1f),
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.Medium,
                                            color = MaterialTheme.colorScheme.onSurface,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    Text(
                                        when {
                                            failure != null -> failure
                                            isComplete -> "Scanned successfully"
                                            isCurrent -> scan.stage.ifBlank { "Analysing on this device" }
                                            else -> "Waiting to be scanned"
                                        },
                                        modifier = Modifier.padding(top = 2.dp),
                                        fontSize = 10.sp,
                                        color = when {
                                            failure != null -> MaterialTheme.colorScheme.error
                                            isComplete -> soundprintSuccessColor()
                                            else -> MaterialTheme.colorScheme.onSurfaceVariant
                                        },
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Text(
                                    when {
                                        failure != null -> "Error"
                                        isComplete -> "Done"
                                        isCurrent -> "Scanning"
                                        else -> "Pending"
                                    },
                                    fontSize = 9.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = when {
                                        failure != null -> MaterialTheme.colorScheme.error
                                        isComplete -> soundprintSuccessColor()
                                        isCurrent -> MaterialTheme.colorScheme.primary
                                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                                    }
                                )
                            }
                        }
                    }
                }
            }
        }

        if (scan.modelDownloadRequired) {
            Column(Modifier.fillMaxWidth().padding(top = 20.dp, bottom = 10.dp)) {
                Text("One-time CLAP2 model download", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
                Text(
                    "Mood discovery needs a one-time ${scan.modelDownloadBytes?.let { "${(it + 999_999L) / 1_000_000L} MB" } ?: "about 200 MB"} download. Download it once while online; analysis then runs on this device without internet. Wi-Fi is recommended.",
                    modifier = Modifier.padding(top = 5.dp),
                    fontSize = 12.sp, lineHeight = 18.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Button(
                    onClick = { scanner.startScan(allowModelDownload = true) },
                    modifier = Modifier.padding(top = 11.dp)
                ) { Text("Download model and analyse") }
            }
        }

        if (scan.running && scan.downloadingModel) {
            Column(Modifier.fillMaxWidth().padding(top = 14.dp, bottom = 8.dp)) {
                Text("Downloading offline model · ${scan.modelPercent}%", fontSize = 12.sp, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onSurface)
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth().padding(top = 7.dp))
                Text(scan.message, modifier = Modifier.padding(top = 5.dp), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }

        if (selectedChoice != null || instrumentalOnly) run {
            val selectedMoodTitle = selectedChoice?.title?.let { it + if (instrumentalOnly) " · Instrumental" else "" }
                ?: "Instrumental only"
            Spacer(Modifier.height(18.dp))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(selectedMoodTitle, modifier = Modifier.padding(top = 3.dp), fontSize = 21.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
                    if (!recommendationsLoading) {
                        Text(
                            if (selectedChoice != null && matchCount > recommendations.size) "$matchCount songs match · showing ${pageStart + 1}–${pageStart + recommendations.size}"
                            else "$matchCount ${if (matchCount == 1) "song matches" else "songs match"}",
                            modifier = Modifier.padding(top = 2.dp),
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                if (recommendations.isNotEmpty()) {
                    TextButton(onClick = { playback.playTracks(allMatchedTracks, shuffleContextKey = activeShuffleContextKey) }) { SoundprintIcon(SoundprintIcons.Play, null); Text("Play all") }
                    TextButton(onClick = { playback.playTracks(allMatchedTracks, shuffle = true, randomStart = true, shuffleContextKey = activeShuffleContextKey) }) { SoundprintIcon(SoundprintIcons.Shuffle, null) }
                }
            }
            if (recommendations.isEmpty()) {
                Column(Modifier.fillMaxWidth().padding(vertical = 16.dp)) {
                    when {
                        recommendationsLoading -> {
                            Text("Comparing your cached songs with this vibe…", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        recommendationError != null -> {
                            Text("Couldn't refresh these mood matches: ${recommendationError}", fontSize = 13.sp, color = MaterialTheme.colorScheme.error)
                        }
                        scan.modelDownloadRequired -> {
                            Text("Download the offline model above to start matching your songs.", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        scan.running || (scan.pending > 0 && scan.stage != "Error") -> {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                                Text("Finding your matches…", fontSize = 13.sp, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onSurface)
                            }
                            Text(
                                "Your songs appear here as the library analysis finishes. You can leave Discover; completed results are saved.",
                                modifier = Modifier.padding(top = 7.dp),
                                fontSize = 11.sp, lineHeight = 16.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        scan.stage == "Error" -> {
                            Text("Couldn't finish analysing your library.", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurface)
                            Text(scan.message, modifier = Modifier.padding(top = 5.dp), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            TextButton(onClick = { scanner.startScan(allowModelDownload = true) }) { Text("Try again") }
                        }
                        tracks.isEmpty() -> Text("Add music to your library to discover songs by mood.", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        else -> Text(
                            if (selectedChoice == null) "No instrumental tracks found yet. Songs appear here as your library analysis finishes."
                            else "No strong matches for this mood yet. Try another mood.",
                            fontSize = 13.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            } else {
                if (rankedMatches.size > 30) Row {
                    TextButton(enabled = pageStart > 0, onClick = { matchPage = pageStart / 30 - 1 }) { Text("Previous") }
                    TextButton(enabled = pageStart + 30 < rankedMatches.size, onClick = { matchPage = pageStart / 30 + 1 }) { Text("Next") }
                }
                recommendations.forEachIndexed { index, (track, score) ->
                    Row(Modifier.fillMaxWidth().clickable { playback.playTracks(recommendations.map { it.first }, startIndex = index, shuffleContextKey = activeShuffleContextKey, openNowPlayingIfSameTrackIsPlaying = true) }.padding(vertical = 11.dp), verticalAlignment = Alignment.CenterVertically) {
                        TrackArtwork(track.artworkUri, track.title, Modifier.size(48.dp).clip(RoundedCornerShape(8.dp)), seed = track.id)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(track.title, fontSize = 13.sp, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(track.artist, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        SoundprintFavoriteIcon(filled = track.isFavorite, modifier = Modifier.size(14.dp), tint = MaterialTheme.colorScheme.primary, hideWhenEmpty = true)
if (track.isFavorite) Spacer(Modifier.width(6.dp))
                        var expanded by remember(track.id) { mutableStateOf(false) }
                        Box {
                            Text("···", modifier = Modifier.clickable { expanded = true }.padding(8.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                            SoundprintDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                                SoundprintMenuItem("Song insights") {
                                    expanded = false
                                    insightTrackId = if (insightTrackId == track.id) null else track.id
                                }
                                SoundprintMenuItem("Change mood") {
                                    expanded = false
                                    editingTrack = track
                                }
                                if (corrections.containsKey(track.id)) {
                                    SoundprintMenuItem("Reset correction", destructive = true) {
                                        scanner.removeMoodCorrection(track.id)
                                        corrections = scanner.moodCorrections()
                                        expanded = false
                                    }
                                }
                            }
                        }
                    }
                    AnimatedVisibility(
                        visible = insightTrackId == track.id,
                        enter = expandVertically(tween(260, easing = FastOutSlowInEasing)) + fadeIn(tween(220)),
                        exit = shrinkVertically(tween(220, easing = FastOutSlowInEasing)) + fadeOut(tween(140))
                    ) {
                        val profile = profiles[track.id]
                        Column(Modifier.fillMaxWidth().padding(start = 33.dp, end = 8.dp, bottom = 10.dp)) {
                            Text("SONG INSIGHTS", fontSize = 9.sp, letterSpacing = 1.2.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary)
                            if (profile != null) {
                                Text("Primary mood · ${profile.primaryMood?.title ?: "Unclassified"}", modifier = Modifier.padding(top = 4.dp), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurface)
                                Text("Other vibes · " + profile.scores.entries.sortedByDescending { it.value }.drop(1).take(3).joinToString(" · ") { "${SoundprintMood.entries.firstOrNull { mood -> mood.id == it.key }?.title ?: it.key} ${(((it.value * 2f) - 1f).coerceIn(-1f, 1f) * 100f).toInt()}% similarity" }, modifier = Modifier.padding(top = 3.dp), fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            } else {
                                Text("This song has a manually selected mood.", modifier = Modifier.padding(top = 4.dp), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                    Spacer(Modifier.height(0.dp))
                }
            }
        }

        if (scan.failed > 0) {
            var failureOffset by remember { mutableStateOf(0) }
            val offset = minOf(failureOffset, (scan.failed - 1) / SoundprintLimits.BATCH_SIZE * SoundprintLimits.BATCH_SIZE)
            var page by remember(offset) { mutableStateOf(emptyMap<String, String>()) }
            LaunchedEffect(scanner, offset, scan.failed, scan.lastCompletedTrackId, scan.running) {
                page = scanner.failurePage(offset)
            }
            if (scan.failed > SoundprintLimits.BATCH_SIZE) Row {
                TextButton(enabled = offset > 0, onClick = { failureOffset = offset - SoundprintLimits.BATCH_SIZE }) { Text("Previous failures") }
                TextButton(enabled = offset + SoundprintLimits.BATCH_SIZE < scan.failed, onClick = { failureOffset = offset + SoundprintLimits.BATCH_SIZE }) { Text("Next failures") }
            }
            Spacer(Modifier.height(22.dp))
            Text("SONGS WITHOUT A MATCH", fontSize = 10.sp, letterSpacing = 1.4.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurfaceVariant)
            page.forEach { (id, message) ->
                val track = tracks.firstOrNull { it.id == id }
                if (track != null) {
                    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(track.title, fontSize = 13.sp, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onSurface)
                            Text(track.artist, modifier = Modifier.padding(top = 2.dp), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text("No mood match is available for this song yet.", modifier = Modifier.padding(top = 3.dp), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        SoundprintFavoriteIcon(filled = track.isFavorite, modifier = Modifier.size(14.dp), tint = MaterialTheme.colorScheme.primary, hideWhenEmpty = true)

                        TextButton(onClick = { editingTrack = track }) { Text("Assign mood") }
                    }
                }
            }
        }
    }

    if (editingTrack != null) {
        SoundprintAlertTab(
            context = SoundprintTabContext.LIBRARY,
            onDismissRequest = { editingTrack = null },
            title = { Text("Correct this song's mood") },
            text = {
                Column(Modifier.height(360.dp).verticalScroll(rememberScrollState())) {
                    SoundprintMood.entries.forEach { mood ->
                        TextButton(onClick = {
                            editingTrack?.let { scanner.saveMoodCorrection(it.id, mood.id) }
                            corrections = scanner.moodCorrections()
                            editingTrack = null
                        }, modifier = Modifier.fillMaxWidth()) { Text(mood.title, modifier = Modifier.fillMaxWidth()) }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { editingTrack = null }) { Text("Close") } }
        )
    }

    pendingMoodPlaylistSave?.let { (playlistName, trackIds) ->
        SoundprintConfirmationDialog(
            action = SoundprintConfirmationAction.CREATE_PLAYLIST_WITH_TRACKS,
            itemName = playlistName.removeSuffix(" Mix"),
            itemCount = trackIds.size,
            context = SoundprintTabContext.LIBRARY,
            onDismiss = { pendingMoodPlaylistSave = null },
            onConfirm = {
                pendingMoodPlaylistSave = null
                moodPlaylistSaving = true
                appScope.launch {
                    val result = runCatching {
                        withContext(Dispatchers.IO) { libraryManager.createPlaylist(playlistName, trackIds) }
                    }
                    result.onSuccess { createdId ->
                        SoundprintNotificationCenter.successWithAction("Playlist saved", "Undo") {
                            appScope.launch {
                                runCatching { withContext(Dispatchers.IO) { libraryManager.deletePlaylist(createdId) } }
                                    .onSuccess { SoundprintNotificationCenter.success("Playlist save undone") }
                                    .onFailure { SoundprintNotificationCenter.error("Undo failed", it.message ?: "Could not remove the saved playlist.") }
                            }
                        }
                    }.onFailure { error ->
                        SoundprintNotificationCenter.error("Couldn't save playlist", error.message ?: "Try saving this mood playlist again.")
                    }
                    moodPlaylistSaving = false
                }
            }
        )
    }

    if (moodActionsOpen && selectedChoice != null) {
        val actionSubtitle = when {
            recommendationsLoading -> "Refreshing your matches"
            else -> "$matchCount matching ${if (matchCount == 1) "song" else "songs"}"
        }
        SoundprintTab(
            title = selectedChoice.title,
            subtitle = actionSubtitle + if (instrumentalOnly) " · Instrumental only" else "",
            icon = discoverChoiceIcon(selectedChoice.id),
            context = SoundprintTabContext.LIBRARY,
            presentation = SoundprintTabPresentation.BOTTOM_SHEET,
            onDismissRequest = { moodActionsOpen = false },
            actions = listOf(
                SoundprintTabAction(
                    label = "Play",
                    onClick = {
                        if (!SoundprintProGate.hasVerifiedProAccess()) {
                            SoundprintProGate.require("Discover music for your mood")
                        } else if (allMatchedTracks.isNotEmpty() && !recommendationsLoading) {
                            playback.playTracks(allMatchedTracks, shuffleContextKey = activeShuffleContextKey)
                            moodActionsOpen = false
                        }
                    },
                    style = SoundprintTabActionStyle.PRIMARY,
                    enabled = allMatchedTracks.isNotEmpty() && !recommendationsLoading,
                    icon = SoundprintIcons.Play
                ),
                SoundprintTabAction(
                    label = if (moodPlaylistSaving) "Saving…" else "Save playlist",
                    onClick = {
                        if (!SoundprintProGate.hasVerifiedProAccess()) {
                            SoundprintProGate.require("Discover music for your mood")
                        } else if (allMatchedTracks.isNotEmpty() && !recommendationsLoading && !moodPlaylistSaving) {
                            val playlistName = "${selectedChoice.title} Mix"
                            pendingMoodPlaylistSave = playlistName to allMatchedTracks.map { it.id }
                            moodActionsOpen = false
                        }
                    },
                    style = SoundprintTabActionStyle.SECONDARY,
                    enabled = allMatchedTracks.isNotEmpty() && !recommendationsLoading && !moodPlaylistSaving,
                    icon = SoundprintIcons.ListMusic
                )
            ),
            content = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            if (recommendationsLoading) "…" else matchCount.toString(),
                            fontSize = 36.sp,
                            lineHeight = 40.sp,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Column(Modifier.padding(start = 12.dp)) {
                            Text(
                                "matching songs",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                if (instrumentalOnly) "Instrumental matches only" else "From your SoundPrint library",
                                modifier = Modifier.padding(top = 2.dp),
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    Text(
                        when {
                            recommendationsLoading -> "Finding the songs that fit this vibe…"
                            recommendationError != null -> recommendationError!!
                            allMatchedTracks.isEmpty() && (scan.running || scan.pending > 0) ->
                                "Your matches will appear here as the library scan finishes."
                            allMatchedTracks.isEmpty() -> "No strong matches yet. Try another mood or let your library finish scanning."
                            else -> "Play all matching songs or save them as a playlist to come back to later."
                        },
                        fontSize = 12.sp,
                        lineHeight = 18.sp,
                        color = if (recommendationError != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        )
    }
}
