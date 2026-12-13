package digital.anchorstudio.soundprint

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal data class SoundprintImportUiProgress(
    val stage: String,
    val currentTitle: String,
    val total: Int,
    val visited: Int,
    val imported: Int,
    val updated: Int,
    val skipped: Int,
    val errors: Int,
    val waiting: Boolean = false,
    /** True once the import has completed; the card then shows the green result state. */
    val finished: Boolean = false
)

/** Success green used for completed work. Progress itself always uses the active theme's primary. */
@Composable
internal fun soundprintSuccessColor(): Color =
    if (LocalSoundprintDarkTheme.current) Color(0xFF4CC38A) else Color(0xFF1E8E5A)

private data class ImportStatChip(val label: String, val tint: Color)

private fun formatCount(value: Int): String = "%,d".format(value.coerceAtLeast(0))

private fun songsLabel(count: Int): String = if (count == 1) "song" else "songs"

/**
 * Master import progress card. While importing it follows the active theme's primary colour;
 * when the import finishes it turns success green and summarises what was added.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SoundprintImportProgressBanner(
    progress: SoundprintImportUiProgress,
    modifier: Modifier = Modifier,
    onDismiss: (() -> Unit)? = null
) {
    val scheme = MaterialTheme.colorScheme
    val total = progress.total.coerceAtLeast(0)
    val visited = progress.visited.coerceAtLeast(0)
    val fraction = when {
        progress.finished -> 1f
        total > 0 -> (visited.toFloat() / total).coerceIn(0f, 1f)
        else -> 0f
    }
    val animatedFraction by animateFloatAsState(
        targetValue = fraction,
        animationSpec = tween(durationMillis = 450),
        label = "importProgress"
    )
    val accent = if (progress.finished) soundprintSuccessColor() else scheme.primary
    val showCount = !progress.finished && !progress.waiting && total > 0

    val headline = when {
        progress.finished -> when {
            progress.imported > 0 -> "${formatCount(progress.imported)} ${songsLabel(progress.imported)} added"
            progress.updated > 0 -> "${formatCount(progress.updated)} ${songsLabel(progress.updated)} updated"
            else -> "Import finished"
        }
        progress.waiting -> "Import queued"
        progress.stage == "Scanning folders" -> "Finding your music"
        progress.stage == "Preparing" -> "Getting music ready"
        else -> "Importing your music"
    }
    val subtitle = when {
        progress.finished ->
            if (progress.imported + progress.updated > 0) "Your library is ready" else "No new songs were found"
        progress.waiting -> "Your import will start shortly"
        else -> progress.stage
    }
    val currentLine = when {
        progress.finished || progress.waiting || progress.currentTitle.isBlank() -> null
        total > 0 -> "Now adding: ${progress.currentTitle}"
        else -> progress.currentTitle
    }
    val chips = buildList<ImportStatChip> {
        if (progress.finished) {
            if (progress.updated > 0) add(ImportStatChip("${formatCount(progress.updated)} updated", scheme.onSurfaceVariant))
            if (progress.skipped > 0) add(ImportStatChip("${formatCount(progress.skipped)} skipped", scheme.onSurfaceVariant))
        } else if (!progress.waiting && total > 0) {
            add(ImportStatChip("${formatCount(progress.imported)} added", accent))
            add(ImportStatChip("${formatCount(progress.updated)} updated", scheme.onSurfaceVariant))
            add(ImportStatChip("${formatCount(progress.skipped)} skipped", scheme.onSurfaceVariant))
        }
        if (progress.errors > 0) add(ImportStatChip("${formatCount(progress.errors)} failed", scheme.error))
    }

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .then(
                if (progress.finished && onDismiss != null) Modifier.clickable(role = Role.Button, onClick = onDismiss)
                else Modifier
            ),
        shape = RoundedCornerShape(22.dp),
        color = scheme.surface,
        tonalElevation = 8.dp,
        shadowElevation = 10.dp,
        border = if (progress.finished) BorderStroke(1.dp, accent.copy(alpha = 0.4f)) else null
    ) {
        Column(
            Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(accent.copy(alpha = 0.16f)),
                    contentAlignment = Alignment.Center
                ) {
                    SoundprintIcon(
                        if (progress.finished) SoundprintIcons.Check else SoundprintIcons.Music,
                        contentDescription = null,
                        modifier = Modifier.size(22.dp),
                        tint = accent
                    )
                }
                Column(Modifier.weight(1f)) {
                    Text(
                        headline,
                        fontSize = if (progress.finished) 18.sp else 16.sp,
                        fontWeight = if (progress.finished) FontWeight.Bold else FontWeight.SemiBold,
                        color = scheme.onSurface
                    )
                    Text(
                        subtitle,
                        modifier = Modifier.padding(top = 2.dp),
                        fontSize = 12.sp,
                        color = scheme.onSurfaceVariant
                    )
                }
                if (showCount) {
                    Text(
                        "${(fraction * 100).toInt()}%",
                        fontSize = 22.sp,
                        fontWeight = FontWeight.Bold,
                        color = accent
                    )
                }
            }
            if (showCount) {
                Row(
                    verticalAlignment = Alignment.Bottom,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        formatCount(visited),
                        fontSize = 40.sp,
                        lineHeight = 44.sp,
                        fontWeight = FontWeight.Bold,
                        color = scheme.onSurface
                    )
                    Text(
                        "of ${formatCount(total)} songs",
                        modifier = Modifier.padding(bottom = 6.dp),
                        fontSize = 14.sp,
                        color = scheme.onSurfaceVariant
                    )
                }
            }
            if (progress.finished || total > 0) {
                LinearProgressIndicator(
                    progress = { animatedFraction },
                    modifier = Modifier.fillMaxWidth().height(10.dp).clip(CircleShape),
                    color = accent,
                    trackColor = scheme.surfaceVariant
                )
            } else {
                LinearProgressIndicator(
                    modifier = Modifier.fillMaxWidth().height(10.dp).clip(CircleShape),
                    color = accent,
                    trackColor = scheme.surfaceVariant
                )
            }
            currentLine?.let {
                Text(
                    it,
                    fontSize = 12.sp,
                    color = scheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (chips.isNotEmpty()) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    chips.forEach { chip ->
                        Text(
                            chip.label,
                            modifier = Modifier
                                .clip(RoundedCornerShape(12.dp))
                                .background(chip.tint.copy(alpha = 0.14f))
                                .padding(horizontal = 10.dp, vertical = 5.dp),
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = chip.tint
                        )
                    }
                }
            }
        }
    }
}
