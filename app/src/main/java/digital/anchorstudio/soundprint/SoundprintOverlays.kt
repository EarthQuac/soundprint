package digital.anchorstudio.soundprint

import android.content.SharedPreferences
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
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
        },
        actionsContent = {
            val colors = MaterialTheme.colorScheme
            val shape = RoundedCornerShape(16.dp)
            Column(
                Modifier.fillMaxWidth().clip(shape)
                    .background(colors.primary.copy(alpha = 0.10f))
                    .border(1.dp, colors.primary.copy(alpha = 0.45f), shape)
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    "Skip tracks under",
                    color = colors.onSurface,
                    fontSize = 14.sp,
                    lineHeight = 19.sp,
                    fontWeight = FontWeight.SemiBold
                )
                ShortTrackChoices(forImport = true)
                Text(
                    "Applies to new imports and playback queues.",
                    color = colors.onSurface,
                    fontSize = 11.sp,
                    lineHeight = 15.sp
                )
            }
        }
    )
}

@Composable
internal fun ShortTrackChoices(forImport: Boolean = false) {
    val app = LocalContext.current.applicationContext
    val settings = SoundprintImportPreferences
    fun current() = if (forImport) settings.importCutoffSeconds(app) else settings.playbackCutoffSeconds(app)
    var selected by remember(app, forImport) { mutableIntStateOf(current()) }
    // Settings can remain mounted behind Add music.
    DisposableEffect(app, forImport) {
        val prefs = settings.prefs(app)
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == settings.CUTOFF_KEY || key == null) selected = current()
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    SoundprintTimeChoices(SHORT_TRACK_SECONDS, selected) { settings.setCutoffSeconds(app, it) }
}

@Composable
internal fun SoundprintTimeChoices(
    options: List<Int>,
    selectedSeconds: Int?,
    onSelect: (Int) -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(9.dp)
    FlowRow(
        modifier = Modifier.selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        options.forEach { seconds ->
            val selected = selectedSeconds == seconds
            Box(
                Modifier.widthIn(min = 31.dp).heightIn(min = 30.dp).clip(shape)
                    .background(if (selected) colors.primary.copy(alpha = 0.16f) else colors.surfaceVariant)
                    .then(if (selected) Modifier.border(1.dp, colors.onSurface, shape) else Modifier)
                    .selectable(selected, role = Role.RadioButton, onClick = { onSelect(seconds) })
                    .padding(horizontal = 4.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    if (seconds == 0) "Off" else "$seconds s",
                    fontSize = 10.sp,
                    lineHeight = 14.sp,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                    color = colors.onSurface
                )
            }
        }
    }
}
