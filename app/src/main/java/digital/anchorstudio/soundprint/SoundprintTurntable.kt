package digital.anchorstudio.soundprint

import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.media3.common.Player
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/*
 * A small turntable: dark plinth, platter, a grooved record with a static light sheen,
 * the song's artwork as the label, and a touch-draggable tonearm. The arm rests off
 * the record while paused and returns to the playing groove when playback resumes.
 * All geometry is expressed as fractions of the square deck so it scales cleanly.
 */

internal val Player.expectsPlayback: Boolean
    get() = isPlaying || (playWhenReady && (playbackState == Player.STATE_BUFFERING || playbackState == Player.STATE_READY))

internal class VinylArm(private val player: Player, private val trackId: String) {
    var motion by mutableStateOf(if (player.expectsPlayback) TonearmMotion.CONTACT else TonearmMotion.REST)
    var gesture by mutableIntStateOf(0)
        private set
    private var angle by mutableFloatStateOf(TonearmMotion.PARK_ANGLE)
    private var lift by mutableFloatStateOf(1f)

    val degrees get() = if (motion == TonearmMotion.CONTACT) groove() else angle
    val height get() = if (motion == TonearmMotion.CONTACT) 0f else lift

    private fun groove() = TonearmMotion.groove(player.currentPosition, player.duration)

    fun sync() {
        if (player.currentMediaItem?.mediaId != trackId) return
        if (motion == TonearmMotion.HELD && player.playWhenReady) {
            player.pause()
            return
        }
        if (motion == TonearmMotion.CONTACT && !player.expectsPlayback) {
            angle = groove()
            lift = 0f
        }
        motion = motion.sync(player.expectsPlayback)
    }

    fun beginDrag() {
        gesture++
        angle = degrees
        lift = height
        motion = TonearmMotion.HELD
        // Cancel playWhenReady even when the controller is still buffering.
        player.pause()
    }

    fun dragTo(value: Float) {
        if (motion == TonearmMotion.HELD) angle = value.coerceIn(TonearmMotion.PARK_ANGLE, 132f)
    }

    fun release(cancelled: Boolean) {
        if (motion == TonearmMotion.HELD) {
            motion = if (cancelled) TonearmMotion.REST else TonearmMotion.release(angle)
        }
    }

    suspend fun move(target: TonearmMotion) {
        if (target == TonearmMotion.CONTACT) return
        if (lift < 1f) animate(lift, 1f, animationSpec = tween(100)) { value, _ -> lift = value }
        if (target == TonearmMotion.HELD) return
        val destination = if (target == TonearmMotion.LOWERING) groove() else TonearmMotion.PARK_ANGLE
        if (angle != destination) {
            animate(angle, destination, animationSpec = tween(230)) { value, _ -> angle = value }
        }
        if (target == TonearmMotion.LOWERING) {
            animate(lift, 0f, animationSpec = tween(125)) { value, _ -> lift = value }
            if (motion.canStart(player.currentMediaItem?.mediaId == trackId, angle, lift)) {
                player.play()
            }
            if (motion == TonearmMotion.LOWERING) {
                motion = if (player.expectsPlayback) TonearmMotion.CONTACT else TonearmMotion.REST
            }
        }
    }
}

