package digital.anchorstudio.soundprint

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.rememberUpdatedState
import androidx.lifecycle.compose.LocalLifecycleOwner
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Bundle
import android.os.Build
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date
import kotlin.math.roundToLong
import kotlin.random.Random

class LockScreenPlayerActivity : ComponentActivity() {
    private var controller by mutableStateOf<MediaController?>(null)
    private var playbackConnection: SoundprintPlaybackConnection? = null
    private val userPresentReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == Intent.ACTION_USER_PRESENT) finish()
        }
    }
    private var revision by mutableStateOf(0)
    private var dismissal: kotlinx.coroutines.Job? = null
    private var sawActiveSession = false

    private fun reconcile(player: Player) {
        revision++
        if (player.playbackState == Player.STATE_READY || player.playbackState == Player.STATE_BUFFERING) {
            sawActiveSession = true
        }
        fun terminal() = lockPlayerTerminal(player.playbackState, player.mediaItemCount, sawActiveSession)
        if (!terminal()) {
            dismissal?.cancel()
            dismissal = null
        } else if (dismissal == null) {
            dismissal = lifecycleScope.launch {
                delay(if (sawActiveSession) 1500L else 5000L)
                if (controller === player && terminal()) finish()
                dismissal = null
            }
        }
    }

    private val playerListener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) = reconcile(player)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED)
        }
        androidx.core.content.ContextCompat.registerReceiver(this, userPresentReceiver, IntentFilter(Intent.ACTION_USER_PRESENT), androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED)
        window.prepareSoundprintWindow()
        playbackConnection = SoundprintPlaybackConnection(this, onConnected = { connected ->
            controller = connected
            connected.addListener(playerListener)
            reconcile(connected)
        }, onSessionLost = ::finish)
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                SoundprintPreferences.themeSettings(applicationContext).collect { settings ->
                    if (!settings.lockScreenPlayerEnabled) finish()
                }
            }
        }
        setContent {
            LockScreenPlayerContent(
                controller, library = MusicLibraryManager.getInstance(applicationContext),
                onDismiss = ::finish, revision = revision
            )
        }
    }

    override fun onDestroy() {
        runCatching { unregisterReceiver(userPresentReceiver) }
        controller?.removeListener(playerListener)
        playbackConnection?.close()
        playbackConnection = null
        controller = null
        super.onDestroy()
    }
}

@Composable
private fun LockScreenPlayerActivity.LockScreenPlayerContent(controller: MediaController?, library: MusicLibraryManager, onDismiss: () -> Unit, revision: Int) {
    val context = LocalContext.current
    val settings by SoundprintPreferences.themeSettings(context).collectAsState(initial = SoundprintThemeSettings())
    SoundprintTheme(settings.themeMode, settings.palette) {
        SoundprintSystemBars(window, LocalSoundprintThemeTokens.current.background, LocalSoundprintDarkTheme.current)
        LockScreenPlayerThemedContent(controller, library, onDismiss, LocalSoundprintThemeTokens.current, revision)
    }
}

