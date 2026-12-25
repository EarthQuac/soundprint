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

@Composable
internal fun SoundprintMenuItem(
    label: String,
    icon: Int? = null,
    iconContent: (@Composable () -> Unit)? = null,
    destructive: Boolean = false,
    enabled: Boolean = true,
    proKey: String? = null,
    showProBadge: Boolean = true,
    onClick: () -> Unit
) {
    val tint = when {
        destructive -> MaterialTheme.colorScheme.error
        enabled -> MaterialTheme.colorScheme.onSurface
        else -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
    }
    ProFeatureGate(enabled = proKey != null, featureKey = proKey.orEmpty()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clickable(enabled = enabled, onClick = { if (proKey == null || SoundprintProGate.require(label)) onClick() })
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Start
        ) {
            if (iconContent != null) {
                iconContent()
                Spacer(Modifier.width(12.dp))
            } else if (icon != null) {
                SoundprintIcon(icon, null, modifier = Modifier.size(18.dp), tint = tint)
                Spacer(Modifier.width(12.dp))
            }
            Text(
                text = label,
                modifier = Modifier.weight(1f, fill = false),
                color = tint,
                fontSize = 14.sp,
                lineHeight = 18.sp,
                maxLines = 2
            )
            if (proKey != null && showProBadge) ProFeatureBadge()
        }
    }
}

@Composable
internal fun SoundprintMenuDivider() {
    HorizontalDivider(
        modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
        color = MaterialTheme.colorScheme.outline.copy(alpha = 0.28f)
    )
}


/** Compatibility entry point: all standard dialogs render through the universal tab. */
@Composable
internal fun SoundprintDialog(
    title: String,
    icon: Int,
    onDismissRequest: () -> Unit,
    subtitle: String? = null,
    context: SoundprintTabContext = SoundprintTabContext.GENERAL,
    content: @Composable ColumnScope.() -> Unit,
    actions: @Composable RowScope.() -> Unit
) {
    SoundprintTab(
        title = title,
        icon = icon,
        subtitle = subtitle,
        context = context,
        onDismissRequest = onDismissRequest,
        content = content,
        actionsContent = actions
    )
}


/** Compact, shared import chooser used by Songs, Albums, Home and Settings. */
@Composable
internal fun SoundprintAddMusicDialog(
    onDismiss: () -> Unit,
    onChooseFiles: () -> Unit,
    onChooseSingle: () -> Unit,
    onChooseFolder: () -> Unit,
    onImportLink: () -> Unit,
    onRescan: () -> Unit,
    context: SoundprintTabContext = SoundprintTabContext.LIBRARY
) {
    SoundprintTab(
        title = "Add music",
        icon = SoundprintIcons.AddMusic,
        context = context,
        onDismissRequest = onDismiss,
        content = {
            Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                SoundprintMenuItem("Browse device & Google Drive", SoundprintIcons.FileMusic, onClick = onChooseFiles)
                SoundprintMenuItem("Choose one audio file", SoundprintIcons.Music2, onClick = onChooseSingle)
                SoundprintMenuItem("Scan a music folder", SoundprintIcons.FolderOpen, onClick = onChooseFolder)
                SoundprintMenuItem("Import from link", SoundprintIcons.Link, onClick = onImportLink)
                SoundprintMenuItem("Find all music on device", SoundprintIcons.RefreshCw, onClick = onRescan)
            }
        }
    )
}
