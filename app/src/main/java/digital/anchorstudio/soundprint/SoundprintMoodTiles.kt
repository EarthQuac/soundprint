package digital.anchorstudio.soundprint

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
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
            .height(76.dp)
            .clip(shape)
            .background(container)
            .border(if (selected) 2.dp else 1.dp, outline, shape)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        SoundprintIcon(icon, null, Modifier.size(27.dp), tint = content)
        Text(
            title,
            modifier = Modifier.padding(top = 6.dp),
            fontSize = 13.sp,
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
