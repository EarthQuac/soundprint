package digital.anchorstudio.soundprint

import android.graphics.BitmapFactory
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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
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
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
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
    private val playerListener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (!isPlaying && controller?.playbackState != Player.STATE_BUFFERING) finish()
        }
        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_IDLE || playbackState == Player.STATE_ENDED) finish()
        }
        override fun onMediaItemTransition(mediaItem: androidx.media3.common.MediaItem?, reason: Int) {
            if (mediaItem == null) finish()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON)
        }
        androidx.core.content.ContextCompat.registerReceiver(this, userPresentReceiver, IntentFilter(Intent.ACTION_USER_PRESENT), androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        playbackConnection = SoundprintPlaybackConnection(this, onConnected = { connected ->
            controller = connected
            connected.addListener(playerListener)
            if (!connected.isPlaying) finish()
        })
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                SoundprintPreferences.themeSettings(applicationContext).collect { settings ->
                    if (!settings.lockScreenPlayerEnabled) finish()
                }
            }
        }
        setContent { LockScreenPlayerContent(controller, library = MusicLibraryManager.getInstance(applicationContext), onDismiss = ::finish) }
    }

    override fun onDestroy() {
        runCatching { unregisterReceiver(userPresentReceiver) }
        controller?.removeListener(playerListener)
        playbackConnection?.close()
        playbackConnection = null
        controller = null
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        super.onDestroy()
    }
}

@Composable
private fun LockScreenPlayerContent(controller: MediaController?, library: MusicLibraryManager, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val settings by SoundprintPreferences.themeSettings(context).collectAsState(initial = SoundprintThemeSettings())
    SoundprintTheme(settings.themeMode, settings.palette) {
        LockScreenPlayerThemedContent(controller, library, onDismiss, LocalSoundprintThemeTokens.current)
    }
}

