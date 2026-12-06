// Soundprint - Aura Mode screen (Jetpack Compose, Material 3)
// Change the package line below to match your project.
package digital.anchorstudio.soundprint

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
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
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    albumArt: Painter? = null,
    level: Float = 0f,
    externalAngle: (() -> Float)? = null,
    darkTheme: Boolean = isSystemInDarkTheme(),
) {
    val bg = if (darkTheme) Color(0xFF140B26) else Color(0xFFF6F1FF)
    val fg = if (darkTheme) Color.White else Color(0xFF1E1033)
    val fgSoft = fg.copy(alpha = 0.65f)

    // Own orbit clock, only used when no external angle is supplied.
    var phase by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(orbitEnabled, isPlaying, orbitSeconds, externalAngle) {
        if (externalAngle != null || !orbitEnabled || !isPlaying) return@LaunchedEffect
        var last = withFrameNanos { it }
        while (true) {
            val now = withFrameNanos { it }
            phase = (phase + (now - last) / 1_000_000_000f / orbitSeconds * TWO_PI) % TWO_PI
            last = now
        }
    }

    val pulse by animateFloatAsState(
        targetValue = if (isPlaying) level.coerceIn(0f, 1f) else 0f,
        animationSpec = spring(stiffness = Spring.StiffnessMedium),
        label = "auraPulse",
    )

    Box(modifier.fillMaxSize().background(bg)) {
        if (albumArt != null) {
            Image(
                painter = albumArt,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize().blur(48.dp).alpha(if (darkTheme) 0.28f else 0.18f),
            )
        }

        Column(
            Modifier.fillMaxSize().statusBarsPadding().padding(horizontal = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onClose) {
                    Icon(Icons.Default.Close, contentDescription = "Close Aura", tint = fg)
                }
                Text(
                    "Aura",
                    color = fg,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.padding(24.dp)) // balances the close button
            }

            Spacer(Modifier.height(8.dp))

            Canvas(Modifier.fillMaxWidth().aspectRatio(1f)) {
                val angle = externalAngle?.invoke() ?: phase
                drawAura(angle, pulse, orbitEnabled, darkTheme)
            }

            Spacer(Modifier.height(12.dp))
            Text(
                title,
                color = fg,
                fontSize = 22.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(artist, color = fgSoft, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)

            Spacer(Modifier.height(14.dp))
            Text(
                text = if (headphonesConnected) "Headphones connected \u00B7 full 8D" else "Speaker \u00B7 best with headphones",
                color = if (headphonesConnected) AuraCyan else fgSoft,
                fontSize = 13.sp,
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(fg.copy(alpha = 0.08f))
                    .padding(horizontal = 14.dp, vertical = 6.dp),
            )

            Spacer(Modifier.height(20.dp))
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text("8D Orbit", color = fg, fontSize = 17.sp, fontWeight = FontWeight.Medium)
                Switch(
                    checked = orbitEnabled,
                    onCheckedChange = onOrbitEnabledChange,
                    colors = SwitchDefaults.colors(
                        checkedTrackColor = AuraPink,
                        checkedThumbColor = Color.White,
                    ),
                )
            }

            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("Orbit speed", color = fgSoft, fontSize = 14.sp)
                Text("${orbitSeconds.roundToInt()}s per lap", color = fgSoft, fontSize = 14.sp)
            }
            Slider(
                value = orbitSeconds,
                onValueChange = onOrbitSecondsChange,
                valueRange = 10f..20f,
                enabled = orbitEnabled,
                colors = SliderDefaults.colors(
                    thumbColor = AuraPink,
                    activeTrackColor = AuraCyan,
                    inactiveTrackColor = fg.copy(alpha = 0.15f),
                ),
            )
        }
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