@Composable
@OptIn(ExperimentalFoundationApi::class)
private fun LockScreenPlayerThemedContent(
    controller: MediaController?, library: MusicLibraryManager, onDismiss: () -> Unit, colors: SoundprintPalette, revision: Int
) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val item = remember(controller, revision) { controller?.currentMediaItem }
    val metadata = item?.mediaMetadata ?: MediaMetadata.Builder().build()
    var libraryTitle by remember(item?.mediaId) { mutableStateOf<String?>(null) }
    val title = playbackTitle(item != null, libraryTitle, metadata.title, controller?.mediaMetadata?.title)
    val artist = metadata.artist?.toString()?.takeIf { it.isNotBlank() && !it.equals("unknown", true) }
    val trackId = item?.mediaId.orEmpty()
    val duration = controller?.duration?.coerceAtLeast(0L) ?: 0L
    val playing = controller?.playWhenReady == true
    var position by remember(trackId) { mutableStateOf(controller?.currentPosition ?: 0L) }
    var favorite by remember(trackId) { mutableStateOf(false) }
    val entitled = SoundprintProGate.isResolved && SoundprintProGate.hasPro
    var storedUri by remember(trackId, entitled, SoundprintProGate.cachedAccountId) { mutableStateOf<String?>(null) }
    LaunchedEffect(trackId, entitled, SoundprintProGate.cachedAccountId, metadata.artworkUri) {
        if (trackId.isNotBlank()) {
            libraryTitle = withContext(Dispatchers.IO) { library.song(trackId)?.title }
            val track = library.ensureArtwork(trackId)
            storedUri = track?.artworkUri
            favorite = withContext(Dispatchers.IO) { library.isFavorite(trackId) }
        }
    }
    val sessionUri = metadata.artworkUri?.let { if (it.scheme == "file") it.path else it.toString() }
    val cover = storedUri ?: sessionUri
    LaunchedEffect(controller, revision, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            do {
                position = controller?.currentPosition?.coerceAtLeast(0L) ?: 0L
                if (controller?.isPlaying != true) break
                delay(250)
            } while (true)
        }
    }
    val time = remember { DateFormat.getTimeInstance(DateFormat.SHORT) }
    val date = remember { DateFormat.getDateInstance(DateFormat.FULL) }
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) { now = System.currentTimeMillis(); delay(30_000) }
        }
    }
    val progress = if (duration > 0) (position.toFloat() / duration).coerceIn(0f, 1f) else 0f
    val highlightTarget = if (colors.background.luminance() < 0.5f) colors.foreground else colors.surface
    val accentEnd = androidx.compose.ui.graphics.lerp(colors.primary, highlightTarget, 0.28f)
    val favoriteScope = androidx.compose.runtime.rememberCoroutineScope()
    BoxWithConstraints(Modifier.fillMaxSize().background(colors.background).soundprintBarPadding()) {
        val edge = minOf(maxWidth * .68f, maxHeight * .34f, 300.dp)
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).heightIn(min = maxHeight)
                .padding(horizontal = 24.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.SpaceBetween,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            SoundprintToastHost()
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(time.format(Date(now)), fontSize = 28.sp, fontWeight = FontWeight.Medium, color = colors.foreground)
                Text(date.format(Date(now)), fontSize = 14.sp, color = colors.muted)
            }
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                TrackArtwork(
                    cover, title, Modifier.padding(vertical = 14.dp).size(edge).clip(RoundedCornerShape(24.dp)),
                    seed = trackId, sessionData = metadata.artworkData?.takeIf { cover == sessionUri },
                    entitled = entitled
                )
                Text(title, Modifier.basicMarquee(iterations = Int.MAX_VALUE), maxLines = 1, softWrap = false,
                    color = colors.foreground, fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
                if (artist != null) Text(artist, maxLines = 1, overflow = TextOverflow.Ellipsis, color = colors.muted, fontSize = 15.sp)
                Spacer(Modifier.height(14.dp))
                WaveformSeekBar(
                    seed = trackId, progress = progress, playedStart = colors.primary, playedEnd = accentEnd,
                    unplayed = colors.border, onSeek = { fraction ->
                        if (duration > 0) controller?.seekTo((duration * fraction).roundToLong().coerceIn(0, duration))
                    }
                )
                Spacer(Modifier.height(7.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(formatDuration(position), color = colors.muted, fontSize = 12.sp)
                    Text(formatDuration(duration), color = colors.muted, fontSize = 12.sp)
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
                SoundprintFavoriteIcon(filled = favorite, modifier = Modifier.size(48.dp).clickable {
                    if (trackId.isNotBlank()) {
                        favorite = !favorite
                        favoriteScope.launch(Dispatchers.IO) { library.toggleFavorite(trackId) }
                    }
                }.padding(12.dp), tint = if (favorite) colors.primary else colors.foreground)
                SoundprintIcon(SoundprintIcons.SkipBack, "Previous", Modifier.size(48.dp).clickable { controller?.seekToPreviousMediaItem() }.padding(10.dp), tint = colors.foreground)
                Box(Modifier.size(68.dp).clip(CircleShape).background(colors.primary).clickable {
                    if (playing) controller?.pause() else controller?.play()
                }, contentAlignment = Alignment.Center) {
                    SoundprintIcon(if (playing) SoundprintIcons.Pause else SoundprintIcons.Play, if (playing) "Pause" else "Play", Modifier.size(28.dp), tint = colors.onPrimary)
                }
                SoundprintIcon(SoundprintIcons.SkipForward, "Next", Modifier.size(48.dp).clickable { controller?.seekToNextMediaItem() }.padding(10.dp), tint = colors.foreground)
                SoundprintIcon(SoundprintIcons.X, "Dismiss lock screen player", Modifier.size(48.dp).clickable(onClick = onDismiss).padding(12.dp), tint = colors.muted)
            }
        }
    }
}

@Composable
internal fun WaveformSeekBar(
    seed: String, progress: Float, playedStart: Color, playedEnd: Color, unplayed: Color,
    measured: List<Float>? = null, onSeek: ((Float) -> Unit)?
) {
    val seek by rememberUpdatedState(onSeek)
    val heights = measured ?: remember(seed) { lockScreenWaveformHeights(seed) }
    val input = if (onSeek == null) Modifier else Modifier
        .semantics {
            progressBarRangeInfo = ProgressBarRangeInfo(progress, 0f..1f)
            setProgress { seek?.invoke(it.coerceIn(0f, 1f)); true }
        }
        .pointerInput(seed) { detectTapGestures { seek?.invoke((it.x / size.width).coerceIn(0f, 1f)) } }
        .pointerInput(seed) { detectDragGestures { change, _ -> seek?.invoke((change.position.x / size.width).coerceIn(0f, 1f)) } }
    Box(Modifier.fillMaxWidth().height(48.dp).then(input)) {
        Canvas(Modifier.fillMaxSize()) {
            val count = heights.size
            val barWidth = if (measured == null) 3.dp.toPx() else size.width * .6f / count
            val gap = if (measured == null) 2.dp.toPx() else size.width * .4f / count
            val start = (size.width - (count * barWidth + (count - 1) * gap)) / 2f
            heights.forEachIndexed { index, normalized ->
                val x = start + index * (barWidth + gap) + barWidth / 2
                val barHeight = size.height * normalized
                val fraction = index.toFloat() / (count - 1)
                val color = if (fraction <= progress) androidx.compose.ui.graphics.lerp(playedStart, playedEnd, fraction) else unplayed
                drawLine(color, androidx.compose.ui.geometry.Offset(x, (size.height - barHeight) / 2), androidx.compose.ui.geometry.Offset(x, (size.height + barHeight) / 2), barWidth, cap = StrokeCap.Round)
            }
        }
    }
}

private fun formatDuration(durationMs: Long): String {
    val totalSeconds = (durationMs / 1000).coerceAtLeast(0)
    return "%d:%02d".format(totalSeconds / 60, totalSeconds % 60)
}

internal fun lockScreenWaveformHeights(trackId: String): List<Float> =
    Random(trackId.hashCode()).let { random -> List(WAVEFORM_BAR_COUNT) { random.nextFloat() * 0.72f + 0.22f } }

private const val WAVEFORM_BAR_COUNT = 34
internal fun lockPlayerTerminal(state: Int, items: Int, sawActiveSession: Boolean): Boolean =
    state == Player.STATE_ENDED || (state == Player.STATE_IDLE && (items == 0 || sawActiveSession))
