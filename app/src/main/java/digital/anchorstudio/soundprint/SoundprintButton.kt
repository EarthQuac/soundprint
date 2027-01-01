package digital.anchorstudio.soundprint

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * The shared Soundprint action button. Dialog actions use a fixed 52dp height,
 * the same corner radius and typography, and a visible outline for secondary actions.
 * Tonal buttons retain the accent on the label and can grow with the font scale.
 */
@Composable
internal fun SoundprintButton(
    action: SoundprintTabAction,
    modifier: Modifier = Modifier,
    tonal: Boolean = false,
    adaptive: Boolean = false
) {
    val shape = RoundedCornerShape(18.dp)
    val enabled = action.enabled
    val primary = action.style == SoundprintTabActionStyle.PRIMARY
    val destructive = action.style == SoundprintTabActionStyle.DESTRUCTIVE
    val scheme = MaterialTheme.colorScheme
    val accent = if (destructive) scheme.error else scheme.primary
    val fill = if (tonal || primary || destructive) accent else scheme.surfaceVariant
    val foreground = when {
        tonal -> accent
        primary -> scheme.onPrimary
        destructive -> scheme.onError
        else -> scheme.onSurface
    }
    val outline = if (tonal || primary || destructive) accent else scheme.outline
    val fillAlpha = (if (tonal) 0.12f else 1f) * (if (enabled) 1f else 0.42f)
    val outlineAlpha = (if (tonal) 0.36f else 1f) * (if (enabled) 1f else 0.35f)

    Box(
        modifier = modifier
            .then(if (tonal || adaptive) Modifier.heightIn(min = 52.dp) else Modifier.height(52.dp))
            .clip(shape)
            .background(fill.copy(alpha = fillAlpha))
            .border(1.dp, outline.copy(alpha = outlineAlpha), shape)
            .clickable(enabled = enabled, role = Role.Button, onClick = action.onClick)
            .padding(horizontal = 10.dp, vertical = 5.dp),
        contentAlignment = Alignment.Center
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (action.icon != null) {
                SoundprintIcon(
                    action.icon,
                    null,
                    Modifier.padding(end = 6.dp),
                    tint = foreground.copy(alpha = if (enabled) 1f else 0.55f)
                )
            }
            Text(
                text = action.label,
                // Center the icon and label as a unit. Keep the paragraph inside its own bounds.
                modifier = Modifier.width(IntrinsicSize.Max),
                color = if (adaptive && !enabled) scheme.onSurface else foreground.copy(alpha = if (enabled) 1f else 0.55f),
                fontSize = if (adaptive) 16.sp else if (tonal) 14.sp else 12.sp,
                lineHeight = if (adaptive) 22.sp else if (tonal) 19.sp else 15.sp,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center,
                maxLines = if (tonal || adaptive) Int.MAX_VALUE else 2
            )
        }
    }
}
