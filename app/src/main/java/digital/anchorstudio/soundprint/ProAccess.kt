package digital.anchorstudio.soundprint

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.matchParentSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal data class SoundprintProUiAccess(
    val entitled: Boolean = false,
    val canWriteSoundprintArtworkToFile: Boolean = false,
    val accessLabel: String = "Free",
    val onOpenPro: () -> Unit = {}
)

internal val LocalSoundprintProUiAccess = staticCompositionLocalOf { SoundprintProUiAccess() }

/** The single, quiet star-marked Pro badge. No sparkle artwork or reveal animation. */
@Composable
internal fun ProFeatureBadge(modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier,
        shape = CircleShape,
        color = MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)
    ) {
        Text(
            text = "★ PRO",
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            color = MaterialTheme.colorScheme.primary,
            fontSize = 9.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 0.45.sp,
            maxLines = 1
        )
    }
}

/**
 * Keeps the Pro upgrade entry point without any lock icon, dimming, sparkle or overlay artwork.
 * The actual protected operation must independently verify entitlement before it executes.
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
