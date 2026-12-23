// Soundprint - Aura Mode screen (Jetpack Compose, Material 3)
// Change the package line below to match your project.
package digital.anchorstudio.soundprint

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin

private const val TWO_PI = (2 * PI).toFloat()

/**
 * Full-screen Aura Mode.
 *
 * @param level         0..1 loudness for the beat pulse (pass 0f if you have no analyser).
 * @param externalAngle optional orbit angle in radians (0..2pi) read straight from your
 *                      audio processor so the visual matches what you hear exactly.
 *                      If null, the screen runs its own clock using [orbitSeconds].
 */
@Composable
fun AuraModeScreen(
    title: String,
    artist: String,
    isPlaying: Boolean,
    orbitEnabled: Boolean,
    orbitSeconds: Float,
    headphonesConnected: Boolean,
    onOrbitEnabledChange: (Boolean) -> Unit,
    onOrbitSecondsChange: (Float) -> Unit,
    spatialAudioEnabled: Boolean,
    onSpatialAudioChange: (Boolean) -> Unit,
    forceOrbitOnSpeakers: Boolean,
    onForceOrbitOnSpeakersChange: (Boolean) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    albumArt: Painter? = null,
    level: Float = 0f,
    bassBeat: Float = 0f,
    energy: Float = 0.5f,
    accentA: Color = Color(0xFF22D3EE),
    accentB: Color = Color(0xFFEC4899),
    modes: List<String> = AuraPresets.all.map { it.name },
    selectedMode: String = "Custom",
    onModeSelected: (String) -> Unit = {},
    beatSyncEnabled: Boolean = false,
    onBeatSyncChange: (Boolean) -> Unit = {},
    externalAngle: (() -> Float)? = null,
    darkTheme: Boolean = LocalSoundprintDarkTheme.current,
    livePlayback: Boolean = false,
) {
    val colors = MaterialTheme.colorScheme
    val fg = colors.onBackground
    val fgSoft = colors.onSurfaceVariant
    var phase by remember { mutableFloatStateOf(0f) }

    LaunchedEffect(livePlayback, orbitEnabled, isPlaying, orbitSeconds, externalAngle) {
        if (livePlayback || externalAngle != null || !orbitEnabled || !isPlaying) return@LaunchedEffect
        var last = withFrameNanos { it }
        while (true) {
            val now = withFrameNanos { it }
            phase = (phase + (now - last) / 1_000_000_000f / orbitSeconds.coerceIn(10f, 20f) * TWO_PI) % TWO_PI
            last = now
        }
    }

    val pulse by animateFloatAsState(
        targetValue = if (isPlaying) max(level * 0.6f, bassBeat).coerceIn(0f, 1f) else 0f,
        animationSpec = spring(stiffness = Spring.StiffnessMedium),
        label = "auraPulse",
    )

    Box(modifier.fillMaxSize().background(colors.background)) {
        if (albumArt != null) {
            Image(
                painter = albumArt,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize().blur(24.dp).alpha(if (darkTheme) 0.20f else 0.12f),
            )
        }

        val wave = remember { androidx.compose.ui.graphics.Path() }
        var drift by remember { mutableFloatStateOf(0f) }
        val currentEnergy by androidx.compose.runtime.rememberUpdatedState(energy)
        LaunchedEffect(isPlaying, livePlayback) {
            if (!isPlaying) return@LaunchedEffect
            var last = withFrameNanos { it }
            while (true) {
                val now = withFrameNanos { it }
                val dt = ((now - last) / 1_000_000_000f).coerceAtMost(0.1f)
                val activity = if (livePlayback) AuraAnalysisStore.snapshot.level else currentEnergy
                drift = (drift + dt * (0.18f + 3f * activity)) % TWO_PI
                last = now
            }
        }
        Canvas(Modifier.fillMaxSize()) {
            val angle = drift
            val beat = if (!isPlaying) 0f else if (livePlayback) AuraAnalysisStore.snapshot.bassBeat else bassBeat
            for (lane in 1..4) {
                val base = size.height * lane / 5f
                val amplitude = size.height * (0.012f + 0.09f * beat)
                wave.reset()
                wave.moveTo(0f, base)
                for (segment in 0 until 4) {
                    val x = size.width * segment / 4f
                    val bend = amplitude * sin(angle + lane + segment * 1.7f)
                    wave.cubicTo(x + size.width / 12f, base + bend,
                        x + size.width / 6f, base + bend, x + size.width / 4f, base)
                }
                val tint = if (lane % 2 == 0) accentA else accentB
                drawPath(wave, tint.copy(alpha = 0.07f + 0.10f * beat), style = Stroke((4f + 3f * beat).dp.toPx()))
                drawPath(wave, tint.copy(alpha = 0.28f + 0.50f * beat), style = Stroke(1.5.dp.toPx()))
            }
        }

        Column(
            Modifier.fillMaxSize()
                .statusBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onClose) {
                    SoundprintIcon(SoundprintIcons.X, "Close Aura", tint = fg)
                }
                Text(
                    "Aura",
                    color = fg,
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.weight(1f),
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.width(48.dp))
            }

            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                modes.forEach { mode ->
                    val selected = mode == selectedMode
                    Text(mode, color = if (selected) Color.White else fgSoft, style = MaterialTheme.typography.labelLarge,
                        modifier = Modifier.clip(RoundedCornerShape(50))
                            .then(if (selected) Modifier.background(Brush.horizontalGradient(listOf(accentA, accentB))) else Modifier.background(colors.surfaceVariant))
                            .clickable { onModeSelected(mode) }.padding(horizontal = 14.dp, vertical = 8.dp))
                }
            }

            Spacer(Modifier.height(8.dp))
            Canvas(Modifier.fillMaxWidth(0.78f).aspectRatio(1f)) {
                val snapshot = if (livePlayback) AuraAnalysisStore.snapshot else null
                if (livePlayback && isPlaying) drift // Invalidate only this draw when playback advances.
                val hit = if (!isPlaying) 0f else snapshot?.let { max(it.level * 0.6f, it.bassBeat) } ?: pulse
                drawAura(snapshot?.orbitAngle ?: externalAngle?.invoke() ?: phase, hit, (snapshot?.energy ?: energy).coerceIn(0f, 1f), orbitEnabled, darkTheme, accentA, accentB)
            }
            Spacer(Modifier.height(8.dp))
            Text(
                title.ifBlank { "Nothing playing" },
                color = fg,
                style = MaterialTheme.typography.titleLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                artist.ifBlank { " " },
                color = fgSoft,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )

            Spacer(Modifier.height(12.dp))
            Text(
                if (headphonesConnected) "Headphones connected · full 8D" else "Speaker · best with headphones",
                color = if (headphonesConnected) colors.primary else fgSoft,
                style = MaterialTheme.typography.labelMedium,
                modifier = Modifier.clip(RoundedCornerShape(50))
                    .background(colors.surfaceVariant)
                    .padding(horizontal = 14.dp, vertical = 7.dp),
            )

            Spacer(Modifier.height(18.dp))
            AuraControlCard {
                AuraToggleRow(
                    title = "8D Orbit",
                    description = "Move the sound slowly around you",
                    checked = orbitEnabled,
                    onCheckedChange = onOrbitEnabledChange
                )
                Spacer(Modifier.height(10.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Orbit speed", color = fgSoft, style = MaterialTheme.typography.bodyMedium)
                    Text("${orbitSeconds.roundToInt()}s per lap", color = colors.onSurface, style = MaterialTheme.typography.labelLarge)
                }
                Slider(
                    value = orbitSeconds.coerceIn(10f, 20f),
                    onValueChange = onOrbitSecondsChange,
                    valueRange = 10f..20f,
                    enabled = orbitEnabled,
                    colors = SliderDefaults.colors(
                        thumbColor = accentB,
                        activeTrackColor = accentA,
                        inactiveTrackColor = colors.outlineVariant,
                    ),
                )
            }

            Spacer(Modifier.height(10.dp))
            AuraControlCard {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f).padding(end = 12.dp)) {
                        Text("Sync to beat", color = colors.onSurface, style = MaterialTheme.typography.titleSmall)
                        Text("Use whole-beat laps when tempo detection is confident", color = fgSoft, style = MaterialTheme.typography.bodySmall)
                    }
                    SoundprintSwitch(checked = beatSyncEnabled, onCheckedChange = onBeatSyncChange, enabled = orbitEnabled)
                }
            }

            Spacer(Modifier.height(10.dp))
            AuraControlCard {
                AuraToggleRow(
                    title = "3D audio",
                    description = if (headphonesConnected) "Extra spatial widening for headphones" else "Available when headphones are connected",
                    checked = spatialAudioEnabled,
                    onCheckedChange = onSpatialAudioChange,
                    enabled = headphonesConnected && selectedMode != "Off"
                )
                if (!headphonesConnected) {
                    Spacer(Modifier.height(5.dp))
                    Text(
                        "Bass and reverb remain active on speakers. 3D audio is applied when headphones connect.",
                        color = fgSoft,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }

            if (!headphonesConnected) {
                Spacer(Modifier.height(10.dp))
                AuraControlCard {
                    AuraToggleRow(
                        title = "Full orbit on speakers",
                        description = "Off by default. Speaker playback may sound less natural.",
                        checked = forceOrbitOnSpeakers,
                        onCheckedChange = onForceOrbitOnSpeakersChange,
                        enabled = selectedMode != "Off"
                    )
                }
            }
            Spacer(Modifier.height(20.dp))
        }
    }
}

