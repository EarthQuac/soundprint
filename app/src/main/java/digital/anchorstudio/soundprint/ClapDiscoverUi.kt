package digital.anchorstudio.soundprint

import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.fadeOut
import androidx.compose.animation.fadeIn
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.expandVertically
import androidx.compose.animation.AnimatedVisibility
import android.content.Context
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Box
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
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.animation.AnimatedContent
import kotlinx.coroutines.flow.collectLatest
import androidx.compose.runtime.mutableStateMapOf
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
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkInfo
import androidx.work.workDataOf

/**
 * One sequential scanner shared by Discover and Settings. Each completed track
 * is committed immediately; cancelling or process death never discards work.
 */
class ClapLibraryScanner(
    context: Context,
    private val library: MusicLibraryManager,
    private val notifyOnScanResults: Boolean = true,
    initiallyImporting: Boolean = false
) : AutoCloseable {
    private val app = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val preferences = app.getSharedPreferences("soundprint_clap_scan", Context.MODE_PRIVATE)
    // Cancelled WorkInfo loses its progress after process death. Only a real run writes this.
    private val mutableState = MutableStateFlow(ClapLibraryScanState(
        scanStartedAt = preferences.getLong("unfinished_scan_started_at", 0L),
        lastCompletedTrackId = preferences.getString("last_scanned_track_id", null),
        lastScanAt = preferences.getLong("last_scan_at", 0L)
    ))
    val state: StateFlow<ClapLibraryScanState> = mutableState
    private var scanJob: Job? = null
    private var pendingScanMode: Boolean? = null
    internal var resources: ClapScanResources? = null
    private val checkpoint = ScanCheckpoint(app, ClapMoodScanWork.WORK_NAME)
    @Volatile internal var deferred = false
        private set

    private val database = MusicLibraryDatabase.getInstance(app)
    private val failures = ClapScanFailures(database)
    private val priorities = ClapScanPriorities(preferences)

    internal fun priorities() = priorities.read()

    internal fun setPriority(id: String, priority: ClapPriority) {
        if (id == state.value.currentTrackId || !SoundprintProGate.require("Discover music for your mood")) return
        priorities.assign(id, priority)
    }

    private var summaryJob: Job? = null
    private var importingMusic = initiallyImporting
    private var summaryRequested = false

    @Synchronized
    internal fun setImporting(active: Boolean) {
        if (importingMusic == active) return
        importingMusic = active
        if (active) {
            summaryRequested = summaryJob?.isActive == true || state.value.preview != null
            summaryJob?.cancel()
            if (!state.value.running) mutableState.value = state.value.copy(preview = null)
        } else if (summaryRequested) {
            refreshSummary()
        }
    }

    private data class Plan(var total: Int = 0, var done: Int = 0, var failed: Int = 0,
                            var requested: Int = 0, val work: ScanWorkload = ScanWorkload(ScanMode.MOOD)) {
        val needsAudio get() = work.audio > 0
    }

    // Only the worker needs title order. Summaries keep their stable ID cursor.
    private suspend fun visitPages(retry: Boolean, queue: ClapAnalysisQueue?, visit: suspend (List<MusicTrack>, Int, Int, Int) -> Unit) {
        var cursor: MusicTrack? = null
        while (true) {
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            resources?.checkImportGeneration()
            val page = if (queue == null) library.trackPage(cursor?.id) else database.clapTitlePage(cursor)
            if (page.isEmpty()) break
            cursor = page.last()
            val cached = library.clapMoodProfiles(page)
            val failed = failures.forTracks(page.map { it.id })
            val unfinished = page.filterNot { it.id in cached }
            val stale = failed.keys.filter { it in cached }
            failures.remove(stale)
            val requested = unfinished.filter { (it.id in failed) == retry }
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            resources?.checkImportGeneration()
            if (queue != null) requested.forEach { queue.add(it.id) }
            visit(requested, page.size, page.size - unfinished.size, failed.size - stale.size)
        }
    }

    private suspend fun plan(retry: Boolean, queue: ClapAnalysisQueue? = null, forecast: Boolean = false): Plan {
        failures.migrate(preferences)
        val plan = Plan()
        visitPages(retry, queue) { requested, total, done, failed ->
            plan.total += total
            plan.done += done
            plan.failed += failed
            plan.requested += requested.size
            if ((queue != null || forecast) && requested.isNotEmpty()) {
                val reusable = library.cachedClapAudio(requested)
                requested.forEach { track ->
                    val audio = track.id !in reusable
                    plan.work.change(TrackCost.of(track, ScanMode.MOOD, audio))
                    if (queue != null && audio) plan.work.calibration.offer(track)
                }
            }
        }
        plan.work.librarySize = plan.total
        return plan
    }

    internal suspend fun trackStatus(tracks: List<MusicTrack>) = withContext(Dispatchers.IO) {
        val completed = library.clapMoodProfiles(tracks)
        failures.forTracks(tracks.map { it.id }) + completed.keys.associateWith { "" }
    }

    internal suspend fun failurePage(offset: Int) = withContext(Dispatchers.IO) { failures.page(offset) }

    @Synchronized
    fun refreshSummary() {
        summaryRequested = importingMusic
        if (importingMusic || mutableState.value.running) return
        summaryJob?.cancel()
        summaryJob = scope.launch {
            val state = mutableState.value
            val (summary, page, preview) = try {
                SoundprintLimits.withScanWorker {
                    val summary = plan(false, forecast = true)
                    val retry = summary.failed > 0 && (summary.requested == 0 ||
                        (state.retryFailedOnly && state.stage in setOf("Paused", "Error")))
                    val work = if (retry) plan(true, forecast = true).work else summary.work
                    val device = DevicePerformanceManager.get(app)
                    val load = device.read()
                    ensureActive()
                    val estimate = device.profile(ScanMode.MOOD).estimate(work, load, true)
                    Triple(summary, failures.page(0), ScanPreview(work.tracks, estimate, load.status))
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Exception) {
                synchronized(this@ClapLibraryScanner) {
                    ensureActive()
                    val previous = mutableState.value
                    if (!previous.running) mutableState.compareAndSet(previous, previous.copy(
                        stage = "Error", step = ClapScanStep.LIBRARY, message = "Could not read your library. Try again."
                    ))
                }
                return@launch
            }
            synchronized(this@ClapLibraryScanner) {
                ensureActive()
                val latest = mutableState.value
                if (!latest.running) mutableState.compareAndSet(latest, latest.copy(
                    preview = preview,
                    stage = if (summary.requested > 0 && isPausedByUser() && latest.stage != "Error") "Paused" else latest.stage,
                    completed = summary.done, total = summary.total, failed = summary.failed,
                    pending = summary.requested,
                    lastCompletedTrackId = preferences.getString("last_scanned_track_id", null),
                    failureMessages = page,
                    lastScanAt = preferences.getLong("last_scan_at", 0L)
                ))
            }
        }
    }

    private fun restoreStep(data: androidx.work.Data): ClapScanStep =
        ClapScanStep.entries.firstOrNull { it.name == data.getString(ClapMoodScanWork.PROGRESS_STEP) }
            ?: ClapScanStep.LIBRARY

    init {
        // Remove the retired optional mood-bookmark setting; it is not part of Discover.
        preferences.edit().remove("saved_moods").apply()
        if (notifyOnScanResults) scope.launch {
            WorkManager.getInstance(app).getWorkInfosForUniqueWorkFlow(ClapMoodScanWork.WORK_NAME)
                .combine(scanPowerFlow(app)) { work, power ->
                    work to if (work.any { !it.state.isFinished && it.id.toString() == power.scheduledId })
                        power else ClapPower(false, null)
                }.distinctUntilChanged()
                .collect { (workInfos, power) ->
                val active = workInfos.lastOrNull { !it.state.isFinished }
                if (active != null && isPausedByUser()) {
                    WorkManager.getInstance(app).cancelWorkById(active.id)
                    mutableState.value = mutableState.value.copy(
                        running = false, currentTitle = "", currentTrackId = null,
                        stage = "Paused",
                        message = "Scan paused. Completed profiles are saved and will be reused when you resume."
                    )
                } else if (active != null && power.waiting(active.id.toString())) {
                    // ENQUEUED retries can have empty progress. Retain the last completed counts
                    // and never turn an automatic charging wait into a manual pause.
                    val previous = mutableState.value
                    mutableState.value = previous.restoreCounts(checkpoint.restore(active.id.toString())).waitForCharge(power).copy(
                        scanStartedAt = preferences.getLong("unfinished_scan_started_at", previous.scanStartedAt),
                        retryFailedOnly = ClapMoodScanWork.INPUT_RETRY_FAILED_ONLY in active.tags,
                        scanDevice = ClapMoodScanWork.INPUT_SCAN_DEVICE in active.tags &&
                            preferences.getString("imported_work_id", null) != active.id.toString()
                    )
                } else if (active != null) {
                    val queued = active.state != WorkInfo.State.RUNNING || active.progress.keyValueMap.isEmpty()
                    val data = if (queued) checkpoint.restore(active.id.toString())
                        else active.progress.takeUnless(ClapMoodScanWork::isLegacyModelStep) ?: androidx.work.Data.EMPTY
                    val clock = ScanProgressTime.decode(data)
                    val timing = if (queued && !clock.condition.waiting) ScanProgressTime(ScanCondition.QUEUED) else clock
                    val stage = data.getString(ClapMoodScanWork.PROGRESS_STAGE)?.moodScanText()
                        ?: if (active.state == WorkInfo.State.ENQUEUED) "Queued" else "Preparing"
                    mutableState.value = mutableState.value.copy(
                        running = true,
                        step = restoreStep(data), timing = timing, preview = null,
                        scanDevice = data.getBoolean(ClapMoodScanWork.INPUT_SCAN_DEVICE, ClapMoodScanWork.INPUT_SCAN_DEVICE in active.tags),
                        retryFailedOnly = ClapMoodScanWork.INPUT_RETRY_FAILED_ONLY in active.tags,
                        libraryPercent = data.getInt(ClapMoodScanWork.PROGRESS_LIBRARY_PERCENT, -1).takeIf { it >= 0 },
                        modelPercent = data.getInt(ClapMoodScanWork.PROGRESS_MODEL_PERCENT, -1),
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
                        message = data.getString(ClapMoodScanWork.PROGRESS_MESSAGE).orEmpty().moodScanText()
                    )
                } else if (workInfos.isNotEmpty()) {
                    val latest = workInfos.last()
                    val output = latest.outputData
                    // Ignore old consent prompts and Play transfer errors without emitting a result.
                    if (ClapMoodScanWork.isLegacyModelStep(output)) {
                        mutableState.value = mutableState.value.copy(
                            running = false, step = ClapScanStep.LIBRARY, stage = "", message = "",
                            currentTrackId = null, currentTitle = "", modelPercent = -1,
                            scanStartedAt = 0L, retryFailedOnly = false, scanDevice = false
                        )
                        refreshSummary()
                        return@collect
                    }
                    val terminal = mutableState.value.copy(
                        step = restoreStep(output), timing = ScanProgressTime(), preview = null,
                        retryFailedOnly = output.getBoolean(ClapMoodScanWork.INPUT_RETRY_FAILED_ONLY, false),
                        scanDevice = output.getBoolean(ClapMoodScanWork.INPUT_SCAN_DEVICE, false),
                        libraryPercent = null,
                        total = output.getInt(ClapMoodScanWork.PROGRESS_TOTAL, mutableState.value.total),
                        completed = output.getInt(ClapMoodScanWork.PROGRESS_COMPLETED, mutableState.value.completed),
                        failed = output.getInt(ClapMoodScanWork.PROGRESS_FAILED, mutableState.value.failed),
                        pending = output.getInt(ClapMoodScanWork.PROGRESS_PENDING, mutableState.value.pending)
                    )
                    when (latest.state) {
                        WorkInfo.State.SUCCEEDED -> {
                            mutableState.value = terminal.copy(
                                running = false,
                                scanStartedAt = output.getLong(ClapMoodScanWork.PROGRESS_SCAN_STARTED_AT, latest.progress.getLong(ClapMoodScanWork.PROGRESS_SCAN_STARTED_AT, 0L)),
                                currentTitle = "",
                                currentTrackId = null,
                                lastCompletedTrackId = output.getString(ClapMoodScanWork.PROGRESS_LAST_COMPLETED_TRACK_ID)
                                    ?: mutableState.value.lastCompletedTrackId,
                                stage = output.getString(ClapMoodScanWork.PROGRESS_STAGE).orEmpty().moodScanText(),
                                message = output.getString(ClapMoodScanWork.PROGRESS_MESSAGE).orEmpty().moodScanText()
                            )
                            notifyScanResultOnce(latest, mutableState.value)
                            refreshSummary()
                        }
                        WorkInfo.State.FAILED -> {
                            mutableState.value = terminal.copy(
                                running = false, currentTitle = "", currentTrackId = null,
                                scanStartedAt = output.getLong(ClapMoodScanWork.PROGRESS_SCAN_STARTED_AT, latest.progress.getLong(ClapMoodScanWork.PROGRESS_SCAN_STARTED_AT, mutableState.value.scanStartedAt)),
                                stage = "Error",
                                message = output.getString("error")?.moodScanText() ?: "The background mood scan could not finish."
                            )
                            notifyScanResultOnce(latest, mutableState.value)
                        }
                        WorkInfo.State.CANCELLED -> {
                            mutableState.value = mutableState.value.restoreCounts(checkpoint.restore(latest.id.toString())).copy(
                                retryFailedOnly = ClapMoodScanWork.INPUT_RETRY_FAILED_ONLY in latest.tags,
                                scanDevice = ClapMoodScanWork.INPUT_SCAN_DEVICE in latest.tags &&
                                    preferences.getString("imported_work_id", null) != latest.id.toString(),
                                running = false, currentTitle = "", currentTrackId = null,
                                timing = ScanProgressTime(ScanCondition.PAUSED),
                                stage = "Paused",
                                message = "Scan paused. Completed profiles are saved and will be reused next time."
                            )
                            refreshSummary()
                        }
                        else -> Unit
                    }
                }
            }
        }
    }

    private fun notifyScanResultOnce(workInfo: WorkInfo, result: ClapLibraryScanState) {
        if (!notifyOnScanResults || result.stage == "New music") return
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
                "${result.completed} songs are ready. Retry the remaining songs in Discover."
            )
            else -> SoundprintNotificationCenter.success(
                "Mood results ready",
                "${result.completed} songs are ready for mood discovery."
            )
        }
    }

    private fun markScanned(): Long {
        val now = System.currentTimeMillis()
        preferences.edit().putLong("last_scan_at", now).remove("unfinished_scan_started_at").apply()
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

    internal fun resumeWhenCharging(): Boolean =
        isPausedByUser() && preferences.getBoolean(ClapMoodScanLifecycle.RESUME_CHARGING, false)

    @Synchronized
    fun startScan(
        retryFailedOnly: Boolean = false,
        scanDevice: Boolean = false,
        chargingOnly: Boolean = resumeWhenCharging()
    ) {
        if (importingMusic) {
            SoundprintNotificationCenter.info("Wait for music import to finish.")
            return
        }
        if (state.value.running || !SoundprintProGate.require("Discover music for your mood")) return
        val wasPaused = isPausedByUser()
        ClapMoodScanLifecycle.resume(app)
        enqueueScan(retryFailedOnly, if (wasPaused) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP, scanDevice, chargingOnly)
    }

    /** Automatic triggers must never override a user's explicit pause. */
    @Synchronized
    fun startScanAutomatically() {
        if (importingMusic || !autoScanEnabled() || !SoundprintListeningPreferences.backgroundActivityEnabled(app) ||
            isPausedByUser() || state.value.running ||
            state.value.stage == "Error" || !SoundprintProGate.hasVerifiedProAccess()) return
        enqueueScan(retryFailedOnly = false, policy = ExistingWorkPolicy.KEEP)
    }

    private fun enqueueScan(
        retryFailedOnly: Boolean,
        policy: ExistingWorkPolicy,
        scanDevice: Boolean = false,
        chargingOnly: Boolean = false
    ) {
        if (!SoundprintListeningPreferences.musicRecommendationsEnabled(app)) {
            mutableState.value = mutableState.value.copy(stage = "Error", message = "Music recommendations are disabled in Settings.")
            return
        }
        summaryJob?.cancel()
        val request = OneTimeWorkRequestBuilder<ClapMoodScanWorker>()
            .setBackoffCriteria(androidx.work.BackoffPolicy.LINEAR, 30, java.util.concurrent.TimeUnit.SECONDS)
            .setInputData(workDataOf(
                ClapMoodScanWork.INPUT_RETRY_FAILED_ONLY to retryFailedOnly,
                ClapMoodScanWork.INPUT_SCAN_DEVICE to scanDevice
            ))
            .apply {
                if (chargingOnly) {
                    setConstraints(androidx.work.Constraints.Builder().setRequiresCharging(true).build())
                    addTag(ClapChargeReceiver.KEY)
                }
                if (retryFailedOnly) addTag(ClapMoodScanWork.INPUT_RETRY_FAILED_ONLY)
                if (scanDevice) addTag(ClapMoodScanWork.INPUT_SCAN_DEVICE)
            }
            .addTag(ClapMoodScanWork.WORK_NAME)
            .build()
        if (chargingOnly) preferences.edit().putString(ClapChargeReceiver.KEY, request.id.toString()).apply()
        mutableState.value = mutableState.value.copy(
            preview = null, timing = ScanProgressTime(if (chargingOnly) ScanCondition.CHARGE else ScanCondition.QUEUED),
            running = true, step = ClapScanStep.LIBRARY, retryFailedOnly = retryFailedOnly,
            scanDevice = scanDevice, scanStartedAt = 0L,
            modelPercent = -1, libraryPercent = null,
            stage = "Queued", message = "Checking local music…"
        )
        val queued = mutableState.value
        checkpoint.save(request.id.toString(), ClapMoodScanWork.counters(queued))
        val operation = WorkManager.getInstance(app).enqueueUniqueWork(ClapMoodScanWork.WORK_NAME, policy, request)
        operation.result.addListener({
            try {
                operation.result.get()
            } catch (error: Exception) {
                mutableState.compareAndSet(queued, queued.copy(
                    running = false, stage = "Error", message = "Could not queue the scan. Try again."
                ))
            }
        }, androidx.core.content.ContextCompat.getMainExecutor(app))
    }

    @Synchronized
    internal fun startScanInProcess(
        retryFailedOnly: Boolean = false,
        scanDevice: Boolean = false
    ) {
        if (!SoundprintListeningPreferences.musicRecommendationsEnabled(app)) {
            mutableState.value = mutableState.value.copy(stage = "Error", message = "Music recommendations are disabled in Settings.")
            return
        }
        if (scanJob?.isCompleted == false) {
            pendingScanMode = pendingScanMode?.let { it && retryFailedOnly } ?: retryFailedOnly
            return
        }
        val job = scope.launch(start = CoroutineStart.LAZY) {
            var engine: ClapOnnxEngine? = null
            val device = DevicePerformanceManager.get(app)
            val profile = device.profile(ScanMode.MOOD)
            val clock = ScanClock()
            deferred = false
            try {
                resources?.checkImportQueue()
                resources?.allowed()
                mutableState.value = ClapLibraryScanState(
                    running = true, scanDevice = scanDevice, retryFailedOnly = retryFailedOnly,
                    stage = "Finding music", message = "Checking local music…"
                )
                SoundprintProGate.restoreCached(app)
                SoundprintProAccess.awaitSessionResolved()
                check(SoundprintProGate.hasVerifiedProAccess()) { "Verify Pro access before scanning." }
                val workId = resources?.workId
                if (scanDevice && (workId == null || preferences.getString("imported_work_id", null) != workId)) {
                    val result = SoundprintLimits.withScanWorker {
                        MusicLibraryRepository.getInstance(app).scanDeviceAudio { progress ->
                            resources?.allowed()
                            val percent = if (progress.total > 0) (progress.visited * 100L / progress.total).toInt() else null
                            if (percent != state.value.libraryPercent) {
                                mutableState.value = state.value.copy(
                                    libraryPercent = percent,
                                    message = "Checked ${progress.visited} of ${progress.total} audio files"
                                )
                            }
                        }
                    }
                    if (result.imported + result.updated > 0) library.notifyLibraryImported()
                    check(result.errorCount == 0) { "${result.errorCount} audio files could not be read. Check access and retry." }
                    if (workId != null) preferences.edit().putString("imported_work_id", workId).apply()
                    mutableState.value = state.value.copy(scanDevice = false, message = "Checking saved profiles…")
                }
                val began = System.nanoTime()
                val queue = ClapAnalysisQueue()
                val plan = SoundprintLimits.withScanWorker { plan(retryFailedOnly, queue) }
                val work = plan.work
                if (!profile.calibrated) queue.calibration = work.calibration.selected()
                val load = resources?.allowed() ?: device.read()
                if (work.tracks > 0) profile.record("plan", (System.nanoTime() - began) / 1e6 / plan.total)
                val predicted = profile.estimate(work, load, true)
                var done = plan.done
                var pending = plan.requested
                var failed = plan.failed
                val total = plan.total
                var errors = failures.page(0)
                val action = clapScanAction(total, pending, plan.needsAudio)
                if (action == ClapScanAction.EMPTY || action == ClapScanAction.FINISHED) {
                    preferences.edit().remove("unfinished_scan_started_at").apply()
                    mutableState.value = mutableState.value.copy(
                        running = false,
                        completed = done, total = total, failed = failed, pending = 0,
                        failureMessages = errors, currentTitle = "", currentTrackId = null,
                        scanStartedAt = 0L,
                        step = if (failed > 0) ClapScanStep.ANALYSIS else ClapScanStep.LIBRARY,
                        stage = if (failed > 0) "Retry needed" else "Ready",
                        message = when {
                            total == 0 -> "Your library has no tracks to analyse."
                            retryFailedOnly -> "There are no failed tracks to retry."
                            failed > 0 -> "No new tracks are pending. Retry the failed tracks to try them again."
                            else -> "All tracks have saved mood profiles or manual mood assignments."
                        }
                    )
                    return@launch
                }

                // Reclassification uses only the bundled text vectors and saved audio embeddings.
                val preparing = action == ClapScanAction.PREPARE
                mutableState.value = ClapLibraryScanState(
                    step = if (preparing) ClapScanStep.MODEL else ClapScanStep.ANALYSIS,
                    retryFailedOnly = retryFailedOnly,
                    running = true, completed = done, total = total, failed = failed,
                    timing = clock.update(predicted, load.status),
                    lastCompletedTrackId = preferences.getString("last_scanned_track_id", null),
                    lastScanAt = preferences.getLong("last_scan_at", 0L),
                    pending = pending, failureMessages = errors,
                    scanStartedAt = System.currentTimeMillis(),
                    stage = if (preparing) "Preparing mood scanner" else "Refreshing vibe matches",
                    message = if (preparing) "Checking the offline mood scanner…" else "Using saved audio profiles."
                )
                preferences.edit().putLong("unfinished_scan_started_at", state.value.scanStartedAt).apply()
                val activeEngine = ClapOnnxEngine(app)
                engine = activeEngine
                activeEngine.resources = resources
                if (preparing) SoundprintLimits.withHeavyScanWorker {
                    val modelStart = System.nanoTime()
                    activeEngine.prepare { progress ->
                        resources?.allowed()
                        mutableState.value = mutableState.value.copy(
                            modelPercent = progress.percent, stage = when (progress.phase) {
                                "Verifying offline model" -> "Checking mood scanner"
                                "Initializing offline model" -> "Starting mood scanner"
                                else -> "Preparing mood scanner"
                            },
                            message = when (progress.phase) {
                                "Initializing offline model" -> "Setting up mood scanner · ${progress.completed} of ${progress.total}"
                                else -> "Preparing to analyse songs offline"
                            }
                        )
                    }
                    profile.record("model", (System.nanoTime() - modelStart) / 1e6)
                }
                resources?.checkImportGeneration()
                mutableState.value = mutableState.value.copy(
                    timing = clock.update(profile.estimate(work, load, false), load.status),
                    step = ClapScanStep.ANALYSIS, stage = "Scanning your library",
                    modelPercent = 100,
                    message = if (!plan.needsAudio) "Refreshing vibe matches from saved audio profiles."
                    else "Analysing new songs on this device."
                )
                // Take one ID at a time. No page of prefetched tracks can jump ahead
                // of a new assignment, and the active decoder is never interrupted.
                // Corrections override mood matches, never audio coverage or vocal evidence.
                while (true) {
                    ensureActive()
                    val id = queue.next(priorities.read()) ?: break
                    SoundprintLimits.withHeavyScanWorker {
                        val currentLoad = resources?.allowed() ?: device.read()
                        if (preparing) activeEngine.adapt()
                        val trackStart = System.nanoTime()
                        val ids = listOf(id)
                        val track = library.activeTracksByIds(ids)[id] ?: return@withHeavyScanWorker
                        if (id in library.clapMoodProfiles(listOf(track)) ||
                            (id in failures.forTracks(ids)) != retryFailedOnly) return@withHeavyScanWorker
                        val cachedAudio = library.cachedClapAudio(listOf(track))[id]
                        if (!plan.needsAudio && cachedAudio == null) return@withHeavyScanWorker
                        check(SoundprintProGate.hasVerifiedProAccess()) { "Verify Pro access to continue." }
                        if (retryFailedOnly) failed = (failed - 1).coerceAtLeast(0)
                        kotlinx.coroutines.currentCoroutineContext().ensureActive()
                        mutableState.value = mutableState.value.copy(
                            currentTitle = track.title, currentTrackId = track.id,
                            stage = "Decoding audio", message = "Analysing " + track.title
                        )
                        val cost = TrackCost.of(track, ScanMode.MOOD, cachedAudio == null)
                        val timing = ScanTiming()
                        try {
                            val analysis = if (cachedAudio != null) {
                                mutableState.value = mutableState.value.copy(
                                    stage = "Refreshing vibe matches",
                                    message = "Reclassifying " + track.title + " with the latest vibe descriptions"
                                )
                                activeEngine.classify(cachedAudio.first, cachedAudio.second)
                            } else {
                                SoundprintLimits.withDecoder { activeEngine.analyseTimed(track, timing) {
                                    mutableState.value = mutableState.value.copy(
                                        stage = "Analysing mood",
                                        message = "Analysing the mood of " + track.title
                                    )
                                } }
                            }
                            kotlinx.coroutines.currentCoroutineContext().ensureActive()
                            mutableState.value = mutableState.value.copy(
                                stage = "Saving mood profile",
                                message = "Saving the mood profile for " + track.title
                            )
                            library.saveClapMoodProfile(track, analysis.scores, analysis.embedding, analysis.evidence)
                            if (priorities.read().any { it.id == id }) priorities.remove(setOf(id))
                            if (retryFailedOnly) {
                                failures.remove(listOf(track.id))
                                errors = errors - track.id
                            }
                            done++
                            profile.track(cost, timing, System.nanoTime() - trackStart, currentLoad)
                            profile.save(force = done - plan.done == 5)
                        } catch (hold: ClapDeferred) {
                            throw hold
                        } catch (cancel: CancellationException) {
                            throw cancel
                        } catch (error: Exception) {
                            val detail = if (error is SecurityException) "Audio access denied." else "Could not analyse this song."
                            failures.record(track.id, detail)
                            failed++
                            if (errors.size < SoundprintLimits.BATCH_SIZE || track.id in errors) errors = errors + (track.id to detail)
                        }
                        pending = (pending - 1).coerceAtLeast(0)
                        work.change(cost, -1)
                        resources?.checkImportGeneration()
                        val latest = resources?.read() ?: device.read()
                        val estimate = profile.estimate(work, latest, false)
                        preferences.edit().putString("last_scanned_track_id", track.id).apply()
                        mutableState.value = mutableState.value.copy(
                            completed = done, total = total, failed = failed, pending = pending,
                            timing = clock.update(estimate, latest.status),
                            failureMessages = errors, currentTitle = track.title,
                            currentTrackId = null, lastCompletedTrackId = track.id,
                            stage = "Scanning your library",
                            message = "Processed " + track.title
                        )
                    }
                }
                // Reconcile with SQLite, including songs added or corrected while this run was active.
                val settling = System.nanoTime()
                val finalPlan = SoundprintLimits.withScanWorker { this@ClapLibraryScanner.plan(false) }
                resources?.checkImportGeneration()
                if (total > 0) profile.record("reconcile", (System.nanoTime() - settling) / 1e6 / total)
                if (pending == 0 && failed == 0) profile.finished(predicted, (System.nanoTime() - began) / 1e6)
                done = finalPlan.done
                failed = finalPlan.failed
                errors = failures.page(0)
                mutableState.value = mutableState.value.copy(
                    running = false, completed = done,
                    total = finalPlan.total, failed = failed, pending = finalPlan.requested,
                    failureMessages = errors, currentTitle = "", currentTrackId = null,
                    lastScanAt = markScanned(),
                    stage = when {
                        finalPlan.requested > 0 -> "New music"
                        failed > 0 -> "Retry needed"
                        else -> "Ready"
                    },
                    message = if (failed == 0) "Your library is ready for offline mood discovery." else "Scan finished. Some tracks need another attempt."
                )
            } catch (hold: ClapDeferred) {
                deferred = true
                mutableState.value = mutableState.value.copy(
                    running = false, currentTitle = "", currentTrackId = null,
                    stage = "Queued", message = app.scanCondition(hold.condition),
                    timing = ScanProgressTime(hold.condition)
                )
            } catch (cancel: CancellationException) {
                mutableState.value = mutableState.value.copy(
                    running = false, currentTitle = "", currentTrackId = null,
                    stage = "Paused",
                    message = "Scan paused. Completed profiles are saved and will be reused next time."
                )
                throw cancel
            } catch (error: Exception) {
                preferences.edit().remove("unfinished_scan_started_at").apply()
                mutableState.value = mutableState.value.copy(
                    running = false, currentTitle = "", currentTrackId = null,
                    stage = "Error",
                    message = error.message?.moodScanText() ?: "Could not prepare the mood scanner on this device."
                )
            } finally {
                engine?.close()
                profile.save(force = true)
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
    fun pause(cancel: Boolean = false) {
        pendingScanMode = null
        ClapMoodScanLifecycle.pause(app, cancel)
        scanJob?.cancel()
        WorkManager.getInstance(app).cancelUniqueWork(ClapMoodScanWork.WORK_NAME)
        mutableState.value = mutableState.value.copy(
            running = false, timing = ScanProgressTime(ScanCondition.PAUSED),
            currentTitle = "",
            currentTrackId = null,
            stage = "Paused",
            message = "Scan paused. Completed profiles are saved and will be reused when you resume."
        )
    }

    internal suspend fun eraseDeviceChoices(choices: Set<PrivacyCategory>) {
        val moods = PrivacyCategory.ANALYSIS in choices || PrivacyCategory.CORRECTIONS in choices
        if (moods) {
            pause()
            withContext(Dispatchers.IO) {
                WorkManager.getInstance(app).cancelUniqueWork(ClapMoodScanWork.WORK_NAME).result.get()
            }
            summaryJob?.cancelAndJoin()
            scanJob?.cancelAndJoin()
            if (PrivacyCategory.ANALYSIS in choices) {
                withContext(Dispatchers.IO) {
                    SoundprintLimits.withHeavyAudio { ClapWindowCache.directory(app.cacheDir).deleteRecursively() }
                    ScanProfile.clear(app)
                    checkpoint.clear()
                }
                check(preferences.edit().remove("last_scanned_track_id").remove("last_scan_at")
                    .remove("unfinished_scan_started_at").remove("failures").commit())
            }
        }
        withContext(Dispatchers.IO) { library.eraseDeviceChoices(choices) }
        if (moods) {
            mutableState.value = mutableState.value.copy(moodRevision = mutableState.value.moodRevision + 1)
            refreshSummary()
        }
    }

    suspend fun clearLibraryState() {
        pause()
        val activeJob = synchronized(this) {
            pendingScanMode = null
            scanJob
        }
        activeJob?.cancelAndJoin()
        withContext(Dispatchers.IO) {
            SoundprintLimits.withHeavyAudio { ClapWindowCache.directory(app.cacheDir).deleteRecursively() }
            ScanProfile.clear(app)
            checkpoint.clear()
            failures.clear()
            MoodAssignments.clear(preferences)
        }
        preferences.edit().remove(ClapScanPriorities.KEY).remove("failures").remove("last_scanned_track_id").remove("last_scan_at").remove("unfinished_scan_started_at").apply()
        mutableState.value = ClapLibraryScanState()
    }

    fun continueScan(chargingOnly: Boolean = resumeWhenCharging()) {
        val current = state.value
        startScan(
            retryFailedOnly = current.retryOnContinue,
            scanDevice = current.scanDevice, chargingOnly = chargingOnly
        )
    }

    fun moodCorrections(): Map<String, Set<String>> = MoodAssignments.read(preferences)

    internal suspend fun replaceMoods(trackId: String, before: Set<String>, after: Set<String>): Boolean {
        if (!SoundprintProGate.require("Discover music for your mood")) return false
        val saved = try {
            withContext(Dispatchers.IO) {
                MoodAssignments.replace(preferences, trackId, before, after)
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            SoundprintNotificationCenter.error("Couldn’t save moods", "Try again.")
            return false
        }
        // Manual edits change recommendations, never the scan queue or its forecast.
        mutableState.update { it.copy(moodRevision = it.moodRevision + 1) }
        if (!saved) SoundprintNotificationCenter.info("Moods have changed", "Reopen the song to see its latest moods.")
        return saved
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
internal fun discoverChoiceIcon(id: String): Int = when (id) {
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
    importingMusic: Boolean,
    onAddMusic: () -> Unit,
    resultRequest: Int = 0,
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
    var radioOpen by remember(resultRequest) { mutableStateOf(false) }
    if (BuildConfig.RADIO_BUILDER_ENABLED && radioOpen) SoundprintRadioPanel(libraryManager, playback) { radioOpen = false }
    if (!SoundprintProGate.hasPro) {
        Column(Modifier.fillMaxSize()) {
            Column(Modifier.padding(horizontal = 18.dp, vertical = 12.dp)) {
                DiscoverHeader(onRadio = { radioOpen = true })
            }
            ProFeatureLockedScreen("Discover music for your mood", "Explore your library through personalized mood and activity matching.")
        }
        return
    }
    // The app shell owns the live import banner across all tabs. Never read a partial
    // library for the queue, saved profiles or ETA while that import is in flight.
    if (importingMusic) {
        Column(Modifier.fillMaxSize().padding(horizontal = 18.dp, vertical = 12.dp)) {
            DiscoverHeader(onRadio = { radioOpen = true })
        }
        return
    }
    val scan by scanner.state.collectAsState()
    var tracks by remember { mutableStateOf(emptyList<MusicTrack>()) }
    // SnapshotStateMap.toMap shares immutable storage with the current snapshot.
    // Do not copy the whole library on every single-track checkpoint.
    val liveProfiles = remember(libraryManager) { mutableStateMapOf<String, ClapMoodProfile>() }
    val profiles = liveProfiles.toMap()
    var libraryLoaded by remember { mutableStateOf(false) }
    val revision by libraryManager.metadataRevision.collectAsState()
    var profilesLoaded by remember(scan.running, scan.lastScanAt, revision, scan.stage == "Ready", resultRequest) {
        mutableStateOf(false)
    }
    LaunchedEffect(libraryManager, revision, scan.running, scan.lastScanAt, scan.stage == "Ready", resultRequest) {
        // WorkManager may conflate several completed tracks into one update. Re-read the
        // source-validated profiles on settlement, even when the song IDs haven't changed.
        if (!scan.running) scanner.refreshSummary()
        val songs = withContext(Dispatchers.IO) { libraryManager.allSongs() }
        tracks = songs
        libraryLoaded = true
        val saved = withContext(Dispatchers.IO) { libraryManager.clapMoodProfiles(songs) }
        liveProfiles.clear()
        liveProfiles.putAll(saved)
        profilesLoaded = true
    }
    LaunchedEffect(scanner, tracks, profilesLoaded, scan.running) {
        if (!scan.running || !profilesLoaded) return@LaunchedEffect
        // Keep the saved library usable while the worker adds new matches. Settlement
        // above catches any intermediate progress events coalesced by WorkManager.
        val byId = withContext(Dispatchers.Default) { tracks.associateBy { it.id } }
        scanner.state.map { it.lastCompletedTrackId }.distinctUntilChanged().collect { id ->
            val song = byId[id] ?: return@collect
            if (song.id !in liveProfiles) {
                val added = withContext(Dispatchers.IO) { libraryManager.clapMoodProfiles(listOf(song)) }
                liveProfiles.putAll(added)
            }
        }
    }
    val autoStarting = libraryLoaded && tracks.isNotEmpty() && scan.preview != null && scan.canAutoStart &&
        backgroundActivityEnabled && scanner.autoScanEnabled() && !scanner.isPausedByUser()
    LaunchedEffect(scanner, autoStarting) {
        if (autoStarting) scanner.startScanAutomatically()
    }
    val corrections = remember(scanner, scan.moodRevision) { scanner.moodCorrections() }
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
    var editingTrack by remember { mutableStateOf<MusicTrack?>(null) }
    var insightTrackId by remember { mutableStateOf<String?>(null) }
    var allMatchedTracks by remember(selectedId, instrumentalOnly) { mutableStateOf(emptyList<MusicTrack>()) }
    var rankedMatches by remember(selectedId, instrumentalOnly) { mutableStateOf(emptyList<Pair<MusicTrack, Float>>()) }
    var matchPage by remember(selectedId, instrumentalOnly) { mutableStateOf(0) }
    val pageStart = (matchPage * 30).coerceAtMost((rankedMatches.size - 1).coerceAtLeast(0) / 30 * 30)
    val recommendations = rankedMatches.subList(pageStart, minOf(pageStart + 30, rankedMatches.size))
    var recommendationError by remember { mutableStateOf<String?>(null) }
    var recommendationsLoading by remember { mutableStateOf(false) }
    val scroll = rememberScrollState()
    val results = remember { androidx.compose.foundation.relocation.BringIntoViewRequester() }
    val hasManualMatches = remember(tracks, corrections) {
        corrections.isNotEmpty() && tracks.any { it.id in corrections }
    }
    var showSaved by remember(scan.running, resultRequest, hasManualMatches) {
        mutableStateOf(hasManualMatches || (resultRequest != 0 && !scan.running))
    }
    val displayResults = scan.showDiscover || (showSaved &&
        (hasManualMatches || (profilesLoaded && !scan.running && scan.completed > 0)))
    var revealResults by remember { mutableStateOf(resultRequest != 0) }
    LaunchedEffect(resultRequest) {
        if (resultRequest != 0) {
            moodActionsOpen = false
            editingTrack = null
            scroll.scrollTo(0)
            revealResults = true
        }
    }
    LaunchedEffect(displayResults, revealResults, resultRequest, profilesLoaded) {
        if (displayResults && revealResults && profilesLoaded) {
            if (selectedChoice != null || instrumentalOnly) {
                androidx.compose.runtime.withFrameNanos { }
                results.bringIntoView()
            }
            revealResults = false
        }
    }

    LaunchedEffect(selectedId, instrumentalOnly, tracks, profiles, corrections, displayResults, pendingMoodPlayId) {
        if (!displayResults) {
            recommendationsLoading = false
            pendingMoodPlayId = null
            moodActionsOpen = false
            return@LaunchedEffect
        }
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
            recommendationsLoading = rankedMatches.isEmpty()
            recommendationError = null
            try {
                val profileSnapshot = profiles
                // A manual correction can match even before the first scan finishes.
                val ranked = if (profileSnapshot.isEmpty() && correctionSnapshot.isEmpty()) {
                    emptyList()
                } else withContext(Dispatchers.Default) {
                    songSnapshot.mapNotNull { track ->
                        val profile = profileSnapshot[track.id]
                        val correction = correctionSnapshot[track.id]
                        if (instrumental && !clapSoundsInstrumental(profile)) return@mapNotNull null
                        val score = choice?.score(profile, correction)
                            ?: if (choice == null) clapInstrumentalScore(profile) else null
                        score?.let { track to it }
                    }.sortedByDescending { it.second }
                }
                // A tap can arrive before recomposition cancels the previous ranking job.
                if (selectedId != choice?.id || instrumentalOnly != instrumental) return@LaunchedEffect
                matchCount = ranked.size
                allMatchedTracks = ranked.map { it.first }
                rankedMatches = ranked
                if (choice != null && pendingMoodPlayId == choice.id) {
                    if (ranked.isNotEmpty()) {
                        SoundprintNotificationCenter.clearMoodFeedback()
                        if (SoundprintProGate.hasVerifiedProAccess()) playback.playTracks(ranked.map { it.first }, shuffleContextKey = activeShuffleContextKey)
                        else SoundprintProGate.require("Discover music for your mood")
                    } else {
                        SoundprintNotificationCenter.moodFeedback(
                            "No matches yet",
                            "No scanned songs currently match ${choice.title}."
                        )
                    }
                    pendingMoodPlayId = null
                }
                if (announceCount) {
                    announceCount = false
                    if (ranked.isNotEmpty()) {
                        SoundprintNotificationCenter.moodFeedback(
                            "${ranked.size} ${if (ranked.size == 1) "song matches" else "songs match"} ${choice?.title ?: "Instrumental only"}",
                            if (instrumental && choice != null) "Instrumental only" else null
                        )
                    }
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Exception) {
                if (selectedId != choice?.id || instrumentalOnly != instrumental) return@LaunchedEffect
                rankedMatches = emptyList()
                allMatchedTracks = emptyList()
                if (choice != null && pendingMoodPlayId == choice.id) {
                    pendingMoodPlayId = null
                    SoundprintNotificationCenter.moodFeedback(
                        "Couldn't play this mood",
                        error.message?.moodScanText() ?: "The selected vibe could not be matched.",
                        error = true
                    )
                }
                recommendationError = error.message?.moodScanText() ?: "The selected vibe could not be matched."
            } finally {
                recommendationsLoading = false
            }
        }
    }

    fun saveMoods(track: MusicTrack, before: Set<String>, after: Set<String>) {
        appScope.launch {
            if (!scanner.replaceMoods(track.id, before, after)) return@launch
            if (after.isNotEmpty()) showSaved = true
            val message = when (after.size) {
                0 -> "Mood assignments cleared for ${track.title}"
                1 -> "Mood assigned to ${track.title} · ${MoodAssignments.titles(after)}"
                else -> "Moods assigned to ${track.title} · ${MoodAssignments.titles(after)}"
            }
            SoundprintNotificationCenter.clearMoodFeedback()
            SoundprintNotificationCenter.successWithAction(message, "Undo") {
                appScope.launch {
                    if (scanner.replaceMoods(track.id, after, before)) {
                        SoundprintNotificationCenter.success("Mood change undone", track.title)
                    }
                }
            }
        }
    }

    val selectChoice: (String) -> Unit = { id ->
        announceCount = false
        if (selectedId == id || moodTapAction != "play") SoundprintNotificationCenter.clearMoodFeedback()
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
        }
    }

    Column(Modifier.fillMaxSize().verticalScroll(scroll).padding(horizontal = 18.dp, vertical = 12.dp)) {
        DiscoverHeader(
            onRadio = { radioOpen = true },
            onBlend = if (displayResults) ({
                if (SoundprintProGate.require("Vibe Blender")) vibeBlenderExpanded = true
            }) else null
        )
        if (!scan.running && (!libraryLoaded || (scan.stage != "Error" &&
                (scan.total != tracks.size || (tracks.isNotEmpty() && scan.preview == null))))) {
            SoundprintLinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 10.dp))
            return@Column
        }
        ClapScanProgress(
            scanner, scan, discover = true, autoStarting = autoStarting, onAddMusic = onAddMusic
        )
        if (!scan.showDiscover && (hasManualMatches || scan.completed > 0) && profilesLoaded && !scan.running) {
            TextButton(onClick = { showSaved = !showSaved }) {
                Text(when {
                    showSaved -> "Hide saved matches"
                    hasManualMatches -> "View saved matches"
                    else -> "View saved matches (${scan.completed})"
                })
            }
        }
        if (tracks.isNotEmpty()) {
            DiscoverScanSongs(libraryManager, scanner, scan, tracks, profiles)
        }

        if (displayResults) {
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
                    SoundprintNotificationCenter.clearMoodFeedback()
                    instrumentalOnly = value
                    announceCount = true
                    discoverPrefs.edit().putBoolean("discover_instrumental", value).apply()
                }
            )
        }
        if (selectedChoice != null || instrumentalOnly) run {
            val selectedMoodTitle = selectedChoice?.title?.let { it + if (instrumentalOnly) " · Instrumental" else "" }
                ?: "Instrumental only"
            Spacer(Modifier.height(18.dp))
            Row(Modifier.fillMaxWidth().bringIntoViewRequester(results), verticalAlignment = Alignment.CenterVertically) {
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
                        tracks.isEmpty() -> Text("Add music to your library to discover songs by mood.", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        else -> Text(
                            if (scan.running) "Matching songs will appear as analysis continues."
                            else if (selectedChoice == null) "No instrumental tracks found yet. Songs appear here as your library analysis finishes."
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
                                        saveMoods(track, corrections.getValue(track.id), emptySet())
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
                            val assigned = corrections[track.id]
                            if (assigned != null) {
                                Text("Assigned · ${MoodAssignments.titles(assigned)}", Modifier.padding(top = 4.dp),
                                    fontSize = 11.sp, color = MaterialTheme.colorScheme.primary)
                            }
                            if (profile != null) {
                                val primaryLabel = if (assigned == null) "Primary mood" else "Detected mood"
                                Text("$primaryLabel · ${profile.primaryMood?.title ?: "Unclassified"}", modifier = Modifier.padding(top = 4.dp), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurface)
                                Text("Other vibes · " + profile.scores.entries.sortedByDescending { it.value }.drop(1).take(3).joinToString(" · ") { "${SoundprintMood.entries.firstOrNull { mood -> mood.id == it.key }?.title ?: it.key} ${(((it.value * 2f) - 1f).coerceIn(-1f, 1f) * 100f).toInt()}% similarity" }, modifier = Modifier.padding(top = 3.dp), fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                    Spacer(Modifier.height(0.dp))
                }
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
            val unmatched = remember(page, corrections, tracks) {
                unassignedSongIds(page.keys, corrections).mapNotNull { id -> tracks.firstOrNull { it.id == id } }
            }
            if (unmatched.isNotEmpty()) {
                Spacer(Modifier.height(22.dp))
                Text("SONGS WITHOUT A MATCH", fontSize = 10.sp, letterSpacing = 1.4.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurfaceVariant)
                unmatched.forEach { track ->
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

    editingTrack?.let { track ->
        val before = corrections[track.id].orEmpty()
        AssignMoodDialog(
            songTitle = track.title,
            initial = before,
            onDismiss = { editingTrack = null },
            onSave = { selected ->
                editingTrack = null
                saveMoods(track, before, selected)
            }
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
            sheetGestures = true,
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


@Composable
internal fun AssignMoodDialog(
    songTitle: String,
    initial: Set<String>,
    onDismiss: () -> Unit,
    onSave: (Set<String>) -> Unit
) {
    var selected by remember(songTitle, initial) { mutableStateOf(initial) }
    SoundprintTab(
        title = "Assign mood",
        subtitle = "Choose one or more moods",
        context = SoundprintTabContext.LIBRARY,
        onDismissRequest = onDismiss,
        content = {
            Text(songTitle, fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface)
            Column(Modifier.padding(top = 10.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                for (choices in listOf(discoverMainMoods, discoverMoments)) {
                    if (choices == discoverMoments) {
                        Text("Moments", Modifier.padding(top = 8.dp), fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    choices.forEach { choice ->
                        val checked = choice.id in selected
                        SoundprintMomentRow(
                            title = choice.title,
                            description = "",
                            icon = discoverChoiceIcon(choice.id),
                            selected = checked,
                            multiSelect = true,
                            onClick = { selected = if (checked) selected - choice.id else selected + choice.id }
                        )
                    }
                }
            }
        },
        actions = listOf(
            SoundprintTabAction("Cancel", onDismiss),
            SoundprintTabAction(
                label = if (selected.isEmpty() && initial.isNotEmpty()) "Clear moods" else "Save",
                onClick = { onSave(selected) },
                enabled = selected != initial,
                style = SoundprintTabActionStyle.PRIMARY
            )
        )
    )
}

@Composable
private fun DiscoverHeader(onRadio: () -> Unit, onBlend: (() -> Unit)? = null) {
    Text("Discover", fontSize = 18.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.3).sp, color = MaterialTheme.colorScheme.onSurface)
    Text("Your library, in a different light", modifier = Modifier.padding(top = 2.dp), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    if (!BuildConfig.RADIO_BUILDER_ENABLED && onBlend == null) return
    Row(
        Modifier.fillMaxWidth().padding(top = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (BuildConfig.RADIO_BUILDER_ENABLED) {
            val station by SoundprintRadio.active.collectAsState()
            DiscoverAction(
                if (station != null) "My radio" else "Radio", SoundprintIcons.Waves,
                modifier = Modifier.weight(1f), onClick = onRadio
            )
        }
        if (onBlend != null) ProFeatureGate(modifier = Modifier.weight(1f), featureKey = "discover.vibe_blender") {
            DiscoverAction("Vibe Blender", SoundprintIcons.SlidersHorizontal, Modifier.fillMaxWidth(), pro = true, onClick = onBlend)
        }
    }
}

@Composable
private fun DiscoverScanSongs(
    libraryManager: MusicLibraryManager,
    scanner: ClapLibraryScanner,
    scan: ClapLibraryScanState,
    tracks: List<MusicTrack>,
    profiles: Map<String, ClapMoodProfile>
) {
    var scanSongsExpanded by remember { mutableStateOf(!scan.ready) }
    var searchOpen by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    val context = androidx.compose.ui.platform.LocalContext.current
    val discoverPrefs = remember(context) { context.getSharedPreferences("soundprint_clap_scan", Context.MODE_PRIVATE) }
    var assignments by remember(scanner) { mutableStateOf(scanner.priorities()) }
    DisposableEffect(discoverPrefs, scanner) {
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == ClapScanPriorities.KEY) assignments = scanner.priorities()
        }
        discoverPrefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { discoverPrefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    val listState = rememberLazyListState()
    var queueSongs by remember { mutableStateOf(emptyList<MusicTrack>()) }
    var searching by remember { mutableStateOf(false) }
    // Keep ranked search results stable when the worker completes a priority song.
    val phrase = query.trim()
    val order = if (phrase.isEmpty()) assignments else emptyList()
    val includeCompleted = searchOpen || scan.ready
    val knownProfiles = if (!includeCompleted) profiles else emptyMap()
    LaunchedEffect(tracks, phrase, order, knownProfiles, includeCompleted, scanSongsExpanded) {
        if (!scanSongsExpanded) return@LaunchedEffect
        searching = phrase.isNotEmpty()
        if (searching) delay(150)
        val snapshot = tracks
        queueSongs = withContext(Dispatchers.IO) {
            when {
                phrase.isNotEmpty() -> libraryManager.allSongs(phrase)
                includeCompleted -> orderClapTracks(snapshot, order) { it.id }
                else -> {
                    val waiting = snapshot.filterNot { it.id in knownProfiles }
                    orderClapTracks(waiting, order) { it.id }
                }
            }
        }
        // A keyed LazyColumn otherwise follows the former first item past newly promoted songs.
        if (phrase.isEmpty() && listState.firstVisibleItemIndex == 0 && listState.firstVisibleItemScrollOffset == 0) {
            listState.requestScrollToItem(0)
        }
        searching = false
    }
    val waitingCount = (scan.pending - if (scan.currentTrackId != null) 1 else 0).coerceAtLeast(0)
    Column(Modifier.fillMaxWidth().padding(bottom = 10.dp)) {
        Row(
            Modifier.fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .clickable {
                    scanSongsExpanded = !scanSongsExpanded
                    if (!scanSongsExpanded) {
                        searchOpen = false
                        query = ""
                    }
                }
                .padding(vertical = 9.dp, horizontal = 2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    if (searchOpen) "SONG SEARCH" else if (scan.ready) "SCANNED SONGS" else "SCAN QUEUE",
                    fontSize = 9.sp,
                    letterSpacing = 1.2.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    if (searching) "Searching…"
                    else if (searchOpen && queueSongs.size == 1) "1 song found"
                    else if (searchOpen) "${queueSongs.size} songs found"
                    else "${tracks.size} ${if (tracks.size == 1) "song" else "songs"} · $waitingCount waiting · ${scan.completed} scanned",
                    modifier = Modifier.padding(top = 3.dp),
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
            IconButton(onClick = {
                searchOpen = !searchOpen
                scanSongsExpanded = true
                if (!searchOpen) query = ""
            }) {
                SoundprintIcon(
                    if (searchOpen) SoundprintIcons.X else SoundprintIcons.Search,
                    if (searchOpen) "Close song search" else "Search songs",
                    Modifier.size(18.dp)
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
                AnimatedVisibility(visible = searchOpen) {
                    SoundprintSearchField(query, { query = it }, "Search songs, artists or albums", compact = true)
                }
                val (activeSong, songs) = remember(queueSongs, searching, scan.currentTrackId) {
                    splitScanQueue(if (searching) emptyList() else queueSongs, scan.currentTrackId) { it.id }
                }
                LaunchedEffect(phrase, searchOpen) { listState.scrollToItem(0) }
                // Read only the viewport, even when the library contains thousands of tracks.
                var status by remember { mutableStateOf(emptyMap<String, String?>()) }
                LaunchedEffect(songs, scan.lastCompletedTrackId, scan.running) {
                    snapshotFlow { listState.layoutInfo.visibleItemsInfo.map { it.index } }
                        .collectLatest { indices ->
                            val visible = indices.mapNotNull { songs.getOrNull(it) }
                            val loaded = scanner.trackStatus(visible)
                            status = visible.associate { it.id to loaded[it.id] }
                        }
                }
                if (searchOpen && !searching && songs.isEmpty()) {
                    Text("No matching songs", Modifier.padding(vertical = 10.dp), fontSize = 12.sp)
                }
                val songRow: @Composable (MusicTrack, Modifier) -> Unit = { track, rowModifier ->
                    val isCurrent = scan.currentTrackId == track.id
                    val isComplete = !isCurrent && (status[track.id] == "" || track.id in profiles)
                    val failure = status[track.id]?.takeIf { !isCurrent && !isComplete && it.isNotEmpty() }
                    Row(
                        rowModifier.fillMaxWidth().heightIn(min = 48.dp),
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
                                    else -> track.artist.ifBlank { "Waiting to be scanned" }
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
                        if (isComplete || isCurrent) {
                            Text(
                                if (isComplete) "Done" else "Scanning",
                                fontSize = 9.sp, fontWeight = FontWeight.SemiBold,
                                color = if (isComplete) soundprintSuccessColor() else MaterialTheme.colorScheme.primary
                            )
                        } else if (track.id in status) {
                            val assigned = assignments.firstOrNull { it.id == track.id }?.priority
                            var open by remember { mutableStateOf(false) }
                            Box {
                                TextButton(onClick = { open = true }) {
                                    AnimatedContent(assigned, label = "Scan priority") { priority ->
                                        Text(priority?.label ?: "Priority", fontSize = 11.sp)
                                    }
                                    SoundprintDropdownArrow(open, Modifier.padding(start = 4.dp),
                                        description = "Analysis priority for ${track.title}")
                                }
                                SoundprintDropdownMenu(open, onDismissRequest = { open = false }, width = 160.dp) {
                                    ClapPriority.entries.forEach { priority ->
                                        SoundprintMenuItem(priority.label,
                                            icon = if (priority == assigned) SoundprintIcons.Check else null) {
                                            open = false
                                            scanner.setPriority(track.id, priority)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                Column(Modifier.fillMaxWidth().heightIn(max = 216.dp)) {
                    if (activeSong != null) songRow(activeSong, Modifier)
                    LazyColumn(Modifier.fillMaxWidth().containVerticalScroll(), state = listState) {
                        items(songs, key = { it.id }) { track ->
                            songRow(track, Modifier.animateItem(fadeOutSpec = null))
                        }
                    }
                }
            }
        }
    }
}
