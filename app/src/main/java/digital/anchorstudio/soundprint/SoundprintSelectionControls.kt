package digital.anchorstudio.soundprint

import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import kotlinx.coroutines.CoroutineScope

// Keep the selection across tab switches without writing a large library to a Bundle.
internal class SoundprintSongActions(val scope: CoroutineScope) {
    var selection by mutableStateOf(SoundprintSongSelection())
    var busy by mutableStateOf(false)
}

internal val LocalSongActions = staticCompositionLocalOf<SoundprintSongActions> {
    error("Song actions require the app scope")
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SoundprintSelectionControls(
    selection: SoundprintSongSelection,
    shown: Set<String>,
    enabled: Boolean,
    onChange: (SoundprintSongSelection) -> Unit
) {
    val hidden = remember(selection.ids, shown) { selection.ids.count { it !in shown } }
    FlowRow(Modifier.fillMaxWidth(), itemVerticalAlignment = Alignment.CenterVertically) {
        TextButton(enabled = enabled && shown.isNotEmpty(), onClick = { onChange(selection.toggleShown(shown)) }) {
            Text(if (selection.allShown(shown)) "Deselect shown" else "Select all")
        }
        Spacer(Modifier.weight(1f))
        if (hidden > 0) Text("$hidden hidden", style = MaterialTheme.typography.labelSmall)
        TextButton(enabled = enabled && selection.ids.isNotEmpty(), onClick = { onChange(selection.clear()) }) {
            Text("Clear all")
        }
    }
}