@Composable
internal fun SoundprintVinylDeck(
    artwork: String?,
    title: String,
    trackId: String,
    finish: PlayerDiscFinish,
    arm: VinylArm?,
    grooveAngle: Float,
    playing: Boolean,
    spin: Boolean,
    spinSeconds: Int,
    accent: Color,
    modifier: Modifier = Modifier,
    illuminated: Boolean = false,
    previewArm: Boolean = false
) {
    DisposableEffect(arm) { onDispose { arm?.release(cancelled = true) } }
    val seconds = spinSeconds.coerceAtLeast(1)
    var angle by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(spin, playing, seconds) {
        if (spin && playing) {
            var last = withFrameNanos { it }
            while (true) {
                val now = withFrameNanos { it }
                angle = (angle + (now - last) / 1_000_000_000f * 360f / seconds) % 360f
                last = now
            }
        }
    }

    val colors = when (finish) {
        PlayerDiscFinish.CLASSIC -> Color(0xFF1B1B20) to Color(0xFF050507)
        PlayerDiscFinish.PRISMATIC -> Color(0xFF2E1A5C) to Color(0xFF070B1F)
        PlayerDiscFinish.MIDNIGHT -> Color(0xFF0F2347) to Color(0xFF02050D)
    }
    val prismatic = finish == PlayerDiscFinish.PRISMATIC

    BoxWithConstraints(modifier) {
        val side = minOf(maxWidth, maxHeight)
        val recordSize = side * 0.74f
        val labelSize = side * 0.25f
        val spindleSize = side * 0.03f
        Box(Modifier.size(side).align(Alignment.Center)) {
            Canvas(Modifier.fillMaxSize()) {
                drawDeck()
                if (illuminated) {
                    val s = size.minDimension
                    val platter = Offset(s * .44f, s * .56f)
                    drawCircle(
                        Brush.radialGradient(
                            .75f to Color.Transparent, .93f to accent.copy(alpha = .4f),
                            1f to Color.Transparent, center = platter, radius = s * .44f
                        ), s * .44f, platter
                    )
                    drawCircle(accent.copy(alpha = if (playing) .94f else .38f), s * .407f,
                        platter, style = Stroke(width = s * .005f))
                    drawCircle(accent, s * .009f, Offset(.06f * s, .078f * s))
                }
            }
            if (illuminated) {
                val labelSizeSp = with(androidx.compose.ui.platform.LocalDensity.current) { (side * .035f).toSp() }
                androidx.compose.material3.Text(
                    "${60f / seconds} RPM",
                    modifier = Modifier.offset(x = side * .09f, y = side * .052f),
                    fontSize = labelSizeSp, lineHeight = labelSizeSp * 1.2f,
                    color = accent
                )
            }
            Box(
                Modifier
                    .offset(x = side * 0.44f - recordSize / 2, y = side * 0.56f - recordSize / 2)
                    .size(recordSize)
                    .graphicsLayer { rotationZ = angle }
                    .clip(CircleShape)
            ) {
                Canvas(Modifier.fillMaxSize()) { drawRecordFace(colors.first, colors.second, prismatic) }
                Box(Modifier.size(labelSize).align(Alignment.Center).clip(CircleShape)) {
                    TrackArtwork(artwork, title, Modifier.fillMaxSize(), seed = trackId)
                }
                Canvas(Modifier.size(spindleSize).align(Alignment.Center)) {
                    val r = size.minDimension / 2f
                    drawCircle(color = Color(0xFF0E0E10), radius = r)
                    drawCircle(color = Color.White.copy(alpha = 0.35f), radius = r, style = Stroke(width = 1.5f))
                }
            }
            Canvas(
                Modifier.fillMaxSize().pointerInput(arm) {
                    if (arm != null) detectDragGestures(
                        onDragStart = { point ->
                            val s = minOf(size.width, size.height).toFloat()
                            val pivot = Offset(s * 0.90f, s * 0.12f)
                            val theta = arm.degrees * (PI.toFloat() / 180f)
                            val tip = pivot + Offset(cos(theta), sin(theta)) * (s * 0.50f)
                            val segment = tip - pivot
                            val lengthSquared = segment.x * segment.x + segment.y * segment.y
                            val projection = (((point - pivot).x * segment.x + (point - pivot).y * segment.y) /
                                lengthSquared.coerceAtLeast(1f)).coerceIn(0f, 1f)
                            val nearest = pivot + segment * projection
                            // Generous enough for a fingertip, while keeping record gestures clear.
                            if (hypot(point.x - nearest.x, point.y - nearest.y) <= s * 0.095f ||
                                hypot(point.x - pivot.x, point.y - pivot.y) <= s * 0.105f
                            ) {
                                arm.beginDrag()
                            }
                        },
                        onDrag = { change, _ ->
                            if (arm.motion == TonearmMotion.HELD) {
                                change.consume()
                                val s = minOf(size.width, size.height).toFloat()
                                val pivot = Offset(s * 0.90f, s * 0.12f)
                                val vector = change.position - pivot
                                arm.dragTo(Math.toDegrees(atan2(vector.y.coerceAtLeast(0f).toDouble(), vector.x.toDouble())).toFloat())
                            }
                        },
                        onDragEnd = { arm.release(cancelled = false) },
                        onDragCancel = { arm.release(cancelled = true) }
                    )
                }
            ) {
                drawSheen()
                if (arm != null) {
                    val degrees = if (arm.motion == TonearmMotion.CONTACT) grooveAngle else arm.degrees
                    drawTonearm(degrees, arm.height, accent)
                } else if (previewArm) drawTonearm(grooveAngle, 0f, accent)
            }
        }
    }
}

