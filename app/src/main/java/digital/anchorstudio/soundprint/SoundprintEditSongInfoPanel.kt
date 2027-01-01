package digital.anchorstudio.soundprint

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Shared, compact song metadata editor. Callers persist the returned MusicTrack
 * through MusicLibraryManager so all entry points have identical behavior.
 */
@Composable
internal fun SoundprintEditSongInfoPanel(
    track: MusicTrack,
    busy: Boolean = false,
    suggestions: List<SoundprintGenreSuggestion> = emptyList(),
    onDismiss: () -> Unit,
    onSave: (MusicTrack) -> Unit
) {
    var title by remember(track.id) { mutableStateOf(track.title) }
    var artist by remember(track.id) { mutableStateOf(track.artist) }
    var album by remember(track.id) { mutableStateOf(track.album) }
    var albumArtist by remember(track.id) { mutableStateOf(track.albumArtist) }
    var year by remember(track.id) { mutableStateOf(track.year.takeIf { it > 0 }?.toString().orEmpty()) }
    var genre by remember(track.id) { mutableStateOf(track.genre) }
    var artworkUri by remember(track.id) { mutableStateOf(track.artworkUri) }
    var artworkError by remember(track.id) { mutableStateOf<String?>(null) }
    var showArtworkPicker by remember(track.id) { mutableStateOf(false) }

    val context = LocalContext.current
    val artworkAccess = LocalSoundprintProUiAccess.current
    val hasChanges = title.trim() != track.title ||
        artist.trim() != track.artist ||
        album.trim() != track.album ||
        albumArtist.trim() != track.albumArtist ||
        (year.toIntOrNull()?.takeIf { it in 1000..2100 } ?: 0) != track.year ||
        genre.trim() != track.genre ||
        (artworkAccess.entitled && artworkUri != track.artworkUri)
    val artworkPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val persisted = runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
            if (persisted.isSuccess) {
                artworkUri = uri.toString()
                artworkError = null
            } else {
                artworkError = "Couldn't keep access to that image. Please choose another."
            }
        }
    }

    SoundprintTab(
        title = "Edit song info",
        subtitle = "Update the details shown in your music library",
        icon = SoundprintIcons.Pencil,
        context = SoundprintTabContext.LIBRARY,
        onDismissRequest = { if (!busy) onDismiss() },
        dismissEnabled = !busy,
        content = {
            Column(verticalArrangement = Arrangement.spacedBy(11.dp)) {
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Song title") },
                    singleLine = true,
                    shape = RoundedCornerShape(15.dp),
                    colors = soundprintOutlinedFieldColors()
                )
                OutlinedTextField(
                    value = artist,
                    onValueChange = { artist = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Artist") },
                    singleLine = true,
                    shape = RoundedCornerShape(15.dp),
                    colors = soundprintOutlinedFieldColors()
                )
                OutlinedTextField(
                    value = album,
                    onValueChange = { album = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Album") },
                    singleLine = true,
                    shape = RoundedCornerShape(15.dp),
                    colors = soundprintOutlinedFieldColors()
                )
                OutlinedTextField(
                    value = albumArtist,
                    onValueChange = { albumArtist = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Album artist") },
                    singleLine = true,
                    shape = RoundedCornerShape(15.dp),
                    colors = soundprintOutlinedFieldColors()
                )
                OutlinedTextField(
                    value = year,
                    onValueChange = { year = it.filter(Char::isDigit).take(4) },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Release year") },
                    placeholder = { Text("e.g. 2025") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    shape = RoundedCornerShape(15.dp),
                    colors = soundprintOutlinedFieldColors()
                )
                SoundprintGenreMenu(
                    value = genre,
                    suggestions = suggestions,
                    onSelect = { genre = it },
                    modifier = Modifier.fillMaxWidth()
                )
                Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                    Text(
                        "Artwork",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    ProFeatureGate(
                        modifier = Modifier.fillMaxWidth(),
                        featureKey = "song_custom_artwork"
                    ) {
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(17.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                            onClick = { if (!busy && SoundprintProGate.require("Custom artwork")) showArtworkPicker = true }
                        ) {
                            SoundprintArtworkRow(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                cover = { NativeArtwork(artworkUri, track.id, Modifier.size(54.dp), 12) },
                                details = {
                                    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        Text(
                                            if (artworkUri.isNullOrBlank()) "Choose artwork" else if (SoundprintArtwork.isBundledUri(context, artworkUri)) "SoundPrint artwork selected" else "Custom artwork selected",
                                            modifier = Modifier.fillMaxWidth(),
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = FontWeight.Medium,
                                            color = MaterialTheme.colorScheme.onSurface
                                        )
                                        Text(
                                            "Choose from SoundPrint catalogue or your device",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                },
                                action = {
                                    OutlinedButton(
                                        enabled = !busy,
                                        onClick = { if (SoundprintProGate.require("Custom artwork")) showArtworkPicker = true },
                                        shape = RoundedCornerShape(50),
                                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp)
                                    ) {
                                        ProFeatureBadge()
                                        Text("Change", fontSize = 12.sp, lineHeight = 17.sp, fontWeight = FontWeight.SemiBold)
                                    }
                                }
                            )
                        }
                    }
                    artworkError?.let {
                        Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        },
        actionsContent = {
            SoundprintControlGroup(minCell = 112.dp, maxColumns = 2, gap = 9.dp) {
                SoundprintTabActionButton(
                    SoundprintTabAction("Cancel", onClick = onDismiss, enabled = !busy),
                    Modifier.weight(1f)
                )
                SoundprintTabActionButton(
                    SoundprintTabAction(
                        if (busy) "Saving…" else "Save changes",
                        style = SoundprintTabActionStyle.PRIMARY,
                        icon = SoundprintIcons.Save,
                        enabled = !busy && hasChanges && title.isNotBlank() && validSongYear(year),
                        onClick = {
                            onSave(
                                track.copy(
                                    title = title.trim(),
                                    artist = artist.trim(),
                                    album = album.trim(),
                                    albumArtist = albumArtist.trim(),
                                    year = year.toIntOrNull()?.takeIf { it in 1000..2100 } ?: 0,
                                    genre = genre.trim(),
                                    artworkUri = if (artworkAccess.entitled) artworkUri else track.artworkUri
                                )
                            )
                        }
                    ),
                    Modifier.weight(1f)
                )
            }
        }
    )

    if (showArtworkPicker) {
        SoundprintArtworkPickerDialog(
            currentUri = artworkUri,
            onDismiss = { showArtworkPicker = false },
            onChooseFromDevice = {
                showArtworkPicker = false
                artworkPicker.launch(arrayOf("image/*"))
            },
            onSelect = { selectedUri ->
                artworkUri = selectedUri
                artworkError = null
                showArtworkPicker = false
            }
        )
    }
}

private fun validSongYear(value: String): Boolean =
    value.isBlank() || value.toIntOrNull()?.let { it in 1000..2100 } == true
