package digital.anchorstudio.soundprint

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.workDataOf
import java.util.UUID
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.combine
import androidx.compose.ui.res.stringResource
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class TwinSenseScanController(
    context: android.content.Context,
    library: MusicLibraryManager,
    private val scope: CoroutineScope
) {
    private val scanner = TwinSenseScanner(context.applicationContext, library)
    var result by mutableStateOf<TwinSenseScanResult?>(null)
        private set
    var progress by mutableStateOf(TwinSenseScanProgress())
        private set
    var scanning by mutableStateOf(false)
        private set
    var advancedScanning by mutableStateOf(false)
        private set
    var error by mutableStateOf("")
        private set
    private val app = context.applicationContext
    private val manager = WorkManager.getInstance(app)
    private val completion = TwinSenseScanCompletion(app)
    private val settings = app.getSharedPreferences(TwinSenseScanWork.NAME, android.content.Context.MODE_PRIVATE)
    private val checkpoint = ScanCheckpoint(app, TwinSenseScanWork.NAME)
    private var session = settings.getString("paused_session", null)
    private var chargingOnly = settings.getBoolean("paused_charging", false)
    var paused by mutableStateOf(session != null)
        private set

    suspend fun preview(advanced: Boolean): ScanPreview? {
        if (advanced && !SoundprintProGate.hasVerifiedProAccess()) return null
        return runCatchingSuspend { scanner.preview(advanced) }.getOrNull()
    }

    var completedScanId by mutableStateOf<UUID?>(null)
        private set
    private var activeId: UUID? = null
    var resultsRequested by mutableStateOf(false)
    var cleaning by mutableStateOf(false)
        private set
    var loading by mutableStateOf(false)
        private set

    init {
        // Reattach after navigation or process recreation. Never replay terminal notifications here.
        scope.launch {
            if (paused) {
                val saved = checkpoint.restore(requireNotNull(session))
                progress = TwinSenseScanWork.decode(saved).copy(
                    advanced = settings.getBoolean("paused_advanced", false),
                    scanTotal = settings.getInt("paused_total", 0),
                    timing = ScanProgressTime(ScanCondition.PAUSED))
                advancedScanning = progress.advanced
                scanning = true
            }
            manager.getWorkInfosForUniqueWorkFlow(TwinSenseScanWork.NAME)
                .combine(scanPowerFlow(app)) { jobs, power -> jobs to power.plugged }
                .collect { (jobs, plugged) ->
                val active = jobs.firstOrNull { !it.state.isFinished }
                if (active != null) {
                    if (paused) {
                        manager.cancelWorkById(active.id)
                        return@collect
                    }
                    completedScanId = null
                    scanning = true
                    activeId = active.id
                    advancedScanning = TwinSenseScanWork.ADVANCED in active.tags
                    val key = active.tags.firstOrNull { it.startsWith(TwinSenseScanWork.SESSION_TAG) }
                        ?.removePrefix(TwinSenseScanWork.SESSION_TAG) ?: active.id.toString()
                    session = key
                    chargingOnly = TwinSenseScanWork.CHARGING in active.tags
                    val live = active.state == WorkInfo.State.RUNNING && active.progress.keyValueMap.isNotEmpty()
                    val data = if (live) active.progress else checkpoint.restore(key)
                    val saved = if (data.keyValueMap.isNotEmpty()) TwinSenseScanWork.decode(data)
                        else progress.copy(advanced = advancedScanning)
                    progress = when {
                        chargingOnly && !plugged -> saved.copy(timing = ScanProgressTime(ScanCondition.CHARGE))
                        live -> saved
                        saved.timing.condition.waiting && saved.timing.condition != ScanCondition.CHARGE -> saved
                        else -> saved.copy(timing = ScanProgressTime(ScanCondition.QUEUED))
                    }
                    return@collect
                }
                // Include a scan completed while the app was gone, without replaying its toast.
                completedScanId = jobs.firstOrNull { completion.pending(it.id, it.state) }?.id
                val terminal = jobs.firstOrNull { it.id == activeId } ?: return@collect
                activeId = null
                if (terminal.state == WorkInfo.State.CANCELLED && paused) return@collect
                clearPause()
                scanning = false
                advancedScanning = false
                when (terminal.state) {
                    WorkInfo.State.SUCCEEDED -> {
                        progress = TwinSenseScanWork.decode(terminal.outputData)
                        error = if (progress.failed > 0) "${progress.failed} tracks could not be analyzed." else ""
                        restore(0L)
                    }
                    WorkInfo.State.CANCELLED -> {
                        progress = TwinSenseScanProgress()
                        error = "Scan cancelled. Completed fingerprints remain saved for the next scan."
                    }
                    else -> {
                        progress = TwinSenseScanProgress()
                        error = terminal.outputData.getString(TwinSenseScanWork.ERROR) ?: "TwinSense could not finish this scan."
                    }
                }
            }
        }
    }

    fun acknowledgeCompletion(id: UUID? = null) {
        if (id != null && id != completedScanId) return
        completion.acknowledge(id)
        completedScanId = null
    }

    fun restore(offset: Long = result?.offset ?: 0L) {
        if (scanning || cleaning || loading) return
        loading = true
        scope.launch {
            try {
                result = scanner.loadSavedResults(offset)
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                error = "TwinSense could not load the saved scan. Your previous results remain stored."
                SoundprintNotificationCenter.error("Could not load TwinSense results")
            } finally {
                loading = false
            }
        }
    }

    fun change(single: String? = null, undo: String? = null, onChanged: () -> Unit) {
        if (cleaning || (undo == null && (scanning || loading || result == null))) return
        cleaning = true
        val previous = result
        scope.launch {
            try {
                val operation = scanner.change(previous, single, undo)
                val succeeded = operation.succeeded
                val failed = operation.failed
                if (undo != null) {
                    when {
                        failed > 0 -> SoundprintNotificationCenter.error("Undo incomplete", "$succeeded restored · $failed could not be restored")
                        succeeded > 0 -> SoundprintNotificationCenter.success(if (succeeded == 1) "Song restored" else "$succeeded songs restored")
                        else -> SoundprintNotificationCenter.info("These songs are no longer in the Recycle Bin.")
                    }
                } else if (succeeded > 0) {
                    val label = if (single != null) "Moved to Recycle Bin" else "$succeeded songs moved to Recycle Bin"
                    SoundprintNotificationCenter.successWithAction(label + if (failed > 0) " · $failed skipped" else "", "Undo") {
                        change(undo = operation.token, onChanged = onChanged)
                    }
                } else {
                    SoundprintNotificationCenter.error("No songs moved", "Refresh TwinSense and try again.")
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                SoundprintNotificationCenter.error("TwinSense could not complete this action", "Check the Recycle Bin for any songs already moved.")
            } finally {
                cleaning = false
                onChanged()
                restore()
            }
        }
    }

    fun clearError() { error = "" }

    private fun clearPause() {
        paused = false
        settings.edit().remove("paused_session").remove("paused_charging").remove("paused_advanced")
            .remove("paused_total").apply()
    }

    fun pause() {
        val key = session ?: return
        val id = activeId ?: return
        if (!scanning || paused || progress.comparisonFinished) return
        progress = progress.copy(timing = ScanProgressTime(ScanCondition.PAUSED))
        paused = true
        settings.edit().putString("paused_session", key).putBoolean("paused_charging", chargingOnly)
            .putBoolean("paused_advanced", advancedScanning).putInt("paused_total", progress.scanTotal).apply()
        checkpoint.save(key, TwinSenseScanWork.encode(progress))
        manager.cancelWorkById(id)
    }

    fun resume() {
        if (!paused) return
        startScan(advancedScanning, progress.scanTotal, chargingOnly, session)
    }

    fun cancel() {
        if (paused) {
            clearPause()
            activeId = null
            scanning = false
            advancedScanning = false
            progress = TwinSenseScanProgress()
            checkpoint.clear()
        }
        manager.cancelUniqueWork(TwinSenseScanWork.NAME)
    }

    fun cancelForEntitlementLoss() {
        if (advancedScanning) cancel()
    }

    fun startScan(advanced: Boolean, totalTracks: Int, requireCharging: Boolean = false, resume: String? = null) {
        if ((scanning && resume == null) || cleaning || loading || totalTracks < 2) return
        // Enforce entitlement at the controller boundary too; UI locking alone is not an access check.
        if (advanced && !SoundprintProGate.hasVerifiedProAccess()) {
            SoundprintProGate.require("TwinSense Advanced Scan")
            return
        }
        error = ""
        completedScanId = null
        scanning = true
        advancedScanning = advanced
        val key = resume ?: UUID.randomUUID().toString()
        session = key
        chargingOnly = requireCharging
        clearPause()
        progress = (if (resume == null) TwinSenseScanProgress(scanTotal = totalTracks, advanced = advanced) else progress)
            .copy(timing = ScanProgressTime(if (requireCharging) ScanCondition.CHARGE else ScanCondition.QUEUED))
        checkpoint.save(key, TwinSenseScanWork.encode(progress))
        val request = OneTimeWorkRequestBuilder<TwinSenseScanWorker>()
            .addTag(TwinSenseScanWork.SESSION_TAG + key)
            .setBackoffCriteria(androidx.work.BackoffPolicy.LINEAR, 30, java.util.concurrent.TimeUnit.SECONDS)
            .setConstraints(androidx.work.Constraints.Builder().setRequiresCharging(requireCharging).build())
            .setInputData(workDataOf(
                TwinSenseScanWork.SESSION to key,
                TwinSenseScanWork.CHARGING to requireCharging,
                TwinSenseScanWork.ADVANCED to advanced,
                TwinSenseScanWork.TOTAL to totalTracks,
                TwinSenseScanWork.ACCOUNT to if (advanced) SoundprintProGate.cachedAccountId else null
            ))
            .apply {
                if (advanced) addTag(TwinSenseScanWork.ADVANCED)
                if (requireCharging) addTag(TwinSenseScanWork.CHARGING)
            }
            .build()
        activeId = request.id
        SoundprintNotificationCenter.cancel(app, TwinSenseScanNotifications.RESULT_ID)
        val enqueue = manager.enqueueUniqueWork(TwinSenseScanWork.NAME,
            if (resume != null) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP, request)
        scope.launch {
            try {
                withContext(Dispatchers.IO) { enqueue.result.get() }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                if (activeId == request.id) {
                    activeId = null
                    scanning = false
                    advancedScanning = false
                    error = "TwinSense could not start this scan."
                    SoundprintNotificationCenter.error(error)
                }
            }
        }
    }
}

@Composable
internal fun TwinSenseDropdown(
    library: MusicLibraryManager,
    controller: TwinSenseScanController,
    onLibraryChanged: () -> Unit,
    onOpenRecycleBin: () -> Unit
) {
    val pro = LocalSoundprintProUiAccess.current
    var manuallyOpened by remember { mutableStateOf(false) }
    val expanded = manuallyOpened || controller.resultsRequested
    val completedScanId = controller.completedScanId.takeUnless { expanded || controller.scanning }
    // A tab already showing scan progress must not acknowledge the next result.
    LaunchedEffect(controller, expanded) {
        if (expanded) controller.acknowledgeCompletion()
    }
    if (completedScanId != null && LocalWindowInfo.current.isWindowFocused) {
        val lifecycle = LocalLifecycleOwner.current.lifecycle
        LaunchedEffect(controller, lifecycle, completedScanId) {
            lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                delay(7_000L)
                controller.acknowledgeCompletion(completedScanId)
            }
        }
    }
    fun closeResults() {
        manuallyOpened = false
        controller.resultsRequested = false
    }
    var songsCount by remember { mutableIntStateOf(0) }
    val result = controller.result
    val progress = controller.progress
    val scanning = controller.scanning
    val advancedScanning = controller.advancedScanning
    val cleaning = controller.cleaning
    val busy = scanning || cleaning || controller.loading
    var error by remember { mutableStateOf("") }
    var pendingRemoval by remember { mutableStateOf<MusicTrack?>(null) }
    var confirmCleanup by remember { mutableStateOf(false) }

    LaunchedEffect(library, expanded, cleaning, controller.resultsRequested) {
        if (!cleaning) {
            runCatchingSuspend { songsCount = withContext(Dispatchers.IO) { library.trackCount() } }
                .onFailure { error = "Could not load your music library." }
            if (controller.resultsRequested) controller.restore(0L)
            else if (expanded) controller.restore()
        }
    }
    LaunchedEffect(pro.entitled, SoundprintProGate.isResolved) {
        if (advancedScanning && SoundprintProGate.isResolved && !pro.entitled) controller.cancelForEntitlementLoss()
        // Re-check a signed-in account when this surface is opened so an external Pro
        // purchase cannot leave this screen showing stale Free-tier badge/lock state.
        if (!pro.entitled && SoundprintProGate.isResolved && SoundprintProAccess.hasSession()) {
            runCatchingSuspend { SoundprintProAccess.refresh() }.onSuccess { status ->
                SoundprintProGate.updateEntitlement(status)
            }
        }
    }

    val matches = remember(result) { result?.groups?.flatMap { it.matches }.orEmpty() }
    val cleanupCount = result?.cleanupCount ?: 0

    val revision by library.metadataRevision.collectAsState()
    var preview by remember(expanded, scanning, pro.entitled, revision) { mutableStateOf<ScanPreview?>(null) }
    var estimating by remember(expanded, scanning, pro.entitled, revision, songsCount) { mutableStateOf(true) }
    LaunchedEffect(expanded, scanning, songsCount, pro.entitled, revision) {
        if (expanded && !scanning && songsCount >= 2) {
            preview = controller.preview(pro.entitled)
            estimating = false
        }
    }
    fun startScan(advanced: Boolean, chargingOnly: Boolean = false) {
        if (busy || songsCount < 2) return
        if (advanced && !pro.entitled) {
            SoundprintProGate.require("TwinSense Advanced Scan")
            return
        }
        controller.clearError()
        controller.startScan(advanced, songsCount, chargingOnly)
    }

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Surface(
                modifier = Modifier.weight(1f).height(40.dp).clip(CircleShape)
                    .clickable { manuallyOpened = true }
                    .semantics { if (completedScanId != null) stateDescription = "Scan complete" },
                shape = CircleShape,
                color = if (expanded) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface,
                border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.75f))
            ) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 13.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center) {
                    if (completedScanId != null) SoundprintScanMark(completed = true)
                    else TwinSenseMark(Modifier.size(19.dp))
                    Spacer(Modifier.width(7.dp))
                    Text("TwinSense", fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
                        color = if (expanded) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface)
                    if (scanning) {
                        Spacer(Modifier.width(7.dp))
                        CircularProgressIndicator(Modifier.size(13.dp), strokeWidth = 1.7.dp)
                    }
                }
            }
            Surface(
                modifier = Modifier.weight(1f).height(40.dp).clip(CircleShape).clickable(onClick = onOpenRecycleBin),
                shape = CircleShape,
                color = MaterialTheme.colorScheme.surface,
                border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.75f))
            ) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 13.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center) {
                    SoundprintIcon(SoundprintIcons.Trash, null, Modifier.size(17.dp),
                        tint = MaterialTheme.colorScheme.onSurface)
                    Spacer(Modifier.width(7.dp))
                    Text("Recycle Bin", fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface)
                }
            }
        }

        if (expanded) {
            var showAdvancedHelp by remember(pro.entitled) { mutableStateOf(false) }
            SoundprintTab(
                context = SoundprintTabContext.LIBRARY,
                title = "TwinSense",
                subtitle = "Duplicate detection & library cleanup",
                onDismissRequest = { closeResults() },
                headerAction = if (pro.entitled) {
                    {
                        IconButton(onClick = { showAdvancedHelp = true }) {
                            SoundprintIcon(SoundprintIcons.CircleQuestionMark, "What Advanced scan checks",
                                Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
                        }
                    }
                } else null,
                actions = when {
                    scanning -> listOf(
                        if (controller.paused) SoundprintTabAction(stringResource(R.string.scan_resume), controller::resume)
                        else SoundprintTabAction(stringResource(R.string.scan_pause), controller::pause),
                        SoundprintTabAction("Cancel scan", controller::cancel)
                    )
                    result != null && result.matchCount > TwinSenseStore.PAGE_SIZE -> listOf(
                        SoundprintTabAction("Previous", { controller.restore(result.offset - TwinSenseStore.PAGE_SIZE) },
                            enabled = !busy && result.offset > 0),
                        SoundprintTabAction("Next", { controller.restore(result.offset + TwinSenseStore.PAGE_SIZE) },
                            enabled = !busy && result.offset + matches.size < result.matchCount)
                    )
                    else -> emptyList()
                },
                content = {
                    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        Text("Find duplicate tracks in your library", fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
                        Text("Compare audio and track details, then review matches before cleaning up.",
                            fontSize = 12.sp, lineHeight = 17.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (songsCount < 2) {
                            Text("Add 2 or more songs to your library to use TwinSense.", fontSize = 11.sp,
                                lineHeight = 15.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        val lengthy = preview?.lengthy == true
                        if (!scanning && songsCount >= 2 && !(lengthy && pro.entitled)) {
                            ScanForecast(preview, false, { startScan(pro.entitled, it) }, ::closeResults)
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            if (!pro.entitled && !lengthy) {
                                TwinSenseScanButton(
                                    title = "Basic scan",
                                    modifier = Modifier.weight(1f),
                                    enabled = !busy && !estimating && songsCount >= 2,
                                    onClick = { startScan(false) }
                                )
                            }
                            ProFeatureGate(
                                modifier = if (pro.entitled) Modifier.wrapContentWidth() else Modifier.weight(1f),
                                featureKey = "twinsense_advanced_scan",
                                openedFromNotification = controller.resultsRequested,
                            ) {
                                if (lengthy && pro.entitled) {
                                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                            ProFeatureBadge()
                                            Text("Advanced scan", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                                        }
                                        ScanForecast(preview, false, { startScan(true, it) }, ::closeResults)
                                    }
                                } else TwinSenseScanButton(
                                    title = "Advanced scan",
                                    modifier = Modifier.fillMaxWidth(),
                                    enabled = !busy && !estimating && songsCount >= 2,
                                    proFeature = true,
                                    onClick = {
                                        if (pro.entitled) startScan(true)
                                        else SoundprintProGate.require("TwinSense Advanced Scan")
                                    }
                                )
                            }
                        }
                        if (!busy && !estimating && songsCount >= 2 && preview?.lengthy != true) {
                            TextButton(onClick = { startScan(pro.entitled, true) }) { Text(stringResource(R.string.scan_charging)) }
                        }
                        if (scanning || progress.comparisonFinished) {
                            TwinSenseScanProgressCard(progress = progress)
                        }
                        if (controller.error.isNotBlank()) Text(controller.error, fontSize = 11.sp, color = MaterialTheme.colorScheme.error)
                        if (error.isNotBlank()) Text(error, fontSize = 11.sp, color = MaterialTheme.colorScheme.error)
                        if (controller.loading) SoundprintLinearProgressIndicator(Modifier.fillMaxWidth())
                        if (result != null && !busy && matches.isEmpty()) {
                            Text("No duplicate tracks found.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (result != null && !scanning && matches.isNotEmpty()) {
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            Row(Modifier.fillMaxWidth().padding(vertical = 5.dp), verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Column(Modifier.weight(1f)) {
                                    Text("TwinSense findings", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                                    Text("${result.duplicateLabel()} · ${result.alternativeLabel()}",
                                        fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                Button(
                                    onClick = { confirmCleanup = true },
                                    enabled = cleanupCount > 0 && !busy,
                                    contentPadding = PaddingValues(horizontal = 13.dp, vertical = 0.dp),
                                    modifier = Modifier.height(38.dp),
                                    shape = CircleShape
                                ) {
                                    Text(
                                        when {
                                            cleaning -> "Cleaning…"
                                            cleanupCount > 0 -> "Smart Cleanup · $cleanupCount"
                                            else -> "Smart Cleanup"
                                        },
                                        fontSize = 11.sp,
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                }
                            }
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            Column(Modifier.fillMaxWidth()) {
                                if (result.matchCount > TwinSenseStore.PAGE_SIZE) {
                                    Text("Matches ${result.offset + 1}–${result.offset + matches.size} of ${result.matchCount}",
                                        fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                matches.forEachIndexed { index, match ->
                                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                        Text("MATCH ${result.offset + index + 1}", fontSize = 9.sp, letterSpacing = 1.sp,
                                            fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                                        Spacer(Modifier.weight(1f))
                                        Text(
                                            when (match.kind) {
                                                TwinSenseMatchKind.EXACT_AUDIO -> "EXACT"
                                                TwinSenseMatchKind.ALTERNATIVE -> "ALTERNATIVE"
                                                else -> "REVIEW"
                                            },
                                            fontSize = 9.sp, fontWeight = FontWeight.Bold,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    TwinSenseDropdownMatch(match, showReasons = result.showReasonsFor(match)) {
                                        if (!busy) pendingRemoval = it
                                    }
                                }
                            }
                        }
                    }
                }
            )
            if (showAdvancedHelp) TwinSenseAdvancedHelp { showAdvancedHelp = false }
        }
    }

    pendingRemoval?.let { track ->
        SoundprintConfirmationDialog(
            action = SoundprintConfirmationAction.MOVE_TRACK_TO_RECYCLE_BIN,
            itemName = track.title,
            context = SoundprintTabContext.LIBRARY,
            onDismiss = { pendingRemoval = null },
            confirmEnabled = !busy,
            onConfirm = {
                pendingRemoval = null
                controller.change(single = track.id, onChanged = onLibraryChanged)
            }
        )
    }

    if (confirmCleanup) {
        SoundprintConfirmationDialog(
            action = SoundprintConfirmationAction.TWIN_SENSE_CLEANUP,
            itemCount = cleanupCount,
            context = SoundprintTabContext.LIBRARY,
            onDismiss = { confirmCleanup = false },
            confirmEnabled = !busy,
            busy = cleaning,
            busyLabel = "Cleaning…",
            onConfirm = {
                confirmCleanup = false
                controller.change(onChanged = onLibraryChanged)
            }
        )
    }
}

@Composable
private fun TwinSenseAdvancedHelp(onDismiss: () -> Unit) {
    SoundprintTab(
        context = SoundprintTabContext.LIBRARY,
        title = "What Advanced scan checks",
        onDismissRequest = onDismiss,
        content = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                for (item in listOf(
                    "Audio patterns from start to finish",
                    "Added, trimmed or changed intros",
                    "File signatures, format, bitrate and size",
                    "Title, artist, album, filename and duration"
                )) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("•", color = MaterialTheme.colorScheme.primary)
                        Text(item, fontSize = 13.sp, lineHeight = 18.sp, color = MaterialTheme.colorScheme.onSurface)
                    }
                }
                HorizontalDivider(Modifier.padding(vertical = 4.dp))
                Text("Same recording, different files", fontWeight = FontWeight.SemiBold, fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurface)
                Text("Adele – Hello.mp3 · 320 kbps\nAUD-20261230.m4a · 128 kbps",
                    fontSize = 12.sp, lineHeight = 19.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("TwinSense can match them by sound.", fontSize = 12.sp, color = MaterialTheme.colorScheme.primary)
            }
        }
    )
}

@Composable
private fun TwinSenseScanButton(
    title: String,
    modifier: Modifier = Modifier,
    enabled: Boolean,
    proFeature: Boolean = false,
    onClick: () -> Unit
) {
    val palette = LocalSoundprintThemeTokens.current
    val active = enabled
    val disabledContent = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f)
    val container = when {
        active -> palette.primary
        else -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)
    }
    val content = when {
        active -> palette.onPrimary
        else -> disabledContent
    }
    val shape = RoundedCornerShape(12.dp)

    Surface(
        modifier = modifier
             .height(38.dp)
            .clip(shape)
            .then(if (enabled) Modifier.clickable(onClick = onClick) else Modifier),
        shape = shape,
        color = container,
        contentColor = content,
        border = androidx.compose.foundation.BorderStroke(
            1.dp,
            if (active) palette.primary else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f)
        )
    ) {
        Box(
            Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
            contentAlignment = Alignment.Center
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    title,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = content,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (proFeature) ProFeatureBadge()
            }
        }
    }
}

@Composable
private fun TwinSenseDropdownMatch(match: TwinSenseMatch, showReasons: Boolean, onRemove: (MusicTrack) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(vertical = 11.dp)) {
        Row(Modifier.fillMaxWidth().padding(bottom = 9.dp),
            horizontalArrangement = Arrangement.spacedBy(9.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(when {
                match.kind == TwinSenseMatchKind.EXACT_AUDIO -> "Exact audio match"
                match.kind == TwinSenseMatchKind.ALTERNATIVE || match.versionWarning -> "Possible alternative"
                else -> "Possible duplicate"
            }, fontSize = 11.sp, fontWeight = FontWeight.Medium,
                color = if (match.kind == TwinSenseMatchKind.EXACT_AUDIO) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
            Text("${match.confidence}% confidence", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        TwinSenseComparedTrack(match.first, 0, onRemove)
        TwinSenseComparedTrack(match.second, 1, onRemove)
        if (showReasons) {
            var reasonsExpanded by remember(match.first.id, match.second.id) { mutableStateOf(false) }
            Text(if (reasonsExpanded) "Why TwinSense reached this conclusion · Hide" else "Why TwinSense reached this conclusion",
                Modifier.padding(top = 8.dp).clickable { reasonsExpanded = !reasonsExpanded },
                fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (reasonsExpanded) match.reasons.forEach {
                Text("• $it", Modifier.padding(start = 12.dp, top = 3.dp), fontSize = 10.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
}

@Composable
private fun TwinSenseComparedTrack(track: MusicTrack, index: Int, onRemove: (MusicTrack) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(34.dp).clip(RoundedCornerShape(7.dp)).background(MaterialTheme.colorScheme.surfaceVariant),
                contentAlignment = Alignment.Center) {
                SoundprintIcon(SoundprintIcons.Music2, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(15.dp))
            }
            Column(Modifier.weight(1f).padding(start = 10.dp)) {
                Text(track.title.ifBlank { "Unknown title" }, fontSize = 13.sp, fontWeight = FontWeight.Medium,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(track.artist.ifBlank { "Unknown artist" } + if (track.album.isNotBlank()) " · ${track.album}" else "",
                    fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1,
                    overflow = TextOverflow.Ellipsis)
            }
            SoundprintFavoriteIcon(filled = track.isFavorite, modifier = Modifier.size(14.dp), tint = MaterialTheme.colorScheme.primary, hideWhenEmpty = true)

        }
        Row(Modifier.padding(start = 44.dp, top = 6.dp), horizontalArrangement = Arrangement.spacedBy(9.dp)) {
            Text(formatTwinSenseDuration(track.durationMs / 1000.0), fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(if (track.sizeBytes > 0L) "${ "%.1f".format(track.sizeBytes / (1024.0 * 1024.0)) } MB" else "Size unknown",
                fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (track.bitrate > 0) Text("${track.bitrate / 1000} kbps", fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (track.sampleRate > 0) Text("${track.sampleRate} Hz", fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        TextButton(onClick = { onRemove(track) }, modifier = Modifier.padding(start = 32.dp).height(29.dp),
            contentPadding = PaddingValues(horizontal = 7.dp, vertical = 0.dp)) {
            SoundprintIcon(SoundprintIcons.Trash2, null, modifier = Modifier.size(13.dp))
            Spacer(Modifier.width(5.dp))
            Text("Remove ${if (index == 0) "first" else "second"} track", fontSize = 11.sp,
                color = MaterialTheme.colorScheme.error)
        }
    }
}


@Composable
internal fun TwinSenseMark(modifier: Modifier = Modifier) {
    val strokeColor = MaterialTheme.colorScheme.onSurface
    androidx.compose.foundation.Canvas(modifier.size(28.dp)) {
        val scale = size.minDimension / 24f
        val stroke = 2f * scale
        drawRoundRect(
            color = strokeColor,
            topLeft = Offset(3f * scale, 3f * scale),
            size = Size(18f * scale, 18f * scale),
            cornerRadius = CornerRadius(5f * scale),
            style = Stroke(width = stroke)
        )
        val bars = listOf(
            7.5f to 10f, 7.5f to 14f,
            10.2f to 7.5f, 10.2f to 16.5f,
            13.8f to 7.5f, 13.8f to 16.5f,
            16.5f to 10f, 16.5f to 14f
        )
        bars.chunked(2).forEach { pair ->
            val x = pair.first().first * scale
            drawLine(
                color = strokeColor,
                start = Offset(x, pair.first().second * scale),
                end = Offset(x, pair.last().second * scale),
                strokeWidth = stroke,
                cap = androidx.compose.ui.graphics.StrokeCap.Round
            )
        }
    }
}