private fun DrawScope.drawDeck() {
    val s = size.minDimension
    val corner = CornerRadius(s * 0.075f, s * 0.075f)
    drawRoundRect(
        brush = Brush.verticalGradient(listOf(Color(0xFF2B2B31), Color(0xFF111114))),
        size = Size(s, s),
        cornerRadius = corner
    )
    drawRoundRect(color = Color.White.copy(alpha = 0.07f), size = Size(s, s), cornerRadius = corner, style = Stroke(width = 1.5f))
    val center = Offset(s * 0.44f, s * 0.56f)
    drawCircle(color = Color.Black.copy(alpha = 0.35f), radius = s * 0.415f, center = center + Offset(0f, s * 0.012f))
    drawCircle(
        brush = Brush.radialGradient(listOf(Color(0xFF45454C), Color(0xFF232327)), center = center, radius = s * 0.40f),
        radius = s * 0.40f,
        center = center
    )
    drawCircle(color = Color.White.copy(alpha = 0.10f), radius = s * 0.40f, center = center, style = Stroke(width = 2f))
}

private fun DrawScope.drawRecordFace(base: Color, edge: Color, prismatic: Boolean) {
    val r = size.minDimension / 2f
    val c = center
    drawCircle(brush = Brush.radialGradient(listOf(base, edge), center = c, radius = r), radius = r, center = c)
    if (prismatic) {
        drawCircle(
            brush = Brush.sweepGradient(
                listOf(Color(0x33FF5FA2), Color(0x3358D6FF), Color(0x33A1FF7A), Color(0x33FFD35A), Color(0x33FF5FA2)),
                center = c
            ),
            radius = r,
            center = c
        )
    }
    var ring = r * 0.42f
    var index = 0
    while (ring < r * 0.985f) {
        val bright = index % 7 == 0
        drawCircle(
            color = Color.White.copy(alpha = if (bright) 0.10f else 0.035f),
            radius = ring,
            center = c,
            style = Stroke(width = if (bright) 1.6f else 1f)
        )
        ring += r * 0.028f
        index += 1
    }
    drawCircle(color = Color.Black.copy(alpha = 0.5f), radius = r * 0.34f + 2f, center = c, style = Stroke(width = 4f))
    drawCircle(color = Color.White.copy(alpha = 0.16f), radius = r - 1.5f, center = c, style = Stroke(width = 2f))
}

/** Light reflection that stays put while the record turns underneath it. */
private fun DrawScope.drawSheen() {
    val s = size.minDimension
    val c = Offset(s * 0.44f, s * 0.56f)
    drawCircle(
        brush = Brush.sweepGradient(
            0f to Color.Transparent,
            0.06f to Color.White.copy(alpha = 0.16f),
            0.14f to Color.Transparent,
            0.50f to Color.Transparent,
            0.56f to Color.White.copy(alpha = 0.12f),
            0.64f to Color.Transparent,
            1f to Color.Transparent,
            center = c
        ),
        radius = s * 0.37f,
        center = c
    )
}

private fun DrawScope.drawTonearm(degrees: Float, lift: Float, accent: Color) {
    val s = size.minDimension
    val pivot = Offset(s * 0.90f, s * 0.12f)
    val theta = degrees * (PI.toFloat() / 180f)
    val direction = Offset(cos(theta), sin(theta))
    val tip = pivot + direction * (s * 0.50f) - Offset(0f, s * 0.018f * lift)
    val shadow = Offset(s * lift * 0.016f, s * (0.014f + lift * 0.025f))
    drawLine(color = Color.Black.copy(alpha = 0.35f), start = pivot + shadow, end = tip + shadow, strokeWidth = s * 0.02f, cap = StrokeCap.Round)
    drawLine(color = Color(0xFF55555C), start = pivot - direction * (s * 0.05f), end = pivot - direction * (s * 0.11f), strokeWidth = s * 0.05f, cap = StrokeCap.Round)
    drawLine(color = Color(0xFFD7D7DD), start = pivot, end = tip, strokeWidth = s * 0.018f, cap = StrokeCap.Round)
    val shellTheta = theta + 0.45f
    val shellEnd = tip + Offset(cos(shellTheta), sin(shellTheta)) * (s * 0.075f)
    drawLine(color = Color(0xFF2A2A30), start = tip, end = shellEnd, strokeWidth = s * 0.04f, cap = StrokeCap.Round)
    drawCircle(color = accent, radius = s * 0.012f, center = shellEnd)
    drawCircle(color = Color(0xFF3A3A41), radius = s * 0.07f, center = pivot)
    drawCircle(color = Color(0xFF8B8B93), radius = s * 0.035f, center = pivot)
    drawCircle(color = Color(0xFF1B1B1F), radius = s * 0.012f, center = pivot)
}
