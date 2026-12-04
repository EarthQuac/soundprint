package digital.anchorstudio.soundprint

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

@Composable
internal fun VibeBlenderPanel(
    context: Context,
    libraryManager: MusicLibraryManager,
    playback: SoundprintPlaybackConnection,
    scanPending: Int
) {
    val blender = remember(context, libraryManager) { VibeBlender(context, libraryManager) }
    var expanded by remember { mutableStateOf(false) }
    var vibeAId by remember { mutableStateOf("rainy_night_drive") }
    var vibeBId by remember { mutableStateOf("villain_arc") }
    var weightB by remember { mutableStateOf(0.30f) }
    var matches by remember { mutableStateOf(emptyList<ScoredTrack>()) }
    var matchCount by remember { mutableStateOf(0) }
    var saving by remember { mutableStateOf(false) }
    var playlistName by remember { mutableStateOf("Rainy Night Drive × Villain Arc") }
    var savedName by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(blender, expanded, vibeAId, vibeBId, weightB, scanPending > 0) {
        if (!expanded) return@LaunchedEffect
        loading = true
        errorMessage = null
        delay(120L)
        try {
            val result = withContext(Dispatchers.IO) {
                blender.evaluateBlend(vibeAId, vibeBId, weightB, limit = 30)
            }
            matches = result.matches
            matchCount = result.matchingTrackCount
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (error: Exception) {
            matches = emptyList()
            matchCount = 0
            errorMessage = error.message ?: "The blended mix could not be refreshed."
        } finally {
            loading = false
        }
    }

    LaunchedEffect(vibeAId, vibeBId, weightB) { savedName = null }

    val vibeA = SoundprintMood.entries.first { it.id == vibeAId }
    val vibeB = SoundprintMood.entries.first { it.id == vibeBId }

    Column(
        Modifier.fillMaxWidth()
            .padding(bottom = 22.dp)
            .clip(RoundedCornerShape(20.dp))
            .background(MaterialTheme.colorScheme.surface)
            .clickable(enabled = !expanded) { expanded = true }
            .padding(16.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("VIBE BLENDER", fontSize = 10.sp, letterSpacing = 1.35.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                Text("Mix Vibes", Modifier.padding(top = 4.dp), fontSize = 19.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
                Text("Blend two moods into one custom discovery mix.", Modifier.padding(top = 3.dp), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            ProFeatureBadge()
            TextButton(onClick = { expanded = !expanded }) { Text(if (expanded) "Close" else "Mix") }
        }
        if (expanded) {
            Row(Modifier.fillMaxWidth().padding(top = 14.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                VibePicker("VIBE A", vibeA, SoundprintMood.entries, Modifier.weight(1f)) { id ->
                    vibeAId = id
                    if (vibeBId == id) vibeBId = SoundprintMood.entries.first { it.id != id }.id
                }
                VibePicker("VIBE B", vibeB, SoundprintMood.entries.filter { it.id != vibeAId }, Modifier.weight(1f)) { vibeBId = it }
            }
            Text(
                "${((1f - weightB) * 100f).toInt()}% ${vibeA.title}  /  ${(weightB * 100f).toInt()}% ${vibeB.title}",
                Modifier.padding(top = 8.dp), fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface
            )
            Slider(value = weightB, onValueChange = { weightB = it }, valueRange = 0f..1f, steps = 9)
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(if (loading) "Updating mix…" else "$matchCount matching tracks", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
                    Text("Cosine similarity ≥ 0.22 · Top 30 ranked", Modifier.padding(top = 2.dp), fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (scanPending > 0) Text("Scan in progress", fontSize = 10.sp, color = MaterialTheme.colorScheme.primary)
            }
            errorMessage?.let { Text(it, Modifier.padding(top = 8.dp), fontSize = 11.sp, color = MaterialTheme.colorScheme.error) }
            if (matches.isEmpty()) {
                Text(
                    when {
                        loading -> "Re-ranking your cached songs…"
                        errorMessage != null -> "The mix could not be updated. Adjust the blend or try again."
                        scanPending > 0 -> "Your mix will fill in as the library scan finishes."
                        else -> "No cached tracks meet this blend yet. Try another balance or scan your library."
                    },
                    Modifier.padding(top = 8.dp), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                Column(Modifier.fillMaxWidth().padding(top = 8.dp)) {
                    matches.take(3).forEach { scored ->
                        Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(scored.track.title, fontSize = 11.sp, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(scored.track.artist, fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            Text("${(scored.score * 100f).toInt()}%", fontSize = 10.sp, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }
            Row(Modifier.fillMaxWidth().padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = { if (SoundprintProGate.hasPro) playback.playTracks(matches.map { it.track }) },
                    enabled = matches.isNotEmpty() && !loading && errorMessage == null,
                    modifier = Modifier.weight(1f)
                ) { Text("Play mix") }
                OutlinedButton(
                    onClick = { playlistName = "${vibeA.title} × ${vibeB.title}"; saving = true },
                    enabled = matches.isNotEmpty() && !loading && errorMessage == null,
                    modifier = Modifier.weight(1f)
                ) { Text("Save playlist") }
            }
            savedName?.let { Text("Saved to Playlists · $it", Modifier.padding(top = 7.dp), fontSize = 10.sp, color = Color(0xFF32A56A)) }
        }
    }

    if (saving) {
        AlertDialog(
            onDismissRequest = { saving = false },
            title = { Text("Save blended playlist") },
            text = {
                OutlinedTextField(value = playlistName, onValueChange = { playlistName = it }, label = { Text("Playlist name") }, singleLine = true)
            },
            confirmButton = {
                TextButton(onClick = {
                    if (SoundprintProGate.hasPro && playlistName.isNotBlank() && matches.isNotEmpty()) {
                        libraryManager.createPlaylist(playlistName.trim(), matches.map { it.track.id })
                        savedName = playlistName.trim()
                        saving = false
                    }
                }, enabled = playlistName.isNotBlank() && matches.isNotEmpty() && !loading && errorMessage == null) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { saving = false }) { Text("Cancel") } }
        )
    }
}

@Composable
private fun VibePicker(
    label: String,
    selected: SoundprintMood,
    options: List<SoundprintMood>,
    modifier: Modifier = Modifier,
    onSelect: (String) -> Unit
) {
    var menuOpen by remember { mutableStateOf(false) }
    Column(modifier) {
        Text(label, fontSize = 9.sp, letterSpacing = 1.1.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurfaceVariant)
        TextButton(onClick = { menuOpen = true }, modifier = Modifier.fillMaxWidth()) {
            Text(selected.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
            options.forEach { option ->
                DropdownMenuItem(text = { Text(option.title) }, onClick = { onSelect(option.id); menuOpen = false })
            }
        }
    }
}
