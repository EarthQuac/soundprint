package digital.anchorstudio.soundprint

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.HorizontalDivider
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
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
    content: @Composable ColumnScope.() -> Unit
) {
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismissRequest,
        modifier = Modifier.width(width),
        shape = RoundedCornerShape(24.dp),
        containerColor = MaterialTheme.colorScheme.surface,
        tonalElevation = 5.dp,
        shadowElevation = 16.dp,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.54f)),
        content = content
    )
}

@Composable
internal fun SoundprintMenuItem(
    label: String,
    icon: Int? = null,
    destructive: Boolean = false,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    val tint = when {
        destructive -> MaterialTheme.colorScheme.error
        enabled -> MaterialTheme.colorScheme.onSurface
        else -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Start
    ) {
        if (icon != null) {
            SoundprintIcon(icon, null, modifier = Modifier.size(18.dp), tint = tint)
            Spacer(Modifier.width(12.dp))
        }
        Text(
            text = label,
            color = tint,
            fontSize = 14.sp,
            lineHeight = 18.sp,
            maxLines = 2
        )
    }
}

@Composable
internal fun SoundprintMenuDivider() {
    HorizontalDivider(
        modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
        color = MaterialTheme.colorScheme.outline.copy(alpha = 0.28f)
    )
}


/** Shared dialog panel for consistent SoundPrint overlays. */
@Composable
internal fun SoundprintDialog(
    title: String,
    icon: Int,
    onDismissRequest: () -> Unit,
    subtitle: String? = null,
    content: @Composable ColumnScope.() -> Unit,
    actions: @Composable RowScope.() -> Unit
) {
    Dialog(
        onDismissRequest = onDismissRequest,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 20.dp).widthIn(max = 440.dp)
                .heightIn(max = LocalConfiguration.current.screenHeightDp.dp * 0.88f)
                .shadow(22.dp, RoundedCornerShape(22.dp))
                .clip(RoundedCornerShape(22.dp))
                .background(MaterialTheme.colorScheme.surface)
                .border(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.58f), RoundedCornerShape(22.dp))
                .padding(horizontal = 20.dp, vertical = 18.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                androidx.compose.foundation.layout.Box(
                    Modifier.size(46.dp).clip(RoundedCornerShape(17.dp))
                        .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.12f))
                        .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.38f), RoundedCornerShape(17.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    SoundprintIcon(icon, null, Modifier.size(21.dp), tint = MaterialTheme.colorScheme.primary)
                }
                Text(title, color = MaterialTheme.colorScheme.onSurface, fontSize = 18.sp, lineHeight = 22.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold)
            }
            if (!subtitle.isNullOrBlank()) {
                Text(subtitle, Modifier.padding(top = 8.dp), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp, lineHeight = 18.sp)
            }
            Column(Modifier.fillMaxWidth().weight(1f, fill = false).heightIn(max = LocalConfiguration.current.screenHeightDp.dp * 0.62f).verticalScroll(rememberScrollState()).padding(top = 14.dp), content = content)
            Row(
                Modifier.fillMaxWidth().padding(top = 14.dp),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
                content = actions
            )
        }
    }
}


/** Compact, shared import chooser used by Songs, Albums, Home and Settings. */
@Composable
internal fun SoundprintAddMusicDialog(
    onDismiss: () -> Unit,
    onChooseFiles: () -> Unit,
    onChooseSingle: () -> Unit,
    onChooseFolder: () -> Unit,
    onImportLink: () -> Unit,
    onRescan: () -> Unit
) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 30.dp).widthIn(max = 360.dp)
                .clip(RoundedCornerShape(24.dp))
                .background(MaterialTheme.colorScheme.surface)
                .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.5f), RoundedCornerShape(24.dp))
                .padding(16.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                androidx.compose.foundation.layout.Box(
                    Modifier.size(36.dp).clip(RoundedCornerShape(12.dp))
                        .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)),
                    contentAlignment = Alignment.Center
                ) {
                    SoundprintIcon(SoundprintIcons.AddMusic, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
                }
                Text("Add music", Modifier.padding(start = 10.dp), color = MaterialTheme.colorScheme.onSurface,
                    fontSize = 16.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold)
                Spacer(Modifier.weight(1f))
                androidx.compose.material3.IconButton(onClick = onDismiss, modifier = Modifier.size(32.dp)) {
                    SoundprintIcon(SoundprintIcons.X, "Close", Modifier.size(17.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Spacer(Modifier.height(8.dp))
            SoundprintMenuItem("Browse device & Google Drive", SoundprintIcons.FileMusic, onClick = onChooseFiles)
            SoundprintMenuItem("Choose one audio file", SoundprintIcons.Music2, onClick = onChooseSingle)
            SoundprintMenuItem("Scan a music folder", SoundprintIcons.FolderOpen, onClick = onChooseFolder)
            SoundprintMenuItem("Import from link", SoundprintIcons.Link, onClick = onImportLink)
            SoundprintMenuItem("Rescan saved folders", SoundprintIcons.RefreshCw, onClick = onRescan)
        }
    }
}
