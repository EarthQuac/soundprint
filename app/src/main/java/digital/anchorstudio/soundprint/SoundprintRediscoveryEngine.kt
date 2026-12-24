package digital.anchorstudio.soundprint

import android.content.Context
import androidx.compose.animation.animateContentSize
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

import kotlin.math.ceil
import kotlin.math.max

/**
 * Offline candidate selection for Home rediscovery.
 *
 * Every build, debug included, uses the production 90-day lookback and the occasional-day
 * schedule. Flip [PREVIEW_MODE] to true only while testing, to bypass the age window and
 * the schedule on imported libraries. Mood is deliberately not a filter: every eligible
 * track can participate, regardless of its CLAP mood/moment.
 */
internal object SoundprintRediscoveryEngine {
    const val PREVIEW_MODE = false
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
        // Both sources can survive an import or restore. Never let stale stats hide a recent play.
        fun lastPlayed(track: MusicTrack) = maxOf(
            stats[track.id]?.lastPlayedAt ?: Long.MIN_VALUE, track.lastPlayedAt ?: Long.MIN_VALUE
        )
        return tracks.asSequence()
            .filter { it.isAvailable && it.durationMs > 0L }
            .filter { track ->
                previewMode || (track.addedAt <= cutoff && lastPlayed(track) <= cutoff)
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
                        val leftPlayed = lastPlayed(left)
                        val rightPlayed = lastPlayed(right)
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

/**
 * Picks the decorative cover behind a rediscovery mix from the bundled catalogue.
 * Each mix gets its own random cover (remembered for that mix), and a cover is not used again
 * until every other cover has been used once.
 */
internal object SoundprintRediscoveryArt {
    private const val PREFS = "soundprint_rediscovery_art"
    private const val USED = "used_covers"
    private const val LAST = "last_cover"

    fun uriFor(context: Context, sessionId: String): String? {
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val key = "session_$sessionId"
        prefs.getString(key, null)?.takeIf { SoundprintArtwork.isBundledUri(context, it) }?.let { return it }
        val all = SoundprintArtwork.catalogueUris(context)
        if (all.isEmpty()) return null
        val used = HashSet(prefs.getStringSet(USED, emptySet()).orEmpty())
        val unused = all.filter { it !in used }
        val last = prefs.getString(LAST, null)
        val pick = if (unused.isNotEmpty()) unused.random() else all.filter { it != last }.ifEmpty { all }.random()
        val nextUsed = if (unused.isNotEmpty()) used + pick else setOf(pick)
        prefs.edit().putString(key, pick).putString(LAST, pick).putStringSet(USED, nextUsed).apply()
        return pick
    }
}

private const val MAX_REDISCOVERY_ART_DIMENSION = 1_200

@Composable
internal fun RediscoveryBackdrop(artworkUri: String?, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val bitmap by produceState<ImageBitmap?>(null, artworkUri) {
        value = withContext(Dispatchers.IO) {
            try {
                if (artworkUri.isNullOrBlank()) return@withContext null
                SoundprintLimits.withDecoder {
                    val uri = Uri.parse(artworkUri)
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    context.contentResolver.openInputStream(uri)?.use { input ->
                        BitmapFactory.decodeStream(input, null, bounds)
                    }
                    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@withDecoder null
                    // Artwork is decorative; decode only enough pixels for a large phone display.
                    var sampleSize = 1
                    while (maxOf(bounds.outWidth, bounds.outHeight) / sampleSize > MAX_REDISCOVERY_ART_DIMENSION) {
                        sampleSize *= 2
                    }
                    val options = BitmapFactory.Options().apply {
                        inSampleSize = sampleSize
                        inPreferredConfig = android.graphics.Bitmap.Config.RGB_565
                    }
                    context.contentResolver.openInputStream(uri)?.use { input ->
                        BitmapFactory.decodeStream(input, null, options)?.asImageBitmap()
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
        }
    }
    Box(
        modifier.background(
            Brush.linearGradient(listOf(MaterialTheme.colorScheme.primary.copy(alpha = 0.55f), MaterialTheme.colorScheme.surface))
        )
    ) {
        bitmap?.let { Image(it, contentDescription = null, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
    }
}

/**
 * Home rediscovery state that lives outside HomeScreen, so the open mix page (and the mix itself)
 * survive opening Now Playing and coming back. Also remembers which mixes were collapsed.
 */
internal object SoundprintRediscoveryHomeState {
    val session = mutableStateOf<RediscoverySession?>(null)
    val tracks = mutableStateOf<List<MusicTrack>>(emptyList())
    val mixOpen = mutableStateOf(false)

    private const val PREFS = "soundprint_rediscovery_ui"
    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun isCollapsed(context: Context, sessionId: String): Boolean =
        prefs(context).getBoolean("collapsed_$sessionId", false)

    fun setCollapsed(context: Context, sessionId: String, collapsed: Boolean) {
        prefs(context).edit().putBoolean("collapsed_$sessionId", collapsed).apply()
    }
}

@Composable
internal fun SoundprintRediscoveryCard(
    songCount: Int,
    moodLabels: List<String>,
    started: Boolean,
    collapsed: Boolean,
    artworkUri: String?,
    onPlay: () -> Unit,
    onNotNow: () -> Unit,
    onOpen: () -> Unit
) {
    Box(Modifier.fillMaxWidth().animateContentSize()) {
        if (collapsed) SoundprintRediscoveryCompactPanel(songCount, artworkUri, onOpen)
        else SoundprintRediscoveryFullCard(songCount, moodLabels, started, artworkUri, onPlay, onNotNow, onOpen)
    }
}

/** The small panel "Not now" leaves behind: tap it (or the arrow) to open the mix. */
@Composable
private fun SoundprintRediscoveryCompactPanel(songCount: Int, artworkUri: String?, onOpen: () -> Unit) {
    val shape = RoundedCornerShape(18.dp)
    val onArt = Color.White
    Box(
        modifier = Modifier.fillMaxWidth().clip(shape)
            .border(BorderStroke(1.dp, Color.White.copy(alpha = 0.14f)), shape)
            .clickable(onClickLabel = "Open rediscovery mix", onClick = onOpen)
    ) {
        RediscoveryBackdrop(artworkUri, Modifier.matchParentSize())
        Box(
            Modifier.matchParentSize().background(
                Brush.horizontalGradient(listOf(Color.Black.copy(alpha = 0.84f), Color.Black.copy(alpha = 0.55f)))
            )
        )
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 10.dp, end = 12.dp, top = 10.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            RediscoveryBackdrop(artworkUri, Modifier.size(44.dp).clip(RoundedCornerShape(11.dp)))
            Column(modifier = Modifier.weight(1f).padding(start = 12.dp), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                Text("Rediscover me", fontSize = 15.sp, fontWeight = FontWeight.Bold, color = onArt)
                Text("$songCount songs", fontSize = 12.sp, color = onArt.copy(alpha = 0.76f))
            }
            SoundprintIcon(SoundprintIcons.ChevronRight, "Open rediscovery mix", Modifier.size(24.dp), tint = onArt)
        }
    }
}

@Composable
private fun SoundprintRediscoveryFullCard(
    songCount: Int,
    moodLabels: List<String>,
    started: Boolean,
    artworkUri: String?,
    onPlay: () -> Unit,
    onNotNow: () -> Unit,
    onOpen: () -> Unit
) {
    val shape = RoundedCornerShape(24.dp)
    val onArt = Color.White
    Box(
        modifier = Modifier.fillMaxWidth().clip(shape)
            .border(BorderStroke(1.dp, Color.White.copy(alpha = 0.14f)), shape)
    ) {
        RediscoveryBackdrop(artworkUri, Modifier.matchParentSize())
        // Dark scrim keeps the text readable on any cover, in light and dark themes.
        Box(
            Modifier.matchParentSize().background(
                Brush.horizontalGradient(listOf(Color.Black.copy(alpha = 0.84f), Color.Black.copy(alpha = 0.50f)))
            )
        )
        Column(
            modifier = Modifier.fillMaxWidth().padding(start = 18.dp, end = 10.dp, top = 16.dp, bottom = 10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                // No maxLines / ellipsis anywhere: every line wraps instead of being cut off.
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("REDISCOVER", fontSize = 10.sp, letterSpacing = 1.4.sp, fontWeight = FontWeight.Bold, color = onArt.copy(alpha = 0.72f))
                    Text(
                        if (started) "Your rediscovery mix" else "Haven't heard these in a while?",
                        fontSize = 21.sp,
                        lineHeight = 26.sp,
                        fontWeight = FontWeight.Bold,
                        color = onArt
                    )
                    Text(
                        if (moodLabels.isNotEmpty()) moodLabels.take(3).joinToString(" · ") else "A mix from across your music library",
                        fontSize = 13.sp,
                        color = onArt.copy(alpha = 0.86f)
                    )
                    Text("$songCount songs", fontSize = 12.sp, fontWeight = FontWeight.Medium, color = onArt.copy(alpha = 0.72f))
                }
                Box(
                    modifier = Modifier.padding(start = 8.dp).size(44.dp).clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.18f))
                        .clickable(onClickLabel = "Open rediscovery mix", onClick = onOpen),
                    contentAlignment = Alignment.Center
                ) {
                    SoundprintIcon(SoundprintIcons.ChevronRight, "Open rediscovery mix", Modifier.size(24.dp), tint = onArt)
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.End
            ) {
                TextButton(onClick = onNotNow) {
                    Text("Not now", color = onArt.copy(alpha = 0.86f))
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
