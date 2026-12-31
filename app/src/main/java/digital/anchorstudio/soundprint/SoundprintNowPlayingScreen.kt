package digital.anchorstudio.soundprint

import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.ui.util.lerp
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.rememberUpdatedState
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.content.Intent
import android.media.AudioManager
import android.net.Uri
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.animateColorAsState
import androidx.palette.graphics.Palette
import androidx.core.graphics.ColorUtils
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

internal enum class PlayerDiscStyle { VINYL, CD, ARTWORK, NONE }
internal enum class PlayerDiscFinish { CLASSIC, PRISMATIC, MIDNIGHT }

@Composable
fun SoundprintNowPlayingScreen(
    controller: MediaController?,
    library: MusicLibraryManager,
    scanner: ClapLibraryScanner,
    playback: SoundprintPlaybackConnection,
    onBack: () -> Unit,
    onMinimize: () -> Unit = onBack,
    onFavoriteChanged: () -> Unit = {}
) {
    val proAccess = LocalSoundprintProUiAccess.current
    val context = LocalContext.current
    val audioManager = remember(context) { context.getSystemService(android.content.Context.AUDIO_SERVICE) as AudioManager }
    val maxMediaVolume = remember(audioManager) { audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1) }
    val scope = rememberCoroutineScope()
    val lyricsPanelRequester = remember { BringIntoViewRequester() }
    val playerPrefs = remember { context.getSharedPreferences("soundprint_now_playing", 0) }
    val metadataAutofillPreferences = remember(context) {
        context.getSharedPreferences("soundprint_native_preferences", android.content.Context.MODE_PRIVATE)
    }
    val discoverShufflePrefs = remember { context.getSharedPreferences("soundprint_clap_scan", 0) }
    val queueStore = remember(context) { PlaybackQueueStore(context) }
    var shuffleContextKey by remember { mutableStateOf(queueStore.shuffleContextKey()) }
    var trackId by remember { mutableStateOf(controller?.currentMediaItem?.mediaId.orEmpty()) }
    var sessionTitle by remember(controller) { mutableStateOf(controller?.mediaMetadata?.title?.toString()) }
    var title by remember(trackId) { mutableStateOf("") }
    var artist by remember(trackId) { mutableStateOf("") }
    var album by remember(trackId) { mutableStateOf("") }
    var genre by remember(trackId) { mutableStateOf("") }
    var year by remember(trackId) { mutableIntStateOf(0) }
    var artwork by remember(trackId) { mutableStateOf<String?>(null) }
    // Seed the first frame from the live session, including when the Activity was recreated.
    var duration by remember(controller) { mutableLongStateOf(controller?.duration?.coerceAtLeast(0L) ?: 0L) }
    var position by remember(controller) { mutableLongStateOf(controller?.currentPosition?.coerceAtLeast(0L) ?: 0L) }
    var playing by remember(controller) { mutableStateOf(controller?.isPlaying == true) }
    var shuffle by remember { mutableStateOf(false) }
    var originalQueueIds by remember { mutableStateOf(emptyList<String>()) }
    var repeatMode by remember { mutableIntStateOf(controller?.repeatMode ?: Player.REPEAT_MODE_OFF) }
    // Keep the raw framework index: some OEM volume panels can temporarily report
    // an index above getStreamMaxVolume() when their extra-volume mode is enabled.
    var mediaVolumeIndex by remember(audioManager) {
        mutableIntStateOf(audioManager.getStreamVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(0))
    }
    val volume = (mediaVolumeIndex.toFloat() / maxMediaVolume.toFloat()).coerceIn(0f, 1f)

    fun setDeviceMediaVolume(value: Float) {
        val target = (value.coerceIn(0f, 1f) * maxMediaVolume).roundToInt().coerceIn(0, maxMediaVolume)
        audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0)
        mediaVolumeIndex = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(0)
    }
    var queueIds by remember { mutableStateOf(emptyList<String>()) }
    var currentIndex by remember { mutableIntStateOf(-1) }
    var showRemainingTime by remember { mutableStateOf(false) }

    fun beginNoRepeatShuffle(player: MediaController) {
        val originalOrder = (0 until player.mediaItemCount).map { player.getMediaItemAt(it).mediaId }
        originalQueueIds = originalOrder
        playerPrefs.edit()
            .putString("queue-original-order", originalOrder.joinToString(","))
            .putBoolean("queue-shuffle", true)
            .apply()
        shuffleContextKey?.let { discoverShufflePrefs.edit().putBoolean(it, true).apply() }

        // The playback service owns the shuffle permutation and persists it with the queue.
        // Remove duplicate song IDs first so a repeated queue entry cannot replay the same track.
        val currentIndexBeforeRemoval = player.currentMediaItemIndex
        val currentId = player.currentMediaItem?.mediaId
        val seen = HashSet<String>()
        if (!currentId.isNullOrBlank()) seen.add(currentId)
        for (index in player.mediaItemCount - 1 downTo 0) {
            if (index == currentIndexBeforeRemoval) continue
            val id = player.getMediaItemAt(index).mediaId
            if (id.isBlank() || !seen.add(id)) player.removeMediaItem(index)
        }

        val currentIndex = player.currentMediaItemIndex
        if (player.mediaItemCount == 0 || currentIndex !in 0 until player.mediaItemCount) {
            shuffle = false
            playerPrefs.edit().putBoolean("queue-shuffle", false).remove("queue-original-order").apply()
            shuffleContextKey?.let { discoverShufflePrefs.edit().putBoolean(it, false).apply() }
            originalQueueIds = emptyList()
            return
        }
        player.shuffleModeEnabled = true
        shuffle = true
    }

    fun endNoRepeatShuffle(player: MediaController) {
        val savedOriginalOrder = originalQueueIds
        val playingId = player.currentMediaItem?.mediaId
        val savedPosition = player.currentPosition.coerceAtLeast(0L)
        val wasPlaying = player.isPlaying
        val fallbackMediaItems = (0 until player.mediaItemCount)
            .map { player.getMediaItemAt(it) }
            .associateBy { it.mediaId }
        player.shuffleModeEnabled = false
        shuffle = false
        originalQueueIds = emptyList()
        playerPrefs.edit().remove("queue-original-order").putBoolean("queue-shuffle", false).apply()
        shuffleContextKey?.let { discoverShufflePrefs.edit().putBoolean(it, false).apply() }

        // Restore original queue entries (including intentional duplicates) from the local library.
        // Rebuilding only happens when shuffle is turned off, never during shuffled playback.
        scope.launch {
            val restoredItems = withContext(Dispatchers.IO) {
                val savedTracksById = library.tracksByIds(savedOriginalOrder)
                savedOriginalOrder.mapNotNull { id ->
                    savedTracksById[id]?.toSoundprintMediaItem() ?: fallbackMediaItems[id]
                }
            }
            if (controller !== player || restoredItems.isEmpty()) return@launch
            val restoredIndex = restoredItems.indexOfFirst { it.mediaId == playingId }.takeIf { it >= 0 } ?: 0
            player.setMediaItems(restoredItems, restoredIndex, savedPosition)
            player.prepare()
            if (wasPlaying) player.play()
        }
    }

    fun reconcileNoRepeatQueue(player: MediaController) {
        if (!shuffle || player.mediaItemCount == 0) return
        val currentId = player.currentMediaItem?.mediaId
        val seen = HashSet<String>()
        if (!currentId.isNullOrBlank()) seen.add(currentId)
        for (index in player.mediaItemCount - 1 downTo 0) {
            if (index == player.currentMediaItemIndex) continue
            val id = player.getMediaItemAt(index).mediaId
            if (id.isBlank() || !seen.add(id)) player.removeMediaItem(index)
        }

        val liveIds = (0 until player.mediaItemCount).map { player.getMediaItemAt(it).mediaId }.toSet()
        val reconciled = originalQueueIds.filter { it in liveIds }.toMutableList()
        liveIds.forEach { id -> if (id !in reconciled) reconciled += id }
        if (reconciled != originalQueueIds) {
            originalQueueIds = reconciled
            playerPrefs.edit().putString("queue-original-order", reconciled.joinToString(",")).apply()
        }
    }

    LaunchedEffect(controller, shuffle) {
        val connectedPlayer = controller
        if (connectedPlayer != null) {
            shuffleContextKey = queueStore.shuffleContextKey()
            val storedOrder = playerPrefs.getString("queue-original-order", "").orEmpty().split(',').filter { it.isNotBlank() }
            originalQueueIds = if (playerPrefs.getBoolean("queue-shuffle", false)) storedOrder else emptyList()
            // The playback service's persisted queue snapshot is authoritative. Merely
            // reconnecting Now Playing must never turn shuffle on by itself.
            shuffle = connectedPlayer.shuffleModeEnabled
        }
        while (controller != null) {
            val player = controller
            if (shuffle) reconcileNoRepeatQueue(player)
            trackId = player.currentMediaItem?.mediaId.orEmpty()
            position = player.currentPosition.coerceAtLeast(0L)
            duration = player.duration.takeIf { it > 0L && it != androidx.media3.common.C.TIME_UNSET } ?: 0L
            repeatMode = player.repeatMode
            mediaVolumeIndex = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(0)
            currentIndex = player.currentMediaItemIndex
            queueIds = (0 until player.mediaItemCount).map { player.getMediaItemAt(it).mediaId }
            // The queue context can change without the shuffle boolean changing (e.g. two
            // Discover modes that are both unshuffled), so keep the mode key in sync too.
            shuffleContextKey = queueStore.shuffleContextKey()
            // Five updates per second stays responsive while avoiding a 10 Hz
            // recomposition of the full Now Playing screen and its artwork tree.
            delay(200)
        }
    }
    val artworkRevision by library.artworkRevision.collectAsState()
    val metadataRevision by library.metadataRevision.collectAsState()
    var metadataReady by remember(trackId) { mutableStateOf(false) }
    var libraryTrack by remember(trackId) { mutableStateOf<MusicTrack?>(null) }
    LaunchedEffect(trackId, metadataRevision, controller) {
        val id = trackId
        if (id.isBlank()) return@LaunchedEffect
        val loaded = withContext(Dispatchers.IO) { library.song(id) }
        if (id != trackId) return@LaunchedEffect
        libraryTrack = loaded
        if (loaded != null) {
            title = loaded.title; artist = loaded.artist; album = loaded.album; genre = loaded.genre; year = loaded.year
            if (artwork == null) artwork = loaded.artworkUri
            duration = max(duration, loaded.durationMs)
        } else {
            val metadata = controller?.currentMediaItem?.takeIf { it.mediaId == trackId }?.mediaMetadata
            title = metadata?.title?.toString().orEmpty()
            artist = metadata?.artist?.toString().orEmpty()
            album = metadata?.albumTitle?.toString().orEmpty()
        }
        metadataReady = true
    }
    // Cover recovery may wait for the decoder or publish another artwork revision.
    // It must never cancel the title load or reset edited metadata.
    LaunchedEffect(trackId, artworkRevision, metadataRevision) {
        val id = trackId
        if (id.isBlank()) return@LaunchedEffect
        val cover = library.ensureArtwork(id)
        if (trackId == id && cover != null) artwork = cover.artworkUri
    }

    var discStyle by remember { mutableStateOf(runCatching { PlayerDiscStyle.valueOf(playerPrefs.getString("disc-style", "VINYL") ?: "VINYL") }.getOrDefault(PlayerDiscStyle.VINYL)) }
    var discFinish by remember { mutableStateOf(runCatching { PlayerDiscFinish.valueOf(playerPrefs.getString("disc-finish", "CLASSIC") ?: "CLASSIC") }.getOrDefault(PlayerDiscFinish.CLASSIC)) }
    var spin by remember { mutableStateOf(playerPrefs.getBoolean("disc-spin", true)) }
    var spinSpeed by remember { mutableIntStateOf(playerPrefs.getInt("disc-speed", 4).coerceIn(2, 8)) }
    var tonearm by remember { mutableStateOf(playerPrefs.getBoolean("disc-tonearm", true)) }
    val style = rememberPlayerStyle()
    var stylesOpen by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    val dedicatedDeck = style == PlayerStyle.VINYL
    val useArm = dedicatedDeck || (style == PlayerStyle.SIGNATURE && tonearm && discStyle == PlayerDiscStyle.VINYL)
    val arm = remember(controller, trackId, useArm) {
        if (controller != null && trackId.isNotBlank() && useArm) {
            VinylArm(controller, trackId)
        } else null
    }
    val togglePlayback: () -> Unit = {
        when {
            arm == null || controller == null -> playback.toggle()
            arm.motion == TonearmMotion.HELD -> Unit
            arm.motion == TonearmMotion.LOWERING -> arm.motion = TonearmMotion.REST
            controller.isPlaying -> playback.toggle()
            controller.expectsPlayback -> controller.pause()
            else -> arm.motion = TonearmMotion.LOWERING
        }
    }
    // Keep cueing alive while the artwork scrolls out of the LazyColumn.
    if (arm != null) {
        val motion = arm.motion
        LaunchedEffect(arm, motion, arm.gesture) { arm.move(motion) }
    }
    DisposableEffect(controller, arm) {
        val listener = object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) {
                playing = player.isPlaying
                sessionTitle = player.mediaMetadata.title?.toString()
                val mediaId = player.currentMediaItem?.mediaId.orEmpty()
                if (mediaId != trackId || events.contains(Player.EVENT_POSITION_DISCONTINUITY)) {
                    trackId = mediaId
                    position = player.currentPosition.coerceAtLeast(0L)
                    duration = player.duration.coerceAtLeast(0L)
                }
                arm?.sync()
            }
        }
        controller?.addListener(listener)
        onDispose { controller?.removeListener(listener) }
    }
    var ambientGlow by remember { mutableStateOf(playerPrefs.getBoolean("disc-glow", true)) }
    var queueOpen by remember { mutableStateOf(false) }
    var confirmClearQueue by remember { mutableStateOf(false) }
    var pendingDeleteEqPreset by remember { mutableStateOf<String?>(null) }
    var pendingOverwriteEqPreset by remember { mutableStateOf<String?>(null) }
    var pendingSaveEqPreset by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(discStyle, discFinish, spin, spinSpeed, tonearm, ambientGlow) {
        playerPrefs.edit().putString("disc-style", discStyle.name).putString("disc-finish", discFinish.name)
            .putBoolean("disc-spin", spin).putInt("disc-speed", spinSpeed)
            .putBoolean("disc-tonearm", tonearm).putBoolean("disc-glow", ambientGlow).apply()
    }
    var customizerOpen by remember { mutableStateOf(false) }
    var editTrack by remember { mutableStateOf<MusicTrack?>(null) }
    var editSaving by remember { mutableStateOf(false) }
    var pendingSongInfoSave by remember { mutableStateOf<Pair<MusicTrack, MusicTrack>?>(null) }
    var lyricsForGenre by remember(trackId) { mutableStateOf("") }
    var clapGenreProfile by remember(trackId) { mutableStateOf<ClapMoodProfile?>(null) }
    LaunchedEffect(trackId) {
        lyricsForGenre = playerPrefs.getString("lyrics:$trackId", "").orEmpty()
        while (true) {
            clapGenreProfile = withContext(Dispatchers.IO) { library.song(trackId)?.let { library.clapMoodProfile(it) } }
            delay(1800L)
        }
    }
    val genreSuggestions = remember(clapGenreProfile, lyricsForGenre) {
        SoundprintGenreInference.suggest(clapGenreProfile, lyricsForGenre)
    }
    var playlistOpen by remember { mutableStateOf(false) }
    var playlistBusy by remember { mutableStateOf(false) }
    var pendingPlaylistAddition by remember { mutableStateOf<Pair<String, ManagedPlaylist>?>(null) }
    var playlists by remember { mutableStateOf(emptyList<ManagedPlaylist>()) }
    var infoOpen by remember { mutableStateOf(false) }
    var moreOpen by remember { mutableStateOf(false) }
    var optionsOpen by remember { mutableStateOf(false) }
    var sleepOpen by remember { mutableStateOf(false) }
    var sleepMinutes by remember { mutableStateOf("30") }
    val playbackOptionsPrefs = remember { context.getSharedPreferences("soundprint_playback_options", 0) }
    var sleepRemaining by remember { mutableLongStateOf(0L) }
    val lyricsSearch = rememberLyricsSearch(trackId, title, artist)
    var lyricsExpanded by remember { mutableStateOf(false) }
    // Capture existence before the first Now Playing preference write. Older
    // installs retain Silk even when they have never selected a named preset.
    val initialWorld = remember(playbackOptionsPrefs) {
        AuraWorld.restore(playbackOptionsPrefs.getString("aura_world", null), playbackOptionsPrefs.contains("aura_preset"))
    }
    LaunchedEffect(playbackOptionsPrefs) {
        if (!playbackOptionsPrefs.contains("aura_world"))
            playbackOptionsPrefs.edit().putString("aura_world", initialWorld.name).apply()
    }
    var auraFullscreen by remember(playbackOptionsPrefs) {
        mutableStateOf(playbackOptionsPrefs.getBoolean("aura_mode_active", false))
    }
    fun closeAura() {
        auraFullscreen = false
        playbackOptionsPrefs.endAuraSession()
    }
    var auraPreset by remember {
        mutableStateOf(
            (playbackOptionsPrefs.getString("aura_preset", "Off") ?: "Off").let { saved ->
                when (saved) {
                    "Auto", "Dreamscape" -> "Custom"
                    else -> saved.takeIf { candidate -> AuraPresets.all.any { it.name == candidate } } ?: "Custom"
                }
            }
        )
    }
    var auraOrbitEnabled by remember { mutableStateOf(if (auraPreset == "Off") false else if (auraPreset != "Custom") true else playbackOptionsPrefs.getBoolean("aura_orbit_enabled", true)) }
    var auraOrbitSeconds by remember { mutableIntStateOf(if (auraPreset == "Custom") playbackOptionsPrefs.getInt("aura_orbit_seconds", 15).coerceIn(10, 20) else AuraPresets.find(auraPreset).orbitSeconds) }
    var auraHeadphonesConnected by remember { mutableStateOf(playbackOptionsPrefs.getBoolean("aura_headphones_connected", false)) }
    var forceAuraOrbitOnSpeakers by remember { mutableStateOf(playbackOptionsPrefs.getBoolean("aura_force_speaker_orbit", false)) }
    var spatialAudio by remember { mutableStateOf(auraPreset != "Off" && playbackOptionsPrefs.getBoolean("spatial_audio_enabled", false)) }
    var auraBeatSync by remember { mutableStateOf(if (auraPreset == "Custom") playbackOptionsPrefs.getBoolean("aura_beat_sync_enabled", false) else AuraPresets.find(auraPreset).beatSync) }
    var auraAccentA by remember { mutableStateOf(Color(0xFF22D3EE)) }
    var auraAccentB by remember { mutableStateOf(Color(0xFFEC4899)) }
    var equalizerOpen by remember { mutableStateOf(false) }
    var bass by remember { mutableFloatStateOf(playbackOptionsPrefs.getFloat("audio_lab_bass", 0f).coerceIn(-1f, 1f)) }
    var treble by remember { mutableFloatStateOf(playbackOptionsPrefs.getFloat("audio_lab_treble", 0f).coerceIn(-1f, 1f)) }
    var eqEnabled by remember { mutableStateOf(playbackOptionsPrefs.getBoolean("audio_lab_enabled", true)) }
    var preamp by remember { mutableFloatStateOf(playbackOptionsPrefs.getFloat("audio_lab_preamp", 0f).coerceIn(-1f, 1f)) }
    var selectedEqPreset by remember { mutableStateOf(playbackOptionsPrefs.getString("audio_lab_preset", "Flat") ?: "Flat") }
    var customEqPresets by remember { mutableStateOf(decodeCustomEqPresets(playbackOptionsPrefs.getString("audio_lab_custom_presets", null))) }
    var newEqPresetName by remember { mutableStateOf("") }
    var eqCompareReference by remember { mutableStateOf(false) }
    var autoEqEnabled by remember(trackId) {
        mutableStateOf(playbackOptionsPrefs.getBoolean(soundprintAutoEqPreferenceKey(trackId), false))
    }
    var outputRoute by remember { mutableStateOf("speaker") }
    var loadedEqProfileKey by remember { mutableStateOf("") }
    var eqMemoryScope by remember { mutableStateOf(playbackOptionsPrefs.getString("audio_lab_memory_scope", "Song") ?: "Song") }
    val eqPresets = remember {
        linkedMapOf(
            "Flat" to List(10) { 0f },
            "Bass" to listOf(0.75f, 0.65f, 0.45f, 0.2f, 0f, 0f, 0f, 0f, 0f, 0f),
            "Treble" to listOf(0f, 0f, 0f, 0f, 0f, 0.1f, 0.25f, 0.45f, 0.6f, 0.7f),
            "Vocal" to listOf(-0.25f, -0.15f, 0f, 0.2f, 0.4f, 0.5f, 0.35f, 0.1f, 0f, -0.1f),
            "Rock" to listOf(0.45f, 0.3f, -0.1f, -0.25f, 0.05f, 0.3f, 0.5f, 0.55f, 0.45f, 0.45f),
            "Pop" to listOf(-0.1f, 0.05f, 0.2f, 0.35f, 0.25f, 0f, -0.05f, -0.05f, 0.05f, 0.1f),
            "Jazz" to listOf(0.25f, 0.15f, 0f, 0.15f, -0.1f, -0.1f, 0f, 0.1f, 0.2f, 0.3f),
            "Classical" to listOf(0.35f, 0.25f, 0.1f, 0f, -0.1f, -0.1f, 0f, 0.15f, 0.25f, 0.35f)
        )
    }
    var eqLevels by remember {
        mutableStateOf(
            playbackOptionsPrefs.getString("audio_lab_eq_levels", null)
                ?.split(",")
                ?.let { saved -> List(10) { index ->
                    saved.getOrNull(index)?.toFloatOrNull()?.let { if (it.isFinite()) it.coerceIn(-1f, 1f) else 0f } ?: 0f
                } }
                ?: List(10) { 0f }
        )
    }
    var gapless by remember { mutableStateOf(playbackOptionsPrefs.getBoolean("gapless_enabled", false)) }
    var loudness by remember { mutableStateOf(playbackOptionsPrefs.getBoolean("loudness_leveling", false)) }
    var stopAfterCurrent by remember { mutableStateOf(playbackOptionsPrefs.getBoolean("stop_after_current", false)) }
    var crossfade by remember { mutableIntStateOf(playbackOptionsPrefs.getInt("crossfade_seconds", 0).coerceIn(0, 8)) }
    val doubleTapSeekSeconds = remember { playbackOptionsPrefs.getInt("double_tap_seek_seconds", 10).coerceIn(5, 60) }
    val artworkSeek = remember(trackId, controller, duration, doubleTapSeekSeconds) { ArtworkSeekBurst() }
    var seekFeedback by remember(artworkSeek) { mutableStateOf<ArtworkSeekResult?>(null) }
    LaunchedEffect(seekFeedback) {
        if (seekFeedback != null) {
            delay(ARTWORK_SEEK_FEEDBACK_MS)
            seekFeedback = null
        }
    }

    // The service owns the timer, not this screen. Its absolute deadline survives
    // navigation away from Now Playing and fades the audio before pausing.
    LaunchedEffect(Unit) {
        while (true) {
            val endAt = playbackOptionsPrefs.getLong("sleep_ends_at", 0L)
            sleepRemaining = (endAt - System.currentTimeMillis()).coerceAtLeast(0L)
            delay(1000L)
        }
    }
    LaunchedEffect(bass, treble, eqLevels, eqEnabled, preamp, selectedEqPreset) {
        playbackOptionsPrefs.edit()
            .putFloat("audio_lab_bass", bass.coerceIn(-1f, 1f))
            .putFloat("audio_lab_treble", treble.coerceIn(-1f, 1f))
            .putString("audio_lab_eq_levels", eqLevels.joinToString(","))
            .putBoolean("audio_lab_enabled", eqEnabled)
            .putFloat("audio_lab_preamp", preamp.coerceIn(-1f, 1f))
            .putString("audio_lab_preset", selectedEqPreset)
            .apply()
    }
    LaunchedEffect(customEqPresets) {
        playbackOptionsPrefs.edit()
            .putString("audio_lab_custom_presets", encodeCustomEqPresets(customEqPresets))
            .apply()
    }
    LaunchedEffect(eqCompareReference) {
        playbackOptionsPrefs.edit().putBoolean("audio_lab_ab_reference", eqCompareReference).apply()
    }
    DisposableEffect(Unit) {
        onDispose { playbackOptionsPrefs.edit().putBoolean("audio_lab_ab_reference", false).apply() }
    }
    LaunchedEffect(autoEqEnabled, trackId, eqMemoryScope) {
        playbackOptionsPrefs.edit()
            .putBoolean(soundprintAutoEqPreferenceKey(trackId), autoEqEnabled)
            .putString("audio_lab_memory_scope", eqMemoryScope)
            .apply()
    }
    DisposableEffect(audioManager) {
        fun updateEqRoute() {
            val outputs = runCatching { audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).toList() }.getOrDefault(emptyList())
            val active = outputs.firstOrNull { device -> device.type in setOf(
                android.media.AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
                android.media.AudioDeviceInfo.TYPE_WIRED_HEADSET,
                android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
                android.media.AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
                android.media.AudioDeviceInfo.TYPE_USB_HEADSET,
                android.media.AudioDeviceInfo.TYPE_USB_DEVICE,
                android.media.AudioDeviceInfo.TYPE_BLE_HEADSET,
                android.media.AudioDeviceInfo.TYPE_BLE_SPEAKER
            ) }
            val name = active?.productName?.toString()?.trim().orEmpty()
            outputRoute = if (active == null) "speaker" else active.type.toString() + ":" + name.ifBlank { "device" }
        }
        val callback = object : android.media.AudioDeviceCallback() {
            override fun onAudioDevicesAdded(addedDevices: Array<out android.media.AudioDeviceInfo>) = updateEqRoute()
            override fun onAudioDevicesRemoved(removedDevices: Array<out android.media.AudioDeviceInfo>) = updateEqRoute()
        }
        runCatching { audioManager.registerAudioDeviceCallback(callback, null) }
        updateEqRoute()
        onDispose { runCatching { audioManager.unregisterAudioDeviceCallback(callback) } }
    }
    val eqMemoryId = when (eqMemoryScope) {
        "Album" -> album.takeIf { it.isNotBlank() } ?: trackId
        "Genre" -> genre.takeIf { it.isNotBlank() } ?: trackId
        "Queue" -> queueIds.sorted().joinToString(",").takeIf { it.isNotBlank() } ?: trackId
        else -> trackId
    }
    val eqProfileKey = "audio_lab_profile:" + eqMemoryScope + ":" + eqMemoryId + ":" + outputRoute
    LaunchedEffect(eqProfileKey) {
        loadedEqProfileKey = ""
        val values = playbackOptionsPrefs.getString(eqProfileKey, null)?.split("|")
        if (values != null && values.size >= 6) {
            eqEnabled = values[0].toBooleanStrictOrNull() ?: true
            bass = values[1].toFloatOrNull()?.coerceIn(-1f, 1f) ?: 0f
            treble = values[2].toFloatOrNull()?.coerceIn(-1f, 1f) ?: 0f
            preamp = values[3].toFloatOrNull()?.coerceIn(-1f, 1f) ?: 0f
            selectedEqPreset = values[4]
            // Profiles written before headphone correction was removed have seven
            // fields; retain their saved band values while ignoring that legacy field.
            val savedLevels = values[if (values.size >= 7) 6 else 5]
            eqLevels = savedLevels.split(",").let { saved -> List(10) { i -> saved.getOrNull(i)?.toFloatOrNull()?.takeIf(Float::isFinite)?.coerceIn(-1f, 1f) ?: 0f } }
        } else {
            eqEnabled = true
            bass = 0f
            treble = 0f
            preamp = 0f
            selectedEqPreset = "Flat"
            eqLevels = List(10) { 0f }
        }
        loadedEqProfileKey = eqProfileKey
    }
    LaunchedEffect(eqProfileKey, bass, treble, eqLevels, eqEnabled, preamp, selectedEqPreset) {
        if (loadedEqProfileKey == eqProfileKey) {
            val value = listOf(eqEnabled.toString(), bass.toString(), treble.toString(), preamp.toString(), selectedEqPreset, eqLevels.joinToString(",")).joinToString("|")
            playbackOptionsPrefs.edit().putString(eqProfileKey, value).apply()
        }
    }
    LaunchedEffect(gapless) {
        playbackOptionsPrefs.edit().putBoolean("gapless_enabled", gapless).apply()
    }
    LaunchedEffect(loudness) {
        playbackOptionsPrefs.edit().putBoolean("loudness_leveling", loudness).apply()
    }
    LaunchedEffect(spatialAudio, auraPreset) {
        if (auraPreset != "Off") playbackOptionsPrefs.edit().putBoolean("spatial_audio_enabled", spatialAudio).apply()
    }
    LaunchedEffect(auraPreset) {
        playbackOptionsPrefs.edit().putString("aura_preset", auraPreset).apply()
    }
    LaunchedEffect(auraBeatSync, auraPreset) {
        if (auraPreset == "Custom") playbackOptionsPrefs.edit().putBoolean("aura_beat_sync_enabled", auraBeatSync).apply()
    }
    LaunchedEffect(trackId, artwork) {
        val paletteColors = withContext(Dispatchers.IO) { extractAuraArtworkColors(context, artwork) }
        auraAccentA = Color(paletteColors?.first ?: android.graphics.Color.rgb(34, 211, 238))
        auraAccentB = Color(paletteColors?.second ?: android.graphics.Color.rgb(236, 72, 153))
    }
    val animatedAuraAccentA by animateColorAsState(auraAccentA, tween(650), label = "aura-accent-a")
    val animatedAuraAccentB by animateColorAsState(auraAccentB, tween(650), label = "aura-accent-b")
    LaunchedEffect(auraOrbitEnabled, auraOrbitSeconds, auraPreset) {
        if (auraPreset == "Custom") playbackOptionsPrefs.edit()
            .putBoolean("aura_orbit_enabled", auraOrbitEnabled)
            .putInt("aura_orbit_seconds", auraOrbitSeconds.coerceIn(10, 20))
            .apply()
    }
    LaunchedEffect(forceAuraOrbitOnSpeakers) {
        playbackOptionsPrefs.edit().putBoolean("aura_force_speaker_orbit", forceAuraOrbitOnSpeakers).apply()
    }
    DisposableEffect(playbackOptionsPrefs) {
        val routeListener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { preferences, key ->
            if (key == null || key == "aura_headphones_connected") {
                auraHeadphonesConnected = preferences.getBoolean("aura_headphones_connected", false)
            }
            if (key == null || key == "aura_force_speaker_orbit") {
                forceAuraOrbitOnSpeakers = preferences.getBoolean("aura_force_speaker_orbit", false)
            }
            if (key == "audio_lab_ab_reference") {
                eqCompareReference = preferences.getBoolean("audio_lab_ab_reference", false)
            }
            if (key == "aura_mode_active" && !preferences.getBoolean("aura_mode_active", false)) {
                auraFullscreen = false
            }
        }
        playbackOptionsPrefs.registerOnSharedPreferenceChangeListener(routeListener)
        auraHeadphonesConnected = playbackOptionsPrefs.getBoolean("aura_headphones_connected", false)
        forceAuraOrbitOnSpeakers = playbackOptionsPrefs.getBoolean("aura_force_speaker_orbit", false)
        onDispose { playbackOptionsPrefs.unregisterOnSharedPreferenceChangeListener(routeListener) }
    }
    LaunchedEffect(stopAfterCurrent) {
        playbackOptionsPrefs.edit().putBoolean("stop_after_current", stopAfterCurrent).apply()
    }
    LaunchedEffect(crossfade) {
        playbackOptionsPrefs.edit().putInt("crossfade_seconds", crossfade).apply()
    }
    LaunchedEffect(SoundprintProGate.isResolved, SoundprintProGate.hasPro) {
        if (!SoundprintProGate.isResolved || !SoundprintProGate.hasPro) {
            if (SoundprintProGate.isResolved) gapless = false
            loudness = false
            stopAfterCurrent = false
            crossfade = 0
        }
    }

    val progress = if (duration > 0L) (position.toFloat() / duration).coerceIn(0f, 1f) else 0f
    val animatedProgress by animateFloatAsState(progress, tween(90, easing = LinearEasing), label = "player-progress")
    var favorite by remember { mutableStateOf(false) }
    LaunchedEffect(trackId) { favorite = withContext(Dispatchers.IO) { library.isFavorite(trackId) } }
    val track = libraryTrack?.copy(
        title = title, artist = artist, album = album, genre = genre, year = year,
        artworkUri = artwork, durationMs = duration
    )
    val upcomingQueueCount = (queueIds.size - currentIndex - 1).coerceAtLeast(0)
    // The inline preview only renders five rows. Keep its database/artwork work bounded;
    // the full queue dialog loads rows lazily as they enter the viewport.
    val queueTracks = produceState(emptyList<Pair<Int, MusicTrack>>(), queueIds, currentIndex) {
        val upcomingPreview = (currentIndex + 1 until queueIds.size)
            .take(5)
            .map { index -> index to queueIds[index] }
        value = withContext(Dispatchers.IO) {
            upcomingPreview.mapNotNull { (index, id) ->
                (library.ensureArtwork(id) ?: library.song(id))?.let { index to it }
            }
        }
    }.value
    val displaySleep = if (sleepRemaining > 0L) "%d:%02d".format(sleepRemaining / 60000L, (sleepRemaining / 1000L) % 60L) else "Sleep"
    // Aura bass, reverb and optional virtualizer are owned by PlaybackService so
    // both the active and standby crossfade audio sessions receive the same effects.

    // Keep manual profiles intact. Only the service writes to the two audio sinks.
    val effectiveEq = remember(eqLevels, preamp, bass, treble, autoEqEnabled, clapGenreProfile) {
        SoundprintEqSettings(eqLevels, preamp, bass, treble)
            .effective(autoEqEnabled, clapGenreProfile?.primaryMood?.id)
    }
    val manualEqEnabled = !autoEqEnabled
    val manualAlpha = if (manualEqEnabled) 1f else 0.42f

    val displayPlayer = !auraFullscreen || controller?.currentMediaItem == null || !SoundprintProGate.hasPro
    val waveform = if (displayPlayer && style == PlayerStyle.WAVE) rememberPlayerWaveform(libraryTrack, duration) else null
    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        // Keep the artwork-derived ambient light inside the artwork's list item.
        // It now scrolls with the record instead of remaining pinned to the screen.
        val nowPlayingList = androidx.compose.foundation.lazy.rememberLazyListState()
        if (displayPlayer && style == PlayerStyle.CINEMA) {
            CinemaBackdrop(artwork, title, trackId, Modifier.matchParentSize().graphicsLayer {
                alpha = if (nowPlayingList.firstVisibleItemIndex == 0)
                    1f - (nowPlayingList.firstVisibleItemScrollOffset / 48.dp.toPx()).coerceIn(0f, .88f)
                else .12f
            })
        }
        if (displayPlayer) LazyColumn(
            state = nowPlayingList,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(0.dp)
        ) {
            item {
                Box(Modifier.fillMaxWidth()) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        IconButton(onClick = onBack) { SoundprintIcon(SoundprintIcons.ArrowLeft, "Go back") }
                        Row {
                            IconButton(onClick = { queueOpen = true }) { SoundprintIcon(SoundprintIcons.ListMusic, "Queue") }
                            IconButton(onClick = onMinimize) { SoundprintIcon(SoundprintIcons.X, "Minimize to mini player", tint = MaterialTheme.colorScheme.error) }
                        }
                    }
                    Text(
                        "NOW PLAYING",
                        Modifier.align(Alignment.Center),
                        fontSize = 11.sp,
                        letterSpacing = 1.8.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            item {
                Box(Modifier.fillMaxWidth().padding(top = 10.dp), contentAlignment = Alignment.Center) {
                    if ((style == PlayerStyle.SIGNATURE || dedicatedDeck) && ambientGlow && artwork != null && LocalSoundprintDarkTheme.current) {
                        Box(Modifier.matchParentSize().alpha(.25f)) {
                            TrackArtwork(artwork, title, Modifier.fillMaxSize().blur(42.dp), seed = trackId)
                        }
                    }
                    val bounds = when (style) {
                        PlayerStyle.MINIMAL -> Modifier.fillMaxWidth().height(168.dp)
                        PlayerStyle.CASSETTE -> Modifier.widthIn(max = 420.dp).fillMaxWidth().aspectRatio(1.59f)
                        PlayerStyle.WAVE -> Modifier.widthIn(max = 300.dp).fillMaxWidth(.78f).aspectRatio(1f)
                        PlayerStyle.CINEMA -> Modifier.fillMaxWidth().height(
                            (androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp * .42f).dp
                        )
                        else -> Modifier.widthIn(max = 384.dp).fillMaxWidth().aspectRatio(1f)
                    }
                    Box(
                        bounds.pointerInput(artworkSeek) {
                                awaitEachGesture {
                                    val down = awaitFirstDown()
                                    val up = waitForUpOrCancellation() ?: return@awaitEachGesture
                                    val player = controller ?: return@awaitEachGesture
                                    if (player.currentMediaItem?.mediaId != trackId || !player.isCurrentMediaItemSeekable) {
                                        return@awaitEachGesture
                                    }
                                    val direction = when {
                                        down.position.x < size.width * .38f -> -1
                                        down.position.x > size.width * .62f -> 1
                                        else -> 0
                                    }
                                    val result = artworkSeek.tap(
                                        direction, up.uptimeMillis, player.currentPosition, duration,
                                        doubleTapSeekSeconds * 1000L, viewConfiguration.doubleTapTimeoutMillis
                                    )
                                    if (result != null) {
                                        up.consume()
                                        player.seekTo(result.targetMs)
                                        seekFeedback = result
                                    } else {
                                        // A new burst or a center tap clears previous-direction feedback.
                                        seekFeedback = null
                                    }
                                }
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        when (style) {
                            PlayerStyle.SIGNATURE, PlayerStyle.VINYL -> PlayerDisc(
                                if (dedicatedDeck) PlayerDiscStyle.VINYL else discStyle,
                                discFinish, artwork, title, trackId, arm, TonearmMotion.groove(position, duration),
                                playing, dedicatedDeck || spin, spinSpeed, illuminated = dedicatedDeck
                            )
                            PlayerStyle.CASSETTE -> Cassette(title, animatedProgress, playing)
                            PlayerStyle.MINIMAL -> TrackArtwork(
                                artwork, title, Modifier.size(128.dp).clip(RoundedCornerShape(18.dp)), seed = trackId
                            )
                            PlayerStyle.WAVE -> TrackArtwork(
                                artwork, title, Modifier.fillMaxSize().clip(RoundedCornerShape(24.dp)), seed = trackId
                            )
                            PlayerStyle.CINEMA -> Unit // The cover fills the player behind this gesture target.
                        }
                        seekFeedback?.let { feedback ->
                            Text(
                                feedback.label,
                                modifier = Modifier.align(if (feedback.direction < 0) Alignment.CenterStart else Alignment.CenterEnd)
                                    .padding(horizontal = 14.dp)
                                    .background(Color.Black.copy(alpha = .70f), RoundedCornerShape(18.dp))
                                    .padding(horizontal = 14.dp, vertical = 9.dp),
                                color = Color.White,
                                fontWeight = FontWeight.Bold,
                                fontSize = 20.sp
                            )
                        }
                        if (style == PlayerStyle.SIGNATURE) {
                            IconButton(onClick = { customizerOpen = true }, modifier = Modifier.align(Alignment.BottomEnd).padding(12.dp).background(Color.Black.copy(alpha=.55f), CircleShape)) {
                                SoundprintIcon(SoundprintIcons.SlidersHorizontal, "Customize artwork", tint = Color.White)
                            }
                        }
                    }
                }
            }
            item {
                Spacer(Modifier.height(22.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        val item = controller?.currentMediaItem
                        val displayTitle = playbackTitle(
                            item != null || trackId.isNotBlank(),
                            title.takeIf { item == null || item.mediaId == trackId },
                            item?.mediaMetadata?.title,
                            sessionTitle
                        )
                        val minimal = style == PlayerStyle.MINIMAL
                        Text(displayTitle, fontSize = if (minimal) 30.sp else 20.sp,
                            lineHeight = if (minimal) 34.sp else 24.sp,
                            fontWeight = if (minimal) FontWeight.Medium else FontWeight.Bold,
                            maxLines = if (minimal) 2 else 1, overflow = TextOverflow.Ellipsis)
                        Text("$artist · $album", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    IconButton(onClick = { track?.let { editTrack = it } }) { SoundprintIcon(SoundprintIcons.Pencil, "Edit song info", tint = MaterialTheme.colorScheme.onSurfaceVariant) }
                    IconButton(onClick = {
                        library.toggleFavorite(trackId)
                        favorite = library.isFavorite(trackId)
                        onFavoriteChanged()
                    }) {
                        SoundprintFavoriteIcon(filled = favorite, modifier = Modifier.size(24.dp), tint = if (favorite) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                                }
            }
            item {
                Spacer(Modifier.height(16.dp))
                if (waveform != null) {
                    val colors = MaterialTheme.colorScheme
                    WaveformSeekBar(trackId, animatedProgress, colors.primary,
                        androidx.compose.ui.graphics.lerp(colors.primary, colors.onSurface, .26f),
                        colors.onSurfaceVariant.copy(alpha = .33f), measured = waveform
                    ) { fraction ->
                        if (duration > 0L && controller != null && controller.currentMediaItem?.mediaId == trackId && controller.isCurrentMediaItemSeekable) {
                            controller.seekTo((duration * fraction).toLong().coerceIn(0L, duration))
                        }
                    }
                } else Box(
                    Modifier.fillMaxWidth().height(30.dp)
                        .pointerInput(duration) {
                            detectTapGestures { point ->
                                if (duration > 0L && size.width > 0) controller?.seekTo((point.x / size.width * duration).toLong().coerceIn(0L, duration))
                            }
                        }
                        .pointerInput(duration) {
                            detectDragGestures(
                                onDragStart = { point ->
                                    if (duration > 0L && size.width > 0) controller?.seekTo((point.x / size.width * duration).toLong().coerceIn(0L, duration))
                                },
                                onDrag = { change, _ ->
                                    change.consume()
                                    if (duration > 0L && size.width > 0) controller?.seekTo((change.position.x / size.width * duration).toLong().coerceIn(0L, duration))
                                }
                            )
                        },
                    contentAlignment = Alignment.Center
                ) {
                    val seekTrackColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = .9f)
                    val seekActiveColor = MaterialTheme.colorScheme.primary
                    val seekThumbCenterColor = MaterialTheme.colorScheme.background
                    Canvas(Modifier.fillMaxWidth().height(24.dp)) {
                        val centerY = size.height / 2f
                        val trackHeight = 4.dp.toPx()
                        val radius = 7.dp.toPx()
                        val thumbX = (animatedProgress * size.width).coerceIn(radius, size.width - radius)
                        drawRoundRect(
                            color = seekTrackColor,
                            topLeft = androidx.compose.ui.geometry.Offset(0f, centerY - trackHeight / 2f),
                            size = androidx.compose.ui.geometry.Size(size.width, trackHeight),
                            cornerRadius = CornerRadius(trackHeight / 2f)
                        )
                        drawRoundRect(
                            color = seekActiveColor,
                            topLeft = androidx.compose.ui.geometry.Offset(0f, centerY - trackHeight / 2f),
                            size = androidx.compose.ui.geometry.Size(thumbX, trackHeight),
                            cornerRadius = CornerRadius(trackHeight / 2f)
                        )
                        drawCircle(seekActiveColor.copy(alpha = .16f), radius = 13.dp.toPx(), center = androidx.compose.ui.geometry.Offset(thumbX, centerY))
                        drawCircle(seekActiveColor, radius = radius, center = androidx.compose.ui.geometry.Offset(thumbX, centerY))
                        drawCircle(seekThumbCenterColor, radius = 3.dp.toPx(), center = androidx.compose.ui.geometry.Offset(thumbX, centerY))
                    }
                }
                Row(Modifier.fillMaxWidth().padding(top = 3.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Row(
                        Modifier.clip(RoundedCornerShape(8.dp)).clickable { showRemainingTime = !showRemainingTime }.padding(horizontal = 7.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        AnimatedContent(
                            targetState = showRemainingTime,
                            transitionSpec = {
                                (fadeIn(tween(150)) + slideInVertically(tween(170)) { it / 3 }) togetherWith
                                    (fadeOut(tween(120)) + slideOutVertically(tween(140)) { -it / 3 })
                            },
                            label = "elapsed-remaining-time"
                        ) { remaining ->
                            Text(
                                if (duration <= 0L) "Indexing…" else if (remaining) "-${formatPlayerTime((duration - position).coerceAtLeast(0L))}" else formatPlayerTime(position),
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                        Spacer(Modifier.width(4.dp))
                        SoundprintIcon(SoundprintIcons.ArrowLeftRight, null, modifier = Modifier.size(12.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Text(if (duration > 0L) formatPlayerTime(duration) else "--:--", fontSize = 11.sp, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Spacer(Modifier.height(12.dp))
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                    IconButton(onClick = {
                        val player = controller ?: return@IconButton
                        if (!shuffle) beginNoRepeatShuffle(player)
                        else endNoRepeatShuffle(player)
                    }, modifier = Modifier.size(48.dp)) {
                        SoundprintIcon(SoundprintIcons.Shuffle, "Shuffle", modifier = Modifier.size(20.dp), tint = if (shuffle) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    IconButton(onClick = {
                        val player = controller ?: return@IconButton
                        if (player.currentPosition > 4_000L) player.seekTo(0L) else player.seekToPreviousMediaItem()
                    }, modifier = Modifier.size(48.dp)) {
                        SoundprintIcon(SoundprintIcons.SkipBack, "Previous track", modifier = Modifier.size(28.dp), tint = MaterialTheme.colorScheme.onSurface)
                    }
                    FilledIconButton(
                        onClick = togglePlayback,
                        modifier = Modifier.size(if (style == PlayerStyle.MINIMAL) 52.dp else 64.dp),
                        shape = CircleShape
                    ) {
                        val canPause = playing || arm?.motion == TonearmMotion.LOWERING || arm?.motion == TonearmMotion.CONTACT
                        SoundprintIcon(if (canPause) SoundprintIcons.Pause else SoundprintIcons.Play, if (canPause) "Pause" else "Play", modifier = Modifier.size(30.dp))
                    }
                    IconButton(onClick = { skipToNextAndPreservePlaybackState(controller) }, modifier = Modifier.size(48.dp)) {
                        SoundprintIcon(SoundprintIcons.SkipForward, "Next track", modifier = Modifier.size(28.dp), tint = MaterialTheme.colorScheme.onSurface)
                    }
                    IconButton(onClick = {
                        controller?.repeatMode = when (repeatMode) { Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL; Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE; else -> Player.REPEAT_MODE_OFF }
                    }, modifier = Modifier.size(48.dp)) {
                        SoundprintIcon(if (repeatMode == Player.REPEAT_MODE_ONE) SoundprintIcons.Repeat1 else SoundprintIcons.Repeat, "Repeat", modifier = Modifier.size(20.dp), tint = if (repeatMode == Player.REPEAT_MODE_OFF) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.primary)
                    }
                }
            }
            item {
                Spacer(Modifier.height(24.dp))
                Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                    Column {
                        Text("Quick actions", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-.2).sp)
                        Text("The essentials, within reach", Modifier.padding(top = 2.dp), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    SoundprintIcon(SoundprintIcons.AudioLines, null, modifier = Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Spacer(Modifier.height(12.dp))
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        PlayerQuickAction("Equalizer", SoundprintIcons.SlidersHorizontal, Modifier.weight(1f), selected = equalizerOpen) { equalizerOpen = true }
                        PlayerQuickAction("Aura Mode", SoundprintIcons.Waves, Modifier.weight(1f), proFeature = true) {
                            if (!SoundprintProGate.require("Aura Mode") || controller?.currentMediaItem == null) return@PlayerQuickAction
                            playbackOptionsPrefs.edit()
                                .putString("aura_preset", auraPreset)
                                .putString("aura_session_account", SoundprintProGate.cachedAccountId)
                                .putBoolean("aura_mode_active", true).apply()
                            auraFullscreen = true
                        }
                        PlayerQuickAction("Playlist", SoundprintIcons.Plus, Modifier.weight(1f)) {
                            if (playlistOpen) {
                                playlistOpen = false
                            } else {
                                playlistOpen = true
                                scope.launch {
                                    try {
                                        val available = withContext(Dispatchers.IO) { library.playlists() }
                                        if (playlistOpen) playlists = available
                                    } catch (cancelled: CancellationException) {
                                        throw cancelled
                                    } catch (failure: Exception) {
                                        playlistOpen = false
                                        SoundprintNotificationCenter.error(failure.message ?: "Could not load your playlists.")
                                    }
                                }
                            }
                        }
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        PlayerQuickAction("Song info", SoundprintIcons.Info, Modifier.weight(1f), selected = infoOpen) { infoOpen = !infoOpen }
                        PlayerQuickAction("Lyrics", SoundprintIcons.BookOpenText, Modifier.weight(1f)) { lyricsExpanded = true; scope.launch { delay(80); lyricsPanelRequester.bringIntoView() } }
                        PlayerQuickAction(displaySleep, if (sleepRemaining > 0L) SoundprintIcons.TimerReset else SoundprintIcons.Moon, Modifier.weight(1f), selected = sleepOpen) {
                            sleepMinutes = if (sleepRemaining > 0L) ((sleepRemaining + 59_999L) / 60_000L).toString() else "30"
                            sleepOpen = true
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 52.dp).clip(RoundedCornerShape(16.dp))
                        .background(MaterialTheme.colorScheme.surface.copy(alpha = .6f))
                        .clickable { moreOpen = !moreOpen }
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        if (moreOpen) "Less" else "More actions",
                        modifier = Modifier.weight(1f),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    SoundprintDropdownArrow(moreOpen)
                }
                AnimatedVisibility(
                    visible = moreOpen,
                    enter = fadeIn(tween(180)) + expandVertically(animationSpec = tween(220, easing = FastOutSlowInEasing)) +
                        slideInVertically(animationSpec = tween(220, easing = FastOutSlowInEasing)) { -it / 12 },
                    exit = fadeOut(tween(130)) + shrinkVertically(animationSpec = tween(180)) +
                        slideOutVertically(animationSpec = tween(180)) { -it / 16 }
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            PlayerAction("Share track", SoundprintIcons.Share2, Modifier.weight(1f)) { context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, "Listening to “$title” by $artist on Soundprint."), "Share track")) }
                            PlayerAction("Restart track", SoundprintIcons.RotateCcw, Modifier.weight(1f)) { controller?.seekTo(0L) }
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            PlayerAction("Playback options", SoundprintIcons.Settings2, Modifier.weight(1f)) { optionsOpen = true }
                            PlayerAction("Queue", SoundprintIcons.ListMusic, Modifier.weight(1f)) { queueOpen = true }
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            PlayerAction("Equalizer", SoundprintIcons.SlidersHorizontal, Modifier.weight(1f)) { equalizerOpen = true }
                            PlayerAction("Player Styles", SoundprintIcons.Palette, Modifier.weight(1f)) { stylesOpen = true }
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
                Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(MaterialTheme.colorScheme.surface).padding(14.dp)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text("Phone media volume", fontSize = 12.sp, fontWeight = FontWeight.Medium)
                        Column(horizontalAlignment = Alignment.End) {
                            Text("$mediaVolumeIndex / $maxMediaVolume", fontSize = 12.sp, color = if (mediaVolumeIndex > maxMediaVolume) Color(0xFFE07A68) else MaterialTheme.colorScheme.primary)
                            if (mediaVolumeIndex > maxMediaVolume) {
                                Text("${(mediaVolumeIndex * 100f / maxMediaVolume).roundToInt()}% · Above system range", fontSize = 9.sp, color = Color(0xFFE07A68))
                            }
                        }
                    }
                    Box(
                        Modifier.fillMaxWidth().height(30.dp)
                            .pointerInput(Unit) {
                                detectTapGestures { point ->
                                    val next = (point.x / size.width).coerceIn(0f, 1f)
                                    setDeviceMediaVolume(next)
                                }
                            }
                            .pointerInput(Unit) {
                                detectDragGestures(onDrag = { change, _ ->
                                    change.consume()
                                    val next = (change.position.x / size.width).coerceIn(0f, 1f)
                                    setDeviceMediaVolume(next)
                                })
                            },
                        contentAlignment = Alignment.CenterStart
                    ) {
                        val volumeTrackColor = MaterialTheme.colorScheme.surfaceVariant
                        val volumeActiveColor = MaterialTheme.colorScheme.primary
                        // Keep the normal range in the theme accent, then warn gently as
                        // the device volume approaches its upper limit.
                        val volumeRangeBrush = Brush.horizontalGradient(
                            colorStops = arrayOf(
                                0f to volumeActiveColor,
                                0.84f to volumeActiveColor,
                                0.93f to Color(0xFFE0B15B),
                                1f to Color(0xFFE07A68)
                            )
                        )
                        Canvas(Modifier.fillMaxWidth().height(16.dp)) {
                            val h = 5.dp.toPx()
                            val cy = size.height / 2f
                            drawRoundRect(volumeTrackColor, androidx.compose.ui.geometry.Offset(0f, cy - h / 2f), androidx.compose.ui.geometry.Size(size.width, h), CornerRadius(h / 2f))
                            // Clamp the visual fill independently from the raw system index.
                            // OEM extra-volume modes can report values greater than the
                            // framework's normal stream maximum.
                            val displayedProgress = volume.coerceIn(0f, 1f)
                            drawRoundRect(volumeRangeBrush, androidx.compose.ui.geometry.Offset(0f, cy - h / 2f), androidx.compose.ui.geometry.Size(size.width * displayedProgress, h), CornerRadius(h / 2f))
                            val thumbColor = when {
                                volume >= 0.97f -> Color(0xFFE07A68)
                                volume >= 0.88f -> Color(0xFFE0B15B)
                                else -> volumeActiveColor
                            }
                            drawCircle(thumbColor, 7.dp.toPx(), androidx.compose.ui.geometry.Offset((size.width * volume).coerceIn(7.dp.toPx(), size.width - 7.dp.toPx()), cy))
                        }
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) { Text("Muted", fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant); Text("Maximum phone volume", fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                }
            }
            item {
                Box(Modifier.bringIntoViewRequester(lyricsPanelRequester)) {
                    val applyMetadata: (String, String, String, Int, Boolean) -> Boolean =
                        { matchedTitle, matchedArtist, matchedAlbum, matchedYear, restoring ->
                            val enabledForThisAccount =
                                proAccess.entitled &&
                                    SoundprintProGate.isResolved &&
                                    SoundprintProGate.hasPro &&
                                    metadataAutofillPreferences.getBoolean("lyrics_metadata_autofill_enabled", true)
                            val previousTrack = if (enabledForThisAccount) library.song(trackId) else null
                            if (previousTrack == null) {
                                false
                            } else {
                                val nextTitle = matchedTitle.ifBlank { previousTrack.title }.trim()
                                val nextArtist = matchedArtist.ifBlank { previousTrack.artist }.trim()
                                val nextAlbum = if (restoring) matchedAlbum else matchedAlbum.ifBlank { previousTrack.album }.trim()
                                val nextYear = if (restoring) matchedYear else matchedYear.takeIf { it in 1000..2100 } ?: previousTrack.year
                                val changed = nextTitle != previousTrack.title ||
                                    nextArtist != previousTrack.artist ||
                                    nextAlbum != previousTrack.album ||
                                    nextYear != previousTrack.year
                                if (!changed) {
                                    false
                                } else {
                                    runCatching {
                                        if (restoring) {
                                            library.updateSongMetadata(previousTrack.copy(
                                                title = nextTitle, artist = nextArtist, album = nextAlbum, year = nextYear
                                            ))
                                        } else {
                                            library.updateSongMetadata(
                                                trackId, nextTitle, nextArtist, nextAlbum,
                                                previousTrack.genre, nextYear
                                            )
                                        }
                                        title = nextTitle
                                        artist = nextArtist
                                        album = nextAlbum
                                        year = nextYear
                                        SoundprintNotificationCenter.successWithAction("Song details autofilled", "Undo") {
                                            scope.launch {
                                                runCatching {
                                                    withContext(Dispatchers.IO) {
                                                        library.updateSongMetadata(previousTrack)
                                                    }
                                                }.onSuccess {
                                                    if (trackId == previousTrack.id) {
                                                        title = previousTrack.title
                                                        artist = previousTrack.artist
                                                        album = previousTrack.album
                                                        year = previousTrack.year
                                                    }
                                                    SoundprintNotificationCenter.success("Song details restored")
                                                }.onFailure { failure ->
                                                    SoundprintNotificationCenter.error(
                                                        "Couldn't undo song details",
                                                        failure.message ?: "Please try again."
                                                    )
                                                }
                                            }
                                        }
                                    }.fold(
                                        onSuccess = { true },
                                        onFailure = { failure ->
                                            SoundprintNotificationCenter.error(
                                                "Couldn't autofill song details",
                                                failure.message ?: "Please try again."
                                            )
                                            false
                                        }
                                    )
                                }
                            }
                        }
                    if (metadataReady) SoundprintLyricsPanel(
                        search = lyricsSearch,
                        trackYear = year,
                        trackId = trackId,
                        title = title,
                        artist = artist,
                        album = album,
                        duration = duration,
                        player = controller,
                        expanded = lyricsExpanded,
                        onExpandedChange = { lyricsExpanded = it },
                        seek = { target -> controller?.seekTo(target) },
                        onLyricsChanged = { lyricsForGenre = it },
                        onMetadataMatch = { t, a, record, y -> applyMetadata(t, a, record, y, false) },
                        onRestoreMetadata = { t, a, record, y -> applyMetadata(t, a, record, y, true) }
                    )
                }
            }
            item {
                SoundprintNowPlayingMoodSection(
                    library = library,
                    scanner = scanner,
                    playback = playback,
                    currentTrackId = trackId,
                    queueCount = upcomingQueueCount,
                    onOpenQueue = { queueOpen = true }
                )
            }
            if (upcomingQueueCount > 0) item {
                Column(
                    Modifier.fillMaxWidth().padding(top = 18.dp).clip(RoundedCornerShape(24.dp))
                        .background(MaterialTheme.colorScheme.surface.copy(alpha = .72f))
                        .padding(15.dp)
                ) {
                    Row(Modifier.fillMaxWidth().padding(bottom = 9.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Up next", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-.2).sp)
                            Text("$upcomingQueueCount ${if (upcomingQueueCount == 1) "track" else "tracks"} in line", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        TextButton(onClick = { queueOpen = true }, contentPadding = PaddingValues(horizontal = 9.dp, vertical = 5.dp)) {
                            Text("Manage queue", fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                    queueTracks.take(5).forEachIndexed { index, entry ->
                        val (queueIndex, queuedTrack) = entry
                        Row(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
                                .clickable { controller?.seekTo(queueIndex, 0L) }
                                .padding(horizontal = 5.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text((index + 1).toString().padStart(2, '0'), modifier = Modifier.width(25.dp), fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = .75f), fontWeight = FontWeight.Medium)
                            TrackArtwork(queuedTrack.artworkUri, queuedTrack.title, Modifier.size(42.dp).clip(RoundedCornerShape(10.dp)), seed = queuedTrack.id)
                            Column(Modifier.weight(1f).padding(start = 11.dp, end = 8.dp)) {
                                Text(queuedTrack.title, fontSize = 12.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(queuedTrack.artist, fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            if (queuedTrack.durationMs > 0L) Text(formatPlayerTime(queuedTrack.durationMs), fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            SoundprintIcon(SoundprintIcons.Play, null, modifier = Modifier.padding(start = 8.dp).size(16.dp), tint = MaterialTheme.colorScheme.primary.copy(alpha = .8f))
                        }
                    }
                    if (upcomingQueueCount > 5) TextButton(onClick = { queueOpen = true }, modifier = Modifier.align(Alignment.CenterHorizontally)) {
                        Text("Show all $upcomingQueueCount tracks", fontSize = 11.sp)
                    }
                }
            }
        }
    }

    if (playlistOpen) SoundprintTab(
        title = "Add to playlist",
        subtitle = "Save “${title}” to one of your playlists.",
        icon = SoundprintIcons.ListMusic,
        context = SoundprintTabContext.NOW_PLAYING,
        maxWidthOverride = 420.dp,
        onDismissRequest = { playlistOpen = false },
        actionsContent = {
            Spacer(Modifier.weight(1f))
            TextButton(onClick = { playlistOpen = false }) { Text("Done") }
        },
        content = {
        if (playlists.isEmpty()) {
            Column(Modifier.fillMaxWidth().padding(vertical = 12.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SoundprintIcon(SoundprintIcons.ListMusic, null, modifier = Modifier.size(30.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("No playlists yet", fontWeight = FontWeight.SemiBold)
                Text("Create a playlist in the Playlists section, then return here to add this song.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                playlists.forEach { list ->
                    val alreadyAdded = trackId in list.trackIds
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.42f))
                            .clickable(enabled = !alreadyAdded && !playlistBusy) {
                                pendingPlaylistAddition = trackId to list
                                playlistOpen = false
                            }
                            .padding(horizontal = 12.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        SoundprintIcon(SoundprintIcons.ListMusic, null, modifier = Modifier.size(19.dp), tint = MaterialTheme.colorScheme.primary)
                        Column(Modifier.weight(1f).padding(start = 11.dp)) {
                            Text(list.name, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text("${list.trackIds.size} songs", fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (alreadyAdded) {
                            Text("Added", fontSize = 11.sp, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
                        } else {
                            SoundprintIcon(SoundprintIcons.Plus, "Add to ${list.name}", modifier = Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }
        }
    )

    if (infoOpen) {
                SoundprintTab(
                    title = "Track details",
                    subtitle = "Current song information",
                    icon = SoundprintIcons.Info,
                    context = SoundprintTabContext.NOW_PLAYING,
                    maxWidthOverride = 440.dp,
                    onDismissRequest = { infoOpen = false },
                    content = {
                        Column(Modifier.fillMaxWidth()) {
                val fileName = track?.uri?.let { runCatching { Uri.parse(it).lastPathSegment.orEmpty() }.getOrDefault("") }.orEmpty()
                val extension = fileName.substringAfterLast('.', "").takeIf { it.isNotBlank() }?.uppercase()
                val mime = track?.mimeType.orEmpty()
                val format = extension ?: when {
                    mime.contains("mpeg", true) -> "MP3"
                    mime.contains("wav", true) -> "WAV"
                    mime.contains("flac", true) -> "FLAC"
                    mime.contains("ogg", true) -> "OGG"
                    mime.contains("aac", true) -> "AAC"
                    mime.contains("mp4", true) || mime.contains("m4a", true) -> "M4A"
                    mime.isNotBlank() -> mime.substringAfter('/').uppercase()
                    else -> "Unknown"
                }
                val codec = track?.encoding?.takeIf { it.isNotBlank() } ?: mime.substringAfter('/', "").takeIf { it.isNotBlank() }?.uppercase() ?: "Not identified"
                val size = track?.sizeBytes ?: 0L
                val fileSize = when {
                    size <= 0L -> "Unknown"
                    size < 1024L * 1024L -> "${(size / 1024.0).toInt()} KB"
                    else -> "${"%.2f".format(java.util.Locale.getDefault(), size / (1024.0 * 1024.0))} MB"
                }
                val sampleRate = track?.sampleRate ?: 0
                val channels = track?.channelCount ?: 0
                val addedAt = track?.addedAt ?: 0L
                val lastPlayed = track?.lastPlayedAt
                val dateAdded = if (addedAt > 0L) java.text.DateFormat.getDateInstance().format(java.util.Date(addedAt)) else "Unknown"
                val lastPlayedLabel = lastPlayed?.let { java.text.DateFormat.getDateTimeInstance().format(java.util.Date(it)) } ?: "Not played yet"
                val detailSections = listOf(
                    "TRACK" to listOf(
                        "Title" to title.ifBlank { "No title" },
                        "Artist" to artist.ifBlank { "No artist" },
                        "Album" to album.ifBlank { "No album" },
                        "Genre" to genre.ifBlank { "No genre" },
                        "Year" to if (year > 0) year.toString() else "No year",
                        "Duration" to if (duration > 0L) formatPlayerTime(duration) else "Indexing…",
                        "Date added" to dateAdded
                    ),
                    "AUDIO" to listOf(
                        "Format" to format,
                        "Encoding / codec" to codec,
                        "Bitrate" to if ((track?.bitrate ?: 0) > 0) "${(track?.bitrate ?: 0) / 1000} kbps" else "Not available",
                        "Sample rate" to if (sampleRate > 0) "${"%.3f".format(java.util.Locale.getDefault(), sampleRate / 1000.0).trimEnd('0').trimEnd('.')} kHz" else "Not available",
                        "Channels" to when (channels) { 1 -> "Mono (1)"; in 2..Int.MAX_VALUE -> "$channels channels"; else -> "Not available" },
                        "File size" to fileSize
                    ),
                    "LIBRARY" to listOf(
                        "Last played" to lastPlayedLabel,
                        "Times played" to (track?.playCount?.toString() ?: "0"),
                        "Folder" to (track?.folder?.takeIf { it.isNotBlank() } ?: "Unknown")
                    )
                )
                Column(Modifier.fillMaxWidth()) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        IconButton(
                            onClick = {
                                val copied = listOf(title, artist, album, genre, format).filter { it.isNotBlank() }.joinToString(" · ")
                                val clipboard = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                                clipboard.setPrimaryClip(android.content.ClipData.newPlainText("Track details", copied))
                                SoundprintNotificationCenter.success("Track info copied")
                            },
                            modifier = Modifier.size(36.dp)
                        ) { SoundprintIcon(SoundprintIcons.Copy, "Copy track details", modifier = Modifier.size(17.dp)) }
                    }
                    Spacer(Modifier.height(6.dp))
                    detailSections.forEach { (sectionTitle, rows) ->
                        Column(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp))
                                .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.42f))
                                
                                .padding(11.dp)
                        ) {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Box(
                                    Modifier.size(width = 3.dp, height = 16.dp).clip(CircleShape)
                                        .background(MaterialTheme.colorScheme.primary)
                                )
                                Text(
                                    sectionTitle,
                                    Modifier.padding(start = 9.dp).weight(1f),
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold,
                                    letterSpacing = 1.35.sp,
                                    color = MaterialTheme.colorScheme.primary
                                )
                                Text(
                                    "${rows.size} FIELDS",
                                    fontSize = 9.sp,
                                    letterSpacing = 0.8.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.78f)
                                )
                            }
                            Spacer(Modifier.height(11.dp))
                            rows.chunked(2).forEachIndexed { rowIndex, pair ->
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    pair.forEach { (label, value) ->
                                        Column(
                                            Modifier.weight(1f).clip(RoundedCornerShape(12.dp))
                                                .background(MaterialTheme.colorScheme.surface)
                                                
                                                .padding(horizontal = 9.dp, vertical = 8.dp)
                                        ) {
                                            Text(
                                                label.uppercase(),
                                                fontSize = 9.sp,
                                                letterSpacing = 0.45.sp,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 1
                                            )
                                            Text(
                                                value.ifBlank { "Not available" },
                                                Modifier.padding(top = 3.dp),
                                                fontSize = 11.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                color = MaterialTheme.colorScheme.onSurface,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    }
                                    if (pair.size == 1) Spacer(Modifier.weight(1f))
                                }
                                if (rowIndex != rows.chunked(2).lastIndex) Spacer(Modifier.height(8.dp))
                            }
                        }
                        if (sectionTitle != detailSections.last().first) Spacer(Modifier.height(9.dp))
                    }
                }
                        
                        }
                    }
                )
            }
    if (queueOpen) SoundprintFloatingDialog(
        onDismissRequest = { queueOpen = false },
        title = "Queue · ${queueIds.size}",
        maxWidth = 440.dp,
        actions = {
            TextButton(onClick = { confirmClearQueue = true }) { Text("Clear queue", color = MaterialTheme.colorScheme.error) }
            Spacer(Modifier.weight(1f))
            TextButton(onClick = { queueOpen = false }) { Text("Done") }
        }
    ) {
        LazyColumn(Modifier.heightIn(max = 420.dp)) {
            itemsIndexed(queueIds) { index, id ->
                val item = produceState<MusicTrack?>(null, id) {
                    value = withContext(Dispatchers.IO) { library.ensureArtwork(id) ?: library.song(id) }
                }.value
                if (item != null) {
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 3.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(if (index == currentIndex) MaterialTheme.colorScheme.primary.copy(alpha = .09f) else Color.Transparent)
                            .clickable { controller?.seekTo(index, 0L); queueOpen = false }
                            .padding(horizontal = 7.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            (index + 1).toString().padStart(2, '0'),
                            modifier = Modifier.width(25.dp),
                            fontSize = 10.sp,
                            color = if (index == currentIndex) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            fontWeight = FontWeight.SemiBold
                        )
                        TrackArtwork(item.artworkUri, item.title, Modifier.size(42.dp).clip(RoundedCornerShape(10.dp)), seed = item.id)
                        Column(Modifier.weight(1f).padding(start = 10.dp, end = 6.dp)) {
                            Text(item.title, fontSize = 12.sp, fontWeight = if (index == currentIndex) FontWeight.Bold else FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(if (index == currentIndex) "Now playing · ${item.artist}" else item.artist, fontSize = 10.sp, color = if (index == currentIndex) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        if (index > 0) IconButton(onClick = { controller?.moveMediaItem(index, index - 1) }, modifier = Modifier.size(30.dp)) { SoundprintIcon(SoundprintIcons.ChevronUp, "Move up", modifier = Modifier.size(17.dp)) }
                        if (index < queueIds.lastIndex) IconButton(onClick = { controller?.moveMediaItem(index, index + 1) }, modifier = Modifier.size(30.dp)) { SoundprintIcon(SoundprintIcons.ChevronDown, "Move down", modifier = Modifier.size(17.dp)) }
                        IconButton(onClick = { controller?.removeMediaItem(index) }, modifier = Modifier.size(30.dp)) { SoundprintIcon(SoundprintIcons.X, "Remove", modifier = Modifier.size(16.dp)) }
                    }
                }
            }
        }
    }
    pendingPlaylistAddition?.let { (selectedTrackId, playlist) ->
        SoundprintConfirmationDialog(
            action = SoundprintConfirmationAction.ADD_TRACK_TO_PLAYLIST,
            itemName = title,
            context = SoundprintTabContext.NOW_PLAYING,
            onDismiss = { pendingPlaylistAddition = null },
            onConfirm = {
                pendingPlaylistAddition = null
                playlistBusy = true
                scope.launch {
                    runCatching {
                        withContext(Dispatchers.IO) { library.addToPlaylist(playlist.id, playlist.trackIds + selectedTrackId) }
                    }.onSuccess {
                        SoundprintNotificationCenter.successWithAction("Added to ${playlist.name}", "Undo") {
                            scope.launch {
                                runCatching { withContext(Dispatchers.IO) { library.removeFromPlaylist(playlist.id, selectedTrackId) } }
                                    .onSuccess { SoundprintNotificationCenter.success("Song removed from playlist") }
                                    .onFailure { SoundprintNotificationCenter.error("Undo failed", it.message ?: "Could not undo the playlist addition.") }
                            }
                        }
                    }.onFailure {
                        SoundprintNotificationCenter.error(it.message ?: "Could not add this song to the playlist.")
                    }
                    playlistBusy = false
                }
            }
        )
    }
    if (confirmClearQueue) {
        SoundprintConfirmationDialog(
            action = SoundprintConfirmationAction.CLEAR_PLAYBACK_QUEUE,
            itemCount = queueIds.size,
            context = SoundprintTabContext.NOW_PLAYING,
            onDismiss = { confirmClearQueue = false },
            onConfirm = {
                val queuedIds = queueIds
                val currentId = controller?.currentMediaItem?.mediaId
                val savedPosition = controller?.currentPosition?.coerceAtLeast(0L) ?: 0L
                val wasPlaying = controller?.isPlaying == true
                val wasShuffled = controller?.shuffleModeEnabled == true
                controller?.clearMediaItems()
                confirmClearQueue = false
                queueOpen = false
                SoundprintNotificationCenter.successWithAction("Playback queue cleared", "Undo") {
                    scope.launch {
                        runCatching {
                            val restoredTracks = withContext(Dispatchers.IO) {
                                queuedIds.mapNotNull { library.song(it) }
                            }
                            val player = controller ?: error("Playback is no longer connected.")
                            if (restoredTracks.isNotEmpty()) {
                                val restoredIndex = restoredTracks.indexOfFirst { it.id == currentId }.takeIf { it >= 0 } ?: 0
                                player.setMediaItems(restoredTracks.map { it.toSoundprintMediaItem() }, restoredIndex, savedPosition)
                                player.shuffleModeEnabled = wasShuffled
                                player.prepare()
                                if (wasPlaying) player.play()
                            }
                        }.onSuccess {
                            SoundprintNotificationCenter.success("Playback queue restored")
                        }.onFailure {
                            SoundprintNotificationCenter.error("Undo failed", it.message ?: "Could not restore the playback queue.")
                        }
                    }
                }
            }
        )
    }
    if (auraFullscreen && controller?.currentMediaItem != null && SoundprintProGate.hasPro) AuraModeScreen(
        trackId = trackId,
        preferences = playbackOptionsPrefs,
        initialWorld = initialWorld,
        onToggle = togglePlayback,
        onPrevious = { controller?.run { if (currentPosition > 4_000L) seekTo(0L) else seekToPreviousMediaItem() } },
        onNext = { skipToNextAndPreservePlaybackState(controller) },
        title = title,
        artist = artist,
        isPlaying = playing,
        orbitEnabled = auraOrbitEnabled,
        orbitSeconds = auraOrbitSeconds.toFloat(),
        headphonesConnected = auraHeadphonesConnected,
        onOrbitEnabledChange = { auraOrbitEnabled = it; auraPreset = "Custom" },
        onOrbitSecondsChange = { auraOrbitSeconds = it.roundToInt().coerceIn(10, 20); auraPreset = "Custom" },
        accentA = animatedAuraAccentA,
        accentB = animatedAuraAccentB,
        modes = AuraPresets.all.map { it.name },
        selectedMode = auraPreset,
        onModeSelected = { name ->
            val mode = AuraPresets.find(name)
            auraPreset = mode.name
            spatialAudio = mode.name != "Off" && playbackOptionsPrefs.getBoolean("spatial_audio_enabled", false)
            if (mode.name == "Custom") {
                auraOrbitSeconds = playbackOptionsPrefs.getInt("aura_orbit_seconds", 15).coerceIn(10, 20)
                auraBeatSync = playbackOptionsPrefs.getBoolean("aura_beat_sync_enabled", false)
                auraOrbitEnabled = playbackOptionsPrefs.getBoolean("aura_orbit_enabled", true)
            } else {
                auraOrbitSeconds = mode.orbitSeconds
                auraBeatSync = mode.beatSync
                auraOrbitEnabled = mode.name != "Off"
            }
        },
        beatSyncEnabled = auraBeatSync,
        onBeatSyncChange = { auraBeatSync = it; auraPreset = "Custom" },
        spatialAudioEnabled = spatialAudio,
        onSpatialAudioChange = { spatialAudio = it; auraPreset = "Custom" },
        forceOrbitOnSpeakers = forceAuraOrbitOnSpeakers,
        onForceOrbitOnSpeakersChange = { forceAuraOrbitOnSpeakers = it; auraPreset = "Custom" },
        onNavigateBack = onBack,
        onClose = ::closeAura
    )
    if (stylesOpen) PlayerStylePicker(style, track) { stylesOpen = false }

    if (customizerOpen) {
        ArtworkCustomizerDialog(
            discStyle = discStyle,
            discFinish = discFinish,
            spin = spin,
            spinSpeed = spinSpeed,
            tonearm = tonearm,
            ambientGlow = ambientGlow,
            onDiscStyle = { discStyle = it },
            onDiscFinish = { discFinish = it },
            onSpin = { spin = it },
            onSpinSpeed = { spinSpeed = it },
            onTonearm = { tonearm = it },
            onAmbientGlow = { ambientGlow = it },
            onDismiss = { customizerOpen = false }
        )
    }
    editTrack?.let { editing ->
        SoundprintEditSongInfoPanel(
            track = editing,
            busy = editSaving,
            suggestions = genreSuggestions,
            onDismiss = { if (!editSaving) editTrack = null },
            onSave = { updated -> pendingSongInfoSave = editing to updated }
        )
    }
    pendingSongInfoSave?.let { (previous, updated) ->
        SoundprintConfirmationDialog(
            action = SoundprintConfirmationAction.SAVE_SONG_METADATA,
            itemName = previous.title,
            context = SoundprintTabContext.NOW_PLAYING,
            onDismiss = { pendingSongInfoSave = null },
            onConfirm = {
                pendingSongInfoSave = null
                scope.launch {
                    editSaving = true
                    try {
                        withContext(Dispatchers.IO) { library.updateSongMetadata(updated) }
                        title = updated.title
                        artist = updated.artist
                        album = updated.album
                        genre = updated.genre
                        year = updated.year
                        artwork = updated.artworkUri
                        editTrack = null
                        SoundprintNotificationCenter.successWithAction("Song information updated", "Undo") {
                            scope.launch {
                                runCatching { withContext(Dispatchers.IO) { library.updateSongMetadata(previous) } }
                                    .onSuccess {
                                        title = previous.title
                                        artist = previous.artist
                                        album = previous.album
                                        genre = previous.genre
                                        year = previous.year
                                        artwork = previous.artworkUri
                                        SoundprintNotificationCenter.success("Previous song information restored")
                                    }
                                    .onFailure { SoundprintNotificationCenter.error("Undo failed", it.message ?: "Could not restore song information.") }
                            }
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (failure: Exception) {
                        SoundprintNotificationCenter.error(failure.message ?: "Could not save song information.")
                    } finally {
                        editSaving = false
                    }
                }
            }
        )
    }
    if (sleepOpen) SoundprintFloatingDialog(
        onDismissRequest = { sleepOpen = false },
        title = "Sleep timer",
        subtitle = "Stop playback after…",
        maxWidth = 340.dp,
        actions = {
            TextButton(onClick = {
                playbackOptionsPrefs.edit().remove("sleep_ends_at").apply()
                sleepRemaining = 0L
                sleepOpen = false
            }) { Text(if (sleepRemaining > 0) "Cancel timer" else "Close") }
            Spacer(Modifier.weight(1f))
            Button(onClick = {
                val minutes = (sleepMinutes.toLongOrNull()?.coerceIn(1, 720) ?: 30)
                playbackOptionsPrefs.edit().putLong("sleep_ends_at", System.currentTimeMillis() + minutes * 60_000L).apply()
                sleepRemaining = minutes * 60_000L
                sleepOpen = false
            }) { Text(if (sleepRemaining > 0) "Update timer" else "Start timer") }
        }
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.48f)).padding(4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                listOf(15, 30, 45, 60).forEach { minutes ->
                    val selected = sleepMinutes == minutes.toString()
                    Box(
                        Modifier.weight(1f).height(44.dp).clip(RoundedCornerShape(12.dp))
                            .background(if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant)
                            .clickable { sleepMinutes = minutes.toString() },
                        contentAlignment = Alignment.Center
                    ) {
                        Text("${minutes}m", fontSize = 12.sp, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                            color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            OutlinedTextField(sleepMinutes, { sleepMinutes = it }, label = { Text("Custom minutes") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.fillMaxWidth(), singleLine = true,
                colors = soundprintOutlinedFieldColors()
            )
            if (sleepRemaining > 0) Text("Remaining: $displaySleep", fontSize = 12.sp, color = MaterialTheme.colorScheme.primary)
        }
    }
    if (optionsOpen) SoundprintFloatingDialog(
        onDismissRequest = { optionsOpen = false },
        title = "Playback options",
        subtitle = "Fine-tune how your music plays.",
        maxWidth = 360.dp,
        actions = {
            Spacer(Modifier.weight(1f))
            Button(onClick = { optionsOpen = false }) { Text("Done") }
        }
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            PlayerToggle("Gapless playback", "Seamless transitions between queued tracks", gapless, proFeature = true) { gapless = it }
            PlayerToggle("Loudness leveling", "Keep volume consistent", loudness, proFeature = true) { loudness = it }
            PlayerToggle("Stop after this song", "Pause at the end of the current track", stopAfterCurrent, proFeature = true) { stopAfterCurrent = it }
            ProFeatureGate(Modifier.fillMaxWidth(), featureKey = "crossfade") {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("Crossfade", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        ProFeatureBadge()
                    }
                    Text("Blend into the next queued track", fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    PlayerChoiceRow(listOf("Off", "2s", "4s", "6s", "8s"), if (crossfade == 0) "Off" else "${crossfade}s") {
                        crossfade = it.removeSuffix("s").toIntOrNull() ?: 0
                    }
                }
            }
        }
    }
    if (equalizerOpen) SoundprintTab(
        title = "Equalizer",
        subtitle = "Shape the sound of every track.",
        icon = SoundprintIcons.SlidersHorizontal,
        context = SoundprintTabContext.AUDIO_EDITOR,
        maxWidthOverride = 560.dp,
        onDismissRequest = { eqCompareReference = false; equalizerOpen = false },
        actionsContent = {
            TextButton(enabled = manualEqEnabled, onClick = {
                eqCompareReference = false
                eqEnabled = true
                eqLevels = List(10) { 0f }
                bass = 0f
                treble = 0f
                preamp = 0f
                selectedEqPreset = "Flat"
            }) { Text("Reset") }
            Spacer(Modifier.weight(1f))
            Button(onClick = { eqCompareReference = false; equalizerOpen = false }) { Text("Done") }
        },
        content = {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Equalizer", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
                    Text(
                        when {
                            eqCompareReference -> "B · Reference (EQ bypassed)"
                            eqEnabled -> "A · EQ enabled"
                            else -> "EQ bypassed"
                        },
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                SoundprintSwitch(checked = eqEnabled, onCheckedChange = {
                    eqEnabled = it
                    if (!it) eqCompareReference = false
                })
            }
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.24f))
                    .padding(horizontal = 8.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.Top) {
                    val labels = listOf("31", "62", "125", "250", "500", "1k", "2k", "4k", "8k", "16k")
                    labels.forEachIndexed { index, label ->
                        Column(
                            Modifier.weight(1f),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            AudioLabBandFader(
                                value = effectiveEq.levels[index],
                                label = "$label Hz",
                                enabled = eqEnabled && manualEqEnabled,
                                onValueChange = { value ->
                                    eqLevels = eqLevels.toMutableList().also { it[index] = value.coerceIn(-1f, 1f) }
                                    selectedEqPreset = "Custom"
                                }
                            )
                            Text(label, modifier = Modifier.alpha(manualAlpha), fontSize = 9.sp, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, softWrap = false)
                        }
                    }
                }
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Auto-EQ", fontSize = 12.sp, fontWeight = FontWeight.Medium)
                    Text(
                        when {
                            !autoEqEnabled -> "Off for this song"
                            clapGenreProfile?.primaryMood != null -> "For this song · ${clapGenreProfile?.primaryMood?.title}"
                            clapGenreProfile != null -> "Flat · No matching mood"
                            else -> "Flat until this song is scanned"
                        },
                        fontSize = 10.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                SoundprintSwitch(checked = autoEqEnabled, onCheckedChange = {
                    autoEqEnabled = it
                    if (it) {
                        eqEnabled = true
                        eqCompareReference = false
                    }
                    playbackOptionsPrefs.edit()
                        .putBoolean(soundprintAutoEqPreferenceKey(trackId), it)
                        .apply()
                })
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("A/B compare", fontSize = 12.sp, fontWeight = FontWeight.Medium)
                    Text("Switch between your EQ and the bypassed reference", fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                SoundprintSwitch(checked = eqCompareReference, onCheckedChange = { eqCompareReference = it }, enabled = eqEnabled)
            }
            Text("Remember EQ for", modifier = Modifier.alpha(manualAlpha), fontSize = 12.sp, fontWeight = FontWeight.Medium)
            PlayerChoiceRow(listOf("Song", "Album", "Genre", "Queue"), eqMemoryScope, enabled = manualEqEnabled) { eqMemoryScope = it }
            Text("Output: " + outputRoute.substringBefore(':'), fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text("Presets", modifier = Modifier.alpha(manualAlpha), fontSize = 12.sp, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            PlayerChoiceRow(eqPresets.keys.toList() + customEqPresets.map { it.name }, if (manualEqEnabled) selectedEqPreset else "", enabled = manualEqEnabled) { preset ->
                selectedEqPreset = preset
                val customPreset = customEqPresets.firstOrNull { it.name.equals(preset, ignoreCase = true) }
                if (customPreset != null) {
                    eqLevels = customPreset.levels
                    bass = customPreset.bass
                    treble = customPreset.treble
                    preamp = customPreset.preamp
                } else {
                    eqLevels = eqPresets[preset] ?: eqLevels
                }
            }
            OutlinedTextField(
                value = newEqPresetName,
                enabled = manualEqEnabled,
                onValueChange = { newEqPresetName = it.take(MAX_CUSTOM_EQ_PRESET_NAME_LENGTH) },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Save current EQ preset") },
                placeholder = { Text("Preset name") },
                singleLine = true,
                colors = soundprintOutlinedFieldColors()
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    enabled = manualEqEnabled && normalizeCustomEqPresetName(newEqPresetName).isNotBlank(),
                    onClick = {
                        val name = normalizeCustomEqPresetName(newEqPresetName)
                        val duplicate = customEqPresets.any { it.name.equals(name, ignoreCase = true) }
                        when {
                            name.isBlank() -> SoundprintNotificationCenter.warning("Enter a preset name")
                            eqPresets.keys.any { it.equals(name, ignoreCase = true) } -> SoundprintNotificationCenter.warning("Choose a different name", "Built-in presets cannot be overwritten.")
                            customEqPresets.size >= MAX_CUSTOM_EQ_PRESETS && !duplicate -> SoundprintNotificationCenter.warning("Preset limit reached", "Delete a saved preset before adding another.")
                            duplicate -> pendingOverwriteEqPreset = name
                            else -> pendingSaveEqPreset = name
                        }
                    }
                ) { Text("Save preset") }
                val selectedCustomPreset = customEqPresets.firstOrNull { it.name.equals(selectedEqPreset, ignoreCase = true) }
                if (selectedCustomPreset != null) {
                    TextButton(enabled = manualEqEnabled, onClick = { pendingDeleteEqPreset = selectedCustomPreset.name }) { Text("Delete selected") }
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                @Composable fun tone(label: String, value: Float, update: (Float) -> Unit) {
                    Column(
                        Modifier.weight(1f).clip(RoundedCornerShape(16.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant).padding(vertical = 8.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(label, modifier = Modifier.alpha(manualAlpha), fontSize = 12.sp, fontWeight = FontWeight.Medium)
                        AudioLabBandFader(value, label, eqEnabled && manualEqEnabled, update)
                        Text(if (value == 0f) "0 dB" else "%+.1f dB".format(value * 12f),
                            modifier = Modifier.alpha(manualAlpha), fontSize = 11.sp, color = MaterialTheme.colorScheme.primary)
                    }
                }
                tone("Preamp", effectiveEq.preamp) { preamp = it }
                tone("Bass", effectiveEq.bass) { bass = it; selectedEqPreset = "Custom" }
                tone("Treble", effectiveEq.treble) { treble = it; selectedEqPreset = "Custom" }
            }
            Text(if (autoEqEnabled) "Turn off Auto-EQ to restore manual settings." else "Reduce preamp if boosting bands causes clipping.", fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        }
    )
    pendingDeleteEqPreset?.let { presetName ->
        SoundprintConfirmationDialog(
            action = SoundprintConfirmationAction.DELETE_EQ_PRESET,
            itemName = presetName,
            context = SoundprintTabContext.NOW_PLAYING,
            onDismiss = { pendingDeleteEqPreset = null },
            onConfirm = {
                val removed = customEqPresets.firstOrNull { it.name.equals(presetName, ignoreCase = true) }
                customEqPresets = customEqPresets.filterNot { it.name.equals(presetName, ignoreCase = true) }
                selectedEqPreset = "Custom"
                pendingDeleteEqPreset = null
                if (removed != null) SoundprintNotificationCenter.successWithAction("EQ preset deleted", "Undo") {
                    customEqPresets = upsertCustomEqPreset(customEqPresets, removed)
                    SoundprintNotificationCenter.success("EQ preset restored", presetName)
                }
            }
        )
    }
    pendingSaveEqPreset?.let { presetName ->
        SoundprintConfirmationDialog(
            action = SoundprintConfirmationAction.SAVE_EQ_PRESET,
            itemName = presetName,
            context = SoundprintTabContext.NOW_PLAYING,
            onDismiss = { pendingSaveEqPreset = null },
            onConfirm = {
                val saved = CustomEqPreset(presetName, eqLevels, bass, treble, preamp)
                customEqPresets = upsertCustomEqPreset(customEqPresets, saved)
                selectedEqPreset = presetName
                newEqPresetName = ""
                pendingSaveEqPreset = null
                SoundprintNotificationCenter.successWithAction("EQ preset saved", "Undo") {
                    customEqPresets = customEqPresets.filterNot { it.name.equals(presetName, ignoreCase = true) }
                    if (selectedEqPreset.equals(presetName, ignoreCase = true)) selectedEqPreset = "Custom"
                    SoundprintNotificationCenter.success("EQ preset save undone")
                }
            }
        )
    }
    pendingOverwriteEqPreset?.let { presetName ->
        SoundprintConfirmationDialog(
            action = SoundprintConfirmationAction.OVERWRITE_EQ_PRESET,
            itemName = presetName,
            context = SoundprintTabContext.NOW_PLAYING,
            onDismiss = { pendingOverwriteEqPreset = null },
            onConfirm = {
                val previous = customEqPresets.firstOrNull { it.name.equals(presetName, ignoreCase = true) }
                val updated = CustomEqPreset(presetName, eqLevels, bass, treble, preamp)
                customEqPresets = upsertCustomEqPreset(customEqPresets, updated)
                selectedEqPreset = presetName
                newEqPresetName = ""
                pendingOverwriteEqPreset = null
                if (previous != null) SoundprintNotificationCenter.successWithAction("EQ preset overwritten", "Undo") {
                    customEqPresets = upsertCustomEqPreset(customEqPresets, previous)
                    SoundprintNotificationCenter.success("Previous EQ preset restored", presetName)
                }
            }
        )
    }
}

@Composable
private fun SoundprintFloatingDialog(
    onDismissRequest: () -> Unit,
    title: String,
    subtitle: String? = null,
    maxWidth: androidx.compose.ui.unit.Dp = 360.dp,
    actions: @Composable RowScope.() -> Unit = {},
    content: @Composable ColumnScope.() -> Unit
) {
    SoundprintTab(
        title = title,
        subtitle = subtitle,
        context = SoundprintTabContext.NOW_PLAYING,
        maxWidthOverride = maxWidth,
        onDismissRequest = onDismissRequest,
        content = content,
        actionsContent = actions
    )
}

/** Decodes artwork no larger than [maxEdge] px so huge embedded covers cannot exhaust memory or exceed the draw limit. */
private fun decodeArtworkSampled(context: android.content.Context, uri: String?, maxEdge: Int = 1024, data: ByteArray? = null): Bitmap? {
    fun open(): java.io.InputStream? = when {
        data != null -> data.inputStream()
        uri.isNullOrBlank() -> null
        uri.startsWith("/") -> java.io.FileInputStream(uri)
        else -> context.contentResolver.openInputStream(Uri.parse(uri))
    }
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    open()?.use { BitmapFactory.decodeStream(it, null, bounds) }
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    val safeMaxEdge = maxEdge.coerceAtLeast(1)
    var sample = 1
    while (maxOf(bounds.outWidth, bounds.outHeight).toLong() > safeMaxEdge.toLong() * sample && sample < (1 shl 29)) {
        sample *= 2
    }
    val options = BitmapFactory.Options().apply { inSampleSize = sample }
    return open()?.use { BitmapFactory.decodeStream(it, null, options) }
}

@Composable
internal fun TrackArtwork(
    uri: String?, title: String, modifier: Modifier = Modifier, seed: String = title,
    sessionData: ByteArray? = null, entitled: Boolean = LocalSoundprintProUiAccess.current.entitled
) {
    val context = LocalContext.current
    val visibleUri = uri?.takeIf { entitled || it.startsWith("/") }
    val bytes = sessionData?.takeIf {
        (uri == null || visibleUri != null) && it.isNotEmpty() && it.size <= 4 * 1024 * 1024
    }
    val account = if (entitled) SoundprintProGate.cachedAccountId else null
    var bitmap by remember(seed, visibleUri, bytes, account) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(seed, visibleUri, bytes, account) {
        bitmap = withContext(Dispatchers.IO) {
            bytes?.let { runCatching { decodeArtworkSampled(context, null, 768, it) }.getOrNull() }
                ?: runCatching { decodeArtworkSampled(context, visibleUri) }.getOrNull()
        }
    }
    val loadedBitmap = bitmap
    if (loadedBitmap != null) {
        Image(loadedBitmap.asImageBitmap(), title, modifier, contentScale = ContentScale.Crop)
    } else {
        Box(
            modifier = modifier
                .clip(RoundedCornerShape(12.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant),
            contentAlignment = Alignment.Center
        ) {
            SoundprintIcon(
                SoundprintIcons.Music2,
                contentDescription = "No artwork",
                modifier = Modifier.size(26.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
fun SoundprintMiniPlayer(
    controller: MediaController?,
    library: MusicLibraryManager,
    onOpen: () -> Unit,
    onExpand: () -> Unit,
    onToggle: () -> Unit,
    onNext: () -> Unit,
    onClear: () -> Unit,
    expanded: Boolean,
    onCollapse: () -> Unit,
    onBottomInset: (androidx.compose.ui.unit.Dp) -> Unit = {},
    onAnchorChanged: (Float, Float) -> Unit = { _, _ -> }
) {
    var track by remember { mutableStateOf<MusicTrack?>(null) }
    var trackId by remember { mutableStateOf(controller?.currentMediaItem?.mediaId.orEmpty()) }
    var playing by remember { mutableStateOf(controller?.isPlaying == true) }
    var position by remember { mutableLongStateOf(0L) }
    var duration by remember { mutableLongStateOf(0L) }

    LaunchedEffect(controller) {
        while (controller != null) {
            trackId = controller.currentMediaItem?.mediaId.orEmpty()
            playing = controller.isPlaying
            position = controller.currentPosition.coerceAtLeast(0L)
            duration = controller.duration.takeIf { it > 0L && it != androidx.media3.common.C.TIME_UNSET } ?: 0L
            delay(250)
        }
    }
    // Reload the current song whenever artwork changes while it is playing. If it still has no cover,
    // re-check for a short while so covers added by an import or rescan appear without replaying.
    val artworkRevision by library.artworkRevision.collectAsState()
    LaunchedEffect(trackId, artworkRevision) {
        var attempts = 0
        while (true) {
            val loaded = if (trackId.isBlank()) null else withContext(Dispatchers.IO) { library.ensureArtwork(trackId) ?: library.song(trackId) }
            track = loaded
            if (trackId.isBlank() || !loaded?.artworkUri.isNullOrBlank() || attempts >= 30) break
            attempts++
            delay(2000)
        }
    }

    val item = controller?.currentMediaItem ?: return
    val title = track?.title?.takeIf(String::isNotBlank) ?: item.mediaMetadata.title?.toString().orEmpty()
    val artist = track?.artist?.takeIf(String::isNotBlank) ?: item.mediaMetadata.artist?.toString().orEmpty()
    val artworkUri = track?.artworkUri

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val density = LocalDensity.current
        val maxWidthPx = with(density) { maxWidth.toPx() }
        val maxHeightPx = with(density) { maxHeight.toPx() }
        val collapsedSize = with(density) { 64.dp.toPx() }
        val panelWidth = with(density) { 276.dp.toPx() }
        val panelHeight = with(density) { 136.dp.toPx() }
        val initialPosition = Offset(
            (maxWidthPx - collapsedSize - with(density) { 18.dp.toPx() }).coerceAtLeast(0f),
            (maxHeightPx - collapsedSize - with(density) { 18.dp.toPx() }).coerceAtLeast(0f)
        )
        val initialX = initialPosition.x
        val initialY = initialPosition.y
        var dragOffset by remember(maxWidthPx, maxHeightPx) { mutableStateOf(Offset(initialX, initialY)) }
        val panelOpen = expanded
        // One progress value drives the whole circle <-> panel morph (size, corners, shadow, content
        // cross-fade) so the player visibly grows out of the circle instead of swapping instantly.
        val morph by animateFloatAsState(
            targetValue = if (panelOpen) 1f else 0f,
            animationSpec = tween(360, easing = FastOutSlowInEasing),
            label = "mini-player-morph"
        )
        // The panel's real height is measured so the morph ends exactly at its natural size.
        var measuredPanelHeight by remember { mutableStateOf(0f) }
        val targetPanelHeight = if (measuredPanelHeight > 0f) measuredPanelHeight else panelHeight
        val currentWidth = lerp(collapsedSize, panelWidth, morph)
        val currentHeight = lerp(collapsedSize, targetPanelHeight, morph)
        val widthNow by rememberUpdatedState(currentWidth)
        val heightNow by rememberUpdatedState(currentHeight)
        val safeX = dragOffset.x.coerceIn(0f, (maxWidthPx - currentWidth).coerceAtLeast(0f))
        val safeY = dragOffset.y.coerceIn(0f, (maxHeightPx - currentHeight).coerceAtLeast(0f))
        // Tell the host where the player is so the full-screen player can grow from / shrink back to it.
        SideEffect {
            if (maxWidthPx > 0f && maxHeightPx > 0f) {
                // Reserve the occupied bottom edge only while the player is docked there.
                val bottomGap = maxHeightPx - safeY - currentHeight
                onBottomInset(with(density) {
                    if (bottomGap <= 24.dp.toPx()) (maxHeightPx - safeY).toDp() + 8.dp else 0.dp
                })
                onAnchorChanged(
                    ((safeX + currentWidth / 2f) / maxWidthPx).coerceIn(0f, 1f),
                    ((safeY + currentHeight / 2f) / maxHeightPx).coerceIn(0f, 1f)
                )
            }
        }
        val cornerDp = with(density) { lerp(32.dp.toPx(), 24.dp.toPx(), morph).toDp() }
        val morphShape = RoundedCornerShape(cornerDp)
        val circleAlpha = (1f - morph * 2.2f).coerceIn(0f, 1f)
        val panelAlpha = ((morph - 0.3f) / 0.7f).coerceIn(0f, 1f)
        Box(
            Modifier.offset { IntOffset(safeX.roundToInt(), safeY.roundToInt()) }
                .pointerInput(maxWidthPx, maxHeightPx) {
                    detectDragGestures { change, amount ->
                        change.consume()
                        dragOffset = Offset(
                            (dragOffset.x + amount.x).coerceIn(0f, (maxWidthPx - widthNow).coerceAtLeast(0f)),
                            (dragOffset.y + amount.y).coerceIn(0f, (maxHeightPx - heightNow).coerceAtLeast(0f))
                        )
                    }
                }
        ) {
            Box(
                Modifier
                    .size(with(density) { currentWidth.toDp() }, with(density) { currentHeight.toDp() })
                    .shadow(lerp(18f, 22f, morph).dp, morphShape)
                    .clip(morphShape)
                    .background(MaterialTheme.colorScheme.surface.copy(alpha = .98f))
                    .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = lerp(.30f, .28f, morph)), morphShape)
                    .then(if (!panelOpen) Modifier.clickable(onClick = onExpand) else Modifier)
            ) {
                if (morph < 0.999f) {
                    Box(
                        Modifier.wrapContentSize(Alignment.TopStart, unbounded = true)
                            .size(64.dp)
                            .graphicsLayer { alpha = circleAlpha },
                        contentAlignment = Alignment.Center
                    ) {
                        TrackArtwork(artworkUri, title, Modifier.fillMaxSize().padding(3.dp).clip(CircleShape), seed = trackId)
                        Box(Modifier.size(29.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surface.copy(alpha = .90f)), contentAlignment = Alignment.Center) {
                            SoundprintIcon(SoundprintIcons.Play, "Open floating playback controls", modifier = Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurface)
                        }
                    }
                }
                if (morph > 0.001f) {
                    Column(
                        Modifier.wrapContentSize(Alignment.TopStart, unbounded = true)
                            .width(276.dp)
                            .graphicsLayer { alpha = panelAlpha }
                            .onSizeChanged { size -> if (size.height > 0) measuredPanelHeight = size.height.toFloat() }
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            TrackArtwork(artworkUri, title, Modifier.size(42.dp).clip(RoundedCornerShape(12.dp)), seed = trackId)
                            Column(Modifier.weight(1f).padding(start = 10.dp)) {
                                Text(title, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(artist, fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            IconButton(onClick = onOpen, modifier = Modifier.size(34.dp)) {
                                SoundprintIcon(SoundprintIcons.Maximize, "Open Now Playing", modifier = Modifier.size(17.dp))
                            }
                            IconButton(onClick = onCollapse, modifier = Modifier.size(30.dp)) {
                                SoundprintIcon(SoundprintIcons.ChevronDown, "Minimize floating controls", modifier = Modifier.size(16.dp))
                            }
                            IconButton(onClick = onClear, modifier = Modifier.size(30.dp)) {
                                SoundprintIcon(SoundprintIcons.X, "Stop playback", modifier = Modifier.size(15.dp))
                            }
                        }
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceEvenly) {
                            IconButton(onClick = { controller.seekToPreviousMediaItem() }, modifier = Modifier.size(38.dp)) {
                                SoundprintIcon(SoundprintIcons.SkipBack, "Previous track", modifier = Modifier.size(19.dp))
                            }
                            IconButton(onClick = onToggle, modifier = Modifier.size(42.dp)) {
                                SoundprintIcon(if (playing) SoundprintIcons.Pause else SoundprintIcons.Play, if (playing) "Pause" else "Play", modifier = Modifier.size(23.dp))
                            }
                            IconButton(onClick = onNext, modifier = Modifier.size(38.dp)) {
                                SoundprintIcon(SoundprintIcons.SkipForward, "Next track", modifier = Modifier.size(19.dp))
                            }
                        }
                        if (duration > 0L) {
                            SoundprintLinearProgressIndicator(
                                progress = { (position.toFloat() / duration).coerceIn(0f, 1f) },
                                modifier = Modifier.fillMaxWidth().height(2.dp).clip(CircleShape),
                                color = MaterialTheme.colorScheme.primary,
                                trackColor = MaterialTheme.colorScheme.surfaceVariant
                            )
                        }
                    }
                }
            }
        }
    }
}



@Composable
private fun PlayerQuickAction(
    label: String,
    icon: Int,
    modifier: Modifier = Modifier,
    selected: Boolean = false,
    proFeature: Boolean = false,
    onClick: () -> Unit
) {
    ProFeatureGate(modifier = modifier, enabled = proFeature, featureKey = "quick_action:$icon") {
        Column(
            Modifier.fillMaxWidth().height(88.dp).clip(RoundedCornerShape(18.dp))
                .background(if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant)
                .clickable(onClick = onClick).padding(horizontal = 8.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            SoundprintIcon(icon, null, modifier = Modifier.size(21.dp), tint = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.primary)
            Spacer(Modifier.height(7.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center
            ) {
                Text(label, fontSize = 11.sp, fontWeight = FontWeight.Medium, maxLines = 1, textAlign = TextAlign.Center, overflow = TextOverflow.Ellipsis)
                if (proFeature) {
                    Spacer(Modifier.width(4.dp))
                    ProFeatureBadge()
                }
            }
        }
    }
}
@Composable
private fun PlayerAction(label: String, icon: Int, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Column(
        modifier.height(76.dp).clip(RoundedCornerShape(16.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = .78f))
            .clickable(onClick = onClick).padding(horizontal = 4.dp, vertical = 5.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Box(Modifier.size(28.dp).clip(RoundedCornerShape(9.dp)).background(MaterialTheme.colorScheme.primary.copy(alpha = .10f)), contentAlignment = Alignment.Center) {
            SoundprintIcon(icon, null, modifier = Modifier.size(14.dp), tint = MaterialTheme.colorScheme.primary)
        }
        Spacer(Modifier.height(5.dp))
        Text(label, fontSize = 10.sp, fontWeight = FontWeight.Medium, textAlign = TextAlign.Center, maxLines = 2, lineHeight = 12.sp, overflow = TextOverflow.Ellipsis)
    }
}
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PlayerChoiceRow(options: List<String>, selected: String, enabled: Boolean = true, onSelect: (String) -> Unit) {
    FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
        options.forEach { item ->
            val active = selected.equals(item, true) || selected.equals(item.replace(" ", "_"), true)
            Box(
                Modifier.clip(RoundedCornerShape(50.dp))
                    .background(if (active) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant)
                    .alpha(if (enabled) 1f else 0.42f)
                    .clickable(enabled = enabled) { onSelect(item) }
                    .padding(horizontal = 16.dp, vertical = 11.dp)
            ) {
                Text(item, fontSize = 11.sp, fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                    color = if (active) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}
@Composable
private fun PlayerToggle(title: String, detail: String, checked: Boolean, proFeature: Boolean = false, onChange: (Boolean) -> Unit) {
    ProFeatureGate(Modifier.fillMaxWidth(), enabled = proFeature, featureKey = "player_toggle:$title") {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    Text(title, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                    if (proFeature) ProFeatureBadge()
                }
                Text(detail, fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            SoundprintSwitch(checked = checked, onCheckedChange = onChange)
        }
    }
}

@Composable
internal fun PlayerDisc(
    discStyle: PlayerDiscStyle, discFinish: PlayerDiscFinish, artwork: String?, title: String,
    trackId: String, arm: VinylArm?, grooveAngle: Float, playing: Boolean, spin: Boolean, spinSpeed: Int,
    illuminated: Boolean = false, previewArm: Boolean = false
) {
    if (discStyle == PlayerDiscStyle.NONE) {
        TrackArtwork(artwork, title, Modifier.fillMaxSize().clip(RoundedCornerShape(28.dp)), seed = trackId)
    } else if (discStyle == PlayerDiscStyle.VINYL) {
        SoundprintVinylDeck(
            artwork = artwork, title = title, trackId = trackId, finish = discFinish,
            arm = arm, grooveAngle = grooveAngle,
            playing = playing, spin = spin, spinSeconds = spinSpeed,
            accent = MaterialTheme.colorScheme.primary,
            modifier = Modifier.fillMaxSize(), illuminated = illuminated, previewArm = previewArm
        )
    } else {
        val rotationTransition = rememberInfiniteTransition(label = "vinyl-rotation")
        val rotation by rotationTransition.animateFloat(
            initialValue = 0f,
            targetValue = 360f,
            animationSpec = androidx.compose.animation.core.infiniteRepeatable(
                animation = tween(durationMillis = spinSpeed * 1000, easing = LinearEasing),
                repeatMode = RepeatMode.Restart
            ),
            label = "vinyl-angle"
        )
        Box(Modifier.fillMaxWidth(.82f).aspectRatio(1f).clip(CircleShape)
            .background(discBrush(discStyle, discFinish))
            .then(if (spin && playing) Modifier.rotate(rotation) else Modifier),
            contentAlignment = Alignment.Center) {
            if (discStyle == PlayerDiscStyle.ARTWORK) TrackArtwork(artwork, title, Modifier.fillMaxSize().clip(CircleShape), seed = trackId)
            else Box(Modifier.fillMaxWidth(.34f).aspectRatio(1f).clip(CircleShape)
                ) {
                TrackArtwork(artwork, title, Modifier.fillMaxSize().clip(CircleShape), seed = trackId)
            }
            if (discStyle == PlayerDiscStyle.CD) {
                Box(Modifier.fillMaxSize())
            }
        }
    }
}

private fun discBrush(style:PlayerDiscStyle,finish:PlayerDiscFinish):Brush = when(style){
    PlayerDiscStyle.VINYL -> Brush.radialGradient(
        colors = when (finish) {
            PlayerDiscFinish.CLASSIC -> listOf(Color(0xFF202024), Color(0xFF111114), Color(0xFF29292E), Color(0xFF101013), Color(0xFF202024))
            PlayerDiscFinish.PRISMATIC -> listOf(Color(0xFF37213F), Color(0xFF160F20), Color(0xFF6D315E), Color(0xFF170E21), Color(0xFF37213F))
            PlayerDiscFinish.MIDNIGHT -> listOf(Color(0xFF18212B), Color(0xFF05080D), Color(0xFF293848), Color(0xFF05080D), Color(0xFF18212B))
        },
        tileMode = TileMode.Repeated
    )
    PlayerDiscStyle.CD -> Brush.sweepGradient(when(finish) {
        PlayerDiscFinish.CLASSIC -> listOf(Color(0xFFC8D3DB),Color(0xFFF5D9E5),Color(0xFFA8D5CE),Color(0xFFE9E2B5),Color(0xFFA9BCE8),Color(0xFFF0F0F0))
        PlayerDiscFinish.PRISMATIC -> listOf(Color(0xFFFF6F91),Color(0xFFFFCE70),Color(0xFF7CE7C4),Color(0xFF77A7FF),Color(0xFFD78AFF))
        PlayerDiscFinish.MIDNIGHT -> listOf(Color(0xFF5B6470),Color(0xFFB8C1CC),Color(0xFF353D4B),Color(0xFFE1E5EA),Color(0xFF424A58))
    })
    PlayerDiscStyle.ARTWORK -> Brush.radialGradient(listOf(Color(0xFF27272A),Color(0xFF09090B)))
    PlayerDiscStyle.NONE -> Brush.linearGradient(listOf(Color.DarkGray,Color.Black))
}
private fun formatPlayerTime(ms:Long):String{val seconds=(ms/1000L).coerceAtLeast(0L);return "%d:%02d".format(seconds/60L,seconds%60L)}

@Composable
private fun ArtworkCustomizerDialog(
    discStyle: PlayerDiscStyle,
    discFinish: PlayerDiscFinish,
    spin: Boolean,
    spinSpeed: Int,
    tonearm: Boolean,
    ambientGlow: Boolean,
    onDiscStyle: (PlayerDiscStyle) -> Unit,
    onDiscFinish: (PlayerDiscFinish) -> Unit,
    onSpin: (Boolean) -> Unit,
    onSpinSpeed: (Int) -> Unit,
    onTonearm: (Boolean) -> Unit,
    onAmbientGlow: (Boolean) -> Unit,
    onDismiss: () -> Unit
) {
    SoundprintTab(
        title = "Customize player",
        subtitle = "Make the player feel like yours.",
        icon = SoundprintIcons.Settings2,
        context = SoundprintTabContext.NOW_PLAYING,
        maxWidthOverride = 420.dp,
        onDismissRequest = onDismiss,
        content = {
            Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
                        Text("PLAYER STYLE", fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.15.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        listOf(
                            PlayerDiscStyle.VINYL to ("Vinyl" to "Turntable with a grooved record"),
                            PlayerDiscStyle.CD to ("CD" to "Iridescent compact disc"),
                            PlayerDiscStyle.ARTWORK to ("Artwork" to "Full circular album art"),
                            PlayerDiscStyle.NONE to ("Album cover" to "Square cover, no disc")
                        ).forEach { (style, copy) ->
                            Row(
                                Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
                                    .background(if (discStyle == style) MaterialTheme.colorScheme.primary.copy(alpha = .09f) else MaterialTheme.colorScheme.background)
                                    .clickable { onDiscStyle(style) }
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(copy.first, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                                    Text(copy.second, fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                if (discStyle == style) SoundprintIcon(SoundprintIcons.CircleCheckBig, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                            }
                        }
                    }
                    if (discStyle == PlayerDiscStyle.VINYL || discStyle == PlayerDiscStyle.CD) {
                        Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
                            Text("FINISH", fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.15.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                                listOf(
                                    PlayerDiscFinish.CLASSIC to "Classic",
                                    PlayerDiscFinish.PRISMATIC to "Prismatic",
                                    PlayerDiscFinish.MIDNIGHT to "Midnight"
                                ).forEach { (finish, label) ->
                                    FilterChip(
                                        selected = discFinish == finish,
                                        onClick = { onDiscFinish(finish) },
                                        label = {
                                            Text(
                                                label,
                                                fontSize = 11.sp,
                                                maxLines = 1,
                                                softWrap = false,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        },
                                        modifier = Modifier.weight(1f).heightIn(min = 40.dp)
                                    )
                                }
                            }
                        }
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("TURNTABLE", fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.15.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        PlayerToggle("Spin while playing", "The disc stops turning when you pause", spin, onChange = onSpin)
                        if (spin) {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Text("Speed", fontSize = 12.sp, fontWeight = FontWeight.Medium)
                                Spacer(Modifier.weight(1f))
                                listOf(8 to "Slow", 4 to "Normal", 2 to "Fast").forEach { (speed, label) ->
                                    FilterChip(
                                        selected = spinSpeed == speed,
                                        onClick = { onSpinSpeed(speed) },
                                        label = { Text(label, fontSize = 10.sp) },
                                        modifier = Modifier.padding(start = 3.dp)
                                    )
                                }
                            }
                        }
                        if (discStyle == PlayerDiscStyle.VINYL) {
                            PlayerToggle("Turntable arm", "Show the arm on the record", tonearm, onChange = onTonearm)
                        }
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("BACKGROUND", fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.15.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        PlayerToggle("Ambient glow", "Soft colour drawn from the album artwork", ambientGlow, onChange = onAmbientGlow)
                    }
            }
        },
        actions = listOf(
            SoundprintTabAction(
                "Reset",
                onClick = {
                    onDiscStyle(PlayerDiscStyle.VINYL)
                    onDiscFinish(PlayerDiscFinish.CLASSIC)
                    onSpin(true)
                    onSpinSpeed(4)
                    onTonearm(true)
                    onAmbientGlow(true)
                }
            ),
            SoundprintTabAction("Done", style = SoundprintTabActionStyle.PRIMARY, onClick = onDismiss)
        )
    )
}

@Composable
internal fun SoundprintGenreMenu(
    value: String,
    suggestions: List<SoundprintGenreSuggestion>,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    var expanded by remember { mutableStateOf(false) }
    var genreQuery by remember { mutableStateOf("") }
    var searchExpanded by remember { mutableStateOf(false) }
    val allGenres = remember {
        (SoundprintGenreInference.genres + SoundprintGenreInference.commonGenres + listOf(
            "Afrobeats", "Afrobeat", "Amapiano", "Alternative R&B", "Art Pop", "Baroque", "Bluegrass",
            "Bossa Nova", "Breakbeat", "Britpop", "Chillout", "Christian", "Contemporary R&B",
            "Dancehall", "Deep House", "Drum and Bass", "Dubstep", "EDM", "Emo", "Experimental",
            "Flamenco", "Garage", "Grime", "Grunge", "Hardcore", "Indie Pop", "Indie Rock",
            "Instrumental", "K-Pop", "Kizomba", "Latin Pop", "Lo-fi", "Merengue", "Neo-Soul",
            "New Wave", "Opera", "Orchestral", "Phonk", "Piano", "Progressive House",
            "Psychedelic Rock", "Salsa", "Samba", "Ska", "Soft Rock", "Synthwave", "Trance",
            "Traditional", "Trap", "UK Garage", "World",
            // Broad ID3 and contemporary subgenre vocabulary for manual metadata tagging.
            "Acid", "Acid Jazz", "Acid Punk", "Acoustic", "Afro-Cuban", "Afro House",
            "Afrobeat", "Afro-Pop", "Ambient Dub", "Arena Rock", "Art Rock", "Avant-Garde",
            "Bachata", "Baroque Pop", "Bass", "Beat", "Big Band", "Bluegrass", "Bolero",
            "Boogie", "Breaks", "Cajun", "Calypso", "Celtic", "Chamber Music", "Chanson",
            "Chillwave", "Choral", "Classic Blues", "Classic Country", "Classic Jazz",
            "Classic Pop", "Cloud Rap", "Club", "Contemporary Classical", "Cool Jazz",
            "Country Pop", "Country Rock", "Crunk", "Cumbia", "Dance Pop", "Dark Ambient",
            "Darkwave", "Death Metal", "Deep Techno", "Dembow", "Disco House", "Doo-Wop",
            "Downtempo", "Dream Trance", "Drill", "Drumstep", "Dub", "Dub Techno",
            "Easy Listening", "Electro", "Electro House", "Electro Swing", "Electropop",
            "Emo Pop", "Eurodance", "Eurohouse", "Experimental Electronic", "Fado",
            "Flute", "Freestyle", "French House", "Future Bass", "Future Garage",
            "G-Funk", "Gabber", "Glam Rock", "Glitch", "Goa Trance", "Gothic Rock",
            "Grindcore", "Hard Bop", "Hard Dance", "Hard Trance", "Heavy Metal",
            "Hi-NRG", "Highlife", "Horrorcore", "IDM", "Indie Folk", "Indietronica",
            "Jam Band", "Jazz Fusion", "Jazz Rap", "Jersey Club", "J-Pop", "J-Rock",
            "Jungle", "K-Pop", "Krautrock", "Latin Jazz", "Latin Rock", "Liquid Funk",
            "Lounge", "Math Rock", "Melodic House", "Melodic Techno", "Melodic Trance",
            "Minimal", "Minimal Techno", "Motown", "MPB", "Neo-Classical", "Neo-Psychedelia",
            "New Romantic", "Noise Rock", "Nu-Disco", "Nu-Jazz", "Nu-Metal", "Opera",
            "Orchestral", "Outlaw Country", "Piano Jazz", "Piano Rock", "Post-Bop",
            "Post-Hardcore", "Post-Punk", "Post-Rock", "Power Metal", "Power Pop",
            "Progressive Metal", "Progressive Trance", "Psybient", "Psytrance",
            "Quiet Storm", "Ragga", "Ragtime", "Rockabilly", "Roots Reggae",
            "Samba", "Shoegaze", "Soca", "Soft Jazz", "Soft Rock", "Southern Gospel",
            "Southern Hip-Hop", "Speed Metal", "Stoner Rock", "Surf Rock", "Swing",
            "Symphonic Metal", "Synthwave", "Tech House", "Techno", "Tribal House",
            "UK Drill", "UK Funky", "Vaporwave", "Worldbeat", "Zouk"
        )).distinctBy { it.lowercase() }.sortedBy { it.lowercase() }
    }
    val matchingGenres = allGenres.filter { soundprintSearchMatches(genreQuery, it) }
        .filterNot { option -> suggestions.any { it.genre.equals(option, ignoreCase = true) } && genreQuery.isBlank() }
    Box(modifier) {
        OutlinedTextField(
            value = value,
            onValueChange = {},
            readOnly = true,
            modifier = Modifier.fillMaxWidth().clickable { genreQuery = ""; expanded = true },
            shape = RoundedCornerShape(15.dp),
            label = { Text("Genre") },
            placeholder = { Text("Choose a genre") },
            trailingIcon = {
                Box(
                    Modifier.size(48.dp).clickable {
                        genreQuery = ""
                        expanded = true
                    },
                    contentAlignment = Alignment.Center
                ) {
                    SoundprintDropdownArrow(expanded, description = "Open genre list")
                }
            },
            singleLine = true,
            colors = soundprintOutlinedFieldColors()
        )
        SoundprintDropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false; searchExpanded = false; genreQuery = "" },
            width = 280.dp,
            modifier = Modifier.heightIn(max = 370.dp)
        ) {
            Row(
                Modifier.fillMaxWidth().padding(start = 8.dp, end = 8.dp, top = 2.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Spacer(Modifier.weight(1f))
                IconButton(
                    onClick = {
                        searchExpanded = !searchExpanded
                        if (!searchExpanded) genreQuery = ""
                    },
                    modifier = Modifier.size(36.dp)
                ) {
                    SoundprintIcon(
                        if (searchExpanded) SoundprintIcons.X else SoundprintIcons.Search,
                        if (searchExpanded) "Close genre search" else "Search genres",
                        Modifier.size(17.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            AnimatedVisibility(
                visible = searchExpanded,
                enter = fadeIn() + expandVertically(),
                exit = fadeOut() + shrinkVertically()
            ) {
                Column(Modifier.padding(horizontal = 10.dp, vertical = 4.dp)) {
                    SoundprintSearchField(
                        value = genreQuery,
                        onValueChange = { genreQuery = it },
                        placeholder = "Search genres…",
                        compact = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
            Column(Modifier.heightIn(max = if (searchExpanded) 250.dp else 300.dp).verticalScroll(rememberScrollState())) {
                if (genreQuery.isBlank() && suggestions.isNotEmpty()) {
                    DropdownMenuItem(
                        text = { Text("SUGGESTED · SOUND + LYRICS", fontSize = 10.sp, fontWeight = FontWeight.Bold) },
                        onClick = {},
                        enabled = false
                    )
                    suggestions.forEach { suggestion ->
                        DropdownMenuItem(
                            text = {
                                Column {
                                    Text(suggestion.genre, fontWeight = FontWeight.SemiBold)
                                    Text(suggestion.evidence, fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            },
                            onClick = { onSelect(suggestion.genre); expanded = false; searchExpanded = false; genreQuery = "" }
                        )
                    }
                    DropdownMenuItem(
                        text = { Text("ALL GENRES", fontSize = 10.sp, fontWeight = FontWeight.Bold) },
                        onClick = {},
                        enabled = false
                    )
                }
                matchingGenres.forEach { option ->
                    DropdownMenuItem(
                        text = { Text(option, fontSize = 13.sp) },
                        onClick = { onSelect(option); expanded = false; searchExpanded = false; genreQuery = "" }
                    )
                }
                if (genreQuery.isNotBlank() && matchingGenres.none { it.equals(genreQuery.trim(), true) }) {
                    DropdownMenuItem(
                        text = { Text("Use “${genreQuery.trim()}”", fontSize = 13.sp, fontWeight = FontWeight.SemiBold) },
                        onClick = { onSelect(genreQuery.trim()); expanded = false; searchExpanded = false; genreQuery = "" }
                    )
                }
                if (matchingGenres.isEmpty() && genreQuery.isBlank()) {
                    Text("No genres available", Modifier.padding(14.dp), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}


/** Extracts two restrained, high-contrast accents without doing bitmap work on the UI thread. */
private fun extractAuraArtworkColors(context: android.content.Context, uri: String?): Pair<Int, Int>? {
    if (uri.isNullOrBlank()) return null
    fun open() = if (uri.startsWith("/")) java.io.FileInputStream(uri)
        else context.contentResolver.openInputStream(Uri.parse(uri))
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    runCatching { open()?.use { BitmapFactory.decodeStream(it, null, bounds) } }.getOrNull()
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    var sample = 1
    while (bounds.outWidth / sample > 256 || bounds.outHeight / sample > 256) sample *= 2
    val bitmap = runCatching {
        open()?.use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample }) }
    }.getOrNull() ?: return null
    return try {
        runCatching {
            val palette = Palette.from(bitmap).generate()
            val first = palette.vibrantSwatch ?: palette.lightVibrantSwatch ?: palette.mutedSwatch ?: palette.lightMutedSwatch
            val second = palette.lightVibrantSwatch ?: palette.vibrantSwatch ?: palette.lightMutedSwatch ?: palette.mutedSwatch
            if (first == null && second == null) null
            else {
                fun contrastSafe(rgb: Int): Int {
                    val hsl = FloatArray(3)
                    ColorUtils.colorToHSL(rgb, hsl)
                    // Mid-lightness accents remain visible against both near-black and near-white UI.
                    hsl[1] = hsl[1].coerceIn(0.42f, 0.82f)
                    // Search the full HSL lightness range so every hue can reach the
                    // target luminance, rather than leaving saturated blues too dark.
                    var low = 0f
                    var high = 1f
                    repeat(14) {
                        val mid = (low + high) * 0.5f
                        hsl[2] = mid
                        if (ColorUtils.calculateLuminance(ColorUtils.HSLToColor(hsl)) > 0.18) high = mid else low = mid
                    }
                    hsl[2] = (low + high) * 0.5f
                    return ColorUtils.HSLToColor(hsl)
                }
                val a = contrastSafe(first?.rgb ?: second!!.rgb)
                val b = contrastSafe(second?.rgb ?: first!!.rgb)
                a to if (a == b) contrastSafe(android.graphics.Color.rgb(236, 72, 153)) else b
            }
        }.getOrNull()

    } finally {
        bitmap.recycle()
    }
}


@Composable
private fun AudioLabBandFader(
    value: Float,
    label: String,
    enabled: Boolean,
    onValueChange: (Float) -> Unit
) {
    val trackColor = MaterialTheme.colorScheme.outlineVariant
    val activeColor = MaterialTheme.colorScheme.primary
    val thumbColor = MaterialTheme.colorScheme.onPrimary
    Box(
        Modifier.fillMaxWidth().height(112.dp)
            .then(
                Modifier.semantics {
                    contentDescription = "$label equalizer band"
                    progressBarRangeInfo = ProgressBarRangeInfo(value, -1f..1f)
                    if (enabled) {
                        setProgress { requested ->
                            onValueChange(requested.coerceIn(-1f, 1f))
                            true
                        }
                    } else disabled()
                }
            )
            .then(if (enabled) Modifier else Modifier.alpha(0.38f))
            .pointerInput(enabled) {
                if (enabled) {
                    detectTapGestures { point ->
                        onValueChange((1f - (point.y / size.height).coerceIn(0f, 1f) * 2f).coerceIn(-1f, 1f))
                    }
                }
            }
            .pointerInput(enabled) {
                if (enabled) {
                    detectDragGestures(
                        onDragStart = { point ->
                            onValueChange((1f - (point.y / size.height).coerceIn(0f, 1f) * 2f).coerceIn(-1f, 1f))
                        },
                        onDrag = { change, _ ->
                            change.consume()
                            onValueChange((1f - (change.position.y / size.height).coerceIn(0f, 1f) * 2f).coerceIn(-1f, 1f))
                        }
                    )
                }
            },
        contentAlignment = Alignment.Center
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val centerX = size.width / 2f
            val top = 7.dp.toPx()
            val bottom = size.height - 7.dp.toPx()
            val centerY = (top + bottom) / 2f
            val thumbY = centerY - value.coerceIn(-1f, 1f) * (bottom - top) / 2f
            val trackWidth = 3.dp.toPx()
            drawRoundRect(
                color = trackColor.copy(alpha = 0.75f),
                topLeft = Offset(centerX - trackWidth / 2f, top),
                size = Size(trackWidth, bottom - top),
                cornerRadius = CornerRadius(trackWidth / 2f)
            )
            drawLine(trackColor, Offset(centerX - 8.dp.toPx(), centerY), Offset(centerX + 8.dp.toPx(), centerY), 1.dp.toPx())
            drawRoundRect(
                color = activeColor,
                topLeft = Offset(centerX - trackWidth / 2f, minOf(centerY, thumbY)),
                size = Size(trackWidth, kotlin.math.abs(centerY - thumbY).coerceAtLeast(1.dp.toPx())),
                cornerRadius = CornerRadius(trackWidth / 2f)
            )
            drawCircle(activeColor, 7.dp.toPx(), Offset(centerX, thumbY))
            drawCircle(thumbColor, 3.dp.toPx(), Offset(centerX, thumbY))
        }
    }
}


internal const val ARTWORK_SEEK_FEEDBACK_MS = 800L

internal data class ArtworkSeekResult(val direction: Int, val targetMs: Long, val totalDeltaMs: Long) {
    val label: String
        get() {
            val millis = kotlin.math.abs(totalDeltaMs)
            val seconds = millis / 1_000L
            val fractionalMillis = millis % 1_000L
            val amount = if (fractionalMillis == 0L) seconds.toString()
            else "$seconds." + fractionalMillis.toString().padStart(3, '0').trimEnd('0')
            return (if (direction < 0) "−" else "+") + amount + "s"
        }
}

/** Double tap activates the artwork seek; every following same-side tap extends the burst. */
internal class ArtworkSeekBurst {
    private var side = 0
    private var lastTap = 0L
    private var lastResult: ArtworkSeekResult? = null

    fun tap(direction: Int, timeMs: Long, currentMs: Long, durationMs: Long, stepMs: Long, doubleTapTimeoutMs: Long): ArtworkSeekResult? {
        if (direction == 0 || durationMs <= 0 || stepMs <= 0) {
            side = 0
            lastResult = null
            return null
        }
        val previous = lastResult
        val elapsed = timeMs - lastTap
        val timeout = if (previous == null) doubleTapTimeoutMs else ARTWORK_SEEK_FEEDBACK_MS
        if (direction != side || elapsed !in 0L..timeout) {
            side = direction
            lastTap = timeMs
            lastResult = null
            return null
        }
        lastTap = timeMs
        // MediaController may not yet report the previous seek. Its optimistic target
        // is the base for the next tap, avoiding lost increments during rapid tapping.
        val base = (previous?.targetMs ?: currentMs).coerceIn(0L, durationMs)
        val target = (base + direction * stepMs).coerceIn(0L, durationMs)
        val delta = target - base
        if (delta == 0L) return previous
        return ArtworkSeekResult(direction, target, (previous?.totalDeltaMs ?: 0L) + delta)
            .also { lastResult = it }
    }
}
