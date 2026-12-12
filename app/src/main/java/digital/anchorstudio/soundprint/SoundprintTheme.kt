package digital.anchorstudio.soundprint

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.material3.LocalTextStyle

/** Applies the same saved Soundprint palette and theme tokens used by the main app. */
@Composable
internal fun SoundprintTheme(themeMode: String, paletteName: String, content: @Composable () -> Unit) {
    val dark = when (themeMode) {
        "light" -> false
        "system" -> isSystemInDarkTheme()
        else -> true
    }
    val colors = palette(paletteName, dark)
    val scheme = if (dark) darkColorScheme(
        primary = colors.primary, onPrimary = colors.onPrimary, background = colors.background, onBackground = colors.foreground,
        surface = colors.surface, onSurface = colors.foreground, surfaceVariant = colors.surface2, onSurfaceVariant = colors.muted,
        outline = colors.border, outlineVariant = if (paletteName == "Lavender") androidx.compose.ui.graphics.Color(0xFF444746) else colors.border
    ) else lightColorScheme(
        primary = colors.primary, onPrimary = colors.onPrimary, background = colors.background, onBackground = colors.foreground,
        surface = colors.surface, onSurface = colors.foreground, surfaceVariant = colors.surface2, onSurfaceVariant = colors.muted,
        outline = colors.border, outlineVariant = if (paletteName == "Lavender") colors.border else colors.border
    )
    MaterialTheme(colorScheme = scheme, shapes = SoundprintShapes) {
        CompositionLocalProvider(
            LocalSoundprintDarkTheme provides dark,
            LocalSoundprintThemeTokens provides colors.copy(proGold = if (dark) androidx.compose.ui.graphics.Color(0xFFE2BE68) else androidx.compose.ui.graphics.Color(0xFF936200)),
            LocalTextStyle provides MaterialTheme.typography.bodyMedium.copy(fontFamily = SoundprintFontFamily)
        ) { content() }
    }
}
