package digital.anchorstudio.soundprint

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

internal data class SoundprintTagEditorNavigation(
    val onOpen: (MusicTrack) -> Unit = {}
)

internal val LocalSoundprintTagEditorNavigation = staticCompositionLocalOf { SoundprintTagEditorNavigation() }

/**
 * The one shared song overflow menu used by Home, Songs, search and artist views.
 * Keep menu order, labels, iconography and destructive styling in this component.
 */
@Composable
internal fun SoundprintThreeDotMenu(
    track: MusicTrack,
    onAction: (String) -> Unit
) {
    var expanded by remember(track.id) { mutableStateOf(false) }
    val tagEditorNavigation = LocalSoundprintTagEditorNavigation.current

    Box {
        IconButton(
            onClick = { expanded = true },
            modifier = Modifier.size(36.dp)
        ) {
            SoundprintIcon(
                SoundprintIcons.EllipsisVertical,
                contentDescription = "Song options",
                modifier = Modifier.size(19.dp),
                tint = androidx.compose.material3.MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        SoundprintDropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            width = 232.dp
        ) {
            SoundprintMenuItem("Play next", SoundprintIcons.ListPlus) {
                expanded = false
                onAction("Play next")
            }
            SoundprintMenuItem("Add to queue", SoundprintIcons.ListMusic) {
                expanded = false
                onAction("Add to queue")
            }
            SoundprintMenuItem(
                if (track.isFavorite) "Remove favorite" else "Add to favorites",
                SoundprintIcons.Heart
            ) {
                expanded = false
                onAction("Favorite")
            }
            SoundprintMenuItem("Add to playlist", SoundprintIcons.Plus) {
                expanded = false
                onAction("Playlist")
            }
            SoundprintMenuDivider()
            SoundprintMenuItem("Edit song info", SoundprintIcons.Pencil) {
                expanded = false
                onAction("Edit")
            }
            SoundprintMenuItem("Edit File Tags", SoundprintIcons.FileMusic) {
                expanded = false
                tagEditorNavigation.onOpen(track)
            }
            SoundprintMenuItem("Go to artist", SoundprintIcons.User) {
                expanded = false
                onAction("Artist")
            }
            SoundprintMenuItem(
                "Move to Recycle Bin",
                SoundprintIcons.Trash2,
                destructive = true
            ) {
                expanded = false
                onAction("Recycle")
            }
        }
    }
}
