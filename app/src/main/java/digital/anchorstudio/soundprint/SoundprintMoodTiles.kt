package digital.anchorstudio.soundprint

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Compact selectable mood button used by Discover. The selected tile is filled with the active
 * palette's primary container and outlined in primary; unselected tiles stay quiet.
 */
@Composable
internal fun SoundprintMoodTile(
    title: String,
    icon: Int,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val scheme = MaterialTheme.colorScheme
    val container by animateColorAsState(
        if (selected) scheme.primaryContainer else scheme.surface,
        tween(180), label = "mood-tile-container"
    )
    val outline by animateColorAsState(
        if (selected) scheme.primary else scheme.outlineVariant.copy(alpha = 0.5f),
        tween(180), label = "mood-tile-outline"
    )
    val content by animateColorAsState(
        if (selected) scheme.onPrimaryContainer else scheme.onSurface,
        tween(180), label = "mood-tile-content"
    )
    val shape = RoundedCornerShape(16.dp)
    Column(
        modifier
            // Keep all nine main moods compact and scannable on the Discover page.
            .height(72.dp)
            .clip(shape)
            .background(container)
            .border(if (selected) 2.dp else 1.dp, outline, shape)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        SoundprintIcon(icon, null, Modifier.size(24.dp), tint = content)
        Text(
            title,
            modifier = Modifier.padding(top = 5.dp),
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            color = content
        )
    }
}

/** Small selectable pill for a situation such as Morning Run or Rainy Night Drive. */
@Composable
internal fun SoundprintMomentChip(
    title: String,
    icon: Int,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val scheme = MaterialTheme.colorScheme
    val container by animateColorAsState(
        if (selected) scheme.primaryContainer else scheme.surface,
        tween(180), label = "moment-chip-container"
    )
    val outline by animateColorAsState(
        if (selected) scheme.primary else scheme.outlineVariant.copy(alpha = 0.5f),
        tween(180), label = "moment-chip-outline"
    )
    val content by animateColorAsState(
        if (selected) scheme.onPrimaryContainer else scheme.onSurface,
        tween(180), label = "moment-chip-content"
    )
    Row(
        modifier
            .clip(CircleShape)
            .background(container)
            .border(if (selected) 2.dp else 1.dp, outline, CircleShape)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        SoundprintIcon(icon, null, Modifier.size(17.dp), tint = content)
        Text(title, fontSize = 13.sp, fontWeight = FontWeight.Medium, color = content)
    }
}


/** Compact full-width Moment row, visually distinct from the larger mood tiles. */
@Composable
internal fun SoundprintMomentRow(
    title: String,
    description: String,
    icon: Int,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    multiSelect: Boolean = false
) {
    val scheme = MaterialTheme.colorScheme
    val container by animateColorAsState(if (selected) scheme.primaryContainer.copy(alpha = 0.78f) else scheme.surface, tween(180), label = "moment-row-container")
    val outline by animateColorAsState(if (selected) scheme.primary else scheme.outlineVariant.copy(alpha = 0.48f), tween(180), label = "moment-row-outline")
    val content by animateColorAsState(if (selected) scheme.onPrimaryContainer else scheme.onSurface, tween(180), label = "moment-row-content")
    val shape = RoundedCornerShape(14.dp)
    Row(
        modifier.fillMaxWidth().clip(shape).background(container)
            .border(if (selected) 1.5.dp else 1.dp, outline, shape)
            .then(
                if (multiSelect) Modifier.toggleable(selected, role = Role.Checkbox) { onClick() }
                else Modifier.selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            )
            .padding(horizontal = 11.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.size(34.dp).clip(RoundedCornerShape(10.dp))
            .background(if (selected) scheme.primary.copy(alpha = 0.13f) else scheme.surfaceVariant.copy(alpha = 0.48f)),
            contentAlignment = Alignment.Center) {
            SoundprintIcon(icon, null, Modifier.size(17.dp), tint = if (selected) scheme.primary else scheme.onSurfaceVariant)
        }
        Column(Modifier.weight(1f).padding(start = 10.dp)) {
            Text(title, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = content, maxLines = if (multiSelect) Int.MAX_VALUE else 1)
            if (description.isNotBlank()) Text(
                description,
                Modifier.padding(top = 2.dp),
                fontSize = 10.sp,
                lineHeight = 13.sp,
                color = if (selected) content.copy(alpha = 0.78f) else scheme.onSurfaceVariant,
                maxLines = 2
            )
        }
        Box(Modifier.size(19.dp).clip(RoundedCornerShape(5.dp))
            .background(if (selected) scheme.primary else scheme.surface.copy(alpha = 0f))
            .border(1.dp, if (selected) scheme.primary else scheme.outlineVariant, RoundedCornerShape(5.dp)),
            contentAlignment = Alignment.Center) {
            if (selected) SoundprintIcon(SoundprintIcons.Check, null, Modifier.size(12.dp), tint = scheme.onPrimary)
        }
    }
}
