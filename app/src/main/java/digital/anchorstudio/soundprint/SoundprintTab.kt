package digital.anchorstudio.soundprint

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.ui.semantics.Role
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
    dismissEnabled: Boolean = true
) {
    val screenHeight = LocalConfiguration.current.screenHeightDp.dp
    val horizontalInset = when (context) {
        SoundprintTabContext.AUDIO_EDITOR -> 16.dp
        SoundprintTabContext.SETTINGS, SoundprintTabContext.NOW_PLAYING -> 20.dp
        else -> 20.dp
    }
    val maxWidth = when (context) {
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

    val modalShape = if (presentation == SoundprintTabPresentation.BOTTOM_SHEET) {
        RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp, bottomStart = 0.dp, bottomEnd = 0.dp)
    } else {
        RoundedCornerShape(26.dp)
    }
    Dialog(
        onDismissRequest = { if (dismissEnabled) onDismissRequest() },
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = true)
    ) {
        androidx.compose.foundation.layout.Box(
            Modifier.fillMaxWidth().then(
                if (presentation == SoundprintTabPresentation.BOTTOM_SHEET) Modifier.fillMaxSize() else Modifier
            ),
            contentAlignment = if (presentation == SoundprintTabPresentation.BOTTOM_SHEET) Alignment.BottomCenter else Alignment.Center
        ) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = if (presentation == SoundprintTabPresentation.BOTTOM_SHEET) 0.dp else horizontalInset)
                    .widthIn(max = maxWidthOverride ?: maxWidth)
                    .heightIn(max = screenHeight * (if (presentation == SoundprintTabPresentation.BOTTOM_SHEET) 0.82f else maxHeightFraction))
                    .graphicsLayer {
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
                    .padding(horizontal = 20.dp, vertical = 18.dp)
            ) {
                if (titleContent != null) {
                    titleContent()
                } else if (!title.isNullOrBlank()) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        if (icon != null) {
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
                        IconButton(onClick = onDismissRequest, enabled = dismissEnabled, modifier = Modifier.size(36.dp)) {
                            SoundprintIcon(SoundprintIcons.X, "Close", modifier = Modifier.size(17.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
                Column(
                    Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .heightIn(max = screenHeight * 0.64f)
                        .verticalScroll(rememberScrollState())
                        .padding(top = if (titleContent != null || !title.isNullOrBlank()) 14.dp else 0.dp),
                    content = content
                )
                if (actionsContent != null || actions.isNotEmpty()) {
                    Row(
                        Modifier.fillMaxWidth().padding(top = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(9.dp, Alignment.End),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (actionsContent != null) actionsContent()
                        else actions.forEach { action ->
                            SoundprintTabActionButton(
                                action = action,
                                modifier = if (actions.size > 1) Modifier.weight(action.weight.coerceAtLeast(0.1f)) else Modifier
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
    val container = when (action.style) {
        SoundprintTabActionStyle.PRIMARY -> MaterialTheme.colorScheme.primary
        SoundprintTabActionStyle.SECONDARY -> MaterialTheme.colorScheme.surfaceVariant
        SoundprintTabActionStyle.DESTRUCTIVE -> MaterialTheme.colorScheme.error
    }
    val foreground = when (action.style) {
        SoundprintTabActionStyle.PRIMARY -> MaterialTheme.colorScheme.onPrimary
        SoundprintTabActionStyle.SECONDARY -> MaterialTheme.colorScheme.onSurface
        SoundprintTabActionStyle.DESTRUCTIVE -> MaterialTheme.colorScheme.onError
    }
    Row(
        modifier
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(50))
            .background(if (action.enabled) container else container.copy(alpha = 0.42f))
            .clickable(enabled = action.enabled, role = Role.Button, onClick = action.onClick)
            .padding(horizontal = 12.dp, vertical = 11.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (action.icon != null) {
            SoundprintIcon(action.icon, null, Modifier.size(16.dp), tint = foreground.copy(alpha = if (action.enabled) 1f else 0.55f))
            androidx.compose.foundation.layout.Spacer(Modifier.size(7.dp))
        }
        Text(
            action.label,
            color = foreground.copy(alpha = if (action.enabled) 1f else 0.55f),
            fontSize = 12.sp,
            lineHeight = 15.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 2
        )
    }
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
