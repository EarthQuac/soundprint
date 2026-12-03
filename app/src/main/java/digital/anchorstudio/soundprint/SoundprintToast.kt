package digital.anchorstudio.soundprint

import android.os.Handler
import android.os.Looper
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal enum class SoundprintToastKind { SUCCESS, ERROR, WARNING, INFO, LOADING }

internal data class SoundprintToastMessage(
    val id: Long,
    val kind: SoundprintToastKind,
    val title: String,
    val description: String? = null,
    val actionLabel: String? = null,
    val onAction: (() -> Unit)? = null
)

/**
 * App-wide in-app feedback renderer. Calls are routed through SoundprintNotificationCenter;
 * Android system notifications use the same center for channel setup and dispatch.
 */
internal object SoundprintToast {
    private val handler = Handler(Looper.getMainLooper())
    private val mutableMessage = MutableStateFlow<SoundprintToastMessage?>(null)
    val message = mutableMessage.asStateFlow()

    private val pendingMessages = java.util.ArrayDeque<SoundprintToastMessage>()
    private var nextId = 0L
    private var lastKey = ""
    private var lastShownAt = 0L

    private val dismissRunnable = Runnable { advanceQueue() }

    fun success(title: String, description: String? = null) =
        show(SoundprintToastKind.SUCCESS, title, description)

    fun successWithAction(title: String, actionLabel: String, action: () -> Unit) =
        show(SoundprintToastKind.SUCCESS, title, actionLabel = actionLabel, onAction = action)

    fun error(title: String, description: String? = null) =
        show(SoundprintToastKind.ERROR, title, description)

    fun warning(title: String, description: String? = null) =
        show(SoundprintToastKind.WARNING, title, description)

    fun info(title: String, description: String? = null) =
        show(SoundprintToastKind.INFO, title, description)

    fun loading(title: String, description: String? = null) =
        show(SoundprintToastKind.LOADING, title, description, durationMs = 0L)

    /** Dismiss the visible message and immediately show the next queued message, if any. */
    fun dismiss() {
        handler.post {
            handler.removeCallbacks(dismissRunnable)
            activate(pendingMessages.pollFirst())
        }
    }

    fun show(
        kind: SoundprintToastKind,
        title: String,
        description: String? = null,
        durationMs: Long = -1L,
        actionLabel: String? = null,
        onAction: (() -> Unit)? = null
    ) {
        val readableTitle = title.trim().ifBlank { "Something happened" }
        val readableDescription = description?.trim()?.takeIf { it.isNotBlank() }
        val key = "${kind.name}:$readableTitle:${readableDescription.orEmpty()}"
        val now = android.os.SystemClock.elapsedRealtime()
        handler.post {
            if (key == lastKey && now - lastShownAt < 2200L) return@post
            lastKey = key
            lastShownAt = now
            val message = SoundprintToastMessage(++nextId, kind, readableTitle, readableDescription, actionLabel, onAction)

            val active = mutableMessage.value
            when {
                // A result supersedes its own indefinite loading state instead of waiting behind it.
                active?.kind == SoundprintToastKind.LOADING && kind != SoundprintToastKind.LOADING -> {
                    pendingMessages.clear()
                    activate(message, durationMs)
                }
                // A new operation takes priority; stale queued results from the previous operation
                // must not appear after the new loading state.
                kind == SoundprintToastKind.LOADING -> {
                    pendingMessages.clear()
                    activate(message, durationMs)
                }
                active == null -> activate(message, durationMs)
                pendingMessages.size < MAX_PENDING -> pendingMessages.addLast(message)
            }
        }
    }

    private fun advanceQueue() {
        activate(pendingMessages.pollFirst())
    }

    private fun activate(message: SoundprintToastMessage?, requestedDurationMs: Long = -1L) {
        handler.removeCallbacks(dismissRunnable)
        // Clearing the final item is essential: otherwise the last toast remains visible forever.
        mutableMessage.value = message
        if (message == null) return
        val descriptionLength = message.title.length + message.description.orEmpty().length
        val duration = when {
            message.kind == SoundprintToastKind.LOADING -> 0L
            requestedDurationMs >= 0L -> requestedDurationMs
            descriptionLength > 110 -> 6_500L
            else -> 4_500L
        }
        if (duration > 0L) handler.postDelayed(dismissRunnable, duration)
    }

    private const val MAX_PENDING = 3
}

