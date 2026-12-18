package digital.anchorstudio.soundprint

import com.composables.icons.lucide.R as LucideR
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Canvas
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.res.painterResource

/**
 * Soundprint's single icon catalogue. Standard glyphs come from
 * com.composables:icons-lucide-android. EighthNotes preserves the supplied Lucide
 * vector because that exact glyph is not included in the Android pack.
 */
internal object SoundprintIcons {
    val Clock = LucideR.drawable.lucide_ic_clock
    val Plus = LucideR.drawable.lucide_ic_plus
    val X = LucideR.drawable.lucide_ic_x
    val Heart = LucideR.drawable.lucide_ic_heart
    val Lock = LucideR.drawable.lucide_ic_lock
    val Search = LucideR.drawable.lucide_ic_search
    val Disc3 = LucideR.drawable.lucide_ic_disc_3
    val FileMusic = LucideR.drawable.lucide_ic_file_music
    val Link = LucideR.drawable.lucide_ic_link
    val FolderOpen = LucideR.drawable.lucide_ic_folder_open
    val Image = LucideR.drawable.lucide_ic_image
    val ChevronRight = LucideR.drawable.lucide_ic_chevron_right
    val ChevronLeft = LucideR.drawable.lucide_ic_chevron_left
    val Pencil = LucideR.drawable.lucide_ic_pencil
    val AudioWaveform = LucideR.drawable.lucide_ic_audio_waveform
    val SquareActivity = LucideR.drawable.lucide_ic_square_activity
    val Activity = LucideR.drawable.lucide_ic_activity
    val House = LucideR.drawable.lucide_ic_house
    val Library = LucideR.drawable.lucide_ic_library
    val Music2 = LucideR.drawable.lucide_ic_music_2
    val EllipsisVertical = LucideR.drawable.lucide_ic_ellipsis_vertical
    val Play = LucideR.drawable.lucide_ic_play
    val Pause = LucideR.drawable.lucide_ic_pause
    val SkipForward = LucideR.drawable.lucide_ic_skip_forward
    val ListMusic = LucideR.drawable.lucide_ic_list_music
    val Settings = LucideR.drawable.lucide_ic_settings
    val ArrowLeft = LucideR.drawable.lucide_ic_arrow_left
    val SlidersHorizontal = LucideR.drawable.lucide_ic_sliders_horizontal
    val ArrowLeftRight = LucideR.drawable.lucide_ic_arrow_left_right
    val Shuffle = LucideR.drawable.lucide_ic_shuffle
    val SkipBack = LucideR.drawable.lucide_ic_skip_back
    val Repeat1 = LucideR.drawable.lucide_ic_repeat_1
    val Repeat = LucideR.drawable.lucide_ic_repeat
    val Copy = LucideR.drawable.lucide_ic_copy
    val ChevronUp = LucideR.drawable.lucide_ic_chevron_up
    val ChevronDown = LucideR.drawable.lucide_ic_chevron_down
    val CircleCheckBig = LucideR.drawable.lucide_ic_circle_check_big
    val Mail = LucideR.drawable.lucide_ic_mail
    val UserRound = LucideR.drawable.lucide_ic_user_round
    val ArrowDown = LucideR.drawable.lucide_ic_arrow_down
    val ArrowUp = LucideR.drawable.lucide_ic_arrow_up
    val Trash2 = LucideR.drawable.lucide_ic_trash_2
    val Download = LucideR.drawable.lucide_ic_download
    val Save = LucideR.drawable.lucide_ic_save
    val ChartNoAxesColumnIncreasing = LucideR.drawable.lucide_ic_chart_no_axes_column_increasing
    val Headphones = LucideR.drawable.lucide_ic_headphones
    val RefreshCw = LucideR.drawable.lucide_ic_refresh_cw
    val Waves = LucideR.drawable.lucide_ic_waves
    val Zap = LucideR.drawable.lucide_ic_zap
    val History = LucideR.drawable.lucide_ic_history
    val ShieldCheck = LucideR.drawable.lucide_ic_shield_check
    val Cloud = LucideR.drawable.lucide_ic_cloud
    val Sprout = LucideR.drawable.lucide_ic_sprout
    val MoonStar = LucideR.drawable.lucide_ic_moon_star
    val Moon = LucideR.drawable.lucide_ic_moon
    val Frown = LucideR.drawable.lucide_ic_frown
    val Smile = LucideR.drawable.lucide_ic_smile
    val Flame = LucideR.drawable.lucide_ic_flame
    val PartyPopper = LucideR.drawable.lucide_ic_party_popper
    val Brain = LucideR.drawable.lucide_ic_brain
    val CarFront = LucideR.drawable.lucide_ic_car_front
    val Dumbbell = LucideR.drawable.lucide_ic_dumbbell
    val ArchiveRestore = LucideR.drawable.lucide_ic_archive_restore
    val ArrowUpDown = LucideR.drawable.lucide_ic_arrow_up_down
    val ArrowDownUp = LucideR.drawable.lucide_ic_arrow_down_up
    val CopyCheck = LucideR.drawable.lucide_ic_copy_check
    val Trash = LucideR.drawable.lucide_ic_trash
    val ListPlus = LucideR.drawable.lucide_ic_list_plus
    val Check = LucideR.drawable.lucide_ic_check
    val Infinity = LucideR.drawable.lucide_ic_infinity
    val Palette = LucideR.drawable.lucide_ic_palette
    val Timer = LucideR.drawable.lucide_ic_timer
    val CircleAlert = LucideR.drawable.lucide_ic_circle_alert
    val AudioLines = LucideR.drawable.lucide_ic_audio_lines
    val Tags = LucideR.drawable.lucide_ic_tags
    val Music = LucideR.drawable.lucide_ic_music
    val EighthNotes = R.drawable.lucide_ic_eighth_notes
    val User = LucideR.drawable.lucide_ic_user
    val FolderPlus = LucideR.drawable.lucide_ic_folder_plus
    val AddMusic = R.drawable.lucide_ic_folder_plus_custom
    val SunMoon = LucideR.drawable.lucide_ic_sun_moon
    val Sun = LucideR.drawable.lucide_ic_sun
    val Gauge = LucideR.drawable.lucide_ic_gauge
    val Info = LucideR.drawable.lucide_ic_info
    val BookOpenText = LucideR.drawable.lucide_ic_book_open_text
    val TimerReset = LucideR.drawable.lucide_ic_timer_reset
    val Share2 = LucideR.drawable.lucide_ic_share_2
    val RotateCcw = LucideR.drawable.lucide_ic_rotate_ccw
    val Settings2 = LucideR.drawable.lucide_ic_settings_2
    val Maximize = LucideR.drawable.lucide_ic_maximize
    val Sunset = LucideR.drawable.lucide_ic_sunset
    val Sunrise = LucideR.drawable.lucide_ic_sunrise
    val Footprints = LucideR.drawable.lucide_ic_footprints
    val Briefcase = LucideR.drawable.lucide_ic_briefcase
    val MicOff = LucideR.drawable.lucide_ic_mic_off
    val MapPin = LucideR.drawable.lucide_ic_map_pin
}

