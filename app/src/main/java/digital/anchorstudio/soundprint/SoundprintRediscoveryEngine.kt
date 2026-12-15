package digital.anchorstudio.soundprint

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

import kotlin.math.ceil
import kotlin.math.max

/**
 * Offline candidate selection for Home rediscovery.
 *
 * Debug builds deliberately bypass the age window so imported libraries can be tested
 * immediately. Release builds use the production 90-day lookback. Mood is deliberately
 * not a filter: every eligible track can participate, regardless of its CLAP mood/moment.
 */
internal object SoundprintRediscoveryEngine {
    const val MINIMUM_TRACKS = 10
    const val LOOKBACK_DAYS = 90L
    private const val DAY_MS = 24L * 60L * 60L * 1000L

    fun candidates(
        tracks: List<MusicTrack>,
        stats: Map<String, LibraryListeningStats>,
        now: Long,
        previewMode: Boolean
    ): List<MusicTrack> {
        val cutoff = now - LOOKBACK_DAYS * DAY_MS
        return tracks.asSequence()
            .filter { it.isAvailable && it.durationMs > 0L }
            .filter { track ->
                if (previewMode) true
                else {
                    val lastPlayed = stats[track.id]?.lastPlayedAt ?: track.lastPlayedAt
                    lastPlayed == null || lastPlayed <= cutoff
                }
            }
            .distinctBy { it.id }
            .sortedWith(
                if (previewMode) {
                    Comparator<MusicTrack> { left, right ->
                        val added = right.addedAt.compareTo(left.addedAt)
                        if (added != 0) added else left.title.lowercase().compareTo(right.title.lowercase())
                    }
                } else {
                    Comparator<MusicTrack> { left, right ->
                        val leftPlayed = stats[left.id]?.lastPlayedAt ?: left.lastPlayedAt ?: Long.MIN_VALUE
                        val rightPlayed = stats[right.id]?.lastPlayedAt ?: right.lastPlayedAt ?: Long.MIN_VALUE
                        val played = leftPlayed.compareTo(rightPlayed)
                        if (played != 0) played else left.title.lowercase().compareTo(right.title.lowercase())
                    }
                }
            )
            .toList()
    }

    fun completionTarget(trackCount: Int): Int {
        if (trackCount <= 0) return 0
        return max(4, ceil(trackCount * 0.40).toInt()).coerceAtMost(trackCount)
    }

    /** A song counts after 40% of its duration, capped at 90 seconds for long tracks. */
    fun meaningfulListenThreshold(durationMs: Long): Long =
        if (durationMs > 0L) (durationMs * 0.40).toLong().coerceAtMost(90_000L).coerceAtLeast(1L)
        else 30_000L
}

/** Persisted state for one locally generated rediscovery mix. */
internal data class RediscoverySession(
    val id: String,
    val trackIds: List<String>,
    val moodLabels: List<String>,
    val createdAt: Long,
    val shownAt: Long?,
    val startedAt: Long?,
    val completedAt: Long?,
    val dismissedAt: Long?,
    val previewMode: Boolean
)

@Composable
internal fun SoundprintRediscoveryCard(
    songCount: Int,
    moodLabels: List<String>,
    started: Boolean,
    previewMode: Boolean,
    onPlay: () -> Unit,
    onNotNow: () -> Unit
) {
    val shape = RoundedCornerShape(20.dp)
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = shape,
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.56f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.72f))
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(
                    modifier = Modifier.size(38.dp).clip(RoundedCornerShape(13.dp))
                        .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)),
                    contentAlignment = Alignment.Center
                ) {
                    SoundprintIcon(SoundprintIcons.History, null, Modifier.size(19.dp), tint = MaterialTheme.colorScheme.primary)
                }
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        if (started) "Your rediscovery mix" else "Haven't heard these in a while?",
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        when {
                            moodLabels.isNotEmpty() -> moodLabels.take(3).joinToString(" · ")
                            else -> "A mix from across your music library"
                        },
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Text(
                    "$songCount songs",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.End
            ) {
                if (previewMode) {
                    Text(
                        "TEST PREVIEW",
                        modifier = Modifier.weight(1f),
                        fontSize = 9.sp,
                        letterSpacing = 1.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary
                    )
                } else {
                    Spacer(Modifier.weight(1f))
                }
                TextButton(onClick = onNotNow) {
                    Text("Not now", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Button(
                    onClick = onPlay,
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                    shape = RoundedCornerShape(50)
                ) {
                    SoundprintIcon(SoundprintIcons.Play, null, Modifier.size(15.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(if (started) "Play again" else "Play")
                }
            }
        }
    }
}
