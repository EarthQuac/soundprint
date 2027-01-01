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
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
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
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import kotlinx.coroutines.delay
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

private val technicalDetail = Regex(
    """content://|file:/|/storage/|/data/(?:user|data)/|/sdcard/|com\.anchorstudios\.soundprint|digital\.anchorstudio\.soundprint|(?:java|android|kotlin)\.[\w.]+|\b\w+(?:Exception|Error):|\bat [\w.]+\(""",
    RegexOption.IGNORE_CASE
)
private val fileAccessDetail = Regex(
    """no access to|permission (?:denied|denial)|securityexception|eacces|requires android\.permission""",
    RegexOption.IGNORE_CASE
)

internal fun readableFeedback(value: String): String = when {
    fileAccessDetail.containsMatchIn(value) -> "Access denied. Check permissions and try again."
    technicalDetail.containsMatchIn(value) -> "Couldn’t complete this action. Please try again."
    else -> value.trim()
}

internal enum class SoundprintToastKind { SUCCESS, ERROR, WARNING, INFO, LOADING }

internal data class SoundprintToastMessage(
    val id: Long,
    val kind: SoundprintToastKind,
    val title: String,
    val description: String? = null,
    val actionLabel: String? = null,
    val onAction: (() -> Unit)? = null,
    val onDismiss: (() -> Unit)? = null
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
    // Keep the ordinary queue paused while a changing selection owns the banner.
    private var regularMessage: SoundprintToastMessage? = null
    private var nextId = 0L
    private var lastKey = ""
    private var lastShownAt = 0L

    private var dismissAt = 0L
    private val dismissRunnable = Runnable { advanceQueue() }

    fun success(title: String, description: String? = null) =
        show(SoundprintToastKind.SUCCESS, title, description)

    fun successWithAction(title: String, actionLabel: String, action: () -> Unit) =
        show(
            SoundprintToastKind.SUCCESS,
            title,
            durationMs = ACTION_DURATION_MS,
            actionLabel = actionLabel,
            onAction = action
        )

    fun error(title: String, description: String? = null) =
        show(SoundprintToastKind.ERROR, title, description)

    fun warning(title: String, description: String? = null) =
        show(SoundprintToastKind.WARNING, title, description)

    fun info(title: String, description: String? = null) =
        show(SoundprintToastKind.INFO, title, description)

    fun infoWithAction(title: String, description: String?, actionLabel: String, action: () -> Unit) =
        show(
            SoundprintToastKind.INFO,
            title,
            description,
            durationMs = ACTION_DURATION_MS,
            actionLabel = actionLabel,
            onAction = action
        )

    fun loading(title: String, description: String? = null) =
        show(SoundprintToastKind.LOADING, title, description, durationMs = 0L)

    fun showSelection(kind: SoundprintToastKind, title: String, description: String?) {
        handler.post {
            // Selection feedback never enters the FIFO or its duplicate suppression window.
            display(SoundprintToastMessage(++nextId, kind, readableFeedback(title), description?.let(::readableFeedback)))
        }
    }

    fun clearSelection() {
        handler.post {
            if (mutableMessage.value !== regularMessage) advanceQueue()
        }
    }

    /** Dismiss the visible message and immediately show the next queued message, if any. */
    fun dismiss() {
        handler.post { advanceQueue() }
    }

    /** Consume an Undo/action toast and discard stale queued results from the operation. */
    fun consumeAction(messageId: Long) {
        handler.post {
            if (mutableMessage.value?.id != messageId) return@post
            handler.removeCallbacks(dismissRunnable)
            pendingMessages.clear()
            activate(null)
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
        val readableTitle = readableFeedback(title).ifBlank { "Something happened" }
        val readableDescription = description?.let(::readableFeedback)?.takeIf { it.isNotBlank() }
        val hasAction = actionLabel != null && onAction != null
        val key = "${kind.name}:$readableTitle:${readableDescription.orEmpty()}:$actionLabel"
        val now = android.os.SystemClock.elapsedRealtime()
        handler.post {
            // Never suppress an actionable result: doing so could discard the only live
            // Undo callback for a completed operation.
            if (!hasAction && key == lastKey && now - lastShownAt < 2200L) return@post
            lastKey = key
            lastShownAt = now
            val message = SoundprintToastMessage(++nextId, kind, readableTitle, readableDescription, actionLabel, onAction)

            val active = regularMessage ?: mutableMessage.value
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
        val paused = regularMessage
        if (paused != null && mutableMessage.value !== paused) {
            display(paused, if (paused.onAction != null) ACTION_DURATION_MS else -1L)
        } else {
            activate(pendingMessages.pollFirst())
        }
    }

    private fun activate(message: SoundprintToastMessage?, requestedDurationMs: Long = -1L) {
        regularMessage = message
        display(message, requestedDurationMs)
    }

    private fun display(message: SoundprintToastMessage?, requestedDurationMs: Long = -1L) {
        handler.removeCallbacks(dismissRunnable)
        // Clearing the final item is essential: otherwise the last toast remains visible forever.
        dismissAt = 0L
        mutableMessage.value = message
        if (message == null) return
        val descriptionLength = message.title.length + message.description.orEmpty().length
        val duration = when {
            message.kind == SoundprintToastKind.LOADING -> 0L
            requestedDurationMs >= 0L -> requestedDurationMs
            descriptionLength > 110 -> 6_500L
            else -> 4_500L
        }
        if (duration > 0L) {
            dismissAt = android.os.SystemClock.uptimeMillis() + duration
            handler.postAtTime(dismissRunnable, dismissAt)
        }
    }

    // Only extend this banner's timer. Loading and persistent recommendations have none.
    fun allowReadingTime(id: Long, remainingMs: Long) {
        if (mutableMessage.value?.id != id || dismissAt == 0L) return
        val deadline = android.os.SystemClock.uptimeMillis() + remainingMs
        if (deadline <= dismissAt) return
        handler.removeCallbacks(dismissRunnable)
        dismissAt = deadline
        handler.postAtTime(dismissRunnable, dismissAt)
    }

    private const val ACTION_DURATION_MS = 8_000L
    private const val MAX_PENDING = 3
}

/** Amber accent for warnings; the active theme has no warning token. */
@Composable
private fun soundprintWarningColor(): Color =
    if (LocalSoundprintDarkTheme.current) Color(0xFFE5A93D) else Color(0xFFA85F00)

@Composable
internal fun SoundprintToastHost(modifier: Modifier = Modifier, fallback: SoundprintToastMessage? = null) {
    val transient by SoundprintToast.message.collectAsState()
    val message = transient ?: fallback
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
            (message ?: displayedMessage)?.let { toast ->
                val compact = toast.onDismiss != null
                val scheme = MaterialTheme.colorScheme
                val successColor = soundprintSuccessColor()
                val warningColor = soundprintWarningColor()
                val accent = when (toast.kind) {
                    SoundprintToastKind.SUCCESS -> successColor
                    SoundprintToastKind.ERROR -> scheme.error
                    SoundprintToastKind.WARNING -> warningColor
                    SoundprintToastKind.INFO, SoundprintToastKind.LOADING -> scheme.primary
                }
                val shape = RoundedCornerShape(18.dp)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp)
                        .shadow(14.dp, shape)
                        .clip(shape)
                        .background(scheme.surface)
                        .border(1.dp, accent.copy(alpha = 0.28f), shape)
                        .heightIn(min = if (compact) 48.dp else 60.dp)
                        .semantics { liveRegion = LiveRegionMode.Polite },
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        modifier = Modifier.weight(1f).padding(start = 12.dp, end = 4.dp, top = if (compact) 2.dp else 12.dp, bottom = if (compact) 2.dp else 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        if (!compact) Box(
                            modifier = Modifier.size(38.dp).clip(RoundedCornerShape(12.dp)).background(accent.copy(alpha = 0.16f)),
                            contentAlignment = Alignment.Center
                        ) {
                            if (toast.kind == SoundprintToastKind.LOADING) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(20.dp),
                                    color = accent,
                                    strokeWidth = 2.5.dp
                                )
                            } else {
                                SoundprintIcon(
                                    when (toast.kind) {
                                        SoundprintToastKind.SUCCESS -> SoundprintIcons.Check
                                        SoundprintToastKind.INFO -> SoundprintIcons.Info
                                        else -> SoundprintIcons.CircleAlert
                                    },
                                    contentDescription = null,
                                    modifier = Modifier.size(20.dp),
                                    tint = accent
                                )
                            }
                        }
                        androidx.compose.runtime.key(toast.id) {
                            NotificationPages(toast, compact, Modifier.weight(1f))
                        }
                        if (toast.actionLabel != null && toast.onAction != null) {
                            Text(
                                toast.actionLabel,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(12.dp))
                                    .clickable(role = Role.Button) {
                                        if (!compact) SoundprintToast.consumeAction(toast.id)
                                        toast.onAction.invoke()
                                    }
                                    .padding(horizontal = 10.dp, vertical = 10.dp),
                                color = accent,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                    Box(
                        modifier = Modifier.padding(end = 6.dp).size(44.dp)
                            .clip(CircleShape)
                            .clickable(role = Role.Button) { toast.onDismiss?.invoke() ?: SoundprintNotificationCenter.dismiss() }
                            .semantics { contentDescription = "Dismiss notification" },
                        contentAlignment = Alignment.Center
                    ) {
                        SoundprintIcon(
                            SoundprintIcons.X,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                            tint = scheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }
}

private const val PAGE_TIME_MS = 4_000L

@Composable
private fun NotificationPages(toast: SoundprintToastMessage, compact: Boolean, modifier: Modifier) {
    val scheme = MaterialTheme.colorScheme
    val full = remember(toast.title, toast.description, compact, scheme) {
        buildAnnotatedString {
            withStyle(SpanStyle(color = scheme.onSurface, fontSize = if (compact) 12.sp else 14.sp,
                fontWeight = FontWeight.SemiBold)) { append(toast.title) }
            toast.description?.takeIf { it.isNotBlank() }?.let { detail ->
                append('\n')
                withStyle(SpanStyle(color = scheme.onSurfaceVariant, fontSize = 12.sp)) { append(detail) }
            }
        }
    }
    // Use actual line breaks so font scaling, narrow screens and Undo buttons are respected.
    var start by remember(toast.id, full) { mutableStateOf(0) }
    var next by remember(toast.id, full, start) { mutableStateOf<Int?>(null) }
    Text(
        text = full.subSequence(start, full.length),
        modifier = modifier.clearAndSetSemantics { contentDescription = full.text },
        lineHeight = 19.sp,
        minLines = if (start == 0) 1 else 2,
        maxLines = 2,
        onTextLayout = { layout ->
            val end = start + layout.getLineEnd(layout.lineCount - 1)
            next = if (layout.didOverflowHeight && end > start && end < full.length) end else null
        }
    )
    LaunchedEffect(toast.id, full, start, next) {
        val offset = next
        if (offset != null) {
            SoundprintToast.allowReadingTime(toast.id, PAGE_TIME_MS * 2)
            delay(PAGE_TIME_MS)
            start = offset
        } else if (start > 0) {
            SoundprintToast.allowReadingTime(toast.id, PAGE_TIME_MS)
            if (compact || toast.kind == SoundprintToastKind.LOADING) {
                delay(PAGE_TIME_MS)
                start = 0
            }
        }
    }
}
