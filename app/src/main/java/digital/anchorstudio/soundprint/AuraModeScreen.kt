package digital.anchorstudio.soundprint

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.isActive
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sin

@Composable
internal fun AuraModeScreen(
    trackId: String,
    title: String,
    artist: String,
    isPlaying: Boolean,
    onToggle: () -> Unit,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    accentA: Color,
    accentB: Color,
    modes: List<String>,
    selectedMode: String,
    onModeSelected: (String) -> Unit,
    orbitEnabled: Boolean,
    orbitSeconds: Float,
    headphonesConnected: Boolean,
    onOrbitEnabledChange: (Boolean) -> Unit,
    onOrbitSecondsChange: (Float) -> Unit,
    beatSyncEnabled: Boolean,
    onBeatSyncChange: (Boolean) -> Unit,
    spatialAudioEnabled: Boolean,
    onSpatialAudioChange: (Boolean) -> Unit,
    forceOrbitOnSpeakers: Boolean,
    onForceOrbitOnSpeakersChange: (Boolean) -> Unit,
    onNavigateBack: () -> Unit,
    onClose: () -> Unit
) {
    var controls by remember { mutableStateOf(true) }
    var settings by remember { mutableStateOf(false) }
    BackHandler(onBack = onNavigateBack)
    Box(Modifier.fillMaxSize().background(Color(0xFF070912))) {
        AuraLightField(trackId, isPlaying, accentA, accentB, orbitEnabled)
        Box(Modifier.matchParentSize().clickable(onClickLabel = if (controls) "Hide controls" else "Show controls") {
            controls = !controls
        })
        if (controls || !isPlaying) {
            CompositionLocalProvider(LocalContentColor provides Color.White) {
                Row(Modifier.fillMaxWidth().statusBarsPadding().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onNavigateBack) {
                        SoundprintIcon(SoundprintIcons.ArrowLeft, "Leave player with Aura on", tint = Color.White)
                    }
                    IconButton(onClick = onClose) { SoundprintIcon(SoundprintIcons.X, "Close Aura Mode", tint = Color.White) }
                    Text("Aura Mode", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                    IconButton(onClick = { settings = true }) {
                        SoundprintIcon(SoundprintIcons.Settings2, "Aura settings", tint = Color.White)
                    }
                }
                Column(
                    Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                        .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = .80f))))
                        .navigationBarsPadding().padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleLarge)
                    Text(artist, maxLines = 1, overflow = TextOverflow.Ellipsis, color = Color.White.copy(alpha = .78f))
                    Spacer(Modifier.height(12.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(20.dp), verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = onPrevious) { SoundprintIcon(SoundprintIcons.SkipBack, "Previous", tint = Color.White) }
                        FilledIconButton(onClick = onToggle, modifier = Modifier.size(56.dp)) {
                            SoundprintIcon(if (isPlaying) SoundprintIcons.Pause else SoundprintIcons.Play, if (isPlaying) "Pause" else "Play")
                        }
                        IconButton(onClick = onNext) { SoundprintIcon(SoundprintIcons.SkipForward, "Next", tint = Color.White) }
                    }
                }
            }
        }
    }
    if (settings) SoundprintTab(
        title = "Aura settings", context = SoundprintTabContext.NOW_PLAYING,
        presentation = SoundprintTabPresentation.BOTTOM_SHEET, onDismissRequest = { settings = false },
        content = {
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                modes.forEach { name ->
                    FilterChip(selected = name == selectedMode, onClick = { onModeSelected(name) }, label = { Text(name) })
                }
            }
            @Composable fun option(name: String, checked: Boolean, enabled: Boolean, change: (Boolean) -> Unit) {
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(name, Modifier.weight(1f))
                    SoundprintSwitch(checked = checked, onCheckedChange = change, enabled = enabled)
                }
            }
            option("8D orbit", orbitEnabled, true, onOrbitEnabledChange)
            Text("${orbitSeconds.roundToInt()} seconds per lap")
            Slider(value = orbitSeconds, onValueChange = onOrbitSecondsChange, valueRange = 10f..20f, steps = 9, enabled = orbitEnabled)
            option("Sync orbit to beat", beatSyncEnabled, orbitEnabled, onBeatSyncChange)
            option("3D audio · Headphones", spatialAudioEnabled, headphonesConnected, onSpatialAudioChange)
            if (!headphonesConnected) option("Full orbit on speakers", forceOrbitOnSpeakers, orbitEnabled, onForceOrbitOnSpeakersChange)
        }
    )
}