@Composable
@OptIn(ExperimentalFoundationApi::class)
private fun LockScreenPlayerThemedContent(
    controller: MediaController?, library: MusicLibraryManager, onDismiss: () -> Unit, colors: SoundprintPalette
) {
    var position by remember(controller) { mutableStateOf(controller?.currentPosition ?: 0L) }
    var duration by remember(controller) { mutableStateOf(controller?.duration?.coerceAtLeast(0L) ?: 0L) }
    var playing by remember(controller) { mutableStateOf(controller?.isPlaying == true) }
    var favorite by remember(controller) { mutableStateOf(false) }
    val item = controller?.currentMediaItem
    val metadata = item?.mediaMetadata ?: MediaMetadata.Builder().build()
    val title = metadata.title?.toString()?.takeIf { it.isNotBlank() } ?: "Nothing playing"
    val artist = metadata.artist?.toString()?.takeIf { it.isNotBlank() && !it.equals("unknown", true) }
    val trackId = item?.mediaId.orEmpty()
    LaunchedEffect(controller, trackId) {
        if (controller != null && trackId.isNotBlank()) {
            favorite = withContext(Dispatchers.IO) { library.isFavorite(trackId) }
        }
    }
    LaunchedEffect(controller) {
        while (true) {
            position = controller?.currentPosition?.coerceAtLeast(0L) ?: 0L
            duration = controller?.duration?.coerceAtLeast(0L) ?: 0L
            playing = controller?.isPlaying == true
            delay(250)
        }
    }
    var artwork by remember(metadata.artworkData) { mutableStateOf<android.graphics.Bitmap?>(null) }
    LaunchedEffect(metadata.artworkData) {
        val entitled = SoundprintProGate.isResolved && SoundprintProGate.hasPro
        val data = metadata.artworkData?.takeIf { entitled && it.isNotEmpty() && it.size <= MAX_LOCKSCREEN_ARTWORK_BYTES }
        artwork = withContext(Dispatchers.IO) {
            data?.let { bytes ->
                runCatching {
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                    var sample = 1
                    while (sample < (1 shl 20) && (bounds.outWidth / (sample * 2) >= 512 || bounds.outHeight / (sample * 2) >= 512)) sample *= 2
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
                }.getOrNull()
            }
        }
    }
    val time = remember { DateFormat.getTimeInstance(DateFormat.SHORT) }
    val date = remember { DateFormat.getDateInstance(DateFormat.FULL) }
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { now = System.currentTimeMillis(); delay(30_000) } }
    val progress = if (duration > 0) (position.toFloat() / duration).coerceIn(0f, 1f) else 0f
    val highlightTarget = if (colors.background.luminance() < 0.5f) colors.foreground else colors.surface
    val accentEnd = androidx.compose.ui.graphics.lerp(colors.primary, highlightTarget, 0.28f)
    val favoriteScope = androidx.compose.runtime.rememberCoroutineScope()
    Column(
        Modifier.fillMaxSize().background(colors.background).padding(horizontal = 28.dp, vertical = 26.dp),
        verticalArrangement = Arrangement.SpaceBetween,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        SoundprintToastHost()
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(time.format(Date(now)), fontSize = 28.sp, fontWeight = FontWeight.Medium, color = colors.foreground)
            Text(date.format(Date(now)), fontSize = 14.sp, color = colors.muted)
        }
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center, modifier = Modifier.fillMaxWidth()) {
                val artData = metadata.artworkData
                val artUri = metadata.artworkUri?.toString()
                if (artwork != null) {
                    androidx.compose.foundation.Image(artwork!!.asImageBitmap(), "Album artwork", Modifier.padding(end = 12.dp).size(54.dp).clip(RoundedCornerShape(10.dp)))
                } else if (artUri != null) {
                    TrackArtwork(artUri, title, Modifier.padding(end = 12.dp).size(54.dp).clip(RoundedCornerShape(10.dp)), seed = trackId)
                } else {
                    Box(Modifier.padding(end = 12.dp).size(54.dp).clip(RoundedCornerShape(10.dp)).background(colors.surface), contentAlignment = Alignment.Center) {
                        SoundprintIcon(SoundprintIcons.AudioWaveform, "No artwork", Modifier.size(26.dp), tint = colors.primary)
                    }
                }
                Column(Modifier.weight(1f)) {
                    Text(title, Modifier.fillMaxWidth().basicMarquee(iterations = Int.MAX_VALUE), maxLines = 1, softWrap = false, color = colors.foreground, fontSize = 21.sp, fontWeight = FontWeight.SemiBold)
                    if (artist != null) Text(artist, maxLines = 1, overflow = TextOverflow.Ellipsis, color = colors.muted, fontSize = 15.sp)
                }
            }
            Spacer(Modifier.height(28.dp))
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
            SoundprintFavoriteIcon(filled = favorite, modifier = Modifier.size(24.dp).clickable {
                if (trackId.isNotBlank()) {
                    favorite = !favorite
                    favoriteScope.launch(Dispatchers.IO) { library.toggleFavorite(trackId) }
                }
            }, tint = if (favorite) colors.primary else colors.foreground)
            SoundprintIcon(SoundprintIcons.SkipBack, "Previous", Modifier.size(28.dp).clickable { controller?.seekToPreviousMediaItem() }, tint = colors.foreground)
            Box(Modifier.size(68.dp).clip(CircleShape).background(colors.primary).clickable {
                if (playing) controller?.pause() else controller?.play()
            }, contentAlignment = Alignment.Center) {
                SoundprintIcon(if (playing) SoundprintIcons.Pause else SoundprintIcons.Play, if (playing) "Pause" else "Play", Modifier.size(28.dp), tint = colors.onPrimary)
            }
            SoundprintIcon(SoundprintIcons.SkipForward, "Next", Modifier.size(28.dp).clickable { controller?.seekToNextMediaItem() }, tint = colors.foreground)
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Start) {
            SoundprintIcon(SoundprintIcons.Lock, "Dismiss lock screen player", Modifier.size(20.dp).clickable(onClick = onDismiss), tint = colors.muted)
        }
    }
}

@Composable
private fun WaveformSeekBar(seed: String, progress: Float, playedStart: Color, playedEnd: Color, unplayed: Color, onSeek: (Float) -> Unit) {
    val heights = remember(seed) { lockScreenWaveformHeights(seed) }
    Box(
        Modifier.fillMaxWidth().height(42.dp)
            .pointerInput(Unit) { detectTapGestures { onSeek((it.x / size.width).coerceIn(0f, 1f)) } }
            .pointerInput(Unit) { detectDragGestures { change, _ -> onSeek((change.position.x / size.width).coerceIn(0f, 1f)) } }
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val count = heights.size
            val barWidth = 3.dp.toPx()
            val gap = 2.dp.toPx()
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
private const val MAX_LOCKSCREEN_ARTWORK_BYTES = 4 * 1024 * 1024
