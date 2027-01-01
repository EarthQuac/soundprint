package digital.anchorstudio.soundprint

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat

/** All entry points drive the same WorkManager request and observe its persisted stages. */
@Composable
internal fun ClapScanProgress(
    scanner: ClapLibraryScanner,
    state: ClapLibraryScanState,
    discover: Boolean = false,
    autoStarting: Boolean = false,
    onAddMusic: (() -> Unit)? = null
) {
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    var whenCharging by androidx.compose.runtime.saveable.rememberSaveable(state.running) {
        mutableStateOf(scanner.resumeWhenCharging())
    }
    var dismissed by remember(state.running, state.preview) { mutableStateOf(false) }
    val permission = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO
        else Manifest.permission.READ_EXTERNAL_STORAGE
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) scanner.startScan(scanDevice = true, chargingOnly = whenCharging)
        else SoundprintNotificationCenter.warning("Music access needed", "Allow music access or add files from your library.")
    }
    val addMusic = onAddMusic != null && state.total == 0 && !state.running
    val needsDevice = onAddMusic == null && ((state.total == 0 && state.stage != "Error") ||
        (state.scanDevice && (state.canResume || state.stage == "Error")))
    fun start(charging: Boolean) {
        whenCharging = charging
        when {
            addMusic -> onAddMusic?.invoke()
            needsDevice && ContextCompat.checkSelfPermission(context, permission) != PackageManager.PERMISSION_GRANTED ->
                launcher.launch(permission)
            needsDevice -> scanner.startScan(scanDevice = true, chargingOnly = charging)
            state.ready || (state.stage == "Paused" && !state.canResume) -> scanner.startScan(chargingOnly = charging)
            onAddMusic != null -> scanner.startScan(retryFailedOnly = state.retryOnContinue, chargingOnly = charging)
            else -> scanner.continueScan(charging)
        }
    }
    val current = state.visibleStep
    val error = state.stage == "Error" || state.stage == "Retry needed"
    Column(
        Modifier.fillMaxWidth().padding(vertical = 10.dp)
            .background(colors.surfaceVariant.copy(alpha = 0.34f), RoundedCornerShape(16.dp))
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(9.dp)
    ) {
        // Discover follows the current task inline. Settings and the player retain the guided view.
        val steps = if (discover) listOf(current) else ClapScanStep.entries
        steps.forEach { step ->
            val done = state.ready || step < current
            val active = !done && step == current
            val waiting = active && state.running && (state.waitingForCharge || state.timing.condition.waiting)
            val running = active && !waiting && (state.running || autoStarting)
            val fraction = when (step) {
                ClapScanStep.LIBRARY -> state.libraryPercent?.div(100f)
                ClapScanStep.MODEL -> state.modelFraction
                ClapScanStep.ANALYSIS -> state.percent / 100f
                ClapScanStep.RESULTS -> null
            }
            val description = when {
                waiting -> state.stage
                done -> "Complete"
                running -> fraction?.let { "${(it * 100).toInt()} percent" } ?: "In progress"
                active && error -> "Needs attention"
                active && state.canResume -> "Paused"
                active -> "Ready"
                else -> "Waiting"
            }
            Row(
                Modifier.fillMaxWidth().semantics(mergeDescendants = true) { stateDescription = description },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                SoundprintScanMark(done, running, fraction)
                Text(
                    if (waiting) state.stage else when (step) {
                        ClapScanStep.LIBRARY -> when {
                            done -> "${state.total} local songs"
                            discover && running && !state.scanDevice -> "Preparing offline analysis"
                            else -> "Find local music"
                        }
                        ClapScanStep.MODEL -> if (running && fraction != null) {
                            "${state.stage} · ${state.modelPercent}%"
                        } else if (running) state.stage else "Prepare mood scanner"
                        ClapScanStep.ANALYSIS -> if ((active && !state.running) || done) "Analyse songs · ${state.completed} of ${state.total}" else "Analyse songs"
                        ClapScanStep.RESULTS -> if (state.ready) "Mood results ready" else "Mood results"
                    },
                    fontSize = 13.sp, fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                    color = if (active || done) colors.onSurface else colors.onSurfaceVariant
                )
            }
            if (running && (step == ClapScanStep.MODEL || (discover && step == ClapScanStep.ANALYSIS))) {
                SoundprintLinearProgressIndicator(
                    modifier = Modifier.fillMaxWidth().height(6.dp),
                    progress = if (fraction == null) null else ({ fraction })
                )
            }
        }
        val detail = when {
            state.waitingForCharge -> state.message
            autoStarting -> "Checking saved profiles…"
            state.running && state.currentTitle.isNotBlank() -> state.currentTitle
            state.ready && state.lastScanAt > 0L -> "Last scanned " +
                android.text.format.DateUtils.getRelativeTimeSpanString(state.lastScanAt)
            state.ready -> "Using saved mood profiles"
            error || state.canResume -> state.message
            state.running && state.timing.condition.waiting -> ""
            state.running -> state.message
            addMusic -> "Add music to your library to discover songs by mood."
            state.total == 0 -> "Scan this device or add songs to your library."
            else -> "${state.pending} waiting · ${state.failed} failed"
        }
        if (detail.isNotBlank()) Text(detail, fontSize = 12.sp, maxLines = 3, overflow = TextOverflow.Ellipsis,
            color = if (error) colors.error else colors.onSurfaceVariant)
        val preview = state.preview
        val offer = !addMusic && !state.running && !autoStarting && !state.ready && !dismissed && (preview?.count ?: 0) > 0
        if (offer) {
            ScanForecast(preview, whenCharging, { whenCharging = it }, ::start) { dismissed = true }
        } else if (!addMusic && !state.running && !autoStarting && !dismissed) {
            ScanChargingCheckbox(whenCharging) { whenCharging = it }
        }
        if (state.running) {
            if (state.total > 0) Text(context.scanCounts(state.completed, state.total, state.percent),
                fontSize = 12.sp, color = colors.onSurfaceVariant)
            if (!state.waitingForCharge) LiveScanTiming(state.timing)
        }
        if (!autoStarting && !(offer && preview?.lengthy == true)) {
            SoundprintControlGroup(120.dp, 1) {
                TextButton(modifier = Modifier.weight(1f), onClick = {
                    if (state.running) scanner.pause(cancel = state.waitingForCharge)
                    else if (dismissed) dismissed = false
                    else start(whenCharging)
                }) {
                    Text(when {
                        state.waitingForCharge -> "Cancel"
                        state.running -> "Pause"
                        addMusic -> "Add music"
                        state.canResume -> "Resume"
                        needsDevice -> "Scan device"
                        state.ready -> "Rescan"
                        state.failed > 0 && state.pending == 0 -> "Retry ${state.failed} failed"
                        error -> "Try again"
                        else -> "Start Scan"
                    })
                }
            }
        }
    }
}
