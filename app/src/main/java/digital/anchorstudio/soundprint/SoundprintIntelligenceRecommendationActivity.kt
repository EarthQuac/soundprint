package digital.anchorstudio.soundprint

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat

/** Opens the exact private recommendation referenced by a SoundPrint intelligence notification. */
class SoundprintIntelligenceRecommendationActivity : ComponentActivity() {
    private lateinit var library: MusicLibraryManager
    private lateinit var playback: SoundprintPlaybackConnection
    private var recommendation by mutableStateOf<SoundprintPrivateRecommendation?>(null)
    private var finishAfterQueuedPlayback = false
    private var savingPlaylist by mutableStateOf(false)
    private var playlistSaved by mutableStateOf(false)
    private var confirmSavePlaylist by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, true)
        library = MusicLibraryManager.getInstance(applicationContext)
        playback = SoundprintPlaybackConnection(
            applicationContext,
            onPlayRequested = {
                if (finishAfterQueuedPlayback && !isFinishing) finish()
            },
            onPlayFailed = { message ->
                finishAfterQueuedPlayback = false
                SoundprintNotificationCenter.error("Couldn't play this mix", message)
            }
        )
        loadRecommendation(intent)
        setContent {
            val current = recommendation
            val tracks = current?.trackIds.orEmpty().mapNotNull(library::song)
                .filter { it.uri.isNotBlank() }
                .distinctBy { it.id }
            val ignoreShortTracks = getSharedPreferences("soundprint_playback_options", MODE_PRIVATE)
                .getBoolean("ignore_short_tracks", false)
            val playableTracks = tracks.filter { !ignoreShortTracks || it.durationMs >= 30_000L }
            MaterialTheme(
                colorScheme = darkColorScheme(
                    primary = Color(0xFFC4B5FD),
                    background = Color(0xFF090A0D),
                    surface = Color(0xFF14141B),
                    onBackground = Color(0xFFF5F5F6),
                    onSurface = Color(0xFFF5F5F6)
                )
            ) {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    Column(
                        modifier = Modifier.fillMaxSize().padding(horizontal = 22.dp, vertical = 18.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp)
                    ) {
                        SoundprintToastHost()
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                "SOUNDPRINT INTELLIGENCE",
                                color = MaterialTheme.colorScheme.primary,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = 1.4.sp
                            )
                            TextButtonLabel("Close", onClick = { finish() })
                        }
                        if (current == null) {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("Recommendation unavailable", fontSize = 23.sp, fontWeight = FontWeight.Bold)
                                Text(
                                    "This private music selection may have expired or its notification is no longer current.",
                                    color = Color(0xFFAAA8B4),
                                    fontSize = 14.sp
                                )
                            }
                        } else {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(current.title, fontSize = 29.sp, fontWeight = FontWeight.Bold, lineHeight = 34.sp)
                                Text(current.reason, color = Color(0xFFAAA8B4), fontSize = 14.sp, lineHeight = 20.sp)
                                Text(
                                    tracks.size.toString() + " matching songs · " +
                                        if (current.source == "PERSONAL_ROUTINE") "Personal routine intelligence" else "Time-based intelligence",
                                    color = MaterialTheme.colorScheme.primary,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                                Button(
                                    onClick = {
                                        if (playableTracks.isNotEmpty()) {
                                            finishAfterQueuedPlayback = true
                                            playback.playTracks(playableTracks, replaceQueue = true)
                                        }
                                    },
                                    enabled = playableTracks.isNotEmpty(),
                                    modifier = Modifier.weight(1f).height(50.dp),
                                    shape = RoundedCornerShape(16.dp)
                                ) {
                                    Text("Play", fontWeight = FontWeight.Bold)
                                }
                                OutlinedButton(
                                    onClick = {
                                        if (tracks.isNotEmpty() && !savingPlaylist && !playlistSaved) confirmSavePlaylist = true
                                    },
                                    enabled = tracks.isNotEmpty() && !savingPlaylist && !playlistSaved,
                                    modifier = Modifier.weight(1f).height(50.dp),
                                    shape = RoundedCornerShape(16.dp)
                                ) {
                                    Text(when { savingPlaylist -> "Saving…"; playlistSaved -> "Saved to Playlists"; else -> "Save playlist" }, fontWeight = FontWeight.SemiBold)
                                }
                            }
                            Text(
                                "This is a private SoundPrint recommendation. It won't appear in Playlists unless you save it.",
                                color = Color(0xFF888692),
                                fontSize = 12.sp,
                                lineHeight = 17.sp
                            )
                            Text("YOUR SONGS", fontSize = 11.sp, color = Color(0xFFAAA8B4), fontWeight = FontWeight.Bold, letterSpacing = 1.2.sp)
                            if (confirmSavePlaylist) {
                                SoundprintConfirmationDialog(
                                    action = SoundprintConfirmationAction.CREATE_PLAYLIST_WITH_TRACKS,
                                    itemName = current.title,
                                    itemCount = tracks.size,
                                    context = SoundprintTabContext.PLAYLIST,
                                    onDismiss = { confirmSavePlaylist = false },
                                    onConfirm = {
                                        confirmSavePlaylist = false
                                        if (savingPlaylist || playlistSaved) return@SoundprintConfirmationDialog
                                        savingPlaylist = true
                                        runCatching {
                                            val existingId = SoundprintIntelligenceStore.savedPlaylistId(this@SoundprintIntelligenceRecommendationActivity, current.id)
                                            if (existingId != null) existingId else {
                                                val createdId = library.createPlaylist(current.title, tracks.map { it.id })
                                                val recorded = runCatching {
                                                    SoundprintIntelligenceStore.markSaved(this@SoundprintIntelligenceRecommendationActivity, current.id, createdId)
                                                }.getOrDefault(false)
                                                if (!recorded) {
                                                    library.deletePlaylist(createdId)
                                                    error("SoundPrint couldn't safely record this save. Please try again.")
                                                }
                                                createdId
                                            }
                                        }.onSuccess { createdId ->
                                            playlistSaved = true
                                            SoundprintNotificationCenter.successWithAction("Saved to Playlists", "Undo") {
                                                runCatching {
                                                    library.deletePlaylist(createdId)
                                                    SoundprintIntelligenceStore.clearSaved(this@SoundprintIntelligenceRecommendationActivity, current.id)
                                                }.onSuccess {
                                                    playlistSaved = false
                                                    SoundprintNotificationCenter.success("Playlist save undone")
                                                }.onFailure {
                                                    SoundprintNotificationCenter.error("Undo failed", it.message ?: "Could not undo the saved playlist.")
                                                }
                                            }
                                        }.onFailure {
                                            savingPlaylist = false
                                            SoundprintNotificationCenter.error("Couldn't save playlist", it.message ?: "Try again.")
                                        }
                                        savingPlaylist = false
                                    }
                                )
                            }
                            LazyColumn(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                itemsIndexed(tracks, key = { _, track -> track.id }) { index, track ->
                                    Row(
                                        modifier = Modifier.fillMaxWidth().background(
                                            if (index % 2 == 0) Color(0xFF111117) else Color.Transparent,
                                            RoundedCornerShape(12.dp)
                                        ).padding(horizontal = 12.dp, vertical = 12.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            (index + 1).toString().padStart(2, '0'),
                                            color = Color(0xFF777582),
                                            fontSize = 11.sp,
                                            modifier = Modifier.width(28.dp)
                                        )
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(track.title, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                            Text(track.artist, fontSize = 12.sp, color = Color(0xFFAAA8B4), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        }
                                        Text(
                                            durationLabel(track.durationMs),
                                            fontSize = 11.sp,
                                            color = Color(0xFF777582)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        loadRecommendation(intent)
    }

    private fun loadRecommendation(intent: android.content.Intent?) {
        val id = intent?.getStringExtra(EXTRA_RECOMMENDATION_ID)
        recommendation = id?.let { SoundprintIntelligenceStore.get(this, it) }
        val savedPlaylistId = id?.let { SoundprintIntelligenceStore.savedPlaylistId(this, it) }
        playlistSaved = savedPlaylistId != null && library.playlists().any { it.id == savedPlaylistId }
        if (savedPlaylistId != null && !playlistSaved && id != null) {
            SoundprintIntelligenceStore.clearSaved(this, id)
        }
        savingPlaylist = false
    }

    override fun onDestroy() {
        if (::playback.isInitialized) playback.close()
        super.onDestroy()
    }

    private fun durationLabel(durationMs: Long): String {
        val seconds = (durationMs.coerceAtLeast(0L) / 1000L).toInt()
        return "%d:%02d".format(seconds / 60, seconds % 60)
    }

    companion object {
        const val EXTRA_RECOMMENDATION_ID = "soundprint_recommendation_id"
    }
}

@androidx.compose.runtime.Composable
private fun TextButtonLabel(label: String, onClick: () -> Unit) {
    androidx.compose.material3.TextButton(onClick = onClick) {
        Text(label, color = Color(0xFFAAA8B4), fontSize = 13.sp)
    }
}
