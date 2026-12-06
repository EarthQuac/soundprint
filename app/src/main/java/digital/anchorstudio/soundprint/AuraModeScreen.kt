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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.foundation.rememberScrollState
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
import kotlin.math.roundToInt
import kotlin.math.sin

private const val TWO_PI = (2 * PI).toFloat()
private val AuraCyan = Color(0xFF22D3EE)
private val AuraPink = Color(0xFFEC4899)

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
    preset: String,
    onPresetChange: (String) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    albumArt: Painter? = null,
    level: Float = 0f,
    externalAngle: (() -> Float)? = null,
    darkTheme: Boolean = LocalSoundprintDarkTheme.current,
) {
    val colors = MaterialTheme.colorScheme
    val fg = colors.onBackground
    val fgSoft = colors.onSurfaceVariant
    var phase by remember { mutableFloatStateOf(0f) }
    var presetMenuExpanded by remember { mutableStateOf(false) }
    val presets = listOf("Auto", "Pulse", "Dreamscape", "Slowed + Reverb")

    LaunchedEffect(orbitEnabled, isPlaying, orbitSeconds, externalAngle) {
        if (externalAngle != null || !orbitEnabled || !isPlaying) return@LaunchedEffect
        var last = withFrameNanos { it }
        while (true) {
            val now = withFrameNanos { it }
            phase = (phase + (now - last) / 1_000_000_000f / orbitSeconds.coerceIn(10f, 20f) * TWO_PI) % TWO_PI
            last = now
        }
    }

    val pulse by animateFloatAsState(
        targetValue = if (isPlaying) level.coerceIn(0f, 1f) else 0f,
        animationSpec = spring(stiffness = Spring.StiffnessMedium),
        label = "auraPulse",
    )

    Box(modifier.fillMaxSize().background(colors.background)) {
        if (albumArt != null) {
            Image(
                painter = albumArt,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize().blur(48.dp).alpha(if (darkTheme) 0.20f else 0.12f),
            )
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
                    Icon(Icons.Default.Close, contentDescription = "Close Aura", tint = fg)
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

            Spacer(Modifier.height(4.dp))
            Canvas(Modifier.fillMaxWidth(0.78f).aspectRatio(1f)) {
                drawAura(externalAngle?.invoke() ?: phase, pulse, orbitEnabled, darkTheme)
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
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f).padding(end = 12.dp)) {
                        Text("Tone preset", color = colors.onSurface, style = MaterialTheme.typography.titleSmall)
                        Text("Bass and reverb character", color = fgSoft, style = MaterialTheme.typography.bodySmall)
                    }
                    Box {
                        Row(
                            Modifier.clip(RoundedCornerShape(14.dp))
                                .background(colors.surfaceVariant)
                                .clickable { presetMenuExpanded = true }
                                .padding(horizontal = 13.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(preset, color = colors.onSurface, style = MaterialTheme.typography.labelLarge)
                        }
                        SoundprintDropdownMenu(
                            expanded = presetMenuExpanded,
                            onDismissRequest = { presetMenuExpanded = false },
                            width = 210.dp
                        ) {
                            presets.forEach { option ->
                                SoundprintMenuItem(
                                    label = if (option == preset) "✓  $option" else option,
                                    onClick = {
                                        onPresetChange(option)
                                        presetMenuExpanded = false
                                    }
                                )
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(10.dp))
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
                        thumbColor = colors.primary,
                        activeTrackColor = colors.primary,
                        inactiveTrackColor = colors.outlineVariant,
                    ),
                )
            }

            Spacer(Modifier.height(10.dp))
            AuraControlCard {
                AuraToggleRow(
                    title = "3D audio",
                    description = if (headphonesConnected) "Extra spatial widening for headphones" else "Available when headphones are connected",
                    checked = spatialAudioEnabled,
                    onCheckedChange = onSpatialAudioChange,
                    enabled = headphonesConnected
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
                        onCheckedChange = onForceOrbitOnSpeakersChange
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
private fun DrawScope.drawAura(angle: Float, pulse: Float, active: Boolean, dark: Boolean) {
    val c = center
    val r = size.minDimension * 0.40f
    val tilt = 0.30f // how flat the ring looks (perspective)

    // Ring
    val ringColor = if (dark) Color.White.copy(alpha = 0.12f + 0.10f * pulse)
    else Color(0xFF6D28D9).copy(alpha = 0.18f + 0.12f * pulse)
    drawOval(
        color = ringColor,
        topLeft = Offset(c.x - r, c.y - r * tilt),
        size = Size(r * 2, r * tilt * 2),
        style = Stroke(width = 2.dp.toPx()),
    )

    fun pos(a: Float) = Offset(c.x + r * sin(a), c.y + r * tilt * cos(a))
    fun depth01(a: Float) = (cos(a) + 1f) / 2f // 0 = behind you, 1 = in front

    val baseOrb = size.minDimension * 0.055f

    fun DrawScope.orb(a: Float, scale: Float, alphaMul: Float) {
        val d = depth01(a)
        val radius = baseOrb * (0.65f + 0.35f * d) * scale
        val alpha = (0.50f + 0.50f * d) * alphaMul
        val color = lerp(AuraCyan, AuraPink, (sin(a) + 1f) / 2f) // left = cyan, right = pink
        val p = pos(a)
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
        val core = if (dark) Color(0xFFB9A4FF) else Color(0xFF7C3AED)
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

    if (behind) orbWithTrail(angle, dim, active, { a, s, m -> orb(a, s, m) })
    listener()
    if (!behind) orbWithTrail(angle, dim, active, { a, s, m -> orb(a, s, m) })
}

private fun DrawScope.orbWithTrail(
    angle: Float,
    dim: Float,
    active: Boolean,
    orb: DrawScope.(Float, Float, Float) -> Unit,
) {
    if (active) {
        val steps = 14
        for (k in steps downTo 1) {
            val frac = 1f - k / (steps + 1f)
            orb(angle - k * 0.075f, 0.45f + 0.5f * frac, 0.45f * frac)
        }
    }
    orb(angle, 1f, dim)
}
