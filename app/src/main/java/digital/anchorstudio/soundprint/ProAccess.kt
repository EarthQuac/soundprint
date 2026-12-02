package digital.anchorstudio.soundprint

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.matchParentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics

internal data class SoundprintProUiAccess(
    val entitled: Boolean = false,
    val canWriteSoundprintArtworkToFile: Boolean = false,
    val accessLabel: String = "Free",
    val onOpenPro: () -> Unit = {}
)

internal val LocalSoundprintProUiAccess = staticCompositionLocalOf { SoundprintProUiAccess() }

/**
 * Compatibility shim only. Soundprint deliberately has no visible Pro badges or sparkle glyphs.
 */
@Composable
internal fun ProFeatureBadge(modifier: Modifier = Modifier) {
    // Intentionally renders nothing.
}

/**
 * Enforces the Pro entry-point interaction without showing a lock, dimming the feature,
 * or decorating the content. Sensitive operations must still verify entitlement themselves.
 */
@Composable
internal fun ProFeatureGate(
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    featureKey: String = "",
    content: @Composable () -> Unit
) {
    val access = LocalSoundprintProUiAccess.current
    Box(modifier) {
        content()
        if (enabled && !access.entitled) {
            Box(
                Modifier.matchParentSize()
                    .clickable(onClick = access.onOpenPro)
                    .semantics {
                        contentDescription = "Explore Soundprint Pro feature"
                        role = Role.Button
                    }
            )
        }
    }
}