@Composable
private fun AuraControlCard(content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(22.dp))
            .background(MaterialTheme.colorScheme.surface)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        content = content
    )
}

@Composable
private fun AuraToggleRow(
    title: String,
    description: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    enabled: Boolean = true
) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, color = MaterialTheme.colorScheme.onSurface, style = MaterialTheme.typography.titleSmall)
            Text(description, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        }
        SoundprintSwitch(checked = checked, onCheckedChange = onCheckedChange, enabled = enabled)
    }
}

/** Draws the ring, the listener in the middle and the orbiting light. */
private fun DrawScope.drawAura(angle: Float, pulse: Float, energy: Float, active: Boolean, dark: Boolean, accentA: Color, accentB: Color) {
    val c = center
    val r = size.minDimension * (0.43f - 0.06f * energy)
    val tilt = 0.30f // how flat the ring looks (perspective)

    // Ring
    val ringColor = accentA.copy(alpha = if (dark) 0.20f + 0.10f * pulse else 0.16f + 0.10f * pulse)
    drawOval(
        color = ringColor,
        topLeft = Offset(c.x - r, c.y - r * tilt),
        size = Size(r * 2, r * tilt * 2),
        style = Stroke(width = 2.dp.toPx()),
    )

    fun pos(a: Float) = Offset(c.x + r * sin(a), c.y + r * tilt * cos(a))
    fun depth01(a: Float) = (cos(a) + 1f) / 2f // 0 = behind you, 1 = in front

    val baseOrb = size.minDimension * (0.048f + 0.014f * energy)

    fun DrawScope.orb(a: Float, scale: Float, alphaMul: Float, detailed: Boolean) {
        val d = depth01(a)
        val radius = baseOrb * (0.65f + 0.35f * d) * scale
        val alpha = (0.50f + 0.50f * d) * alphaMul
        val color = lerp(accentA, accentB, (sin(a) + 1f) / 2f)
        val p = pos(a)
        if (!detailed) {
            // Trail particles stay cheap; only the moving orb gets soft shader glows.
            drawCircle(color.copy(alpha = alpha * 0.42f), radius * 0.74f, p)
            return
        }
        if (dark) {
            drawCircle(
                brush = Brush.radialGradient(
                    listOf(color.copy(alpha = 0.55f * alpha), Color.Transparent),
                    center = p,
                    radius = radius * 3.4f,
                ),
                radius = radius * 3.4f,
                center = p,
            )
        } else {
            drawCircle(Color.Black.copy(alpha = 0.10f * alpha), radius * 1.05f, p + Offset(0f, radius * 0.35f))
        }
        drawCircle(
            brush = Brush.radialGradient(
                listOf(Color.White.copy(alpha = alpha), color.copy(alpha = alpha)),
                center = p - Offset(radius * 0.25f, radius * 0.25f),
                radius = radius * 1.2f,
            ),
            radius = radius,
            center = p,
        )
    }

    fun DrawScope.listener() {
        val rad = r * 0.16f * (1f + 0.14f * pulse)
        val core = accentA
        if (dark ) {
            drawCircle(
                brush = Brush.radialGradient(
                    listOf(core.copy(alpha = 0.45f + 0.25f * pulse), Color.Transparent),
                    center = c,
                    radius = rad * 3.2f,
                ),
                radius = rad * 3.2f,
                center = c,
            )
        } else {
            drawCircle(Color.Black.copy(alpha = 0.10f), rad, c + Offset(0f, rad * 0.25f))
        }
        drawCircle(
            brush = Brush.radialGradient(
                listOf(Color.White.copy(alpha = 0.9f), core),
                center = c - Offset(rad * 0.3f, rad * 0.3f),
                radius = rad * 1.3f,
            ),
            radius = rad,
            center = c,
        )
    }

    val dim = if (active) 1f else 0.35f
    val behind = cos(angle) < 0f
    val trailSteps = 8

    if (behind) orbWithTrail(angle, dim, active, trailSteps, { a, s, m, detailed -> orb(a, s, m, detailed) })
    listener()
    if (!behind) orbWithTrail(angle, dim, active, trailSteps, { a, s, m, detailed -> orb(a, s, m, detailed) })
}

private fun DrawScope.orbWithTrail(
    angle: Float,
    dim: Float,
    active: Boolean,
    steps: Int,
    orb: DrawScope.(Float, Float, Float, Boolean) -> Unit,
) {
    if (active) {
        for (k in steps downTo 1) {
            val frac = 1f - k / (steps + 1f)
            orb(angle - k * 0.075f, 0.45f + 0.5f * frac, 0.45f * frac, false)
        }
    }
    orb(angle, 1f, dim, true)
}