@Composable
internal fun SoundprintIcon(
    icon: Int,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    tint: Color? = null
) {
    val painter = painterResource(icon)
    if (tint == null) {
        Icon(painter = painter, contentDescription = contentDescription, modifier = modifier)
    } else {
        Icon(painter = painter, contentDescription = contentDescription, modifier = modifier, tint = tint)
    }
}


/**
 * Shared liquid-heart favorite treatment. Favoriting fills the heart from the bottom with
 * a soft moving liquid surface; unfavoriting drains it and lets the final drop fall away.
 * hideWhenEmpty is for compact row indicators that should disappear after the drain animation.
 */
@Composable
internal fun SoundprintFavoriteIcon(
    filled: Boolean,
    modifier: Modifier = Modifier,
    tint: Color,
    hideWhenEmpty: Boolean = false
) {
    var shouldRender by remember { mutableStateOf(filled) }
    LaunchedEffect(filled) {
        if (filled) shouldRender = true
    }
    val fillFraction by animateFloatAsState(
        targetValue = if (filled) 1f else 0f,
        animationSpec = tween(durationMillis = 620, easing = FastOutSlowInEasing),
        finishedListener = { value ->
            if (!filled && hideWhenEmpty && value <= 0.001f) shouldRender = false
        },
        label = "soundprintFavoriteLiquid"
    )
    val liquidRed = Color(0xFFE53950)
    val waveMotion = remember { Animatable(0f) }
    LaunchedEffect(fillFraction > 0.001f) {
        if (fillFraction > 0.001f) {
            while (true) {
                waveMotion.animateTo((Math.PI * 2.0).toFloat(), tween(durationMillis = 1_180))
                waveMotion.snapTo(0f)
            }
        } else {
            waveMotion.snapTo(0f)
        }
    }
    val wavePhase = waveMotion.value

    AnimatedVisibility(
        visible = !hideWhenEmpty || shouldRender,
        modifier = modifier,
        enter = fadeIn(tween(100)),
        exit = fadeOut(tween(110))
    ) {
        Canvas(Modifier.fillMaxSize().semantics {
            contentDescription = if (filled) "Remove from favorites" else "Add to favorites"
        }) {
            val w = size.width
            val h = size.height
            val heart = Path().apply {
                moveTo(w * 0.5f, h * 0.9f)
                cubicTo(w * 0.42f, h * 0.82f, w * 0.07f, h * 0.53f, w * 0.07f, h * 0.29f)
                cubicTo(w * 0.07f, h * 0.12f, w * 0.28f, h * 0.04f, w * 0.43f, h * 0.14f)
                cubicTo(w * 0.47f, h * 0.17f, w * 0.5f, h * 0.22f, w * 0.5f, h * 0.22f)
                cubicTo(w * 0.5f, h * 0.22f, w * 0.53f, h * 0.17f, w * 0.57f, h * 0.14f)
                cubicTo(w * 0.72f, h * 0.04f, w * 0.93f, h * 0.12f, w * 0.93f, h * 0.29f)
                cubicTo(w * 0.93f, h * 0.53f, w * 0.58f, h * 0.82f, w * 0.5f, h * 0.9f)
                close()
            }

            if (fillFraction > 0.001f) {
                clipPath(heart) {
                    val surfaceY = h * (1f - fillFraction)
                    val wave = h * 0.028f *
                        (1f - kotlin.math.abs(fillFraction - 0.5f) * 2f).coerceIn(0f, 1f)
                    val phase = wavePhase
                    val liquid = Path().apply {
                        moveTo(0f, surfaceY + kotlin.math.sin(phase) * wave)
                        cubicTo(
                            w * 0.22f, surfaceY - kotlin.math.sin(phase + 0.8f) * wave,
                            w * 0.28f, surfaceY + kotlin.math.sin(phase + 1.8f) * wave,
                            w * 0.5f, surfaceY + kotlin.math.sin(phase + 2.7f) * wave
                        )
                        cubicTo(
                            w * 0.72f, surfaceY - kotlin.math.sin(phase + 3.5f) * wave,
                            w * 0.78f, surfaceY + kotlin.math.sin(phase + 4.4f) * wave,
                            w, surfaceY + kotlin.math.sin(phase + 5.2f) * wave
                        )
                        lineTo(w, h)
                        lineTo(0f, h)
                        close()
                    }
                    drawPath(liquid, liquidRed)
                }
            }

            // A tiny tilted bottle pours a continuous red stream into the heart as it fills.
            // It leaves smoothly once the liquid level has risen, keeping the resting icon clean.
            if (filled && fillFraction < 0.42f) {
                val bottleAlpha = (1f - fillFraction / 0.42f).coerceIn(0f, 1f)
                val bottleCenter = Offset(w * 0.79f, h * 0.10f)
                rotate(degrees = 34f, pivot = bottleCenter) {
                    val bottle = Path().apply {
                        moveTo(w * 0.72f, h * 0.015f)
                        lineTo(w * 0.86f, h * 0.015f)
                        lineTo(w * 0.86f, h * 0.075f)
                        lineTo(w * 0.90f, h * 0.105f)
                        lineTo(w * 0.90f, h * 0.25f)
                        quadraticTo(w * 0.90f, h * 0.29f, w * 0.86f, h * 0.29f)
                        lineTo(w * 0.72f, h * 0.29f)
                        quadraticTo(w * 0.68f, h * 0.29f, w * 0.68f, h * 0.25f)
                        lineTo(w * 0.68f, h * 0.105f)
                        lineTo(w * 0.72f, h * 0.075f)
                        close()
                    }
                    drawPath(
                        bottle,
                        liquidRed.copy(alpha = bottleAlpha),
                        style = Stroke(width = size.minDimension * 0.045f)
                    )
                    drawLine(
                        liquidRed.copy(alpha = bottleAlpha),
                        Offset(w * 0.72f, h * 0.015f),
                        Offset(w * 0.86f, h * 0.015f),
                        strokeWidth = size.minDimension * 0.05f,
                        cap = StrokeCap.Round
                    )
                }
                // The bottle's lower-left lip lands here after the tilt transform.
                val streamStart = Offset(w * 0.62f, h * 0.20f)
                val streamEnd = Offset(w * 0.60f, h * 0.29f)
                drawLine(
                    liquidRed.copy(alpha = bottleAlpha),
                    streamStart,
                    streamEnd,
                    strokeWidth = size.minDimension * 0.035f,
                    cap = StrokeCap.Round
                )
                drawCircle(
                    liquidRed.copy(alpha = bottleAlpha),
                    radius = size.minDimension * 0.035f,
                    center = Offset(w * 0.70f, h * (0.24f + fillFraction * 0.12f))
                )
            }

            drawPath(
                heart,
                if (filled || fillFraction > 0.001f) liquidRed else tint,
                style = Stroke(width = size.minDimension * 0.075f, cap = StrokeCap.Round)
            )

            // During the drain, a small red drop travels down from the heart's tip.
            if (!filled && fillFraction in 0.04f..0.96f) {
                val dropProgress = (1f - kotlin.math.abs(fillFraction - 0.5f) * 2f).coerceIn(0f, 1f)
                val radius = size.minDimension * 0.047f
                val centerX = w * 0.5f
                val centerY = h * 0.88f + (1f - fillFraction) * h * 0.09f
                val drop = Path().apply {
                    moveTo(centerX, centerY - radius * 1.8f)
                    cubicTo(
                        centerX - radius * 1.4f, centerY - radius * 0.25f,
                        centerX - radius * 0.85f, centerY + radius,
                        centerX, centerY + radius
                    )
                    cubicTo(
                        centerX + radius * 0.85f, centerY + radius,
                        centerX + radius * 1.4f, centerY - radius * 0.25f,
                        centerX, centerY - radius * 1.8f
                    )
                    close()
                }
                drawPath(drop, liquidRed.copy(alpha = dropProgress))
            }
        }
    }
}
