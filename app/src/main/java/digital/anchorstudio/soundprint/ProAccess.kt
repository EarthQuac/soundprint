package digital.anchorstudio.soundprint

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.invisibleToUser
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

internal data class SoundprintProUiAccess(
    val entitled: Boolean = false,
    val canWriteSoundprintArtworkToFile: Boolean = false,
    val accessLabel: String = "Free",
    val onOpenPro: () -> Unit = {}
)

internal val LocalSoundprintProUiAccess = staticCompositionLocalOf { SoundprintProUiAccess() }

/** The canonical Soundprint Pro marker: a four-pointed, theme-filled sparkle with a gold outline. */
@Composable
internal fun ProFeatureBadge(modifier: Modifier = Modifier) {
    val access = LocalSoundprintProUiAccess.current
    if (!access.entitled) {
        // Reserve a predictable touch/layout-independent slot so the sparkle is
        // never compressed by tight control rows or clipped by adjacent labels.
        Box(
            modifier = modifier.size(20.dp),
            contentAlignment = androidx.compose.ui.Alignment.Center
        ) {
            SoundprintProSparkle(
                modifier = Modifier.size(16.dp),
                contentDescription = "Pro feature"
            )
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
    val goldOutline = Color(0xFFE2BE68)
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

/**
 * Keeps Pro features visibly unavailable to free users without lock artwork.
 * The whole feature is dimmed and taps open the shared Pro upgrade entry point.
 * Protected operations must still independently verify entitlement.
 */
@Composable
internal fun ProFeatureGate(
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    featureKey: String = "",
    openedFromNotification: Boolean = false,
    content: @Composable () -> Unit
) {
    val access = LocalSoundprintProUiAccess.current
    when {
        !enabled -> Box(modifier) { content() }
        access.entitled -> SoundprintProUnlockReveal(
            featureKey = featureKey.ifBlank { content.javaClass.name },
            openedFromNotification = openedFromNotification,
            modifier = modifier,
            content = content
        )
        else -> Box(modifier) {
            Box(
                Modifier
                    .graphicsLayer(alpha = 0.42f)
                    .semantics { invisibleToUser() }
            ) {
                content()
            }
            Box(
                Modifier
                    .matchParentSize()
                    .clickable(onClick = access.onOpenPro)
                    .semantics {
                        contentDescription = "Pro feature. Tap to explore Soundprint Pro."
                        role = Role.Button
                    }
            )
        }
    }
}
