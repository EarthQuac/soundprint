package digital.anchorstudio.soundprint

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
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
    val finished: Boolean = false,
    val fromLink: Boolean = false,
    val artwork: Boolean = false
) {
    val fraction: Float? get() = when {
        finished -> 1f
        total <= 0 || waiting -> null
        else -> (visited.toFloat() / total).coerceIn(0f, 1f)
    }
}

internal fun preparingImportProgress() =
    SoundprintImportUiProgress("Preparing", "", 0, 0, 0, 0, 0, 0)

internal fun artworkUiProgress(enabled: Boolean, scan: LibraryScanProgress? = null) =
    SoundprintImportUiProgress(
        stage = if (enabled) "Applying custom artwork" else "Hiding custom artwork",
        currentTitle = "",
        total = scan?.total ?: 0,
        visited = scan?.visited ?: 0,
        imported = 0,
        updated = scan?.updated ?: 0,
        skipped = 0,
        errors = 0,
        artwork = true
    )

/** Success green used for completed work. Progress itself always uses the active theme's primary. */
@Composable
internal fun soundprintSuccessColor(): Color =
    if (LocalSoundprintDarkTheme.current) Color(0xFF4CC38A) else Color(0xFF1E8E5A)

private fun formatCount(value: Int): String = "%,d".format(value.coerceAtLeast(0))

private fun songsLabel(count: Int): String = if (count == 1) "song" else "songs"

internal fun importProgressText(progress: SoundprintImportUiProgress): Pair<String, String> {
    val total = progress.total.coerceAtLeast(0)
    val visited = progress.visited.coerceAtLeast(0)
    val headline = when {
        progress.artwork -> progress.stage
        progress.fromLink -> when {
            progress.finished -> "Link import complete"
            progress.waiting -> "Link import queued"
            progress.stage == "Downloading" -> "Downloading audio from link"
            progress.stage == "Indexing link" -> "Adding song to library"
            else -> "Connecting to audio link"
        }
        progress.finished -> when {
            progress.imported > 0 -> "${formatCount(progress.imported)} ${songsLabel(progress.imported)} added"
            progress.updated > 0 -> "${formatCount(progress.updated)} ${songsLabel(progress.updated)} updated"
            else -> "Import finished"
        }
        progress.waiting -> "Import queued"
        progress.stage == "Scanning device" -> "Finding music on device"
        progress.stage == "Importing device music" || progress.stage == "Checking saved locations" || progress.stage == "Checking saved files" ||
            progress.stage == "Checking saved folder" -> progress.stage
        progress.stage == "Scanning folders" -> "Finding your music"
        progress.stage == "Preparing" -> "Getting music ready"
        else -> "Importing your music"
    }
    val detail = listOfNotNull(
        when {
            progress.artwork && total == 0 -> "Preparing your library…"
            progress.artwork -> "${formatCount(visited)} of ${formatCount(total)} checked · ${formatCount(progress.updated)} updated"
            progress.fromLink && progress.finished -> "Added · " + progress.currentTitle.ifBlank { "Song from link" }
            progress.fromLink && progress.stage == "Downloading" -> progress.currentTitle + " downloaded"
            progress.fromLink && progress.stage == "Indexing link" -> "Reading track details"
            progress.fromLink && !progress.waiting -> "Starting download…"
            progress.finished -> if (progress.imported + progress.updated > 0) "Your library is ready" else "No new songs were found"
            progress.waiting -> "Starting shortly"
            total > 0 && progress.stage == "Importing device music" ->
                "${formatCount(visited)} of ${formatCount(total)} files · ${formatCount(progress.imported)} added"
            total > 0 && progress.stage == "Scanning device" -> "${formatCount(total)} audio files found"
            total > 0 -> "${formatCount(visited)} of ${formatCount(total)} songs"
            progress.stage == "Checking saved locations" -> "Looking for saved folders and files"
            progress.stage == "Scanning device" -> "Looking for audio files"
            else -> progress.stage
        },
        if (progress.errors > 0) "${formatCount(progress.errors)} failed" else null
    ).joinToString(", ")

    return headline to detail
}

/**
 * Master import progress card. While importing it follows the active theme's primary colour;
 * when the import finishes it turns success green and summarises what was added.
 */
@Composable
internal fun SoundprintImportProgressBanner(
    progress: SoundprintImportUiProgress,
    modifier: Modifier = Modifier,
    onDismiss: (() -> Unit)? = null
) {
    val scheme = MaterialTheme.colorScheme
    val fraction = progress.fraction
    val animatedFraction by animateFloatAsState(
        targetValue = fraction ?: 0f,
        animationSpec = tween(durationMillis = 180),
        label = "importProgress"
    )
    val accent = if (progress.finished) soundprintSuccessColor() else scheme.primary
    val (headline, detail) = importProgressText(progress)

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .then(
                if (progress.finished && onDismiss != null) Modifier.clickable(role = Role.Button, onClick = onDismiss)
                else Modifier
            ),
        shape = RoundedCornerShape(16.dp),
        color = scheme.surface,
        tonalElevation = 6.dp,
        shadowElevation = 6.dp
    ) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                SoundprintIcon(
                    when {
                        progress.finished -> SoundprintIcons.Check
                        progress.artwork -> SoundprintIcons.Image
                        else -> SoundprintIcons.Music
                    },
                    contentDescription = null, modifier = Modifier.size(18.dp), tint = accent
                )
                Column(Modifier.weight(1f)) {
                    Text(headline, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = scheme.onSurface, maxLines = 1)
                    Text(detail, fontSize = 11.sp, color = scheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                if (!progress.finished && fraction != null) Text("${(fraction * 100).toInt()}%", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = accent)
            }
            if (!progress.finished) {
                SoundprintLinearProgressIndicator(
                    modifier = Modifier.fillMaxWidth().height(3.dp).clip(CircleShape),
                    progress = if (fraction != null) ({ animatedFraction }) else null,
                    color = accent,
                    trackColor = scheme.surfaceVariant
                )
            }
        }
    }
}
