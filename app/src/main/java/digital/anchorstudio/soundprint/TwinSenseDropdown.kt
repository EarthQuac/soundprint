package digital.anchorstudio.soundprint

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class TwinSenseScanController(
    context: android.content.Context,
    library: MusicLibraryManager,
    private val scope: CoroutineScope
) {
    internal val scanner = TwinSenseScanner(context.applicationContext, library)
    var result by mutableStateOf<TwinSenseScanResult?>(null)
        private set
    var progress by mutableStateOf(TwinSenseScanProgress(0, 0, "", 0, 0))
        private set
    var scanning by mutableStateOf(false)
        private set
    var advancedScanning by mutableStateOf(false)
        private set
    var error by mutableStateOf("")
        private set
    private var scanJob: Job? = null
    private var restored = false

    fun restore() {
        if (restored) return
        restored = true
        scope.launch { result = scanner.loadSavedResults() }
    }

    fun clearError() { error = "" }

    fun updateResult(updated: TwinSenseScanResult) { result = updated }

    fun cancelForEntitlementLoss() {
        if (advancedScanning) scanJob?.cancel()
    }

    fun startScan(advanced: Boolean, totalTracks: Int) {
        if (scanning || totalTracks < 2) return
        // Enforce entitlement at the controller boundary too; UI locking alone is not an access check.
        if (advanced && !SoundprintProGate.hasVerifiedProAccess()) {
            SoundprintProGate.require("TwinSense Advanced Scan")
            return
        }
        error = ""
        scanning = true
        advancedScanning = advanced
        progress = TwinSenseScanProgress(0, totalTracks, "", 0, 0)
        scanJob = scope.launch {
            try {
                result = scanner.scan(advanced = advanced) { progress = it }
                val failed = result?.failed ?: 0
                if (failed > 0) error = "$failed tracks could not be read or analyzed. Available tracks were still compared."
            } catch (cancel: CancellationException) {
                error = "Scan cancelled. Completed fingerprints remain saved for the next scan."
            } catch (failure: Exception) {
                error = failure.message ?: "TwinSense could not complete this scan."
            } finally {
                scanning = false
                advancedScanning = false
                scanJob = null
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
    val scope = rememberCoroutineScope()
    val scanner = controller.scanner
    var expanded by remember { mutableStateOf(false) }
    var songsCount by remember { mutableIntStateOf(0) }
    val result = controller.result
    val progress = controller.progress
    val scanning = controller.scanning
    val advancedScanning = controller.advancedScanning
    var cleaning by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var pendingRemoval by remember { mutableStateOf<MusicTrack?>(null) }
    var confirmCleanup by remember { mutableStateOf(false) }

    suspend fun refresh() {
        songsCount = withContext(Dispatchers.IO) { library.allSongs().size }
        onLibraryChanged()
    }

    LaunchedEffect(library) {
        runCatching { refresh() }.onFailure { error = it.message ?: "Could not load your music library." }
        controller.restore()
    }
    LaunchedEffect(pro.entitled, SoundprintProGate.isResolved) {
        if (advancedScanning && !pro.entitled) controller.cancelForEntitlementLoss()
        // Re-check a signed-in account when this surface is opened so an external Pro
        // purchase cannot leave this screen showing stale Free-tier badge/lock state.
        if (!pro.entitled && SoundprintProGate.isResolved && SoundprintProAccess.hasSession()) {
            runCatching { SoundprintProAccess.refresh() }.onSuccess { status ->
                SoundprintProGate.updateEntitlement(status.hasPro, status.canWriteSoundprintArtworkToFile)
            }
        }
    }

    val matches = remember(result) { result?.groups?.flatMap { it.matches }.orEmpty() }
    val cleanupTracks = remember(result) { result?.let { TwinSenseCleanupPlanner.tracksToRemove(it) }.orEmpty() }

    fun startScan(advanced: Boolean) {
        if (scanning || songsCount < 2) return
        if (advanced && !pro.entitled) {
            SoundprintProGate.require("TwinSense Advanced Scan")
            return
        }
        controller.clearError()
        controller.startScan(advanced, songsCount)
    }

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Surface(
                modifier = Modifier.weight(1f).height(40.dp).clip(CircleShape).clickable { expanded = !expanded },
                shape = CircleShape,
                color = if (expanded) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface,
                border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.75f))
            ) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 13.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center) {
                    TwinSenseMark(Modifier.size(19.dp))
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
            Dialog(onDismissRequest = { expanded = false }) {
                Surface(
                    modifier = Modifier.fillMaxWidth().fillMaxHeight(0.92f),
                    shape = RoundedCornerShape(24.dp),
                    color = MaterialTheme.colorScheme.surface,
                    tonalElevation = 6.dp
                ) {
                    Column(
                        Modifier.fillMaxSize().verticalScroll(rememberScrollState())
                            .padding(horizontal = 18.dp, vertical = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text("TwinSense", fontSize = 20.sp, fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onSurface)
                                Text("Duplicate detection & library cleanup", fontSize = 12.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            IconButton(onClick = { expanded = false }) {
                                SoundprintIcon(SoundprintIcons.X, "Close TwinSense")
                            }
                        }
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        Text("Find duplicate tracks in your library", fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
                Text("Compare audio and track details, then review matches before cleaning up.",
                    fontSize = 12.sp, lineHeight = 17.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (songsCount < 2) {
                    Text("Add 2 or more songs to your library to use TwinSense.", fontSize = 11.sp,
                        lineHeight = 15.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (!pro.entitled) {
                        TwinSenseScanButton(
                            title = "Basic scan",
                            modifier = Modifier.weight(1f),
                            enabled = !scanning && songsCount >= 2,
                            onClick = { startScan(false) }
                        )
                    }
                    ProFeatureGate(
                        modifier = if (pro.entitled) Modifier.wrapContentWidth() else Modifier.weight(1f),
                        featureKey = "twinsense_advanced_scan",
                    ) {
                        TwinSenseScanButton(
                            title = "Advanced scan",
                            modifier = Modifier.fillMaxWidth(),
                            enabled = !scanning && songsCount >= 2,
                            proFeature = true,
                            onClick = {
                                if (pro.entitled) startScan(true)
                                else SoundprintProGate.require("TwinSense Advanced Scan")
                            }
                        )
                    }
                }
                if (scanning) {
                    LinearProgressIndicator(progress = { progress.percent / 100f },
                        Modifier.fillMaxWidth().height(3.dp), drawStopIndicator = {})
                    Text(if (advancedScanning) "Advanced analysis · ${progress.percent}%" else "Basic scan · ${progress.percent}%",
                        fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (advancedScanning && progress.currentTitle.isNotBlank()) Text(
                        progress.currentTitle, fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1, overflow = TextOverflow.Ellipsis
                    )
                }
                if (controller.error.isNotBlank()) Text(controller.error, fontSize = 11.sp, color = MaterialTheme.colorScheme.error)
                if (error.isNotBlank()) Text(error, fontSize = 11.sp, color = MaterialTheme.colorScheme.error)
                if (result != null && !scanning && matches.isEmpty()) {
                    Text("No duplicate tracks found.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (result != null && !scanning && matches.isNotEmpty()) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    Row(Modifier.fillMaxWidth().padding(vertical = 5.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Column(Modifier.weight(1f)) {
                            val duplicates = matches.count { it.kind != TwinSenseMatchKind.ALTERNATIVE && !it.versionWarning }
                            Text("TwinSense findings", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                            Text("$duplicates possible duplicates · ${matches.size - duplicates} possible alternatives",
                                fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Button(
                            onClick = { confirmCleanup = true },
                            enabled = cleanupTracks.isNotEmpty() && !cleaning && !scanning,
                            contentPadding = PaddingValues(horizontal = 13.dp, vertical = 0.dp),
                            modifier = Modifier.height(38.dp),
                            shape = CircleShape
                        ) {
                            Text(
                                when {
                                    cleaning -> "Cleaning…"
                                    cleanupTracks.isNotEmpty() -> "Smart Cleanup · ${cleanupTracks.size}"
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
                        matches.forEachIndexed { index, match ->
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Text("MATCH ${index + 1}", fontSize = 9.sp, letterSpacing = 1.sp,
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
                            TwinSenseDropdownMatch(match) { pendingRemoval = it }
                        }
                    }
                }
                    }
                }
            }
        }
    }

    pendingRemoval?.let { track ->
        SoundprintConfirmationDialog(
            action = SoundprintConfirmationAction.MOVE_TRACK_TO_RECYCLE_BIN,
            itemName = track.title,
            context = SoundprintTabContext.LIBRARY,
            onDismiss = { pendingRemoval = null },
            onConfirm = {
                pendingRemoval = null
                scope.launch {
                    val previousResult = result
                    val moved = runCatching { withContext(Dispatchers.IO) {
                        library.moveToRecycleBin(track.id, "TwinSense duplicate review")
                    } }
                    if (moved.isSuccess) {
                        previousResult?.let {
                            val updated = scanner.withoutTracks(it, setOf(track.id))
                            controller.updateResult(updated)
                            scanner.saveResult(updated)
                        }
                        SoundprintNotificationCenter.successWithAction("Moved to Recycle Bin", "Undo") {
                            scope.launch {
                                runCatching { withContext(Dispatchers.IO) { library.restoreFromRecycleBin(track.id) } }
                                    .onSuccess {
                                        previousResult?.let { controller.updateResult(it); scanner.saveResult(it) }
                                        refresh()
                                        SoundprintNotificationCenter.success("Song restored")
                                    }
                                    .onFailure { SoundprintNotificationCenter.error("Undo failed", it.message ?: "Could not restore the song.") }
                            }
                        }
                    } else error = moved.exceptionOrNull()?.message ?: "The track could not be moved."
                    refresh()
                }
            }
        )
    }

    if (confirmCleanup) {
        SoundprintConfirmationDialog(
            action = SoundprintConfirmationAction.TWIN_SENSE_CLEANUP,
            itemCount = cleanupTracks.size,
            context = SoundprintTabContext.LIBRARY,
            onDismiss = { confirmCleanup = false },
            confirmEnabled = !cleaning,
            busy = cleaning,
            busyLabel = "Cleaning…",
            onConfirm = {
                confirmCleanup = false
                if (cleaning) return@SoundprintConfirmationDialog
                cleaning = true
                scope.launch {
                    val previousResult = result
                    val moved = mutableSetOf<String>()
                    val failed = mutableSetOf<String>()
                    withContext(Dispatchers.IO) {
                        cleanupTracks.forEach { track ->
                            runCatching { library.moveToRecycleBin(track.id, "TwinSense Smart Cleanup") }
                                .onSuccess { moved += track.id }.onFailure { failed += track.id }
                        }
                    }
                    previousResult?.let {
                        val updated = scanner.withoutTracks(it, moved)
                        controller.updateResult(updated)
                        scanner.saveResult(updated)
                    }
                    if (moved.isNotEmpty()) {
                        val restoredIds = moved.toSet()
                        SoundprintNotificationCenter.successWithAction(
                            "${moved.size} songs moved to Recycle Bin" + if (failed.isNotEmpty()) " · ${failed.size} skipped" else "",
                            "Undo"
                        ) {
                            scope.launch {
                                val restored = mutableSetOf<String>()
                                val restoreFailed = mutableSetOf<String>()
                                restoredIds.forEach { id ->
                                    runCatching { withContext(Dispatchers.IO) { library.restoreFromRecycleBin(id) } }
                                        .onSuccess { restored += id }.onFailure { restoreFailed += id }
                                }
                                if (restoreFailed.isEmpty()) {
                                    previousResult?.let { controller.updateResult(it); scanner.saveResult(it) }
                                    refresh()
                                    SoundprintNotificationCenter.success("${restored.size} songs restored")
                                } else {
                                    refresh()
                                    SoundprintNotificationCenter.error("Undo incomplete", "${restored.size} restored · ${restoreFailed.size} could not be restored")
                                }
                            }
                        }
                    }
                    if (failed.isNotEmpty()) error = "${failed.size} duplicate tracks could not be moved and remain in your library."
                    cleaning = false
                    refresh()
                }
            }
        )
    }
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
private fun TwinSenseDropdownMatch(match: TwinSenseMatch, onRemove: (MusicTrack) -> Unit) {
    var reasonsExpanded by remember(match.first.id, match.second.id) { mutableStateOf(false) }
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
        if (match.reasons.isNotEmpty()) {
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
            if (track.isFavorite) {
                SoundprintFavoriteIcon(filled = true, modifier = Modifier.size(14.dp), tint = MaterialTheme.colorScheme.primary)
            }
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
