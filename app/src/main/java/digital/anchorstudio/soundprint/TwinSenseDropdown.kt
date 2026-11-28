package digital.anchorstudio.soundprint

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun TwinSenseDropdown(library: MusicLibraryManager, onLibraryChanged: () -> Unit) {
    val context = LocalContext.current
    val pro = LocalSoundprintProUiAccess.current
    val scope = rememberCoroutineScope()
    val scanner = remember(context, library) { TwinSenseScanner(context.applicationContext, library) }
    var expanded by remember { mutableStateOf(false) }
    var songsCount by remember { mutableIntStateOf(0) }
    var result by remember { mutableStateOf<TwinSenseScanResult?>(null) }
    var progress by remember { mutableStateOf(TwinSenseScanProgress(0, 0, "", 0, 0)) }
    var scanning by remember { mutableStateOf(false) }
    var advancedScanning by remember { mutableStateOf(false) }
    var cleaning by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var scanJob by remember { mutableStateOf<Job?>(null) }
    var pendingRemoval by remember { mutableStateOf<MusicTrack?>(null) }
    var confirmCleanup by remember { mutableStateOf(false) }

    suspend fun refresh() {
        songsCount = withContext(Dispatchers.IO) { library.allSongs().size }
        onLibraryChanged()
    }

    LaunchedEffect(library) {
        runCatching { refresh() }.onFailure { error = it.message ?: "Could not load your music library." }
        result = scanner.loadSavedResults()
    }
    LaunchedEffect(pro.entitled) {
        if (advancedScanning && !pro.entitled) scanJob?.cancel()
    }

    val matches = remember(result) { result?.groups?.flatMap { it.matches }.orEmpty() }
    val cleanupTracks = remember(result) { result?.let { TwinSenseCleanupPlanner.tracksToRemove(it) }.orEmpty() }

    fun startScan(advanced: Boolean) {
        if (scanning || songsCount < 2) return
        if (advanced && !pro.entitled) {
            SoundprintProGate.require("TwinSense Advanced Scan")
            return
        }
        error = ""
        scanning = true
        advancedScanning = advanced
        progress = TwinSenseScanProgress(0, songsCount, "", 0, 0)
        scanJob = scope.launch {
            try {
                result = scanner.scan(advanced = advanced) { progress = it }
                val failed = result?.failed ?: 0
                if (failed > 0) error = "$failed tracks could not be read or analyzed. Available tracks were still compared."
                refresh()
            } catch (cancel: CancellationException) {
                error = "Scan cancelled. Completed fingerprints remain saved for the next scan."
            } catch (e: Exception) {
                error = e.message ?: "TwinSense could not complete this scan."
            } finally {
                scanning = false
                advancedScanning = false
                scanJob = null
            }
        }
    }

    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp))
            .background(MaterialTheme.colorScheme.surface)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.75f), RoundedCornerShape(18.dp))
    ) {
        Row(
            Modifier.fillMaxWidth().clickable { expanded = !expanded }.padding(horizontal = 13.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            TwinSenseMark(Modifier.size(28.dp))
            Spacer(Modifier.width(10.dp))
            Text("Find duplicate tracks in your library", Modifier.weight(1f), fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
            SoundprintIcon(if (expanded) SoundprintIcons.ChevronUp else SoundprintIcons.ChevronDown,
                if (expanded) "Collapse TwinSense" else "Expand TwinSense", Modifier.size(18.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }

        if (expanded) {
            Column(Modifier.fillMaxWidth().padding(start = 11.dp, end = 11.dp, bottom = 11.dp),
                verticalArrangement = Arrangement.spacedBy(9.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                    if (!pro.entitled) {
                        TwinSenseScanButton(
                            title = "Basic scan",
                            modifier = Modifier.weight(1f),
                            available = !scanning && songsCount >= 2,
                            locked = false,
                            onClick = { startScan(false) }
                        )
                    }
                    TwinSenseScanButton(
                        title = "Advanced scan",
                        modifier = Modifier.weight(1f),
                        available = !scanning && songsCount >= 2 && pro.entitled,
                        locked = !pro.entitled,
                        onClick = {
                            if (pro.entitled) startScan(true)
                            else SoundprintProGate.require("TwinSense Advanced Scan")
                        }
                    )
                }
                if (scanning) {
                    LinearProgressIndicator(progress = { progress.percent / 100f },
                        Modifier.fillMaxWidth().height(4.dp))
                    Text(if (advancedScanning) "Analysing ${progress.percent}%" else "Scanning ${progress.percent}%",
                        fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (error.isNotBlank()) Text(error, fontSize = 12.sp, color = MaterialTheme.colorScheme.error)
                if (result != null && !scanning && matches.isEmpty()) {
                    Text("No duplicate tracks found.", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (result != null && !scanning && matches.isNotEmpty()) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    Row(Modifier.fillMaxWidth().padding(vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Column(Modifier.weight(1f)) {
                            val duplicates = matches.count { it.kind != TwinSenseMatchKind.ALTERNATIVE && !it.versionWarning }
                            Text("TwinSense findings", fontSize = 13.sp, fontWeight = FontWeight.Medium)
                            Text("$duplicates possible duplicates · ${matches.size - duplicates} possible alternatives",
                                fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (cleanupTracks.isNotEmpty()) {
                            Button(onClick = { confirmCleanup = true }, enabled = !cleaning && !scanning,
                                contentPadding = PaddingValues(horizontal = 9.dp, vertical = 0.dp),
                                modifier = Modifier.height(34.dp), shape = RoundedCornerShape(9.dp)) {
                                Text(if (cleaning) "Cleaning…" else "Smart Cleanup · ${cleanupTracks.size}", fontSize = 10.sp)
                            }
                        }
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    Column(
                        Modifier.fillMaxWidth().heightIn(max = 320.dp).verticalScroll(rememberScrollState())
                    ) {
                        matches.forEach { match ->
                            TwinSenseDropdownMatch(match) { pendingRemoval = it }
                        }
                    }
                }
            }
        }
    }

    pendingRemoval?.let { track ->
        AlertDialog(
            onDismissRequest = { pendingRemoval = null },
            title = { Text("Move this track to Recycle Bin?") },
            text = { Text("${track.title} will leave your library but can be restored for 30 days. The original file will remain untouched.") },
            confirmButton = {
                TextButton(onClick = {
                    pendingRemoval = null
                    scope.launch {
                        val moved = runCatching { withContext(Dispatchers.IO) {
                            library.moveToRecycleBin(track.id, "TwinSense duplicate review")
                        } }
                        if (moved.isSuccess) result?.let {
                            val updated = scanner.withoutTracks(it, setOf(track.id))
                            result = updated
                            scanner.saveResult(updated)
                        } else error = moved.exceptionOrNull()?.message ?: "The track could not be moved."
                        refresh()
                    }
                }) { Text("Move to Recycle Bin", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { pendingRemoval = null }) { Text("Cancel") } }
        )
    }

    if (confirmCleanup) {
        AlertDialog(
            onDismissRequest = { confirmCleanup = false },
            title = { Text("Run Smart Cleanup?") },
            text = { Text("Move ${cleanupTracks.size} likely duplicate tracks to Recycle Bin? TwinSense keeps the best-quality original. Possible alternatives and duration-mismatched versions are never auto-removed. Original audio files are never deleted.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmCleanup = false
                    if (cleaning) return@TextButton
                    cleaning = true
                    scope.launch {
                        val moved = mutableSetOf<String>()
                        val failed = mutableSetOf<String>()
                        withContext(Dispatchers.IO) {
                            cleanupTracks.forEach { track ->
                                runCatching { library.moveToRecycleBin(track.id, "TwinSense Smart Cleanup") }
                                    .onSuccess { moved += track.id }.onFailure { failed += track.id }
                            }
                        }
                        result?.let {
                            val updated = scanner.withoutTracks(it, moved)
                            result = updated
                            scanner.saveResult(updated)
                        }
                        if (failed.isNotEmpty()) error = "${failed.size} duplicate tracks could not be moved and remain in your library."
                        cleaning = false
                        refresh()
                    }
                }) { Text("Clean up duplicates", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirmCleanup = false }) { Text("Cancel") } }
        )
    }
}

@Composable
private fun TwinSenseScanButton(
    title: String,
    modifier: Modifier = Modifier,
    available: Boolean,
    locked: Boolean,
    onClick: () -> Unit
) {
    val palette = LocalSoundprintThemeTokens.current
    val darkTheme = LocalSoundprintDarkTheme.current
    val active = available && !locked
    val container = if (active) palette.primary else MaterialTheme.colorScheme.surfaceVariant
    val content = if (active) palette.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant
    val shape = RoundedCornerShape(14.dp)

    Surface(
        modifier = modifier
            .heightIn(min = 58.dp)
            .clip(shape)
            .then(
                if (available || locked) Modifier.clickable(onClick = onClick)
                else Modifier
            ),
        shape = shape,
        color = container,
        contentColor = content,
        border = androidx.compose.foundation.BorderStroke(
            1.dp,
            if (active) palette.primary else MaterialTheme.colorScheme.outlineVariant
        )
    ) {
        Box(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 12.dp),
            contentAlignment = Alignment.Center
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    title,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = content,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (locked) {
                    Text("PRO", fontSize = 9.sp, fontWeight = FontWeight.Bold,
                        letterSpacing = 1.sp, color = content.copy(alpha = 0.78f))
                } else if (!available && !darkTheme) {
                    Text("Unavailable", fontSize = 9.sp, color = content.copy(alpha = 0.78f))
                }
            }
        }
    }
}

@Composable
private fun TwinSenseDropdownMatch(match: TwinSenseMatch, onRemove: (MusicTrack) -> Unit) {
    var reasonsExpanded by remember(match.first.id, match.second.id) { mutableStateOf(true) }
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
private fun TwinSenseArtwork(advanced: Boolean, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    val primary = scheme.primary
    val secondary = scheme.secondary
    val accent = scheme.tertiary
    val base = scheme.surface
    val panel = scheme.surfaceVariant
    Box(
        modifier.background(
            Brush.linearGradient(
                if (advanced) listOf(base, primary.copy(alpha = 0.22f), panel)
                else listOf(base, secondary.copy(alpha = 0.16f), panel)
            )
        )
    ) {
        androidx.compose.foundation.Canvas(Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            val unit = minOf(w, h)
            val cx = w * 0.5f
            val cy = h * 0.49f
            val ink = scheme.onSurface

            drawCircle(primary.copy(alpha = 0.08f), radius = unit * 0.43f, center = Offset(cx, cy))
            drawCircle((if (advanced) accent else primary).copy(alpha = 0.13f), radius = unit * 0.34f, center = Offset(cx, cy))
            drawCircle(ink.copy(alpha = 0.12f), radius = unit * 0.29f, center = Offset(cx, cy),
                style = Stroke(width = unit * 0.006f))
            drawCircle((if (advanced) accent else primary).copy(alpha = 0.32f), radius = unit * 0.22f, center = Offset(cx, cy),
                style = Stroke(width = unit * 0.009f))

            for (i in 0 until 4) {
                val angle = Math.PI * (i * 0.5 - 0.25)
                val radius = unit * 0.39f
                drawCircle(accent.copy(alpha = 0.55f), radius = unit * 0.012f,
                    center = Offset(cx + kotlin.math.cos(angle).toFloat() * radius, cy + kotlin.math.sin(angle).toFloat() * radius))
            }

            if (advanced) {
                drawCircle(secondary.copy(alpha = 0.55f), radius = unit * 0.16f,
                    center = Offset(cx - unit * 0.10f, cy + unit * 0.015f), style = Stroke(unit * 0.012f))
                drawCircle(accent.copy(alpha = 0.65f), radius = unit * 0.16f,
                    center = Offset(cx + unit * 0.10f, cy - unit * 0.015f), style = Stroke(unit * 0.012f))
                for (i in 0 until 19) {
                    val t = i / 18f
                    val x = w * (0.19f + t * 0.62f)
                    val envelope = 0.22f + 0.78f * kotlin.math.sin(Math.PI * t).toFloat()
                    val wave = (0.20f + 0.80f * kotlin.math.abs(kotlin.math.sin(i * 1.17))).toFloat()
                    val barH = unit * 0.20f * envelope * wave
                    drawLine(if (i % 3 == 0) accent.copy(alpha = 0.92f) else primary.copy(alpha = 0.86f),
                        Offset(x, cy - barH * 0.5f), Offset(x, cy + barH * 0.5f),
                        strokeWidth = unit * 0.012f, cap = androidx.compose.ui.graphics.StrokeCap.Round)
                }
                val star = Path().apply {
                    moveTo(cx, cy - unit * 0.105f)
                    lineTo(cx + unit * 0.025f, cy - unit * 0.025f)
                    lineTo(cx + unit * 0.105f, cy)
                    lineTo(cx + unit * 0.025f, cy + unit * 0.025f)
                    lineTo(cx, cy + unit * 0.105f)
                    lineTo(cx - unit * 0.025f, cy + unit * 0.025f)
                    lineTo(cx - unit * 0.105f, cy)
                    lineTo(cx - unit * 0.025f, cy - unit * 0.025f)
                    close()
                }
                drawPath(star, accent.copy(alpha = 0.92f))
                drawCircle(base.copy(alpha = 0.96f), radius = unit * 0.026f, center = Offset(cx, cy))
            } else {
                for (i in 0 until 17) {
                    val t = i / 16f
                    val x = w * (0.18f + t * 0.64f)
                    val envelope = 0.18f + 0.82f * kotlin.math.sin(Math.PI * t).toFloat()
                    val wave = (0.24f + 0.76f * kotlin.math.abs(kotlin.math.sin(i * 0.92 + 0.4))).toFloat()
                    val barH = unit * 0.28f * envelope * wave
                    drawLine(if (i % 4 == 0) accent.copy(alpha = 0.95f) else primary.copy(alpha = 0.90f),
                        Offset(x, cy - barH * 0.5f), Offset(x, cy + barH * 0.5f),
                        strokeWidth = unit * 0.015f, cap = androidx.compose.ui.graphics.StrokeCap.Round)
                }
                drawCircle(base.copy(alpha = 0.92f), radius = unit * 0.055f, center = Offset(cx, cy))
                drawCircle(secondary.copy(alpha = 0.95f), radius = unit * 0.032f, center = Offset(cx, cy))
            }

            for (i in 0 until 9) {
                val tickH = unit * (0.018f + (i % 3) * 0.008f)
                drawRoundRect(ink.copy(alpha = 0.18f),
                    topLeft = Offset(w * (0.34f + i * 0.04f), h * 0.83f - tickH * 0.5f),
                    size = Size(unit * 0.012f, tickH), cornerRadius = CornerRadius(unit * 0.01f))
            }
        }
    }
}


@Composable
private fun TwinSenseMark(modifier: Modifier = Modifier) {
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
