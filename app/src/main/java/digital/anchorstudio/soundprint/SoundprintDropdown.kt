package digital.anchorstudio.soundprint

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Shared native menu surface for SoundPrint contextual actions.
 * Uses the active SoundPrint palette, so Lavender and the other supported
 * palettes remain correct in both light and dark mode. Menus contain only
 * their actual menu content, without a branded header or extra decoration.
 */
@Composable
internal fun SoundprintDropdownMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    width: Dp = 232.dp,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismissRequest,
        modifier = modifier.width(width * androidx.compose.ui.platform.LocalDensity.current.fontScale.coerceIn(1f, 1.5f)),
        shape = RoundedCornerShape(24.dp),
        containerColor = MaterialTheme.colorScheme.surface,
        tonalElevation = 5.dp,
        shadowElevation = 16.dp,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.54f)),
        content = content
    )
}

/** The only arrow for dropdowns and expand/collapse toggles. Points up when open. */
@Composable
internal fun SoundprintDropdownArrow(
    expanded: Boolean,
    modifier: Modifier = Modifier,
    tint: Color = MaterialTheme.colorScheme.primary,
    description: String? = null
) {
    val turn by animateFloatAsState(if (expanded) 180f else 0f, tween(220), label = "dropdown-arrow")
    Box(
        modifier.size(22.dp).clip(CircleShape).background(tint.copy(alpha = 0.12f))
            .semantics { if (description != null) contentDescription = description },
        contentAlignment = Alignment.Center
    ) {
        Canvas(Modifier.size(width = 9.dp, height = 5.dp).rotate(turn)) {
            val stroke = 1.6.dp.toPx()
            val tip = Offset(size.width / 2f, size.height)
            drawLine(tint, Offset.Zero, tip, stroke, StrokeCap.Round)
            drawLine(tint, Offset(size.width, 0f), tip, stroke, StrokeCap.Round)
        }
    }
}
