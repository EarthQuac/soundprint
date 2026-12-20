package digital.anchorstudio.soundprint

import android.content.Context
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

private data class BlenderMoodSelection(val id: String, val weight: Float = 1f)

/** Compact top-right Discover action, matching the TwinSense entry-point treatment. */
@Composable
internal fun VibeBlenderEntry(onClick: () -> Unit) {
    Surface(
        modifier = Modifier.size(width = 148.dp, height = 40.dp).clip(CircleShape).clickable(onClick = onClick),
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.75f))
    ) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 11.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center) {
            SoundprintIcon(SoundprintIcons.SlidersHorizontal, "Vibe Blender", Modifier.size(17.dp), tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.size(7.dp))
            Text("Vibe Blender", fontSize = 11.sp, fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface, maxLines = 1, softWrap = false)
            Spacer(Modifier.size(4.dp))
            ProFeatureBadge()
        }
    }
}

@Composable
internal fun VibeBlenderPanel(
    context: Context,
    libraryManager: MusicLibraryManager,
    playback: SoundprintPlaybackConnection,
    scanPending: Int,
    expanded: Boolean,
    onClose: () -> Unit
) {
    val blender = remember(context, libraryManager) { VibeBlender(context, libraryManager) }
    val selectedMoods = remember {
        mutableStateListOf(
            BlenderMoodSelection("feel_good"),
            BlenderMoodSelection("energize"),
            BlenderMoodSelection("romantic")
        )
    }
    var addMoodOpen by remember { mutableStateOf(false) }
    var matches by remember { mutableStateOf(emptyList<ScoredTrack>()) }
    var matchCount by remember { mutableStateOf(0) }
    var saving by remember { mutableStateOf(false) }
    var playlistName by remember { mutableStateOf("Feel good × Energize × Romantic") }
    var savedName by remember { mutableStateOf<String?>(null) }
    var confirmSavePlaylist by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var saveError by remember { mutableStateOf<String?>(null) }

    val selectionSignature = selectedMoods.joinToString("|") { "${it.id}:${it.weight}" }
    val selectedIds = selectedMoods.map { it.id }.toSet()
    val totalWeight = selectedMoods.sumOf { it.weight.toDouble() }.toFloat().coerceAtLeast(0.0001f)
    val normalizedWeights = selectedMoods.associate { it.id to (it.weight / totalWeight) }
    val selectedDefinitions = selectedMoods.mapNotNull { selection ->
        SoundprintMood.entries.firstOrNull { it.id == selection.id && it.category == "Main Mood" }?.let { it to selection.weight }
    }

    LaunchedEffect(blender, expanded, selectionSignature, scanPending > 0) {
        if (!expanded) return@LaunchedEffect
        loading = true
        errorMessage = null
        delay(180L)
        try {
            val result = withContext(Dispatchers.IO) { blender.evaluateBlend(normalizedWeights, limit = 30) }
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
    LaunchedEffect(selectionSignature) {
        savedName = null
        saveError = null
    }

    AnimatedVisibility(visible = expanded, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
        Column(
            Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 16.dp)
                .clip(RoundedCornerShape(26.dp))
                .background(Brush.linearGradient(listOf(
                    MaterialTheme.colorScheme.primary.copy(alpha = 0.13f),
                    MaterialTheme.colorScheme.tertiary.copy(alpha = 0.075f),
                    MaterialTheme.colorScheme.surface
                )))
                .border(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.30f), RoundedCornerShape(26.dp))
                .padding(17.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(30.dp).clip(RoundedCornerShape(10.dp))
                            .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)), contentAlignment = Alignment.Center) {
                            SoundprintIcon(SoundprintIcons.SlidersHorizontal, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
                        }
                        Spacer(Modifier.width(9.dp))
                        Text("SOUNDPRINT STUDIO", fontSize = 9.sp, letterSpacing = 1.5.sp,
                            fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                    }
                    Text("Blend your own sound.", Modifier.padding(top = 9.dp), fontSize = 21.sp,
                        fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
                    Text("Blend up to six Main Moods. Shape the balance. Get a mix from your library.",
                        Modifier.padding(top = 4.dp), fontSize = 11.sp, lineHeight = 16.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                TextButton(onClick = onClose) { Text("Close") }
            }

            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp))
                    .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.78f))
                    .border(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f), RoundedCornerShape(18.dp))
                    .padding(13.dp),
                verticalArrangement = Arrangement.spacedBy(11.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("YOUR VIBE RECIPE", fontSize = 9.sp, letterSpacing = 1.25.sp,
                            fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text("${selectedMoods.size} of ${VibeBlender.MAX_BLEND_MOODS} moods selected",
                            Modifier.padding(top = 3.dp), fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface)
                    }
                    Box {
                        OutlinedButton(onClick = { addMoodOpen = true }, enabled = selectedMoods.size < VibeBlender.MAX_BLEND_MOODS) {
                            Text("＋ Add mood", fontSize = 11.sp)
                        }
                        SoundprintDropdownMenu(expanded = addMoodOpen, onDismissRequest = { addMoodOpen = false }) {
                            SoundprintMood.entries.filter { it.category == "Main Mood" && it.id !in selectedIds }.forEach { mood ->
                                DropdownMenuItem(
                                    text = { Text(mood.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                    onClick = { selectedMoods.add(BlenderMoodSelection(mood.id)); addMoodOpen = false }
                                )
                            }
                        }
                    }
                }

                selectedDefinitions.forEach { (mood, weight) ->
                    val index = selectedMoods.indexOfFirst { it.id == mood.id }
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(mood.title, fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onSurface)
                                Text("${(weight / totalWeight * 100f).toInt()}% influence",
                                    fontSize = 10.sp, color = MaterialTheme.colorScheme.primary)
                            }
                            if (selectedMoods.size > 2) {
                                TextButton(onClick = { if (index in selectedMoods.indices) selectedMoods.removeAt(index) }) {
                                    Text("Remove", fontSize = 10.sp, color = MaterialTheme.colorScheme.error)
                                }
                            }
                        }
                        Slider(
                            value = weight,
                            onValueChange = { value ->
                                if (index in selectedMoods.indices) selectedMoods[index] = selectedMoods[index].copy(weight = value)
                            },
                            valueRange = 0.1f..1f,
                            steps = 8
                        )
                    }
                }
                Text("Weights are relative. Soundprint normalizes them into one combined vibe.",
                    fontSize = 10.sp, lineHeight = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(if (loading) "Crafting your mix…" else "$matchCount tracks in your blend",
                        fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
                    Text("Top 30 ranked using your saved CLAP2 mood profiles",
                        Modifier.padding(top = 3.dp), fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (scanPending > 0) Text("SCAN IN PROGRESS", fontSize = 9.sp, fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary)
            }

            errorMessage?.let { Text(it, fontSize = 11.sp, lineHeight = 16.sp, color = MaterialTheme.colorScheme.error) }

            if (matches.isEmpty()) {
                Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
                    .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.68f)).padding(15.dp)) {
                    Text(when {
                        loading -> "Finding the tracks that fit your recipe…"
                        errorMessage != null -> "The mix could not be updated. Adjust the recipe or try again."
                        scanPending > 0 -> "Your blend will fill in as the library scan finishes."
                        else -> "No saved mood profiles match this blend yet. Run or retry the offline mood scan, or try another combination."
                    }, fontSize = 11.sp, lineHeight = 17.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            } else {
                Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
                    .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.78f))
                    .border(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.48f), RoundedCornerShape(16.dp))
                    .padding(horizontal = 13.dp, vertical = 7.dp)) {
                    matches.take(5).forEachIndexed { index, scored ->
                        Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text((index + 1).toString().padStart(2, '0'), fontSize = 10.sp,
                                color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
                            Column(Modifier.weight(1f).padding(start = 10.dp)) {
                                Text(scored.track.title, fontSize = 11.sp, fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(scored.track.artist, fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            Text("${(scored.score * 100f).toInt()}%", fontSize = 10.sp,
                                color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }

            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                Button(
                    onClick = {
                        if (SoundprintProGate.hasVerifiedProAccess() && matches.isNotEmpty()) playback.playTracks(matches.map { it.track })
                        else SoundprintProGate.require("Vibe Blender")
                    },
                    enabled = matches.isNotEmpty() && !loading && errorMessage == null,
                    modifier = Modifier.weight(1f)
                ) { Text("Play blend", fontSize = 11.sp) }
                OutlinedButton(
                    onClick = {
                        playlistName = selectedDefinitions.joinToString(" × ") { it.first.title }
                        saving = true
                        saveError = null
                    },
                    enabled = matches.isNotEmpty() && !loading && errorMessage == null,
                    modifier = Modifier.weight(1f)
                ) { Text("Save playlist", fontSize = 11.sp) }
            }
            savedName?.let { Text("✓ Saved to Playlists · $it", fontSize = 10.sp, color = Color(0xFF32A56A)) }
            saveError?.let { Text(it, fontSize = 10.sp, color = MaterialTheme.colorScheme.error) }
        }
    }

    if (confirmSavePlaylist) {
        SoundprintConfirmationDialog(
            action = SoundprintConfirmationAction.CREATE_PLAYLIST_WITH_TRACKS,
            itemName = playlistName.trim(),
            itemCount = matches.size,
            context = SoundprintTabContext.LIBRARY,
            onDismiss = { confirmSavePlaylist = false },
            onConfirm = {
                confirmSavePlaylist = false
                val safeName = playlistName.trim()
                val trackIds = matches.map { it.track.id }
                runCatching { libraryManager.createPlaylist(safeName, trackIds) }
                    .onSuccess { createdId ->
                        savedName = safeName
                        saveError = null
                        SoundprintNotificationCenter.successWithAction("Playlist saved", "Undo") {
                            runCatching { libraryManager.deletePlaylist(createdId) }
                                .onSuccess {
                                    savedName = null
                                    SoundprintNotificationCenter.success("Playlist save undone")
                                }
                                .onFailure { SoundprintNotificationCenter.error("Undo failed", it.message ?: "Could not remove the saved playlist.") }
                        }
                    }
                    .onFailure { saveError = it.message ?: "Playlist could not be saved. Try again." }
            }
        )
    }

    if (saving) {
        AlertDialog(
            onDismissRequest = { saving = false },
            title = { Text("Save your vibe recipe") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = playlistName, onValueChange = { playlistName = it.take(60) },
                        label = { Text("Playlist name") }, singleLine = true)
                    Text("The current top 30 matches will be saved as a playlist.",
                        fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    if (!SoundprintProGate.hasVerifiedProAccess()) {
                        SoundprintProGate.require("Vibe Blender")
                        return@TextButton
                    }
                    val safeName = playlistName.trim()
                    if (safeName.isBlank() || matches.isEmpty()) return@TextButton
                    confirmSavePlaylist = true
                    saving = false
                }, enabled = playlistName.isNotBlank() && matches.isNotEmpty() && !loading) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { saving = false }) { Text("Cancel") } }
        )
    }
}
