package digital.anchorstudio.soundprint

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.onFocusedBoundsChanged
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.runtime.Composable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.TextFieldDefaults

/**
 * Theme-aware input styling: every editable field gets a clearly visible
 * accent outline and a surface fill. The accent follows the active SoundPrint
 * palette (including Lavender), never a hard-coded white border.
 */
@Composable
internal fun soundprintOutlinedFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedBorderColor = MaterialTheme.colorScheme.primary,
    unfocusedBorderColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.92f),
    disabledBorderColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.60f),
    errorBorderColor = MaterialTheme.colorScheme.error,
    cursorColor = MaterialTheme.colorScheme.primary,
    focusedContainerColor = MaterialTheme.colorScheme.surface,
    unfocusedContainerColor = MaterialTheme.colorScheme.surface,
    disabledContainerColor = MaterialTheme.colorScheme.surfaceVariant,
    focusedTextColor = MaterialTheme.colorScheme.onSurface,
    unfocusedTextColor = MaterialTheme.colorScheme.onSurface,
    focusedLabelColor = MaterialTheme.colorScheme.primary,
    unfocusedLabelColor = MaterialTheme.colorScheme.onSurfaceVariant
)

@Composable
internal fun soundprintFilledFieldColors() = TextFieldDefaults.colors(
    focusedIndicatorColor = MaterialTheme.colorScheme.primary,
    unfocusedIndicatorColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.92f),
    disabledIndicatorColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.60f),
    errorIndicatorColor = MaterialTheme.colorScheme.error,
    cursorColor = MaterialTheme.colorScheme.primary,
    focusedContainerColor = MaterialTheme.colorScheme.surface,
    unfocusedContainerColor = MaterialTheme.colorScheme.surface,
    disabledContainerColor = MaterialTheme.colorScheme.surfaceVariant,
    focusedTextColor = MaterialTheme.colorScheme.onSurface,
    unfocusedTextColor = MaterialTheme.colorScheme.onSurface
)

/** Observe taps before child clicks, without consuming down, movement or up. */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
internal fun Modifier.clearOutsideInputFocus(): Modifier = composed {
    val manager = LocalFocusManager.current
    val bounds = remember { FocusBounds() }
    onGloballyPositioned { bounds.root = it }
        .onFocusedBoundsChanged { bounds.focused = it }
        .pointerInput(manager) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                val root = bounds.root?.takeIf { it.isAttached } ?: return@awaitEachGesture
                val field = bounds.focused?.takeIf { it.isAttached } ?: return@awaitEachGesture
                if (root.localBoundingBoxOf(field).contains(down.position)) return@awaitEachGesture
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val change = event.changes.singleOrNull() ?: break
                    if (change.id != down.id || (change.position - down.position).getDistance() > viewConfiguration.touchSlop) break
                    if (!change.pressed) {
                        if (bounds.focused === field && field.isAttached) manager.clearFocus()
                        break
                    }
                }
            }
        }
}

private class FocusBounds {
    var root: LayoutCoordinates? = null
    var focused: LayoutCoordinates? = null
}
