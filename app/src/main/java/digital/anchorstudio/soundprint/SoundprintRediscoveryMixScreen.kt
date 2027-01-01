package digital.anchorstudio.soundprint

import androidx.compose.foundation.layout.heightIn
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The page behind the arrow on the Home rediscovery card: the mix's songs with Play, Shuffle
 * and Save playlist.
 */
@Composable
internal fun SoundprintRediscoveryMixScreen(
    tracks: List<MusicTrack>,
    artworkUri: String?,
    libraryManager: MusicLibraryManager,
    playback: SoundprintPlaybackConnection,
    onBack: () -> Unit,
    onPlay: (shuffle: Boolean) -> Unit
) {
    BackHandler(onBack = onBack)
    val scope = rememberCoroutineScope()
    var saving by remember { mutableStateOf(false) }
    var saved by remember { mutableStateOf(false) }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        item {
            Box(Modifier.fillMaxWidth().heightIn(min = 190.dp)) {
                RediscoveryBackdrop(artworkUri, Modifier.matchParentSize())
                Box(
                    Modifier.matchParentSize().background(
                        Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.45f), Color.Black.copy(alpha = 0.86f)))
                    )
                )
                IconButton(onClick = onBack, modifier = Modifier.padding(start = 4.dp, top = 12.dp)) {
                    SoundprintIcon(SoundprintIcons.ChevronLeft, "Back", tint = Color.White)
                }
                Column(
                    modifier = Modifier.align(Alignment.BottomStart).padding(start = 20.dp, end = 20.dp, top = 60.dp, bottom = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text("REDISCOVER", fontSize = 10.sp, letterSpacing = 1.4.sp, fontWeight = FontWeight.Bold, color = Color.White.copy(alpha = 0.72f))
                    Text("Haven't heard these in a while?", fontSize = 22.sp, lineHeight = 27.sp, fontWeight = FontWeight.Bold, color = Color.White)
                    Text("${tracks.size} songs from across your music library", fontSize = 13.sp, color = Color.White.copy(alpha = 0.86f))
                }
            }

            Column(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                SoundprintControlGroup(115.dp, 2) {
                    Button(
                        onClick = { onPlay(false) },
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                        shape = RoundedCornerShape(28.dp),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary
                        )
                    ) {
                        SoundprintIcon(SoundprintIcons.Play, null, Modifier.size(17.dp))
                        Spacer(Modifier.width(5.dp))
                        Text("Play", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    }
                    Button(
                        onClick = { onPlay(true) },
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                        shape = RoundedCornerShape(28.dp),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.surface,
                            contentColor = MaterialTheme.colorScheme.onSurface
                        )
                    ) {
                        SoundprintIcon(SoundprintIcons.Shuffle, null, Modifier.size(17.dp))
                        Spacer(Modifier.width(5.dp))
                        Text("Shuffle", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
                OutlinedButton(
                    onClick = {
                        scope.launch {
                            saving = true
                            val name = "Rediscovery mix " +
                                java.text.SimpleDateFormat("MMM d", java.util.Locale.getDefault()).format(java.util.Date())
                            runCatching {
                                withContext(Dispatchers.IO) { libraryManager.createPlaylist(name, tracks.map { it.id }) }
                            }.onSuccess {
                                saved = true
                                SoundprintNotificationCenter.success("Saved as $name")
                            }.onFailure {
                                SoundprintNotificationCenter.error(it.message ?: "Could not save this playlist.")
                            }
                            saving = false
                        }
                    },
                    enabled = !saving && !saved,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    shape = RoundedCornerShape(28.dp)
                ) {
                    SoundprintIcon(if (saved) SoundprintIcons.Check else SoundprintIcons.Save, null, Modifier.size(17.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(if (saved) "Saved to your playlists" else "Save playlist", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
        itemsIndexed(tracks, key = { _, track -> track.id }) { index, track ->
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp).clip(RoundedCornerShape(12.dp))
                    .background(MaterialTheme.colorScheme.surface)
                    .clickable { playback.playTracks(tracks, index, replaceQueue = true, openNowPlayingIfSameTrackIsPlaying = true) }
                    .padding(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                NativeArtwork(track.artworkUri, track.id, Modifier.size(42.dp), 9)
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(track.title, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(track.artist, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}
