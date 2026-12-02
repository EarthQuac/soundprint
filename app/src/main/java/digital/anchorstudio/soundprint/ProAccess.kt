package digital.anchorstudio.soundprint

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.invisibleToUser
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

internal data class SoundprintProUiAccess(
    val entitled: Boolean = false,
    val canWriteSoundprintArtworkToFile: Boolean = false,
    val accessLabel: String = "Free",
    val onOpenPro: () -> Unit = {}
)

internal val LocalSoundprintProUiAccess = staticCompositionLocalOf { SoundprintProUiAccess() }

internal data class SoundprintProLockedTokens(
    val surface: Color,
    val text: Color,
    val muted: Color,
    val iconContainer: Color,
    val icon: Color,
    val border: Color
)

internal fun soundprintProLockedTokens(dark: Boolean) = if (dark) {
    SoundprintProLockedTokens(
        surface = Color(0xFF211E2A),
        text = Color(0xFF85818F),
        muted = Color(0xFF85818F),
        iconContainer = Color(0xFF2A2634),
        icon = Color(0xFF8F899E),
        border = Color(0xFF2F2B38)
    )
} else {
    SoundprintProLockedTokens(
        surface = Color(0xFFECEBF0),
        text = Color(0xFF8A8794),
        muted = Color(0xFF8A8794),
        iconContainer = Color(0xFFE2DFEA),
        icon = Color(0xFF8A879F),
        border = Color(0xFFDDDAE3)
    )
}

@Composable
internal fun ProFeatureBadge(modifier: Modifier = Modifier, sparkleSize: Dp = 16.dp) {
    val access = LocalSoundprintProUiAccess.current
    val darkTheme = LocalSoundprintDarkTheme.current
    if (!access.entitled) {
        val reveal = remember { Animatable(0f) }
        LaunchedEffect(Unit) {
            reveal.animateTo(1f, tween(380, easing = FastOutSlowInEasing))
        }
        SoundprintProSparkle(
            modifier = modifier
                .size(sparkleSize)
                .graphicsLayer {
                    scaleX = 0.78f + 0.22f * reveal.value
                    scaleY = 0.78f + 0.22f * reveal.value
                    alpha = reveal.value
                    rotationZ = (1f - reveal.value) * -18f
                },
            contentDescription = "Pro feature",
            fillColor = if (darkTheme) null else LocalSoundprintThemeTokens.current.proGold
        )
    }
}

@Composable
internal fun ProFeatureGate(
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    featureKey: String = "",
    content: @Composable () -> Unit
) {
    val access = LocalSoundprintProUiAccess.current
    if (!enabled) {
        Box(modifier) { content() }
    } else if (access.entitled) {
        // Every Pro surface uses one shared reveal implementation. The composable
        // call-site class supplies a stable default key; callers can override it.
        SoundprintProUnlockReveal(
            featureKey = featureKey.ifBlank { content.javaClass.name },
            modifier = modifier,
            content = content
        )
    } else {
        val dark = LocalSoundprintDarkTheme.current
        val locked = soundprintProLockedTokens(dark)
        if (dark) {
            Box(modifier) {
                Box(Modifier.fillMaxWidth().graphicsLayer(alpha = 0.42f).semantics { invisibleToUser() }) { content() }
                ProFeatureLockOverlay(access.onOpenPro)
            }
        } else {
            val lockedScheme = MaterialTheme.colorScheme.copy(
                primary = locked.icon,
                onPrimary = locked.text,
                primaryContainer = locked.iconContainer,
                onPrimaryContainer = locked.text,
                surface = locked.surface,
                onSurface = locked.text,
                surfaceVariant = locked.iconContainer,
                onSurfaceVariant = locked.muted,
                outline = locked.border,
                outlineVariant = locked.border
            )
            Box(
                modifier.clip(RoundedCornerShape(16.dp))
                    .background(locked.surface)
                    .border(1.dp, locked.border, RoundedCornerShape(16.dp))
            ) {
                Box(Modifier.semantics { invisibleToUser() }) {
                    MaterialTheme(colorScheme = lockedScheme) {
                        content()
                    }
                }
                ProFeatureLockOverlay(access.onOpenPro)
            }
        }
    }
}

@Composable
private fun BoxScope.ProFeatureLockOverlay(onClick: () -> Unit) {
    val reveal = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        reveal.animateTo(1f, tween(300, easing = FastOutSlowInEasing))
    }
    Box(
        Modifier.matchParentSize().clickable(onClick = onClick).semantics {
            contentDescription = "Locked Pro feature. Tap to explore Pro."
            role = Role.Button
        },
        contentAlignment = Alignment.TopEnd
    ) {
        Box(
            Modifier.padding(9.dp).size(27.dp).graphicsLayer {
                scaleX = 0.72f + 0.28f * reveal.value
                scaleY = 0.72f + 0.28f * reveal.value
                alpha = reveal.value
            }.clip(RoundedCornerShape(10.dp))
                .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.94f))
                .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.45f), RoundedCornerShape(10.dp)),
            contentAlignment = Alignment.Center
        ) {
            SoundprintIcon(SoundprintIcons.Lock, "Locked Pro feature", Modifier.size(13.dp), tint = MaterialTheme.colorScheme.primary)
        }
    }
}

@Composable
internal fun SoundprintProSparkle(
    modifier: Modifier = Modifier,
    contentDescription: String? = null,
    fillColor: Color? = null
) {
    val themeFill = fillColor ?: MaterialTheme.colorScheme.primary
    val goldOutline = LocalSoundprintThemeTokens.current.proGold
    val accessibleModifier = if (contentDescription == null) modifier else {
        modifier.semantics { this.contentDescription = contentDescription }
    }
    Canvas(accessibleModifier) {
        val radius = size.minDimension * 0.48f
        val waist = radius * 0.16f
        val centerX = size.width / 2f
        val centerY = size.height / 2f
        val sparkle = Path().apply {
            moveTo(centerX, centerY - radius)
            quadraticTo(centerX + waist, centerY - waist, centerX + radius, centerY)
            quadraticTo(centerX + waist, centerY + waist, centerX, centerY + radius)
            quadraticTo(centerX - waist, centerY + waist, centerX - radius, centerY)
            quadraticTo(centerX - waist, centerY - waist, centerX, centerY - radius)
            close()
        }
        drawPath(sparkle, themeFill)
        drawPath(sparkle, goldOutline, style = Stroke(width = size.minDimension * 0.095f))
    }
}

