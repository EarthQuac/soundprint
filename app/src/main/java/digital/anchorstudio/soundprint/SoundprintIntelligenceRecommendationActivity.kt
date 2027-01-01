package digital.anchorstudio.soundprint

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal fun SoundprintPrivateRecommendation.availableSongs(byId: Map<String, MusicTrack>) =
    trackIds.mapNotNull { byId[it]?.takeIf { song -> song.isAvailable && song.uri.isNotBlank() } }

class SoundprintIntelligenceRecommendationActivity : ComponentActivity() {
    private data class Mix(val item: SoundprintPrivateRecommendation, val songs: List<MusicTrack>, val saved: Boolean)

    private lateinit var library: MusicLibraryManager
    private lateinit var playback: SoundprintPlaybackConnection
    private var requestedId = ""
    private var loadJob: Job? = null
    private var mix by mutableStateOf<Mix?>(null)
    private var notice by mutableStateOf<String?>(null)
    private var retryable by mutableStateOf(false)
    private var confirmSave by mutableStateOf(false)
    private var saving by mutableStateOf<String?>(null)
    private var playing by mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.prepareSoundprintWindow()
        library = MusicLibraryManager.getInstance(applicationContext)
        playback = SoundprintPlaybackConnection(applicationContext,
            onPlayRequested = { if (playing == requestedId && !isFinishing) finish() },
            onPlayFailed = { message ->
                playing = null
                SoundprintNotificationCenter.error("Couldn't play this mix", message)
            }
        )
        loadRecommendation(savedInstanceState?.getString(EXTRA_RECOMMENDATION_ID) ?: intent.mixId())
        setContent {
            val theme by SoundprintPreferences.themeSettings(applicationContext).collectAsState(initial = SoundprintThemeSettings())
            val dark = when (theme.themeMode) {
                "light" -> false
                "system" -> isSystemInDarkTheme()
                else -> true
            }
            val colors = palette(theme.palette, dark)
            SoundprintSystemBars(window, colors.background, dark)
            MaterialTheme(colorScheme = soundprintColorScheme(colors, dark, theme.palette), shapes = SoundprintShapes) {
                CompositionLocalProvider(
                    LocalSoundprintDarkTheme provides dark,
                    LocalSoundprintThemeTokens provides colors,
                    LocalSoundprintProUiAccess provides SoundprintProUiAccess(entitled = SoundprintProGate.hasPro),
                    LocalTextStyle provides MaterialTheme.typography.bodyMedium.copy(fontFamily = SoundprintFontFamily)
                ) {
                    Surface(Modifier.fillMaxSize(), color = colors.background, contentColor = colors.foreground) {
                        Box(Modifier.fillMaxSize().safeDrawingPadding()) {
                            val current = mix
                            if (current != null && SoundprintProGate.hasPro) {
                                key(current.item.id) {
                                    // Both Android and in-app nudges open this account-verified mix directly.
                                    MixContent(current)
                                }
                            } else {
                                Column(Modifier.align(Alignment.Center).padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                                    if (notice == null && current == null) CircularProgressIndicator()
                                    else {
                                        Text(notice ?: "Check your Pro access to open this mix.")
                                        if (retryable || current != null) TextButton(onClick = { loadRecommendation(requestedId) }) { Text("Retry") }
                                    }
                                }
                            }
                            IconButton(onClick = { finish() }, modifier = Modifier.align(Alignment.TopEnd).padding(8.dp)) {
                                SoundprintIcon(SoundprintIcons.X, "Close mix")
                            }
                            SoundprintNotificationHost()
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun MixContent(current: Mix) {
        val item = current.item
        val songs = current.songs
        val cutoffSeconds = SoundprintImportPreferences.playbackCutoffSeconds(applicationContext)
        val canPlay = songs.any { !isShortTrack(it.durationMs, cutoffSeconds) }
        LazyColumn(Modifier.fillMaxSize().padding(horizontal = 20.dp)) {
            item {
                Text(item.title, Modifier.padding(top = 20.dp, end = 44.dp), style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                Text(if (songs.size == 1) "1 matching song" else "${songs.size} matching songs",
                    color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge)
                SoundprintControlGroup(139.dp, 2, Modifier.padding(vertical = 18.dp), gap = 12.dp) {
                    Button(enabled = canPlay && playing == null, modifier = Modifier.weight(1f).heightIn(min = 48.dp), onClick = {
                        if (SoundprintIntelligenceStore.get(applicationContext, item.id) == item) {
                            playing = item.id
                            playback.playTracks(songs, replaceQueue = true)
                        } else loadRecommendation(item.id)
                    }) {
                        SoundprintIcon(SoundprintIcons.Play, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Play")
                    }
                    OutlinedButton(enabled = !current.saved && saving == null, modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                        onClick = { confirmSave = true }) {
                        SoundprintIcon(if (current.saved) SoundprintIcons.Check else SoundprintIcons.Save, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(when { current.saved -> "Saved"; saving == item.id -> "Saving…"; else -> "Save" })
                    }
                }
                if (!canPlay) Text("Short tracks are excluded by your playback settings.", style = MaterialTheme.typography.bodySmall)
            }
            items(songs, key = { it.id }) { song ->
                Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    NativeArtwork(song.artworkUri, song.id, Modifier.size(48.dp), 10)
                    Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                        Text(song.title, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(song.artist, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    val seconds = song.durationMs.coerceAtLeast(0) / 1000
                    Text("%d:%02d".format(seconds / 60, seconds % 60), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
                }
            }
        }
        if (confirmSave) SoundprintConfirmationDialog(
            action = SoundprintConfirmationAction.CREATE_PLAYLIST_WITH_TRACKS,
            itemName = item.title, itemCount = songs.size, context = SoundprintTabContext.PLAYLIST,
            onDismiss = { confirmSave = false }, onConfirm = { confirmSave = false; save(current) }
        )
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        loadRecommendation(intent.mixId())
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString(EXTRA_RECOMMENDATION_ID, requestedId)
        super.onSaveInstanceState(outState)
    }

    private fun Intent.mixId() = data?.lastPathSegment ?: getStringExtra(EXTRA_RECOMMENDATION_ID).orEmpty()

    private fun loadRecommendation(id: String) {
        loadJob?.cancel()
        requestedId = id
        confirmSave = false
        playing = null
        mix = null
        notice = null
        retryable = false
        loadJob = lifecycleScope.launch {
            try {
                val app = applicationContext
                if (!withContext(Dispatchers.IO) { resolveIntelligenceAccess(app) }) {
                    retryable = true
                    notice = "Sign in with your Pro account to open this mix."
                    return@launch
                }
                val result = withContext(Dispatchers.IO) {
                    val item = SoundprintIntelligenceStore.get(app, id) ?: return@withContext null
                    val tracks = item.availableSongs(library.activeTracksByIds(item.trackIds))
                    val saved = SoundprintIntelligenceStore.savedPlaylistId(app, id)
                    Mix(item, tracks, saved != null && library.playlists().any { it.id == saved })
                }
                when {
                    result == null -> notice = "This mix has expired or was removed."
                    result.songs.isEmpty() -> {
                        notice = "The songs in this mix are no longer available on this device."
                        retryable = true
                    }
                    else -> mix = result
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                retryable = true
                notice = "Couldn’t load this mix. Try again."
            }
        }
    }

    private fun save(current: Mix) {
        val id = current.item.id
        if (id != requestedId || current.saved || saving != null) return
        saving = id
        val app = applicationContext
        lifecycleScope.launch {
            try {
                val created = withContext(Dispatchers.IO) {
                    synchronized(SoundprintTimeAwareIntelligence.deliveryLock) {
                        check(SoundprintIntelligenceStore.get(app, id) == current.item) { "This mix is no longer available." }
                        val previous = SoundprintIntelligenceStore.savedPlaylistId(app, id)
                        if (previous != null && library.playlists().any { it.id == previous }) return@synchronized null
                        if (previous != null) check(SoundprintIntelligenceStore.clearSaved(app, id))
                        val playlist = library.createPlaylist(current.item.title, current.songs.map { it.id })
                        if (!runCatching { SoundprintIntelligenceStore.markSaved(app, id, playlist) }.getOrDefault(false)) {
                            library.deletePlaylist(playlist)
                            error("Couldn’t record the save. Try again.")
                        }
                        playlist
                    }
                }
                if (requestedId == id) mix = mix?.copy(saved = true)
                if (created != null) SoundprintNotificationCenter.successWithAction("Saved to Playlists", "Undo") {
                    runCatching {
                        library.deletePlaylist(created)
                        if (SoundprintIntelligenceStore.savedPlaylistId(app, id) == created) {
                            SoundprintIntelligenceStore.clearSaved(app, id)
                        }
                    }.onSuccess {
                        if (requestedId == id) mix = mix?.copy(saved = false)
                        SoundprintNotificationCenter.success("Playlist save undone")
                    }.onFailure { SoundprintNotificationCenter.error("Undo failed", it.message.orEmpty()) }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                SoundprintNotificationCenter.error("Couldn't save playlist", error.message.orEmpty())
            } finally {
                saving = null
            }
        }
    }

    override fun onDestroy() {
        playback.close()
        super.onDestroy()
    }

    companion object {
        const val EXTRA_RECOMMENDATION_ID = "soundprint_recommendation_id"
    }
}
