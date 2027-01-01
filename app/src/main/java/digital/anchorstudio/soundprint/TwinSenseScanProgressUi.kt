package digital.anchorstudio.soundprint

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private fun twinSenseCount(value: Number): String = "%,d".format(value.toLong().coerceAtLeast(0L))

/** Two persistent TwinSense stages; the first remains checked while the second runs. */
@Composable
internal fun TwinSenseScanProgressCard(
    progress: TwinSenseScanProgress,
    modifier: Modifier = Modifier
) {
    val scanFraction = when {
        progress.scanFinished -> 1f
        progress.scanTotal > 0 -> (
            maxOf(progress.scanCompleted.toDouble(), progress.scanProgress) / progress.scanTotal
        ).toFloat().coerceIn(0f, 1f)
        else -> 0f
    }
    val comparisonFraction = when {
        progress.comparisonFinished -> 1f
        progress.comparisonTotal > 0 -> (progress.comparisonCompleted.toFloat() / progress.comparisonTotal).coerceIn(0f, 1f)
        else -> 0f
    }
    val animatedScan by animateFloatAsState(scanFraction, tween(480), label = "twinSenseMusicProgress")
    val animatedComparison by animateFloatAsState(comparisonFraction, tween(420), label = "twinSenseComparisonProgress")
    val scheme = MaterialTheme.colorScheme
    val success = soundprintSuccessColor()

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = scheme.surfaceVariant.copy(alpha = 0.34f),
        border = BorderStroke(1.dp, scheme.outlineVariant.copy(alpha = 0.65f))
    ) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(15.dp)
        ) {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "Scanning music",
                        modifier = Modifier.weight(1f),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = scheme.onSurface
                    )
                    if (progress.scanFinished) {
                        SoundprintScanMark(true)
                    } else if (progress.scanTotal > 0) {
                        Text(
                            "${twinSenseCount(progress.scanCompleted)} of ${twinSenseCount(progress.scanTotal)}",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = scheme.onSurfaceVariant
                        )
                    }
                }
                SoundprintLinearProgressIndicator(
                    progress = { animatedScan },
                    modifier = Modifier.fillMaxWidth().height(6.dp).clip(CircleShape),
                    color = if (progress.scanFinished) success else scheme.primary,
                    trackColor = scheme.outlineVariant.copy(alpha = 0.45f)
                )
                Text(
                    if (progress.advanced) "Songs listed and audio fingerprints processed"
                    else "Songs listed and file fingerprints processed",
                    fontSize = 10.sp,
                    color = scheme.onSurfaceVariant
                )
            }

            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "Metadata comparison",
                        modifier = Modifier.weight(1f),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = scheme.onSurface
                    )
                    when {
                        progress.comparisonFinished -> SoundprintScanMark(true)
                        progress.comparisonPreparing -> CircularProgressIndicator(
                            modifier = Modifier.size(15.dp),
                            strokeWidth = 1.8.dp,
                            color = scheme.primary
                        )
                        progress.comparisonStarted && progress.comparisonTotal > 0 -> Text(
                            "${twinSenseCount(progress.comparisonCompleted)} of ${twinSenseCount(progress.comparisonTotal)}",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = scheme.onSurfaceVariant
                        )
                        else -> Text(
                            if (progress.comparisonStarted) "Preparing…" else "Waiting",
                            fontSize = 10.sp,
                            color = scheme.onSurfaceVariant
                        )
                    }
                }
                SoundprintLinearProgressIndicator(
                    modifier = Modifier.fillMaxWidth().height(6.dp).clip(CircleShape),
                    progress = if (progress.comparisonPreparing) null else ({ animatedComparison }),
                    color = if (progress.comparisonFinished) success else scheme.primary,
                    trackColor = scheme.outlineVariant.copy(alpha = 0.45f)
                )
                Text(
                    when {
                        progress.comparisonFinished -> "Metadata and duplicate-candidate checks completed"
                        progress.comparisonPreparing -> "Preparing duplicate candidates"
                        progress.advanced -> "Comparing metadata and checking candidates against audio fingerprints"
                        else -> "Comparing metadata and checking duplicate candidates"
                    },
                    fontSize = 10.sp,
                    color = scheme.onSurfaceVariant
                )
            }

            if (!progress.comparisonFinished) {
                val context = androidx.compose.ui.platform.LocalContext.current
                val summary = buildString {
                    append(context.scanCounts(progress.scanCompleted, progress.scanTotal, progress.percent))
                    if (progress.grouping) append(" · ").append(context.getString(R.string.scan_grouping))
                    else if (progress.comparisonStarted && progress.comparisonTotal > 0) {
                        append(" · ${progress.pairPercent}%")
                    }
                }
                Text(summary, fontSize = 12.sp, color = scheme.onSurfaceVariant)
                LiveScanTiming(progress.timing)
            }
            if (progress.failed > 0 || progress.fingerprintsReused > 0) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    Text(
                        buildString {
                            if (progress.failed > 0) append("${twinSenseCount(progress.failed)} skipped")
                            if (progress.failed > 0 && progress.fingerprintsReused > 0) append(" · ")
                            if (progress.fingerprintsReused > 0) append("${twinSenseCount(progress.fingerprintsReused)} cached")
                        },
                        fontSize = 9.sp,
                        color = scheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

/** The completion circle pops first; its white check draws in immediately after it lands. */
@Composable
internal fun SoundprintScanMark(completed: Boolean, running: Boolean = false, fraction: Float? = null) {
    val success = soundprintSuccessColor()
    val active = MaterialTheme.colorScheme.primary
    val circleScale by animateFloatAsState(
        targetValue = if (completed) 1f else 0f,
        animationSpec = spring(dampingRatio = 0.58f, stiffness = 520f),
        label = "twinSenseCheckCircle"
    )
    val checkProgress by animateFloatAsState(
        targetValue = if (completed) 1f else 0f,
        animationSpec = tween(durationMillis = 230, delayMillis = if (completed) 125 else 0),
        label = "twinSenseCheckStroke"
    )
    val arc by animateFloatAsState(fraction ?: 0f, tween(240), label = "scanFraction")
    val outline = MaterialTheme.colorScheme.outlineVariant
    androidx.compose.foundation.layout.Box(Modifier.size(21.dp), contentAlignment = Alignment.Center) {
        if (running && fraction == null && !completed) {
            CircularProgressIndicator(Modifier.size(19.dp), strokeWidth = 2.dp)
        }
        Canvas(Modifier.size(21.dp)) {
            if (circleScale < 1f && (!running || fraction != null)) {
                val stroke = androidx.compose.ui.graphics.drawscope.Stroke(2.dp.toPx(), cap = StrokeCap.Round)
                drawCircle(outline, radius = size.minDimension * 0.44f, style = stroke)
                if (running || completed) {
                    drawArc(active, -90f, 360f * arc, useCenter = false, style = stroke)
                }
            }
            val diameter = size.minDimension
            if (circleScale > 0f) {
                drawCircle(lerp(active, success, checkProgress.coerceIn(0f, 1f)), radius = diameter * 0.47f * circleScale, center = center)
            }
            val progress = checkProgress.coerceIn(0f, 1f)
            if (progress > 0f && circleScale > 0.7f) {
                val start = Offset(size.width * 0.27f, size.height * 0.52f)
                val joint = Offset(size.width * 0.44f, size.height * 0.68f)
                val end = Offset(size.width * 0.75f, size.height * 0.34f)
                val firstProgress = (progress * 2f).coerceIn(0f, 1f)
                val secondProgress = ((progress - 0.5f) * 2f).coerceIn(0f, 1f)
                if (firstProgress > 0f) {
                    drawLine(
                        Color.White,
                        start,
                        Offset(
                            start.x + (joint.x - start.x) * firstProgress,
                            start.y + (joint.y - start.y) * firstProgress
                        ),
                        strokeWidth = diameter * 0.105f,
                        cap = StrokeCap.Round
                    )
                }
                if (secondProgress > 0f) {
                    drawLine(
                        Color.White,
                        joint,
                        Offset(
                            joint.x + (end.x - joint.x) * secondProgress,
                            joint.y + (end.y - joint.y) * secondProgress
                        ),
                        strokeWidth = diameter * 0.105f,
                        cap = StrokeCap.Round
                    )
                }
            }
        }
    }
}
