package digital.anchorstudio.soundprint

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

/**
 * Shared compact song metadata editor. The caller owns persistence so every library
 * surface can use the same UI and save through the same MusicLibraryManager method.
 */
@Composable
internal fun SoundprintEditSongInfoPanel(
    track: MusicTrack,
    busy: Boolean = false,
    onDismiss: () -> Unit,
    onSave: (MusicTrack) -> Unit
) {
    var title by remember(track.id) { mutableStateOf(track.title) }
    var artist by remember(track.id) { mutableStateOf(track.artist) }
    var albumArtist by remember(track.id) { mutableStateOf(track.albumArtist) }
    var year by remember(track.id) { mutableStateOf(track.year.takeIf { it > 0 }?.toString().orEmpty()) }
    var genre by remember(track.id) { mutableStateOf(track.genre) }
    var artworkUri by remember(track.id) { mutableStateOf(track.artworkUri) }

    val context = LocalContext.current
    val artworkPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            runCatching {
                // Keep the selected artwork readable after the picker activity closes.
                context.contentResolver
                    .takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            artworkUri = uri.toString()
        }
    }

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text("Edit song info") },
        text = {
            Column(
                Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(9.dp)
            ) {
                OutlinedTextField(
                    value = title, onValueChange = { title = it },
                    modifier = Modifier.fillMaxWidth(), label = { Text("Song title") },
                    singleLine = true, colors = soundprintOutlinedFieldColors()
                )
                OutlinedTextField(
                    value = artist, onValueChange = { artist = it },
                    modifier = Modifier.fillMaxWidth(), label = { Text("Artist") },
                    singleLine = true, colors = soundprintOutlinedFieldColors()
                )
                OutlinedTextField(
                    value = albumArtist, onValueChange = { albumArtist = it },
                    modifier = Modifier.fillMaxWidth(), label = { Text("Album artist") },
                    singleLine = true, colors = soundprintOutlinedFieldColors()
                )
                OutlinedTextField(
                    value = year, onValueChange = { year = it.filter(Char::isDigit).take(4) },
                    modifier = Modifier.fillMaxWidth(), label = { Text("Year") },
                    singleLine = true, colors = soundprintOutlinedFieldColors()
                )
                SoundprintGenreMenu(
                    value = genre,
                    suggestions = emptyList(),
                    onSelect = { genre = it },
                    modifier = Modifier.fillMaxWidth()
                )
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    NativeArtwork(artworkUri, track.id, Modifier.size(48.dp), 9)
                    Column(Modifier.weight(1f)) {
                        Text("Artwork", style = MaterialTheme.typography.labelLarge)
                        Text(
                            if (artworkUri.isNullOrBlank()) "Use embedded or choose an image"
                            else "Custom artwork selected",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    TextButton(enabled = !busy, onClick = {
                        artworkPicker.launch(arrayOf("image/*"))
                    }) { Text("Choose") }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = !busy && title.isNotBlank() && (year.isBlank() || year.toIntOrNull()?.let { it in 1000..2100 } == true),
                onClick = {
                    onSave(
                        track.copy(
                            title = title.trim(),
                            artist = artist.trim(),
                            albumArtist = albumArtist.trim(),
                            year = year.toIntOrNull()?.takeIf { it in 1000..2100 } ?: 0,
                            genre = genre.trim(),
                            artworkUri = artworkUri
                        )
                    )
                }
            ) { Text(if (busy) "Saving…" else "Save changes") }
        },
        dismissButton = {
            TextButton(enabled = !busy, onClick = onDismiss) { Text("Cancel") }
        }
    )
}
