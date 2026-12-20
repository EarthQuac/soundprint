package digital.anchorstudio.soundprint

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Shared pull-to-refresh behavior for library surfaces.
 *
 * The hint is an inline, transparent row: it never draws a scrim or covers the
 * screen. The Material pull indicator appears only while the user is dragging
 * or while a refresh is running.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SoundprintPullToRefresh(
    hintKey: String,
    tracks: List<MusicTrack>,
    modifier: Modifier = Modifier,
    onRefresh: suspend () -> Unit,
    content: @Composable () -> Unit
) {
    val pullState = rememberPullToRefreshState()
    val scope = rememberCoroutineScope()
    var refreshing by remember { mutableStateOf(false) }
    var showHint by remember { mutableStateOf(false) }

    // Show the hint once per real library change (songs, details or artwork), not on every visit.
    // The last seen state is saved so app restarts and navigation don't bring it back.
    val context = androidx.compose.ui.platform.LocalContext.current
    val libraryStamp = remember(tracks) {
        if (tracks.isEmpty()) null else "${tracks.size}:" + tracks.sumOf {
            listOf(it.id, it.title, it.artist, it.album, it.artworkUri).hashCode().toLong()
        }
    }
    LaunchedEffect(libraryStamp) {
        val prefs = context.getSharedPreferences("soundprint_pull_hint", android.content.Context.MODE_PRIVATE)
        if (libraryStamp != null && prefs.getString(hintKey, null) != libraryStamp) {
            prefs.edit().putString(hintKey, libraryStamp).apply()
            showHint = true
            delay(7_000L)
            showHint = false
        }
    }

    val arrowTransition = rememberInfiniteTransition(label = "soundprint-pull-hint")
    val arrowOffset by arrowTransition.animateFloat(
        initialValue = 0f,
        targetValue = 4f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 560),
            repeatMode = RepeatMode.Reverse
        ),
        label = "soundprint-pull-arrow"
    )

    PullToRefreshBox(
        isRefreshing = refreshing,
        onRefresh = {
            if (!refreshing) {
                refreshing = true
                showHint = false
                scope.launch {
                    try {
                        onRefresh()
                    } catch (cancel: CancellationException) {
                        throw cancel
                    } catch (error: Exception) {
                        SoundprintNotificationCenter.error(
                            "Couldn't refresh your library",
                            error.message ?: "Please try pulling down again."
                        )
                    } finally {
                        refreshing = false
                    }
                }
            }
        },
        modifier = modifier,
        state = pullState
    ) {
        Column(Modifier.fillMaxSize()) {
            AnimatedVisibility(
                visible = showHint && !refreshing,
                enter = fadeIn() + slideInVertically { -it / 2 },
                exit = fadeOut() + slideOutVertically { -it / 2 }
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 5.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "↓",
                        modifier = Modifier.graphicsLayer { translationY = arrowOffset.dp.toPx() },
                        color = MaterialTheme.colorScheme.primary,
                        fontSize = 17.sp
                    )
                    Text(
                        "  Pull down to refresh",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 12.sp
                    )
                }
            }
            content()
        }
    }
}
