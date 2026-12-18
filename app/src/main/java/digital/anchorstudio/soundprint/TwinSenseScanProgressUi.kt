package digital.anchorstudio.soundprint

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Shared TwinSense scan-progress surface.
 * Shows stable phase/count information instead of rapidly changing parallel-worker track titles.
 */
@Composable
internal fun TwinSenseScanProgressCard(
    progress: TwinSenseScanProgress,
    modifier: Modifier = Modifier
) {
    val percent = progress.percent.coerceIn(0, 100)
    val detail = when (progress.phase) {
        TwinSenseScanPhase.CHECKING_FILES ->
            "${progress.phaseCompleted} of ${progress.phaseTotal} tracks checked"
        TwinSenseScanPhase.ANALYZING_AUDIO ->
            "${progress.phaseCompleted} of ${progress.phaseTotal} audio candidates analyzed"
        TwinSenseScanPhase.PREPARING_COMPARISON ->
            "Organizing possible matches"
        TwinSenseScanPhase.COMPARING_TRACKS ->
            if (progress.phaseTotal > 0) {
                "${progress.phaseCompleted} of ${progress.phaseTotal} comparisons checked"
            } else {
                "Finishing comparison"
            }
    }

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.34f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f))
    ) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(9.dp)
        ) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        "TwinSense scan",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        progress.phase.label,
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Text(
                    "$percent%",
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary
                )
            }
            LinearProgressIndicator(
                progress = { percent / 100f },
                modifier = Modifier.fillMaxWidth().height(7.dp).clip(CircleShape),
                color = MaterialTheme.colorScheme.primary,
                trackColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
                drawStopIndicator = {}
            )
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    detail,
                    modifier = Modifier.weight(1f),
                    fontSize = 10.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (progress.failed > 0 || progress.fingerprintsReused > 0) {
                    Spacer(Modifier.width(6.dp))
                    Text(
                        buildString {
                            if (progress.failed > 0) append("${progress.failed} skipped")
                            if (progress.failed > 0 && progress.fingerprintsReused > 0) append(" · ")
                            if (progress.fingerprintsReused > 0) append("${progress.fingerprintsReused} cached")
                        },
                        fontSize = 9.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}
