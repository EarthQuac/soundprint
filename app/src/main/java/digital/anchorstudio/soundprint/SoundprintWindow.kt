package digital.anchorstudio.soundprint

import android.os.Build
import android.view.Window
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.core.view.WindowCompat

/** Before setContent. Pre-35 transparency comes from Theme.Soundprint. */
internal fun Window.prepareSoundprintWindow() {
    WindowCompat.setDecorFitsSystemWindows(this, false)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        isNavigationBarContrastEnforced = false
    }
}

/** Draw the palette behind the bars without setting either system bar color. */
@Composable
internal fun SoundprintSystemBars(window: Window, background: Color, darkTheme: Boolean) {
    DisposableEffect(window, background, darkTheme) {
        val decor = window.decorView
        decor.setBackgroundColor(background.toArgb())
        WindowCompat.getInsetsController(window, decor).apply {
            isAppearanceLightStatusBars = !darkTheme
            isAppearanceLightNavigationBars = !darkTheme
        }
        onDispose { }
    }
}

// Compose consumes overlapping insets. Keep keyboard handling with the screen.
internal fun Modifier.soundprintBarPadding(): Modifier =
    systemBarsPadding().displayCutoutPadding()
