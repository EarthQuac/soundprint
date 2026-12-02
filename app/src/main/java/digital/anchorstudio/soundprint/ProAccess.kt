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
internal fun ProFeatureBadge(modifier: Modifier = Modifier) {
    // Pro indicators are intentionally not rendered anywhere in Soundprint.
}

@Composable
internal fun ProFeatureGate(
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    featureKey: String = "",
    content: @Composable () -> Unit
) {
    // Access is enforced by the feature action/controller. Never add visual locks,
    // dimming, overlays, or lock affordances to the UI.
    Box(modifier) { content() }
}

@Composable
internal fun SoundprintProSparkle(
    modifier: Modifier = Modifier,
    contentDescription: String? = null,
    fillColor: Color? = null
) {
    // Retained as a source-compatible no-op; Pro sparkle artwork is not used in Soundprint.
}
