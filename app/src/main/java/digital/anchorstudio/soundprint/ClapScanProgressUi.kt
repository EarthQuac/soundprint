package digital.anchorstudio.soundprint

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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
    moduleRequired: Boolean = false
) {
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    if (moduleRequired && !state.running) {
        if (state.stage == "Error") Text(state.message, color = colors.error, fontSize = 12.sp)
        TextButton(onClick = { scanner.startScan(allowModelDownload = true, moduleOnly = true) }) {
            Text(if (state.stage == "Error") "Retry mood module download" else "Download mood module")
        }
        return
    }
    val permission = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO
        else Manifest.permission.READ_EXTERNAL_STORAGE
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) scanner.startScan(scanDevice = true)
        else SoundprintNotificationCenter.warning("Music access needed", "Allow music access or add files from your library.")
    }
    val needsDevice = !state.modelDownloadRequired && (state.total == 0 && state.stage != "Error" ||
        state.scanDevice && (state.canResume || state.stage == "Error"))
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
            val running = active && (state.running || autoStarting)
            val fraction = when (step) {
                ClapScanStep.LIBRARY -> state.libraryPercent?.div(100f)
                ClapScanStep.MODEL -> state.modelFraction
                ClapScanStep.ANALYSIS -> state.percent / 100f
                ClapScanStep.RESULTS -> null
            }
            val description = when {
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
                    when (step) {
                        ClapScanStep.LIBRARY -> when {
                            done -> "${state.total} local songs"
                            discover && running && !state.scanDevice -> "Preparing offline analysis"
                            else -> "Find local music"
                        }
                        ClapScanStep.MODEL -> if (running && fraction != null) {
                            "${state.stage} · ${state.modelPercent}%"
                        } else if (running) state.stage else "Prepare offline model"
                        ClapScanStep.ANALYSIS -> if (active || done) "Analyse songs · ${state.completed} of ${state.total}" else "Analyse songs"
                        ClapScanStep.RESULTS -> if (state.ready) "Mood results ready" else "Mood results"
                    },
                    fontSize = 13.sp, fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                    color = if (active || done) colors.onSurface else colors.onSurfaceVariant
                )
            }
            if (running && (step == ClapScanStep.MODEL || (discover && step == ClapScanStep.ANALYSIS))) {
                val bar = Modifier.fillMaxWidth().height(6.dp)
                if (fraction == null) LinearProgressIndicator(modifier = bar)
                else LinearProgressIndicator(progress = { fraction }, modifier = bar)
            }
        }
        val detail = when {
            autoStarting -> "Checking saved profiles…"
            state.modelDownloadRequired -> {
                val size = state.modelDownloadBytes?.let { " (${(it + 999_999) / 1_000_000} MB)" }.orEmpty()
                "Download CLAP2 once$size. Analysis runs offline."
            }
            state.running && state.currentTitle.isNotBlank() -> state.currentTitle
            state.ready && state.lastScanAt > 0L -> "Last scanned " +
                android.text.format.DateUtils.getRelativeTimeSpanString(state.lastScanAt)
            state.ready -> "Using saved mood profiles"
            error || state.canResume -> state.message
            state.running -> state.message
            state.total == 0 -> "Scan this device or add songs to your library."
            else -> "${state.pending} waiting · ${state.failed} failed"
        }
        if (detail.isNotBlank()) Text(detail, fontSize = 12.sp, maxLines = 3, overflow = TextOverflow.Ellipsis,
            color = if (error) colors.error else colors.onSurfaceVariant)
        if (!autoStarting) TextButton(
            modifier = Modifier.align(Alignment.End),
            onClick = {
                when {
                    state.running -> scanner.pause()
                    needsDevice && ContextCompat.checkSelfPermission(context, permission) != PackageManager.PERMISSION_GRANTED ->
                        launcher.launch(permission)
                    needsDevice -> scanner.startScan(scanDevice = true)
                    state.ready || (state.stage == "Paused" && !state.canResume && !state.modelDownloadRequired) ->
                        scanner.startScan()
                    else -> scanner.continueScan()
                }
            }
        ) {
            Text(when {
                state.running -> "Pause"
                state.modelDownloadRequired -> "Download and continue"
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
