package digital.anchorstudio.soundprint

import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ProgressIndicatorDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color

/** A plain track with no end dot. Omit progress while the amount of work is unknown. */
@Composable
internal fun SoundprintLinearProgressIndicator(
    modifier: Modifier = Modifier,
    progress: (() -> Float)? = null,
    color: Color = ProgressIndicatorDefaults.linearColor,
    trackColor: Color = ProgressIndicatorDefaults.linearTrackColor
) {
    if (progress == null) {
        LinearProgressIndicator(modifier = modifier, color = color, trackColor = trackColor)
    } else {
        LinearProgressIndicator(
            progress = progress,
            modifier = modifier,
            color = color,
            trackColor = trackColor,
            drawStopIndicator = {}
        )
    }
}
