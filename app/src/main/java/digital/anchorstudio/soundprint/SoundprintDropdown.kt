package digital.anchorstudio.soundprint

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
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
import androidx.compose.ui.unit.sp

/**
 * Shared native menu surface for SoundPrint contextual actions.
 * Uses the active SoundPrint palette, so Lavender and the other supported
 * palettes remain correct in both light and dark mode.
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
        modifier = modifier.width(width),
        shape = RoundedCornerShape(24.dp),
        containerColor = MaterialTheme.colorScheme.surface,
        tonalElevation = 5.dp,
        shadowElevation = 16.dp,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.54f)),
        content = {
            Row(
                Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, top = 8.dp, bottom = 5.dp),
                horizontalArrangement = Arrangement.Start
            ) {
                Box(
                    Modifier.clip(RoundedCornerShape(50.dp))
                        .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.10f))
                        .padding(horizontal = 10.dp, vertical = 5.dp)
                ) {
                    Text(
                        "SoundPrint master",
                        fontSize = 10.sp,
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
                        maxLines = 1
                    )
                }
            }
            content()
        }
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
