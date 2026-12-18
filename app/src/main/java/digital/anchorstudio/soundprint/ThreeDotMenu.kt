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

internal enum class SoundprintSongMenuContext { LIBRARY, ALBUM, PLAYLIST, ARTIST }

/**
 * Shared song overflow menu. Membership actions are deliberately scoped to the
 * detail page that owns the track row; library-wide lists never expose removals.
 */
@Composable
internal fun SoundprintThreeDotMenu(
    track: MusicTrack,
    context: SoundprintSongMenuContext = SoundprintSongMenuContext.LIBRARY,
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
                iconContent = {
                    SoundprintFavoriteIcon(
                        filled = track.isFavorite,
                        modifier = Modifier.size(18.dp),
                        tint = androidx.compose.material3.MaterialTheme.colorScheme.onSurface
                    )
                }
            ) {
                expanded = false
                onAction("Favorite")
            }
            when (context) {
                SoundprintSongMenuContext.LIBRARY -> {
                    SoundprintMenuItem("Add to playlist", SoundprintIcons.Plus) {
                        expanded = false
                        onAction("Playlist")
                    }
                }
                SoundprintSongMenuContext.ARTIST -> {
                    SoundprintMenuItem("Add to playlist", SoundprintIcons.Plus) {
                        expanded = false
                        onAction("Playlist")
                    }
                    SoundprintMenuItem("Add to album", SoundprintIcons.Disc3) {
                        expanded = false
                        onAction("Add to album")
                    }
                }
                SoundprintSongMenuContext.ALBUM -> {
                    SoundprintMenuItem("Move to this album", SoundprintIcons.Disc3) {
                        expanded = false
                        onAction("Move to this album")
                    }
                    SoundprintMenuItem("Add to playlist", SoundprintIcons.Plus) {
                        expanded = false
                        onAction("Playlist")
                    }
                }
                SoundprintSongMenuContext.PLAYLIST -> {
                    SoundprintMenuItem("Move to this playlist", SoundprintIcons.ListMusic) {
                        expanded = false
                        onAction("Move to this playlist")
                    }
                    SoundprintMenuItem("Add to album", SoundprintIcons.Disc3) {
                        expanded = false
                        onAction("Add to album")
                    }
                }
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
            SoundprintMenuDivider()
            when (context) {
                SoundprintSongMenuContext.ALBUM -> SoundprintMenuItem("Remove from album", SoundprintIcons.X, destructive = true) {
                    expanded = false
                    onAction("Remove from album")
                }
                SoundprintSongMenuContext.PLAYLIST -> SoundprintMenuItem("Remove from playlist", SoundprintIcons.X, destructive = true) {
                    expanded = false
                    onAction("Remove from playlist")
                }
                SoundprintSongMenuContext.LIBRARY, SoundprintSongMenuContext.ARTIST -> Unit
            }
            // Keep membership removal above the destructive library action.
            // Recycle Bin is always the final row in every menu context.
            if (context != SoundprintSongMenuContext.LIBRARY) SoundprintMenuDivider()
            SoundprintMenuItem("Move to Recycle Bin", SoundprintIcons.Trash2, destructive = true) {
                expanded = false
                onAction("Recycle")
            }
        }
    }
}
