package digital.anchorstudio.soundprint

import android.content.SharedPreferences
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal const val PLAYER_STYLE_SEARCH = "appearance player styles now playing preview signature minimal vinyl turntable cinema wave waveform cassette"
private const val STYLE_KEY = "player-style"

@Composable
private fun stylePrefs(): SharedPreferences {
    val context = LocalContext.current
    return remember(context) { context.getSharedPreferences("soundprint_now_playing", 0) }
}

@Composable
internal fun rememberPlayerStyle(): PlayerStyle {
    if (!BuildConfig.PLAYER_STYLES_ENABLED) return PlayerStyle.SIGNATURE
    val prefs = stylePrefs()
    var saved by remember(prefs) { mutableStateOf(prefs.getString(STYLE_KEY, null)) }
    DisposableEffect(prefs) {
        val observer = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == STYLE_KEY || key == null) saved = prefs.getString(STYLE_KEY, null)
        }
        prefs.registerOnSharedPreferenceChangeListener(observer)
        saved = prefs.getString(STYLE_KEY, null)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(observer) }
    }
    return PlayerStyle.resolve(saved, SoundprintProGate.isResolved && SoundprintProGate.hasPro)
}

@Composable
internal fun PlayerStylePicker(current: PlayerStyle, track: MusicTrack?, onDismiss: () -> Unit) {
    val prefs = stylePrefs()
    val access = LocalSoundprintProUiAccess.current
    var pending by rememberSaveable(current) { mutableStateOf(current) }
    val disc = PlayerDiscStyle.entries.firstOrNull { it.name == prefs.getString("disc-style", null) } ?: PlayerDiscStyle.VINYL
    val finish = PlayerDiscFinish.entries.firstOrNull { it.name == prefs.getString("disc-finish", null) } ?: PlayerDiscFinish.CLASSIC
    SoundprintTab(
        title = "Player Styles",
        subtitle = pending.description,
        icon = SoundprintIcons.Palette,
        context = SoundprintTabContext.SETTINGS,
        onDismissRequest = onDismiss,
        content = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                PlayerStyle.entries.chunked(2).forEach { pair ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        pair.forEach { style ->
                            val active = pending == style
                            val colors = MaterialTheme.colorScheme
                            val shape = RoundedCornerShape(16.dp)
                            ProFeatureGate(Modifier.weight(1f), enabled = style.premium, featureKey = "player.styles.${style.name}") {
                                Column(
                                    Modifier.fillMaxWidth().clip(shape)
                                        .background(if (active) colors.primary.copy(alpha = .1f) else colors.surfaceVariant.copy(alpha = .54f))
                                        .border(1.dp, if (active) colors.primary else colors.outlineVariant.copy(alpha = .4f), shape)
                                        .selectable(active, role = Role.RadioButton) {
                                            if (!style.premium || access.entitled) pending = style
                                        }.padding(9.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally
                                ) {
                                    Box(Modifier.fillMaxWidth().height(96.dp).clearAndSetSemantics {}, contentAlignment = Alignment.Center) {
                                        val id = track?.id.orEmpty()
                                        val title = track?.title ?: "SoundPrint"
                                        val art = track?.artworkUri ?: if (access.entitled)
                                            SoundprintArtwork.uri(LocalContext.current, "player-style") else null
                                        when (style) {
                                            PlayerStyle.SIGNATURE, PlayerStyle.VINYL -> Box(Modifier.size(92.dp), contentAlignment = Alignment.Center) {
                                                PlayerDisc(
                                                    if (style == PlayerStyle.VINYL) PlayerDiscStyle.VINYL else disc, finish,
                                                    art, title, id, null, TonearmMotion.groove(35L, 100L), active,
                                                    style == PlayerStyle.VINYL || prefs.getBoolean("disc-spin", true),
                                                    prefs.getInt("disc-speed", 4).coerceIn(2, 8),
                                                    illuminated = style == PlayerStyle.VINYL,
                                                    previewArm = style == PlayerStyle.VINYL || prefs.getBoolean("disc-tonearm", true)
                                                )
                                            }
                                            PlayerStyle.CASSETTE -> Cassette(title, .36f, active)
                                            PlayerStyle.CINEMA -> CinemaBackdrop(art, title, id, Modifier.fillMaxSize().clip(RoundedCornerShape(10.dp)))
                                            PlayerStyle.MINIMAL -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                                TrackArtwork(art, title, Modifier.size(42.dp).clip(RoundedCornerShape(9.dp)), seed = id)
                                                Text(title, fontWeight = FontWeight.Bold, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                            }
                                            PlayerStyle.WAVE -> WaveformSeekBar(
                                                id, .42f, colors.primary, colors.primary, colors.onSurfaceVariant.copy(alpha = .42f),
                                                measured = lockScreenWaveformHeights(id), onSeek = null
                                            )
                                        }
                                    }
                                    Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                                        Text(style.label, Modifier.weight(1f), fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
                                            color = if (active) colors.primary else colors.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        if (style.premium) ProFeatureBadge()
                                        if (active) SoundprintIcon(SoundprintIcons.CircleCheckBig, null, Modifier.size(15.dp), colors.primary)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        actions = listOf(
            SoundprintTabAction("Cancel", onDismiss),
            SoundprintTabAction("Apply", {
                if (!pending.premium || SoundprintProGate.require("${pending.label} player")) {
                    prefs.edit().putString(STYLE_KEY, pending.name).apply()
                    onDismiss()
                }
            }, SoundprintTabActionStyle.PRIMARY, enabled = pending != current)
        )
    )
}

@Composable
internal fun CinemaBackdrop(artwork: String?, title: String, trackId: String, modifier: Modifier) {
    val background = MaterialTheme.colorScheme.background
    Box(modifier) {
        TrackArtwork(artwork, title, Modifier.fillMaxSize(), seed = trackId)
        Box(Modifier.matchParentSize().background(Brush.verticalGradient(
            0f to background.copy(alpha = .92f), .16f to background.copy(alpha = .15f),
            .34f to Color.Transparent, .59f to background.copy(alpha = .94f), 1f to background
        )))
    }
}

@Composable
internal fun Cassette(title: String, progress: Float, playing: Boolean) {
    val palette = MaterialTheme.colorScheme
    var left by remember { mutableFloatStateOf(0f) }
    var right by remember { mutableFloatStateOf(0f) }
    val position by rememberUpdatedState(progress)
    LaunchedEffect(playing) {
        if (playing) {
            var last = withFrameNanos { it }
            while (true) {
                val now = withFrameNanos { it }
                val distance = (now - last).coerceAtMost(100_000_000L) / 1_000_000_000f * 8f
                last = now
                left = (left + distance / reelRadius(1f - position)) % 360f
                right = (right + distance / reelRadius(position)) % 360f
            }
        }
    }
    BoxWithConstraints(Modifier.fillMaxWidth().aspectRatio(1.59f)) {
        val edge = maxWidth
        Canvas(Modifier.fillMaxSize()) {
            val s = size.width
            fun point(x: Float, y: Float) = Offset(x*s, y*s)
            val shell = palette.onSurface
            val paper = palette.surface
            val accent = palette.primary
            drawRoundRect(Brush.linearGradient(listOf(shell, shell.copy(alpha = .78f), shell)), cornerRadius = CornerRadius(.05f*s))
            drawRoundRect(paper, point(.045f, .042f), Size(.91f*s, .444f*s), CornerRadius(.028f*s))
            listOf(.133f, .45f).forEach { y -> drawLine(accent, point(.046f,y), point(.954f,y), .021f*s) }
            drawRoundRect(shell, point(.165f, .208f), Size(.67f*s, .17f*s), CornerRadius(.085f*s))
            repeat(11) { i ->
                val x = .4f + .02f*i
                drawLine(paper.copy(alpha = .72f), point(x,.28f), point(x, if (i % 5 == 0) .313f else .296f), .003f*s)
            }
            fun reel(x: Float, fraction: Float, angle: Float) {
                val center = point(x, .293f)
                drawCircle(shell, reelRadius(fraction)*s, center)
                drawCircle(accent, reelRadius(fraction)*s, center, style = Stroke(.003f*s))
                drawCircle(paper, .064f*s, center)
                drawCircle(shell, .038f*s, center)
                repeat(6) { i ->
                    rotate(angle + i*60f, center) {
                        drawLine(paper, point(x, .245f), point(x, .268f), .012f*s)
                    }
                }
            }
            reel(.259f, 1f - position, left)
            reel(.741f, position, right)
            listOf(.063f,.937f).forEach { x ->
                drawCircle(paper.copy(alpha = .7f), .015f*s, point(x,.564f))
                drawLine(shell, point(x-.01f,.564f), point(x+.01f,.564f), .004f*s)
            }
            drawRoundRect(paper.copy(alpha=.18f), point(.18f,.504f), Size(.64f*s, .119f*s), CornerRadius(.018f*s))
            listOf(.254f, .33f, .67f, .746f).forEach { x -> drawCircle(paper, .016f*s, point(x,.577f)) }
        }
        val titleSize = with(androidx.compose.ui.platform.LocalDensity.current) { (edge * .041f).toSp() }
        Text("A   /   " + title, Modifier.padding(horizontal = edge*.085f, vertical = edge*.055f),
            color = palette.onSurface, fontSize = titleSize, lineHeight = titleSize * 1.15f,
            maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Bold)
    }
}

// Keep only a few envelopes in process memory. Never store PCM, covers or titles.
private data class WaveSource(val id: String, val uri: String, val size: Long, val modified: Long, val duration: Long)
private val waveCache = android.util.LruCache<WaveSource, List<Float>>(16)

/** No CLAP model or scan. Reuse only the bounded, cancellable local PCM decoder. */
@Composable
internal fun rememberPlayerWaveform(track: MusicTrack?, duration: Long): List<Float> {
    val context = LocalContext.current.applicationContext
    val fallback = remember { List(72) { .13f } }
    val source = remember(track?.id, track?.uri, track?.sizeBytes, track?.modifiedAt, duration) {
        track?.let { WaveSource(it.id, it.uri, it.sizeBytes, it.modifiedAt, duration) }
    }
    var levels by remember(source) { mutableStateOf(fallback) }
    LaunchedEffect(source) {
        if (track == null || source == null || duration !in 1L..3_600_000L || !SoundprintProGate.hasVerifiedProAccess()) return@LaunchedEffect
        waveCache.get(source)?.let {
            levels = it
            return@LaunchedEffect
        }
        val bars = try {
            withContext(Dispatchers.IO) {
                SoundprintLimits.withScanWorker {
                    SoundprintLimits.withDecoder {
                        withTimeoutOrNull(20_000L) {
                            val envelope = PlayerEnvelope(duration * CLAP_SAMPLE_RATE / 1000)
                            ClapPcmDecoder(context).decode(track, afterBuffer = {}, consume = envelope::append)
                            envelope.levels()
                        }
                    }
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null // Unsupported sources keep a flat, fully seekable progress scale.
        }
        if (bars != null) {
            waveCache.put(source, bars)
            levels = bars
        }
    }
    return levels
}
