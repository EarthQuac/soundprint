package digital.anchorstudio.soundprint

import android.content.SharedPreferences
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.platform.LocalAccessibilityManager
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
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
    artwork: String?,
    preferences: SharedPreferences,
    initialWorld: AuraWorld,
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
    val owner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val switch = remember(preferences) {
        AuraSwitch(AuraWorld.restore(preferences.getString("aura_world", initialWorld.name), true))
    }
    var strength by remember {
        mutableStateOf(AuraStrength.entries.find { it.name == preferences.getString("aura_strength", null) } ?: AuraStrength.BALANCED)
    }
    var quality by remember {
        mutableStateOf(AuraQuality.entries.find { it.name == preferences.getString("aura_quality", null) } ?: AuraQuality.AUTO)
    }
    var reduced by remember { mutableStateOf(preferences.getBoolean("aura_reduce_motion", false)) }
    var failed by remember { mutableStateOf(false) }
    var ready by remember { mutableStateOf(false) }
    var resumed by remember { mutableStateOf(false) }
    var controls by remember { mutableStateOf(false) }
    var sheet by remember { mutableStateOf<AuraSheet?>(null) }
    var interaction by remember { mutableIntStateOf(0) }
    var showName by remember { mutableStateOf(false) }
    val timeout = LocalAccessibilityManager.current?.calculateRecommendedTimeoutMillis(
        originalTimeoutMillis = 4000L, containsIcons = true, containsText = true, containsControls = true
    ) ?: 4000L
    LaunchedEffect(owner) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            resumed = true
            AuraAnalysisStore.show(switch)
            try {
                kotlinx.coroutines.awaitCancellation()
            } finally {
                resumed = false
                AuraAnalysisStore.hide(switch)
            }
        }
    }
    LaunchedEffect(controls, interaction, sheet, isPlaying, resumed) {
        if (controls && sheet == null && isPlaying && resumed) {
            delay(timeout)
            controls = false
        }
    }
    LaunchedEffect(switch.current) {
        if (showName) {
            delay(1450)
            showName = false
        }
    }

    fun finish(commit: Boolean) {
        if (switch.settling || switch.target == switch.current) return
        switch.settling = true
        val end = if (commit) 1f else 0f
        if (commit) preferences.edit().putString("aura_world", switch.target.name).apply()
        scope.launch {
            val length = if (reduced) 180 else if (commit) 1250 else 480
            val duration = (length * abs(end - switch.progress)).roundToInt().coerceAtLeast(90)
            animate(switch.progress, end, animationSpec = tween(duration)) { value, _ ->
                switch.progress = value
            }
            if (commit) {
                switch.current = switch.target
                showName = true
            }
            switch.target = switch.current
            switch.progress = 0f
            switch.settling = false
        }
    }
    BackHandler(onBack = onNavigateBack)
    Box(Modifier.fillMaxSize().background(Color(0xFF020308))) {
        if (failed) {
            SilkCompatibilityField(isPlaying, accentA, accentB, orbitEnabled)
        } else {
            AndroidView(
                modifier = Modifier.matchParentSize(),
                factory = { context ->
                    AuraSurface(context, ready = { ready = true }, failed = {
                        failed = true
                        ready = true
                        SoundprintNotificationCenter.warning("Aura graphics unavailable", "Using Silk on this device.")
                    })
                },
                update = { surface ->
                    surface.submit(
                        AuraScene(switch.current, switch.target, switch.progress,
                            accentA.toArgb(), accentB.toArgb(), strength, quality, reduced,
                            orbitEnabled, isPlaying, trackId),
                        resumed
                    )
                }
            )
        }
        AuraEntrance(ready, reduced, artwork, title, trackId, accentA, accentB)
        Box(
            Modifier.matchParentSize()
                .pointerInput(switch, failed, reduced) {
                    if (!failed) detectHorizontalDragGestures(
                        onDragEnd = { finish(switch.progress >= .22f) },
                        onDragCancel = { finish(false) }
                    ) { change, delta ->
                        change.consume()
                        if (!switch.settling) switch.drag(-delta / size.width.coerceAtLeast(1))
                    }
                }
                .clickable(interactionSource = null, indication = null,
                    onClickLabel = if (controls && isPlaying) "Hide controls" else "Show controls") {
                    controls = !controls
                }
        )
        androidx.compose.animation.AnimatedVisibility(
            visible = showName && !controls && isPlaying,
            modifier = Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(top = 24.dp),
            enter = fadeIn(tween(280)), exit = fadeOut(tween(450))
        ) {
            Text(switch.current.label, color = Color.White, style = MaterialTheme.typography.titleMedium)
        }
        androidx.compose.animation.AnimatedVisibility(
            visible = controls || !isPlaying,
            modifier = Modifier.matchParentSize(),
            enter = fadeIn(tween(210)), exit = fadeOut(tween(290))
        ) {
            CompositionLocalProvider(LocalContentColor provides Color.White) {
                Box(Modifier.fillMaxSize().displayCutoutPadding()) {
                    Row(
                        Modifier.fillMaxWidth()
                            .background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = .73f), Color.Transparent)))
                            .statusBarsPadding().padding(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        IconButton(onClick = onNavigateBack) {
                            SoundprintIcon(SoundprintIcons.ArrowLeft, "Leave player with Aura on")
                        }
                        IconButton(onClick = onClose) { SoundprintIcon(SoundprintIcons.X, "Close Aura Mode") }
                        Text(
                            if (failed) "Silk" else switch.current.label,
                            Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.titleMedium
                        )
                        if (!failed) IconButton(onClick = { sheet = AuraSheet.VISUALS }) {
                            SoundprintIcon(SoundprintIcons.Waves, "Choose visualizer")
                        }
                        IconButton(onClick = { sheet = AuraSheet.SOUND }) {
                            SoundprintIcon(SoundprintIcons.SlidersHorizontal, "Sound effects")
                        }
                    }
                    Column(
                        Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                            .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = .88f))))
                            .navigationBarsPadding().padding(horizontal = 24.dp, vertical = 14.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleLarge)
                        Text(artist, maxLines = 1, overflow = TextOverflow.Ellipsis, color = Color.White.copy(alpha = .78f))
                        Spacer(Modifier.height(10.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(20.dp), verticalAlignment = Alignment.CenterVertically) {
                            IconButton(onClick = { interaction++; onPrevious() }) {
                                SoundprintIcon(SoundprintIcons.SkipBack, "Previous")
                            }
                            FilledIconButton(onClick = { interaction++; controls = true; onToggle() }, modifier = Modifier.size(56.dp)) {
                                SoundprintIcon(if (isPlaying) SoundprintIcons.Pause else SoundprintIcons.Play, if (isPlaying) "Pause" else "Play")
                            }
                            IconButton(onClick = { interaction++; onNext() }) {
                                SoundprintIcon(SoundprintIcons.SkipForward, "Next")
                            }
                        }
                    }
                }
            }
        }
    }
    if (sheet == AuraSheet.VISUALS) AuraVisualSettings(
        switch.current, switch.settling, strength, quality, reduced,
        accentA, accentB, isPlaying && resumed, { sheet = null },
        onSelect = {
            if (!switch.settling) {
                sheet = null
                controls = false
                switch.target = it
                finish(true)
            }
        },
        onStrength = { strength = it; preferences.edit().putString("aura_strength", it.name).apply() },
        onQuality = { quality = it; preferences.edit().putString("aura_quality", it.name).apply() },
        onReduced = { reduced = it; preferences.edit().putBoolean("aura_reduce_motion", it).apply() }
    )
    if (sheet == AuraSheet.SOUND) SoundprintTab(
        title = "Sound effects", context = SoundprintTabContext.NOW_PLAYING,
        presentation = SoundprintTabPresentation.BOTTOM_SHEET, onDismissRequest = { sheet = null },
        content = {
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                modes.forEach { name ->
                    FilterChip(selected = name == selectedMode, onClick = { onModeSelected(name) },
                        label = { Text(AuraPresets.label(name)) })
                }
            }
            Text(when (selectedMode) {
                "Off" -> "Your playback and EQ without added Aura effects."
                "Pulse" -> "Bass enhancement, reverb and beat-synced orbit."
                "Dreamspace" -> "Softened highs, spacious reverb and a slow orbit."
                "Slowed + Reverb" -> "0.85× speed, reverb and a slow orbit."
                else -> "Tune orbit and spatial audio independently."
            }, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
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

private enum class AuraSheet { VISUALS, SOUND }

private class AuraSwitch(initial: AuraWorld) {
    var current by mutableStateOf(initial)
    var target by mutableStateOf(initial)
    var progress by mutableFloatStateOf(0f)
    var settling by mutableStateOf(false)

    fun drag(change: Float) {
        val direction = if (target == current.neighbour(-1)) -1 else 1
        val displacement = (progress * direction + change).coerceIn(-1f, 1f)
        target = current.neighbour(if (displacement < 0f) -1 else 1)
        progress = abs(displacement)
    }
}

@Composable
private fun AuraEntrance(ready: Boolean, reduced: Boolean, artwork: String?, title: String, track: String, a: Color, b: Color) {
    val reveal = remember { Animatable(0f) }
    var finished by remember { mutableStateOf(false) }
    LaunchedEffect(ready) {
        if (ready) {
            reveal.animateTo(1f, tween(if (reduced) 180 else 970))
            finished = true
        }
    }
    if (!finished) Box(
        Modifier.fillMaxSize().graphicsLayer { alpha = 1f - reveal.value }
            .background(Brush.radialGradient(listOf(a, b.copy(alpha = .48f), Color.Black))),
        contentAlignment = Alignment.Center
    ) {
        if (artwork != null) TrackArtwork(
            artwork, title, Modifier.fillMaxWidth(.67f).widthIn(max = 340.dp).aspectRatio(1f)
                .graphicsLayer {
                    val zoom = if (reduced) 1f else 1f + reveal.value * 1.55f
                    scaleX = zoom
                    scaleY = zoom
                    alpha = 1f - reveal.value
                }.clip(RoundedCornerShape(26.dp)), seed = track
        )
    }
}

// Retain the original lightweight field only for devices without a usable ES 3 context.
private class SilkMotion {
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
private fun SilkCompatibilityField(playing: Boolean, first: Color, second: Color, orbit: Boolean) {
    val motion = remember { SilkMotion() }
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