private class AuraMotion {
    var phase = 0f
    var level = 0f
    var bass = 0f
    var hit = 0f
    var pan = 0f
    var frame by mutableIntStateOf(0)

    fun advance(audio: AuraAnalysisSnapshot, dt: Float) {
        val smooth = 1f - exp(-dt * 14f)
        level += (audio.level - level) * smooth
        bass += (audio.bass - bass) * smooth
        hit += (audio.impact - hit) * (if (audio.impact > hit) 1f - exp(-dt * 48f) else smooth)
        pan += (sin(audio.orbitAngle) - pan) * smooth
        phase += dt * (.22f + level * .88f + bass * .7f + hit * 2f)
        frame++
    }
}

@Composable
private fun AuraLightField(trackId: String, playing: Boolean, first: Color, second: Color, orbit: Boolean) {
    val motion = remember(trackId) { AuraMotion() }
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(owner, motion, playing) {
        if (!playing) return@LaunchedEffect
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            var last = withFrameNanos { it }
            while (isActive) withFrameNanos { now ->
                val elapsed = now - last
                if (elapsed >= 15_000_000L) {
                    motion.advance(AuraAnalysisStore.snapshot, (elapsed * 1e-9f).coerceAtMost(.06f))
                    last = now
                }
            }
        }
    }
    Spacer(Modifier.fillMaxSize().drawWithCache {
        val w = size.width
        val h = size.height
        val a = lerp(first, Color(0xFF49DDFF), .32f)
        val b = lerp(second, Color(0xFFBB70FF), .32f)
        val silk = Brush.horizontalGradient(listOf(a, lerp(a, Color.White, .64f), b))
        val mist = Brush.verticalGradient(listOf(a, lerp(a, b, .5f), b))
        val path = Path()
        val thread = Stroke(.9.dp.toPx())
        val halo = Stroke(7.dp.toPx())
        val radius = size.maxDimension * .69f
        val origin = Offset(w * .5f, h * .5f)
        val light = Brush.radialGradient(listOf(b, a.copy(alpha = .32f), Color.Transparent), origin, radius)
        onDrawBehind {
            // Only invalidate drawing. Paths, shaders and stroke styles survive every frame.
            @Suppress("UNUSED_VARIABLE") val frame = motion.frame
            val t = motion.phase
            val kick = motion.hit
            val bend = .08f + motion.level * .14f + motion.bass * .24f + kick * .36f
            val drift = if (orbit) motion.pan else cos(t * .7f)
            val waist = w * (.5f + drift * .19f)
            val y = h * (.46f + sin(t * .6f) * .055f)
            drawRect(mist, alpha = .035f + .08f * motion.level + .21f * kick)
            withTransform({
                translate(waist - origin.x, y - origin.y)
                val zoom = .59f + motion.bass * .35f + kick * .54f
                scale(zoom, zoom, origin)
            }) {
                drawCircle(light, radius, center, alpha = .33f + motion.bass * .22f + kick * .38f)
            }
            for (i in -8..8) {
                val f = i / 8f
                val sweep = h * bend
                val rise = sin(t + f * 1.25f)
                val fall = cos(t * .81f - f * 1.45f)
                val mid = y + sweep * (.23f * rise + f * (.12f + kick * .22f))
                val left = y + sweep * (.72f * rise - .36f * f)
                val right = y + sweep * (.78f * fall + .39f * f)
                val slope = sweep * (.55f * fall - .62f * rise)
                path.rewind()
                path.moveTo(-w * .05f, left)
                path.cubicTo(w * .16f, left + sweep * fall, waist - w * .19f, mid - slope, waist, mid)
                path.cubicTo(waist + w * .19f, mid + slope, w * .84f, right - sweep * rise, w * 1.05f, right)
                if (i % 4 == 0) drawPath(path, silk, alpha = .07f + kick * .11f, style = halo)
                drawPath(path, silk, alpha = .28f + .48f * (1f - f * f) + .22f * kick, style = thread)
            }
        }
    })
}