@Composable
internal fun SoundprintToastHost(modifier: Modifier = Modifier) {
    val message by SoundprintToast.message.collectAsState()
    val maxToastHeight = (LocalConfiguration.current.screenHeightDp * 0.45f).dp
    var displayedMessage by remember { mutableStateOf<SoundprintToastMessage?>(null) }
    LaunchedEffect(message) {
        if (message != null) displayedMessage = message
    }

    Box(modifier = modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
        AnimatedVisibility(
            visible = message != null,
            enter = fadeIn() + slideInVertically(initialOffsetY = { -it / 2 }),
            exit = fadeOut() + slideOutVertically(targetOffsetY = { -it / 2 })
        ) {
            displayedMessage?.let { toast ->
                val darkTheme = LocalSoundprintDarkTheme.current
                val scheme = MaterialTheme.colorScheme
                val themeTokens = LocalSoundprintThemeTokens.current
                val accent = when (toast.kind) {
                    SoundprintToastKind.SUCCESS, SoundprintToastKind.WARNING, SoundprintToastKind.LOADING -> if (darkTheme) Color(0xFFD6A45C) else themeTokens.proGold
                    SoundprintToastKind.ERROR -> if (darkTheme) Color(0xFFD97968) else scheme.error
                    SoundprintToastKind.INFO -> if (darkTheme) Color(0xFF9AABBC) else scheme.primary
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp)
                        .then(if (darkTheme) Modifier.shadow(16.dp, RoundedCornerShape(12.dp)) else Modifier.shadow(12.dp, RoundedCornerShape(12.dp), ambientColor = scheme.primary.copy(alpha = 0.06f), spotColor = scheme.primary.copy(alpha = 0.06f)))
                        .clip(RoundedCornerShape(12.dp))
                        .background(if (darkTheme) Color(0xFF1B1A18) else scheme.surface)
                        
                        .heightIn(min = 56.dp, max = maxToastHeight)
                        .semantics { liveRegion = LiveRegionMode.Polite },
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(Modifier.width(2.dp).heightIn(min = 56.dp).background(when (toast.kind) {
                        SoundprintToastKind.SUCCESS, SoundprintToastKind.WARNING, SoundprintToastKind.LOADING -> Color(0xFFD6A45C)
                        SoundprintToastKind.ERROR -> Color(0xFFD97968)
                        SoundprintToastKind.INFO -> Color(0xFF9AABBC)
                    }))
                    Row(
                        modifier = Modifier.weight(1f).padding(start = 14.dp, end = 8.dp, top = 12.dp, bottom = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        if (toast.kind == SoundprintToastKind.LOADING) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(17.dp),
                                color = accent,
                                strokeWidth = 2.dp
                            )
                        } else {
                            val glyph = when (toast.kind) {
                                SoundprintToastKind.SUCCESS -> "✓"
                                SoundprintToastKind.ERROR -> "!"
                                SoundprintToastKind.WARNING -> "!"
                                SoundprintToastKind.INFO -> "i"
                                SoundprintToastKind.LOADING -> ""
                            }
                            Box(
                                modifier = Modifier.size(18.dp).clip(CircleShape).background(accent.copy(alpha = 0.14f)),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(glyph, color = accent, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                        androidx.compose.foundation.layout.Column(
                            Modifier.weight(1f).heightIn(max = maxToastHeight - 24.dp).verticalScroll(rememberScrollState())
                        ) {
                            Text(
                                toast.title,
                                color = if (darkTheme) Color(0xFFF3F0E9) else scheme.onSurface,
                                fontSize = 13.sp,
                                lineHeight = 17.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = Int.MAX_VALUE
                            )
                            toast.description?.let {
                                Text(
                                    it,
                                    modifier = Modifier.padding(top = 3.dp),
                                    color = if (darkTheme) Color(0xFFAAA59B) else scheme.onSurfaceVariant,
                                    fontSize = 12.sp,
                                    lineHeight = 16.sp,
                                    maxLines = Int.MAX_VALUE
                                )
                            }
                        }
                        if (toast.actionLabel != null && toast.onAction != null) {
                            Text(toast.actionLabel, modifier = Modifier.padding(start = 6.dp).clickable(role = Role.Button) {
                                toast.onAction.invoke()
                                SoundprintNotificationCenter.dismiss()
                            }, color = scheme.primary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                    Box(
                        modifier = Modifier.padding(end = 8.dp).size(26.dp)
                            .clip(CircleShape)
                            .background(if (darkTheme) Color.White.copy(alpha = 0.06f) else scheme.surfaceVariant)
                            .clickable(role = Role.Button) { SoundprintNotificationCenter.dismiss() }
                            .semantics { contentDescription = "Dismiss notification" },
                        contentAlignment = Alignment.Center
                    ) {
                        Text("×", color = if (darkTheme) Color.White.copy(alpha = 0.62f) else scheme.onSurfaceVariant, fontSize = 17.sp, lineHeight = 18.sp)
                    }
                    Spacer(Modifier.width(2.dp))
                }
            }
        }
    }
}
