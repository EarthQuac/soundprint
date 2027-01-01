package digital.anchorstudio.soundprint

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import kotlin.math.abs
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/** Layout profile for the one shared Soundprint modal/tab surface. */
internal enum class SoundprintTabContext {
    GENERAL, SETTINGS, PLAYLIST, LIBRARY, AUDIO_EDITOR, NOW_PLAYING, ACCOUNT
}

internal enum class SoundprintTabPresentation { DIALOG, BOTTOM_SHEET }

internal enum class SoundprintTabActionStyle { PRIMARY, SECONDARY, DESTRUCTIVE }

internal data class SoundprintTabAction(
    val label: String,
    val onClick: () -> Unit,
    val style: SoundprintTabActionStyle = SoundprintTabActionStyle.SECONDARY,
    val enabled: Boolean = true,
    val icon: Int? = null,
    val weight: Float = 1f
)

/**
 * The single adaptive modal surface used throughout Soundprint.
 * Page context adjusts width and vertical breathing room; the visual language,
 * entrance motion, scroll treatment and action layout remain shared.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SoundprintTab(
    title: String? = null,
    subtitle: String? = null,
    icon: Int? = null,
    context: SoundprintTabContext = SoundprintTabContext.GENERAL,
    presentation: SoundprintTabPresentation = SoundprintTabPresentation.DIALOG,
    maxWidthOverride: androidx.compose.ui.unit.Dp? = null,
    onDismissRequest: () -> Unit,
    titleContent: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
    actions: List<SoundprintTabAction> = emptyList(),
    actionsContent: (@Composable RowScope.() -> Unit)? = null,
    dismissEnabled: Boolean = true,
    sheetGestures: Boolean = false,
    headerAction: (@Composable () -> Unit)? = null
) {
    val screenHeight = LocalConfiguration.current.screenHeightDp.dp
    val horizontalInset = when (context) {
        SoundprintTabContext.AUDIO_EDITOR -> 16.dp
        SoundprintTabContext.SETTINGS, SoundprintTabContext.NOW_PLAYING -> 20.dp
        else -> 20.dp
    }
    val panelWidth = when (context) {
        SoundprintTabContext.AUDIO_EDITOR -> 480.dp
        SoundprintTabContext.SETTINGS -> 430.dp
        SoundprintTabContext.PLAYLIST, SoundprintTabContext.LIBRARY -> 460.dp
        SoundprintTabContext.NOW_PLAYING -> 440.dp
        SoundprintTabContext.ACCOUNT -> 420.dp
        SoundprintTabContext.GENERAL -> 440.dp
    }
    val maxHeightFraction = when (context) {
        SoundprintTabContext.AUDIO_EDITOR -> 0.90f
        SoundprintTabContext.SETTINGS -> 0.88f
        else -> 0.88f
    }
    val scale = remember { Animatable(0.965f) }
    val alpha = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        coroutineScope {
            launch { scale.animateTo(1f, tween(230, easing = FastOutSlowInEasing)) }
            launch { alpha.animateTo(1f, tween(190, easing = FastOutSlowInEasing)) }
        }
    }

    val bodyScroll = rememberScrollState()
    val dismiss by rememberUpdatedState(onDismissRequest)
    val gestures = sheetGestures && dismissEnabled && presentation == SoundprintTabPresentation.BOTTOM_SHEET
    var dragY by remember(gestures) { mutableFloatStateOf(0f) }
    val modalShape = if (presentation == SoundprintTabPresentation.BOTTOM_SHEET) {
        RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp, bottomStart = 0.dp, bottomEnd = 0.dp)
    } else {
        RoundedCornerShape(26.dp)
    }
    Dialog(
        onDismissRequest = { if (dismissEnabled) onDismissRequest() },
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = true)
    ) {
        BoxWithConstraints(
            Modifier.fillMaxWidth().clearOutsideInputFocus().then(
                if (presentation == SoundprintTabPresentation.BOTTOM_SHEET) Modifier.fillMaxSize() else Modifier
            ),
            contentAlignment = if (presentation == SoundprintTabPresentation.BOTTOM_SHEET) Alignment.BottomCenter else Alignment.Center
        ) {
            val scaleFactor = LocalDensity.current.fontScale.coerceAtLeast(1f)
            val inset = if (presentation == SoundprintTabPresentation.BOTTOM_SHEET) 0.dp else horizontalInset
            val width = minOf(maxWidth - inset * 2, maxWidthOverride ?: panelWidth)
            val compact = width < 320.dp * scaleFactor
            val padding = if (compact) 12.dp else 20.dp
            val innerWidth = width - padding * 2
            val measureDensity = LocalDensity.current
            val measure = rememberTextMeasurer()
            val labelStyle = androidx.compose.material3.LocalTextStyle.current.copy(
                fontSize = 12.sp, fontWeight = FontWeight.SemiBold
            )
            val totalWeight = actions.sumOf { it.weight.coerceAtLeast(.1f).toDouble() }.toFloat()
            val stack = actions.size > 1 && actions.any { action ->
                val slot = (innerWidth - 9.dp * (actions.size - 1)) * (action.weight.coerceAtLeast(.1f) / totalWeight)
                val label = measure.measure(action.label, style = labelStyle, softWrap = false)
                val chrome = if (action.icon == null) 22.dp else 52.dp
                with(measureDensity) { label.size.width.toDp() } + chrome > slot
            }
            // A keyboard, landscape window or large header can consume the entire body.
            // Switch scroll ownership without moving the content to a new composition.
            val scrollAll = compact || stack || maxHeight < 540.dp * scaleFactor ||
                scaleFactor >= 1.3f || actions.size > 2
            if (gestures) {
                // A separate layer behind the sheet cannot receive a tap that began on the card.
                androidx.compose.foundation.layout.Box(Modifier.fillMaxSize().pointerInput(Unit) {
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        val ready = alpha.value == 1f && scale.value == 1f
                        down.consume()
                        while (true) {
                            val change = awaitPointerEvent().changes.singleOrNull() ?: break
                            if (change.id != down.id || change.isConsumed ||
                                (change.position - down.position).getDistance() > viewConfiguration.touchSlop) break
                            if (!change.pressed) {
                                change.consume()
                                if (ready && change.uptimeMillis - down.uptimeMillis < viewConfiguration.longPressTimeoutMillis) {
                                    dismiss()
                                }
                                break
                            }
                        }
                    }
                })
            }
            Column(
                Modifier
                    .padding(horizontal = inset)
                    .widthIn(max = maxWidthOverride ?: panelWidth)
                    .fillMaxWidth()
                    .heightIn(max = screenHeight * (if (presentation == SoundprintTabPresentation.BOTTOM_SHEET) 0.82f else maxHeightFraction))
                    .then(if (!gestures) Modifier else Modifier.pointerInput(Unit) {
                        val threshold = 64.dp.toPx()
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                            if (scale.value < 1f || bodyScroll.value > 0) return@awaitEachGesture
                            try {
                                while (true) {
                                    val change = awaitPointerEvent(PointerEventPass.Initial).changes.singleOrNull() ?: break
                                    if (change.id != down.id || change.isConsumed) break
                                    val delta = change.position - down.position
                                    if (!change.pressed) {
                                        if (dragY >= threshold && delta.y >= threshold && delta.y > abs(delta.x)) {
                                            change.consume()
                                            dismiss()
                                        }
                                        break
                                    }
                                    if (delta.getDistance() <= viewConfiguration.touchSlop) {
                                        dragY = 0f
                                        continue
                                    }
                                    if (delta.y <= abs(delta.x)) break
                                    change.consume()
                                    dragY = delta.y
                                }
                            } finally {
                                dragY = 0f
                            }
                        }
                    })
                    .graphicsLayer {
                        translationY = dragY
                        scaleX = scale.value
                        scaleY = scale.value
                        this.alpha = alpha.value
                    }
                    .shadow(22.dp, modalShape)
                    .clip(modalShape)
                    .background(MaterialTheme.colorScheme.surface)
                    .border(
                        BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.62f)),
                        modalShape
                    )
                    .then(if (scrollAll) Modifier.verticalScroll(bodyScroll) else Modifier)
                    .padding(horizontal = padding, vertical = 18.dp)
            ) {
                if (titleContent != null) {
                    titleContent()
                } else if (!title.isNullOrBlank()) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        if (icon != null && !compact) {
                            androidx.compose.foundation.layout.Box(
                                Modifier
                                    .size(44.dp)
                                    .clip(RoundedCornerShape(15.dp))
                                    .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)),
                                contentAlignment = Alignment.Center
                            ) {
                                SoundprintIcon(icon, null, Modifier.size(21.dp), tint = MaterialTheme.colorScheme.primary)
                            }
                        }
                        Column(Modifier.weight(1f)) {
                            Text(
                                title,
                                color = MaterialTheme.colorScheme.onSurface,
                                fontSize = 18.sp,
                                lineHeight = 22.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            if (!subtitle.isNullOrBlank()) {
                                Text(
                                    subtitle,
                                    Modifier.padding(top = 3.dp),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    fontSize = 12.sp,
                                    lineHeight = 17.sp
                                )
                            }
                        }
                        headerAction?.invoke()
                        IconButton(onClick = onDismissRequest, enabled = dismissEnabled, modifier = Modifier.size(36.dp)) {
                            SoundprintIcon(SoundprintIcons.X, "Close", modifier = Modifier.size(17.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
                Column(
                    Modifier
                        .fillMaxWidth()
                        .then(if (scrollAll) Modifier else Modifier.weight(1f, fill = false)
                            .heightIn(max = screenHeight * 0.64f)
                            .verticalScroll(bodyScroll))
                        .padding(top = if (titleContent != null || !title.isNullOrBlank()) 14.dp else 0.dp),
                    content = content
                )
                if (actionsContent != null || actions.isNotEmpty()) {
                    FlowRow(
                        Modifier.fillMaxWidth().padding(top = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(9.dp, Alignment.End),
                        verticalArrangement = Arrangement.spacedBy(9.dp),
                        itemVerticalAlignment = Alignment.CenterVertically,
                        maxItemsInEachRow = if (stack) 1 else Int.MAX_VALUE
                    ) {
                        if (actionsContent != null) actionsContent(this)
                        else actions.forEach { action ->
                            SoundprintButton(
                                action = action,
                                modifier = if (actions.size > 1) Modifier.weight(action.weight.coerceAtLeast(0.1f)) else Modifier.fillMaxWidth()
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun SoundprintTabActionButton(
    action: SoundprintTabAction,
    modifier: Modifier = Modifier
) {
    SoundprintButton(action = action, modifier = modifier)
}

/** Drop-in replacement for Material AlertDialog, rendered by SoundprintTab. */
@Composable
internal fun SoundprintAlertTab(
    onDismissRequest: () -> Unit,
    title: (@Composable () -> Unit)? = null,
    text: (@Composable () -> Unit)? = null,
    confirmButton: @Composable () -> Unit,
    dismissButton: (@Composable () -> Unit)? = null,
    context: SoundprintTabContext = SoundprintTabContext.GENERAL,
    dismissEnabled: Boolean = true
) {
    SoundprintTab(
        context = context,
        onDismissRequest = onDismissRequest,
        titleContent = title,
        content = { text?.invoke() },
        dismissEnabled = dismissEnabled,
        actionsContent = {
            if (dismissButton != null) dismissButton()
            confirmButton()
        }
    )
}
