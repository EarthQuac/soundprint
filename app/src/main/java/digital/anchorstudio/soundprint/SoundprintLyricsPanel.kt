package digital.anchorstudio.soundprint

import android.net.Uri
import android.os.SystemClock
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.media3.common.Player
import androidx.compose.ui.graphics.luminance
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.unit.Velocity
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.security.MessageDigest
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

internal data class SoundprintLyricWord(val timeMs: Long, val text: String)
internal data class SoundprintLyricLine(
    val timeMs: Long,
    val text: String,
    val words: List<SoundprintLyricWord> = emptyList()
)
@Serializable
private data class SavedLyricsVersion(
    val text: String, val source: String,
    val matchedTitle: String, val matchedArtist: String, val matchedAlbum: String,
    val title: String, val artist: String, val album: String, val year: Int,
    val offset: Float, val anchors: List<SoundprintLyricAnchor>
)

internal fun LyricsLookupCandidate.canShowTopMatch(): Boolean =
    !(matchEvidence.any { it.label == "Title" && it.result in setOf("Different", "Different version") } &&
        matchEvidence.any { it.label == "Duration" && it.points == 0 && durationSeconds > 0.0 })

@Serializable
internal data class SoundprintLyricAnchor(val lyricMs: Long, val audioMs: Long)

internal fun readBoundedSoundprintLyrics(reader: java.io.Reader, maxChars: Int = 1_000_000): String {
    require(maxChars > 0) { "The lyrics size limit must be positive." }
    val result = StringBuilder()
    val buffer = CharArray(8_192)
    while (true) {
        val count = reader.read(buffer)
        if (count < 0) break
        require(result.length + count <= maxChars) {
            "That lyrics file is too large. Import a file smaller than 1 MB."
        }
        result.append(buffer, 0, count)
    }
    return result.toString()
}

/**
 * Lyrics belong to the recording, not to a transient library row or Android content URI.
 * A five-second duration bucket tolerates small metadata rounding differences while helping
 * distinguish different recordings that share a title and artist.
 */
private fun soundprintLyricsIdentity(title: String, artist: String, durationMs: Long): String {
    fun normalize(value: String): String = value.lowercase(java.util.Locale.ROOT)
        .replace(Regex("[^\\p{L}\\p{N}]"), " ")
        .trim()
        .replace(Regex("\\s+"), " ")
    val durationBucket = if (durationMs > 0L) ((durationMs + 2_500L) / 5_000L).toString() else "unknown"
    val identity = "${normalize(title)}|${normalize(artist)}|$durationBucket"
    return MessageDigest.getInstance("SHA-256")
        .digest(identity.toByteArray(Charsets.UTF_8))
        .joinToString("") { byte -> "%02x".format(byte) }
}

internal fun parseSoundprintLyricTime(minutes: String, seconds: String, fraction: String): Long {
    val fractionMs = when (fraction.length) {
        1 -> (fraction.toIntOrNull() ?: 0) * 100
        2 -> (fraction.toIntOrNull() ?: 0) * 10
        else -> fraction.take(3).toIntOrNull() ?: 0
    }
    return ((minutes.toLongOrNull() ?: 0L) * 60_000L) +
        ((seconds.toLongOrNull() ?: 0L) * 1_000L) + fractionMs
}

internal fun parseSoundprintLrc(value: String): List<SoundprintLyricLine> {
    val result = mutableListOf<SoundprintLyricLine>()
    // LRC permits long minute fields, centiseconds or milliseconds, repeated
    // timestamps on one lyric row, and a document-wide signed millisecond offset.
    val wordTimeRegex = Regex("""<(\d{1,3}):(\d{2})(?:[.:](\d{1,3}))?>""")
    val normalized = value.removePrefix("\uFEFF").replace("\r", "")
    val offsetMs = Regex("""(?im)^\s*\[offset\s*:\s*([+-]?\d+)\s*]\s*$""")
        .find(normalized)?.groupValues?.getOrNull(1)?.toLongOrNull() ?: 0L

    fun timestamp(match: MatchResult): Long? {
        val seconds = match.groupValues[2].toIntOrNull() ?: return null
        if (seconds !in 0..59) return null
        return (parseSoundprintLyricTime(match.groupValues[1], match.groupValues[2], match.groupValues[3]) + offsetMs)
            .coerceAtLeast(0L)
    }

    normalized.lineSequence().forEach { raw ->
        val lineTimes = timedLyricRow.findAll(raw).mapNotNull { match -> timestamp(match)?.let { match to it } }.toList()
        if (lineTimes.isEmpty()) return@forEach
        val lyricText = timedLyricRow.replace(raw, "").trim()
        val wordMatches = wordTimeRegex.findAll(lyricText).toList()
        val words = wordMatches.mapIndexedNotNull { index, match ->
            val start = match.range.last + 1
            val end = wordMatches.getOrNull(index + 1)?.range?.first ?: lyricText.length
            val text = lyricText.substring(start, end).ifBlank { return@mapIndexedNotNull null }
            val seconds = match.groupValues[2].toIntOrNull() ?: return@mapIndexedNotNull null
            if (seconds !in 0..59) return@mapIndexedNotNull null
            val time = (parseSoundprintLyricTime(match.groupValues[1], match.groupValues[2], match.groupValues[3]) + offsetMs)
                .coerceAtLeast(0L)
            SoundprintLyricWord(time, text)
        }
        val plainText = if (words.isNotEmpty()) words.joinToString("") { it.text } else lyricText
        lineTimes.forEach { (_, timeMs) -> result += SoundprintLyricLine(timeMs, plainText, words) }
    }
    return regroupSoundprintLyricFragments(result.sortedBy { it.timeMs })
}

private val soundprintLyricSplitRegex = Regex("""\s+""")
private fun soundprintLyricWordCount(text: String): Int =
    text.trim().split(soundprintLyricSplitRegex).count { it.isNotEmpty() }

/**
 * Some providers deliver word-by-word or syllable-by-syllable rows. Spotify-style lyrics
 * show whole phrases, so when most rows are tiny fragments they are merged back into
 * natural lines. Ordinary line-per-lyric sources are returned unchanged.
 */
internal fun regroupSoundprintLyricFragments(lines: List<SoundprintLyricLine>): List<SoundprintLyricLine> {
    if (lines.size < 6) return lines
    val fragments = lines.count { soundprintLyricWordCount(it.text) <= 2 }
    if (fragments * 100 < lines.size * 60) return lines

    val maxWords = 8
    val maxChars = 44
    val pauseMs = 1_400L
    fun startsNewPhrase(group: List<SoundprintLyricLine>, next: SoundprintLyricLine): Boolean {
        val words = group.sumOf { soundprintLyricWordCount(it.text) }
        val chars = group.sumOf { it.text.trim().length + 1 }
        val previous = group.last()
        val firstWord = next.text.trim().takeWhile { !it.isWhitespace() }
        val nextIsPronounI = firstWord == "I" || firstWord.startsWith("I'") || firstWord.startsWith("I\u2019")
        return words >= maxWords || chars >= maxChars ||
            next.timeMs - previous.timeMs >= pauseMs ||
            (words >= 3 && previous.text.trimEnd().lastOrNull()?.let { it in ".!?,;:…" } == true) ||
            (words >= 4 && !nextIsPronounI && firstWord.firstOrNull()?.isUpperCase() == true)
    }

    fun merge(group: List<SoundprintLyricLine>): SoundprintLyricLine {
        if (group.size == 1) return group.first()
        val text = group.joinToString(" ") { it.text.trim() }.trim()
        val allTimed = group.all { it.words.isNotEmpty() }
        val words = if (allTimed) {
            group.flatMapIndexed { index, line ->
                if (index == group.lastIndex) line.words
                else line.words.mapIndexed { wordIndex, word ->
                    if (wordIndex == line.words.lastIndex && !word.text.last().isWhitespace()) word.copy(text = word.text + " ")
                    else word
                }
            }
        } else {
            emptyList()
        }
        return SoundprintLyricLine(group.first().timeMs, text, words)
    }

    val merged = mutableListOf<SoundprintLyricLine>()
    var group = mutableListOf<SoundprintLyricLine>()
    lines.forEach { line ->
        if (group.isNotEmpty() && startsNewPhrase(group, line)) {
            merged += merge(group)
            group = mutableListOf()
        }
        group += line
    }
    if (group.isNotEmpty()) merged += merge(group)
    return merged
}

private fun alignSoundprintLyricTime(time: Long, anchors: List<SoundprintLyricAnchor>): Long {
    val sorted = anchors.sortedBy { it.lyricMs }
    if (sorted.isEmpty()) return time
    val points = (listOf(SoundprintLyricAnchor(0L, 0L)) + sorted.filter { it.lyricMs > 0L })
        .distinctBy { it.lyricMs }.sortedBy { it.lyricMs }
    if (time <= points.first().lyricMs) {
        return max(0L, time + points.first().audioMs - points.first().lyricMs)
    }
    for (index in 1 until points.size) {
        val left = points[index - 1]
        val right = points[index]
        if (time <= right.lyricMs) {
            val span = right.lyricMs - left.lyricMs
            if (span <= 0L) return right.audioMs
            val progress = (time - left.lyricMs).toDouble() / span.toDouble()
            return (left.audioMs + progress * (right.audioMs - left.audioMs)).toLong().coerceAtLeast(0L)
        }
    }
    val last = points.last()
    return max(0L, time + last.audioMs - last.lyricMs)
}


/** Reject malformed, out-of-song and backwards sync points before interpolation. */
internal fun normalizeSoundprintLyricAnchors(
    anchors: List<SoundprintLyricAnchor>,
    lines: List<SoundprintLyricLine>,
    durationMs: Long
): List<SoundprintLyricAnchor> {
    if (anchors.isEmpty() || lines.isEmpty()) return emptyList()
    val lastLyricMs = lines.last().timeMs.coerceAtLeast(0L)
    val unique = anchors.asSequence()
        .filter { it.lyricMs > 0L && it.lyricMs <= lastLyricMs }
        .filter { it.audioMs >= 0L && (durationMs <= 0L || it.audioMs <= durationMs) }
        .sortedBy { it.lyricMs }
        .distinctBy { it.lyricMs }
        .take(100)
        .toList()
    val valid = mutableListOf<SoundprintLyricAnchor>()
    var previousAudioMs = 0L
    unique.forEach { point ->
        if (point.audioMs >= previousAudioMs) {
            valid += point
            previousAudioMs = point.audioMs
        }
    }
    return valid
}

private fun soundprintLyricClock(ms: Long): String {
    val safe = ms.coerceAtLeast(0L) / 1000L
    return "%d:%02d".format(safe / 60L, safe % 60L)
}

internal fun soundprintLyricsSearchLabel(title: String, artist: String): String {
    val cleanTitle = title.trim()
    val cleanArtist = artist.trim()
    if (cleanTitle.isBlank()) return cleanArtist
    if (cleanArtist.isBlank() || cleanArtist.equals("Unknown artist", ignoreCase = true)) return cleanTitle
    // Some files store "Artist - Song" (or another combined string) in the title
    // field. Do not duplicate the artist when the metadata already includes it.
    if (cleanTitle.contains(cleanArtist, ignoreCase = true)) return cleanTitle
    return "$cleanTitle - $cleanArtist"
}

/** Highlight lands this far ahead of the sung line so the eased animation arrives on the beat. */
private const val SOUNDPRINT_LYRIC_FOCUS_LEAD_MS = 150L

/** Binary search for the last line that starts at or before [positionMs]; -1 before the first line. */
internal fun soundprintLastLineAtOrBefore(startTimes: LongArray, positionMs: Long): Int {
    var low = 0
    var high = startTimes.lastIndex
    var found = -1
    while (low <= high) {
        val mid = (low + high) ushr 1
        if (startTimes[mid] <= positionMs) {
            found = mid
            low = mid + 1
        } else {
            high = mid - 1
        }
    }
    return found
}

// The child gets first use of drags. Short lists can have scrolling disabled entirely.
internal fun Modifier.containVerticalScroll(): Modifier =
    nestedScroll(LyricsScrollBoundary).pointerInput(Unit) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            var dragging = false
            do {
                val event = awaitPointerEvent()
                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                val delta = change.position - down.position
                if (abs(delta.y) > viewConfiguration.touchSlop && abs(delta.y) > abs(delta.x)) dragging = true
                if (dragging) change.consume()
            } while (change.pressed)
        }
    }

// Let the inner list consume first, then keep overscroll and residual velocity here.
internal object LyricsScrollBoundary : NestedScrollConnection {
    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource) =
        Offset(0f, available.y)

    override suspend fun onPostFling(consumed: Velocity, available: Velocity) =
        Velocity(0f, available.y)
}

/**
 * Centres the lyric item using its real measured bounds, so wrapped multi-line lyrics
 * and animated viewport heights stay exactly centred.
 */
private suspend fun LazyListState.centreLyricItem(itemIndex: Int, animate: Boolean) {
    if (layoutInfo.viewportSize.height <= 0) return
    var target = layoutInfo.visibleItemsInfo.firstOrNull { it.index == itemIndex }
    if (target == null) {
        // Far jump (seek, new track): snap close first, then fine-tune below.
        scrollToItem(itemIndex)
        target = layoutInfo.visibleItemsInfo.firstOrNull { it.index == itemIndex } ?: return
    }
    val viewportCentre = (layoutInfo.viewportStartOffset + layoutInfo.viewportEndOffset) / 2f
    val delta = target.offset + target.size / 2f - viewportCentre
    if (abs(delta) < 1f) return
    if (animate) {
        animateScrollBy(delta, tween(durationMillis = 240, easing = CubicBezierEasing(.22f, 1f, .36f, 1f)))
    } else {
        scrollBy(delta)
    }
}

private fun Modifier.soundprintFadingVerticalEdges(fade: Dp = 40.dp): Modifier = this
    .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
    .drawWithContent {
        drawContent()
        val edge = fade.toPx().coerceAtMost(size.height / 3f)
        drawRect(
            brush = Brush.verticalGradient(listOf(Color.Transparent, Color.Black), startY = 0f, endY = edge),
            size = Size(size.width, edge),
            blendMode = BlendMode.DstIn
        )
        drawRect(
            brush = Brush.verticalGradient(listOf(Color.Black, Color.Transparent), startY = size.height - edge, endY = size.height),
            topLeft = Offset(0f, size.height - edge),
            size = Size(size.width, edge),
            blendMode = BlendMode.DstIn
        )
    }

/**
 * One synced lyric row. Type size, weight and line height never change, so nothing reflows
 * while the highlight moves; emphasis is colour, opacity and a draw-phase scale only.
 * [relative] is the distance from the focused line, clamped to -3..3.
 */
@Composable
private fun SoundprintLyricListLine(
    text: String,
    relative: Int,
    startMs: Long,
    onSeek: (Long) -> Unit
) {
    val scheme = MaterialTheme.colorScheme
    val emphasis = if (relative == 0) 1f else 0f
    val presence = when {
        relative == 0 -> 1f
        relative == 1 -> .86f
        relative == 2 -> .66f
        relative > 2 -> .52f
        relative == -1 -> .5f
        else -> .38f
    }
    Surface(
        color = scheme.primary.copy(alpha = .10f * emphasis),
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth()
            .graphicsLayer {
                val scale = 1f + .06f * emphasis
                scaleX = scale
                scaleY = scale
                alpha = presence
            }
            .clickable { onSeek(startMs) }
    ) {
        Text(
            text.ifBlank { "♪" },
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
            fontSize = 16.sp,
            lineHeight = 24.sp,
            fontWeight = FontWeight.SemiBold,
            color = if (relative == 0) scheme.primary else scheme.onSurface,
            textAlign = TextAlign.Center
        )
    }
}

// Owned above the lazy item so scrolling away cannot cancel discovery or drop its results.
@Composable
internal fun rememberLyricsSearch(trackId: String, title: String, artist: String): LyricsSearchState =
    key(trackId, title, artist) {
        val scope = rememberCoroutineScope()
        remember { LyricsSearchState(soundprintLyricsSearchLabel(title, artist), scope) }
    }

internal class LyricsSearchState(initialQuery: String, private val scope: CoroutineScope) {
    var changingMatch by mutableStateOf(false)
    var query by mutableStateOf(initialQuery)
    var matches by mutableStateOf(emptyList<LyricsLookupCandidate>())
        private set
    var searching by mutableStateOf(false)
        private set
    var error by mutableStateOf("")
    private var request: Job? = null
    var selecting by mutableStateOf(false)
        private set
    var pendingSelection by mutableStateOf<LyricsLookupResult?>(null)
        private set
    private var selectionIdentity: String? = null

    fun cancelSelectionUnless(identity: String) {
        if (selecting && selectionIdentity != identity) clear()
    }

    fun select(identity: String, lookup: suspend () -> LyricsLookupResult?) {
        if (searching || selecting) return
        selecting = true
        selectionIdentity = identity
        error = ""
        request = scope.launch {
            try {
                val found = lookup()
                ensureActive()
                if (found == null) {
                    error = "Lyrics weren't found in the available catalogs. Check the track's title and artist tags, or import an .lrc file."
                } else {
                    pendingSelection = found
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                ensureActive()
                error = failure.message ?: "Couldn't fetch lyrics. Check your connection."
            } finally {
                if (isActive && pendingSelection == null) selecting = false
            }
        }
    }

    fun clear() {
        request?.cancel()
        request = null
        selecting = false
        selectionIdentity = null
        pendingSelection = null
        searching = false
        matches = emptyList()
        error = ""
    }

    fun submit(input: String, lookup: suspend (String) -> List<LyricsLookupCandidate>) {
        val clean = input.trim()
        if (clean.isBlank()) {
            error = "Enter a song, artist, movie or soundtrack name."
            return
        }
        clear()
        searching = true
        request = scope.launch {
            try {
                val found = lookup(clean)
                ensureActive()
                matches = found
                if (found.isEmpty()) error = "No matches found. Try a song title, artist, or soundtrack name separately."
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                ensureActive()
                error = failure.message ?: "Couldn't search for lyrics. Check your connection."
            } finally {
                if (isActive) searching = false
            }
        }
    }
}

@Composable
internal fun SoundprintLyricsPanel(
    search: LyricsSearchState,
    trackId: String,
    title: String,
    artist: String,
    album: String,
    duration: Long,
    player: Player?,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    seek: (Long) -> Unit,
    onLyricsChanged: (String) -> Unit,
    onMetadataMatch: (String, String, String, Int) -> Boolean,
    trackYear: Int = 0,
    onRestoreMetadata: (String, String, String, Int) -> Boolean = onMetadataMatch
) {
    val proAccess = LocalSoundprintProUiAccess.current
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("soundprint_now_playing", 0) }
    val stableLyricsId = remember(title, artist, duration) {
        soundprintLyricsIdentity(title, artist, duration)
    }
    val stableLyricsPrefix = "lyrics-v2:$stableLyricsId"
    val scope = rememberCoroutineScope()
    val repository = remember { LyricsLookupRepository() }
    val historyKey = "lyrics-history:$trackId"
    var history by remember(trackId) {
        mutableStateOf(runCatching {
            Json.decodeFromString<List<SavedLyricsVersion>>(prefs.getString(historyKey, null) ?: "[]")
        }.getOrDefault(emptyList()))
    }
    var showHistory by remember(trackId) { mutableStateOf(false) }
    var loadedIdentity by remember(trackId) { mutableStateOf<String?>(null) }
    var lyrics by remember(trackId) { mutableStateOf("") }
    var source by remember(trackId) { mutableStateOf("") }
    var matchedTitle by remember(trackId) { mutableStateOf("") }
    var matchedArtist by remember(trackId) { mutableStateOf("") }
    var matchedAlbum by remember(trackId) { mutableStateOf("") }
    var error by search::error
    val loading by remember(search) { derivedStateOf { search.selecting || search.searching } }
    var karaokeRequestId by remember { mutableIntStateOf(0) }
    val matches = search.matches
    var editorOpen by remember(trackId) { mutableStateOf(false) }
    var draft by remember(trackId) { mutableStateOf("") }
    var karaokeMode by remember(trackId) { mutableStateOf(false) }
    var karaokeLoading by remember(trackId) { mutableStateOf(false) }
    var syncOffset by remember(trackId) { mutableFloatStateOf(0f) }
    var syncAnchors by remember(trackId) { mutableStateOf(emptyList<SoundprintLyricAnchor>()) }
    var selectedSyncLine by remember(trackId) { mutableIntStateOf(0) }
    var syncMenuOpen by remember(trackId) { mutableStateOf(false) }
    var syncLineQuery by remember(trackId) { mutableStateOf("") }
    val listState = rememberLazyListState()
    val lyricsViewportHeight by animateDpAsState(
        targetValue = if (expanded) 448.dp else 256.dp,
        animationSpec = tween(240, easing = FastOutSlowInEasing),
        label = "lyrics-panel-height"
    )
    // Half of the tallest viewport. Fixed, so item offsets never shift while the panel
    // expands or collapses; centring reads the live viewport so either height works.
    val centreSpacerHeight = 224.dp
    val lines = remember(lyrics) { parseSoundprintLrc(lyrics) }
    val safeSyncAnchors = remember(syncAnchors, lines, duration) { normalizeSoundprintLyricAnchors(syncAnchors, lines, duration) }
    // Observe Media3 directly. Only derived boundary changes invalidate the lyric UI.
    val latestPosition = remember(player, trackId) { mutableLongStateOf(-1L) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val followPlayback = lines.isNotEmpty() && !editorOpen && SoundprintProGate.hasPro
    LaunchedEffect(player, trackId, lifecycle, followPlayback) {
        if (player == null || !followPlayback) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            var ticking by mutableStateOf(false)
            fun sample() {
                val current = player.currentMediaItem?.mediaId == trackId
                latestPosition.longValue = if (current) player.currentPosition.coerceAtLeast(0L) else -1L
                ticking = current && player.isPlaying
            }
            val listener = object : Player.Listener {
                override fun onEvents(player: Player, events: Player.Events) = sample()
            }
            player.addListener(listener)
            try {
                sample()
                snapshotFlow { ticking }.collectLatest { playing ->
                    if (playing) while (true) withFrameNanos { sample() }
                }
            } finally {
                player.removeListener(listener)
            }
        }
    }
    val clockSeconds by remember(latestPosition) {
        derivedStateOf { latestPosition.longValue.coerceAtLeast(0L) / 1000L }
    }
    // Resolve every line's start time (anchors + offset) once, not on each playback tick.
    val lineStartTimes = remember(lines, syncOffset, safeSyncAnchors) {
        val offsetMs = (syncOffset * 1000f).toLong()
        LongArray(lines.size) { alignSoundprintLyricTime(lines[it].timeMs, safeSyncAnchors) + offsetMs }
    }
    val activeIndex by remember(lineStartTimes, latestPosition) {
        derivedStateOf { if (latestPosition.longValue < 0) -1 else soundprintLastLineAtOrBefore(lineStartTimes, latestPosition.longValue) }
    }
    // The scrolling list focuses a hair early so its eased animation lands on the beat.
    val focusIndex by remember(lineStartTimes, latestPosition) {
        derivedStateOf {
            soundprintLastLineAtOrBefore(lineStartTimes, latestPosition.value + SOUNDPRINT_LYRIC_FOCUS_LEAD_MS)
        }
    }
    fun lineStartMs(index: Int): Long = lineStartTimes.getOrNull(index)?.coerceAtLeast(0L) ?: 0L
    val latestSeek = rememberUpdatedState(seek)
    val seekToLine = remember { { ms: Long -> latestSeek.value(ms) } }
    val activeLine = lines.getOrNull(activeIndex)
    val wordTimes = remember(activeLine, syncOffset, safeSyncAnchors) {
        val words = activeLine?.words.orEmpty()
        LongArray(words.size) { alignSoundprintLyricTime(words[it].timeMs, safeSyncAnchors) + (syncOffset * 1000f).toLong() }
    }
    val activeWordIndex by remember(wordTimes, latestPosition) {
        derivedStateOf { soundprintLastLineAtOrBefore(wordTimes, latestPosition.longValue) }
    }

    LaunchedEffect(SoundprintProGate.isResolved, SoundprintProGate.hasPro) {
        if (!SoundprintProGate.isResolved || !SoundprintProGate.hasPro) karaokeMode = false
    }

    LaunchedEffect(trackId, stableLyricsId) {
        // Re-entering the same recording must not invalidate its pending selection.
        search.cancelSelectionUnless(stableLyricsId)
        loadedIdentity = stableLyricsId
        karaokeRequestId += 1
        karaokeLoading = false
        // Prefer the durable song identity. Fall back to the original track-ID cache and
        // migrate it so lyrics saved by older app versions remain available after re-import.
        val savedLyrics = prefs.getString(stableLyricsPrefix, null)
        val legacyLyrics = prefs.getString("lyrics:$trackId", null)
        lyrics = savedLyrics ?: legacyLyrics.orEmpty()
        onLyricsChanged(lyrics)
        source = prefs.getString("$stableLyricsPrefix:source", null)
            ?: prefs.getString("lyrics-source:$trackId", "").orEmpty()
        matchedTitle = prefs.getString("$stableLyricsPrefix:match-title", null)
            ?: prefs.getString("lyrics-match-title:$trackId", "").orEmpty()
        matchedArtist = prefs.getString("$stableLyricsPrefix:match-artist", null)
            ?: prefs.getString("lyrics-match-artist:$trackId", "").orEmpty()
        matchedAlbum = prefs.getString("$stableLyricsPrefix:match-album", null)
            ?: prefs.getString("lyrics-match-album:$trackId", "").orEmpty()
        draft = lyrics
        val stableOffsetKey = "$stableLyricsPrefix:offset"
        val legacyOffsetKey = "lyrics-offset:$trackId"
        syncOffset = prefs.getFloat(stableOffsetKey, prefs.getFloat(legacyOffsetKey, 0f)).coerceIn(-10f, 10f)
        val restored = runCatching {
            val raw = prefs.getString(
                "$stableLyricsPrefix:anchors",
                prefs.getString("lyrics-anchors:$trackId", "[]")
            ) ?: "[]"
            val json = JSONArray(raw)
            (0 until json.length()).mapNotNull { index ->
                json.optJSONObject(index)?.let {
                    SoundprintLyricAnchor(it.optLong("lyric"), it.optLong("audio"))
                }?.takeIf { it.lyricMs >= 0L && it.audioMs >= 0L }
            }.take(100)
        }.getOrDefault(emptyList())
        syncAnchors = normalizeSoundprintLyricAnchors(restored, parseSoundprintLrc(lyrics), duration)
        selectedSyncLine = 0
        syncMenuOpen = false

        if (savedLyrics == null && legacyLyrics != null) {
            prefs.edit()
                .putString(stableLyricsPrefix, legacyLyrics)
                .putString("$stableLyricsPrefix:source", source)
                .putString("$stableLyricsPrefix:match-title", matchedTitle)
                .putString("$stableLyricsPrefix:match-artist", matchedArtist)
                .putString("$stableLyricsPrefix:match-album", matchedAlbum)
                .putFloat(stableOffsetKey, syncOffset)
                .putString("$stableLyricsPrefix:anchors", JSONArray().apply {
                    restored.forEach { anchor ->
                        put(JSONObject().put("lyric", anchor.lyricMs).put("audio", anchor.audioMs))
                    }
                }.toString())
                .apply()
        }
    }

    // Auto-follow pauses while the listener browses the lyrics by hand and glides back
    // to the current line shortly after they let go.
    var userBrowsing by remember { mutableStateOf(false) }
    var followResumeAt by remember { mutableLongStateOf(0L) }
    var followEpoch by remember { mutableIntStateOf(0) }
    LaunchedEffect(listState) {
        listState.interactionSource.interactions.collect { interaction ->
            when (interaction) {
                is DragInteraction.Start -> userBrowsing = true
                is DragInteraction.Stop, is DragInteraction.Cancel -> {
                    userBrowsing = false
                    followResumeAt = SystemClock.uptimeMillis() + 2_500L
                    followEpoch += 1
                }
                else -> Unit
            }
        }
    }

    LaunchedEffect(lineStartTimes, latestPosition, followPlayback, karaokeMode, listState) {
        if (!followPlayback || karaokeMode) return@LaunchedEffect
        var lastFocus = Int.MIN_VALUE
        var lastEpoch = followEpoch
        snapshotFlow {
            Triple(focusIndex.coerceAtLeast(0), listState.layoutInfo.viewportSize.height, followEpoch)
        }.collectLatest { (index, _, epoch) ->
            val firstPass = lastFocus == Int.MIN_VALUE
            val glide = !firstPass && (index != lastFocus || epoch != lastEpoch)
            lastFocus = index
            lastEpoch = epoch
            while (userBrowsing || SystemClock.uptimeMillis() < followResumeAt) delay(100)
            try {
                listState.centreLyricItem(index + 1, animate = glide)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: IllegalArgumentException) {
                // Lines changed while scrolling; the next emission re-centres.
            } catch (_: IllegalStateException) {
                // List is not attached (panel scrolled away or editor open).
            }
        }
    }

    fun saveLyrics(
        value: String,
        origin: String,
        foundTitle: String,
        foundArtist: String,
        foundAlbum: String,
        foundYear: Int,
        replaceMatch: Boolean = false,
        restore: SavedLyricsVersion? = null
    ) {
        val parsedReplacement = parseSoundprintLrc(value)
        val switching = replaceMatch || restore != null
        val nextHistory = if (switching && lyrics.isNotBlank()) {
            val previous = SavedLyricsVersion(
                lyrics, source, matchedTitle, matchedArtist, matchedAlbum,
                title, artist, album, trackYear, syncOffset, syncAnchors
            )
            (listOf(previous) + history).filterNot { it == restore }.distinct().take(5)
        } else history
        // Never transfer corrections between recordings, even if some timestamps coincide.
        if (switching) {
            syncOffset = restore?.offset ?: 0f
            syncAnchors = restore?.anchors.orEmpty()
        }
        search.changingMatch = false
        lyrics = value
        syncAnchors = normalizeSoundprintLyricAnchors(syncAnchors, parsedReplacement, duration)
        selectedSyncLine = 0
        syncLineQuery = ""
        source = origin
        matchedTitle = foundTitle
        matchedArtist = foundArtist
        matchedAlbum = foundAlbum
        draft = value
        onLyricsChanged(value)
        val metadataTitle = restore?.title ?: foundTitle
        val metadataArtist = restore?.artist ?: foundArtist
        val metadataAutofilled = if (
            proAccess.entitled &&
            (restore != null || foundTitle.isNotBlank() || foundArtist.isNotBlank() || foundAlbum.isNotBlank() || foundYear > 0)
        ) {
            if (restore != null) onRestoreMetadata(restore.title, restore.artist, restore.album, restore.year)
            else onMetadataMatch(foundTitle, foundArtist, foundAlbum, foundYear)
        } else {
            false
        }
        // Keep the lyrics cache identity aligned only when metadata was really updated.
        // If the user disabled autofill, the lyrics remain attached to the original track identity.
        val identityTitle = if (metadataAutofilled && metadataTitle.isNotBlank()) metadataTitle else title
        val identityArtist = if (metadataAutofilled && metadataArtist.isNotBlank()) metadataArtist else artist
        val savePrefix = "lyrics-v2:${soundprintLyricsIdentity(identityTitle, identityArtist, duration)}"
        val editor = prefs.edit()
        if (savePrefix != stableLyricsPrefix) {
            // Metadata autofill changes the durable identity. Move the existing sync data
            // with the lyrics so it remains aligned, and avoid leaving a stale old identity.
            editor.remove(stableLyricsPrefix)
                .remove("$stableLyricsPrefix:source")
                .remove("$stableLyricsPrefix:match-title")
                .remove("$stableLyricsPrefix:match-artist")
                .remove("$stableLyricsPrefix:match-album")
                .remove("$stableLyricsPrefix:offset")
                .remove("$stableLyricsPrefix:anchors")
        }
        if (nextHistory != history) {
            editor.putString(historyKey, Json.encodeToString(nextHistory))
            history = nextHistory
        }
        val anchorsJson = JSONArray().apply {
            syncAnchors.forEach { anchor ->
                put(JSONObject().put("lyric", anchor.lyricMs).put("audio", anchor.audioMs))
            }
        }.toString()
        editor.putString(savePrefix, value)
            .putString("$savePrefix:source", origin)
            .putString("$savePrefix:match-title", foundTitle)
            .putString("$savePrefix:match-artist", foundArtist)
            .putString("$savePrefix:match-album", foundAlbum)
            .putFloat("$savePrefix:offset", syncOffset)
            .putString("$savePrefix:anchors", anchorsJson)
            .putString("lyrics-anchors:$trackId", anchorsJson)
            .putFloat("lyrics-offset:$trackId", syncOffset)
            // Keep the old key too for backwards compatibility with existing app code.
            .putString("lyrics:$trackId", value)
            .putString("lyrics-source:$trackId", origin)
            .putString("lyrics-match-title:$trackId", foundTitle)
            .putString("lyrics-match-artist:$trackId", foundArtist)
            .putString("lyrics-match-album:$trackId", foundAlbum)
            .apply()
    }

    fun clearLyrics() {
        // Invalidate both independent network workflows so neither can resurrect cleared lyrics.
        karaokeRequestId += 1
        karaokeLoading = false
        lyrics = ""
        onLyricsChanged("")
        source = ""
        matchedTitle = ""
        matchedArtist = ""
        matchedAlbum = ""
        search.clear()
        draft = ""
        karaokeMode = false
        onExpandedChange(false)
        history = emptyList()
        prefs.edit()
            .remove(historyKey)
            .remove(stableLyricsPrefix)
            .remove("$stableLyricsPrefix:source")
            .remove("$stableLyricsPrefix:match-title")
            .remove("$stableLyricsPrefix:match-artist")
            .remove("$stableLyricsPrefix:match-album")
            .remove("$stableLyricsPrefix:offset")
            .remove("$stableLyricsPrefix:anchors")
            .remove("lyrics:$trackId")
            .remove("lyrics-source:$trackId")
            .remove("lyrics-match-title:$trackId")
            .remove("lyrics-match-artist:$trackId")
            .remove("lyrics-match-album:$trackId")
            .remove("lyrics-offset:$trackId")
            .remove("lyrics-anchors:$trackId")
            .apply()
        syncOffset = 0f
        syncAnchors = emptyList()
    }

    fun findLyrics(candidate: LyricsLookupCandidate?) {
        if (loading) return
        search.select(stableLyricsId) {
            withContext(Dispatchers.IO) {
                if (!candidate?.syncedLyrics.isNullOrBlank() || !candidate?.plainLyrics.isNullOrBlank()) {
                    LyricsLookupResult(
                        lyrics = candidate.syncedLyrics?.takeIf { it.isNotBlank() }
                            ?: candidate.plainLyrics?.takeIf { it.isNotBlank() }.orEmpty(),
                        source = candidate.provider,
                        synced = !candidate.syncedLyrics.isNullOrBlank(),
                        matchedTitle = candidate.title,
                        matchedArtist = candidate.artist,
                        matchedAlbum = candidate.album,
                        releaseYear = candidate.releaseYear,
                        durationSeconds = candidate.durationSeconds,
                        instrumental = candidate.instrumental,
                        hasWordSync = candidate.hasWordSync,
                        lyricsFile = candidate.lyricsFile
                    )
                } else if (candidate != null) {
                    // First retrieve from the exact catalogue row the listener chose.
                    // Only fall back to a fresh, tightly-scoped lookup if that provider
                    // cannot resolve the selected record directly.
                    repository.fetchSelectedCandidate(candidate)
                        ?: repository.searchSelectedCandidateFallback(candidate)
                } else {
                    repository.search(title, artist, album, duration)
                }
            }
        }
    }

    // Apply once, after cache restoration, through the currently mounted panel.
    fun applySelection(found: LyricsLookupResult) {
        search.clear()
        try {
            val lyricType = when {
                found.instrumental && found.lyrics.isBlank() -> " · Instrumental"
                found.hasWordSync -> " · Word timed"
                found.synced -> " · Synced"
                parseSoundprintLrc(found.lyrics).isNotEmpty() -> " · Synced"
                else -> " · Plain text"
            }
            if (found.lyrics.isBlank() && !found.instrumental) {
                error = "No lyrics available for this match."
            } else if (found.instrumental && found.lyrics.isBlank()) {
                if (lyrics.isBlank()) {
                    matchedTitle = found.matchedTitle
                    matchedArtist = found.matchedArtist
                    matchedAlbum = found.matchedAlbum
                    source = found.source + lyricType
                    if (proAccess.entitled) {
                        onMetadataMatch(found.matchedTitle, found.matchedArtist, found.matchedAlbum, found.releaseYear)
                    }
                }
                error = "LRCLIB identifies this recording as instrumental. It has no lyrics to display."
            } else {
                saveLyrics(
                    found.lyrics,
                    found.source + lyricType,
                    found.matchedTitle,
                    found.matchedArtist,
                    found.matchedAlbum,
                    found.releaseYear, replaceMatch = true
                )
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            error = failure.message ?: "Couldn't save lyrics."
        }
    }

    val pending = search.pendingSelection
    if (pending != null && loadedIdentity == stableLyricsId) {
        if (lyrics.isNotBlank() && pending.lyrics.isNotBlank()) {
            SoundprintAlertTab(
                onDismissRequest = { search.clear(); search.changingMatch = false },
                title = { Text("Replace saved lyrics?") },
                text = {
                    Text("${syncAnchors.size} sync points and the ${syncOffset}s offset will stop applying. " +
                        "You can restore this version from Previous lyrics. The last five versions are kept.")
                },
                confirmButton = { TextButton(onClick = { applySelection(pending) }) { Text("Replace") } },
                dismissButton = {
                    TextButton(onClick = { search.clear(); search.changingMatch = false }) { Text("Cancel") }
                }
            )
        } else {
            LaunchedEffect(search, pending) {
                if (search.pendingSelection === pending) applySelection(pending)
            }
        }
    }

    if (showHistory) {
        SoundprintAlertTab(
            onDismissRequest = { showHistory = false },
            title = { Text("Restore previous lyrics") },
            text = {
                Column {
                    Text("Restoring also restores song details when lyrics autofill is enabled.")
                    history.forEach { version ->
                        TextButton(onClick = {
                            showHistory = false
                            search.clear()
                            karaokeRequestId++
                            karaokeLoading = false
                            saveLyrics(version.text, version.source, version.matchedTitle, version.matchedArtist,
                                version.matchedAlbum, version.year, restore = version)
                        }) {
                            Text("${version.matchedTitle.ifBlank { version.title }} · ${version.matchedArtist.ifBlank { version.artist }} · ${version.source} · " +
                                "${version.anchors.size} sync points · ${version.offset}s")
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showHistory = false }) { Text("Cancel") } }
        )
    }

    fun openKaraoke() {
        if (!SoundprintProGate.isResolved || !SoundprintProGate.hasPro || karaokeLoading) return
        if (lines.any { it.words.isNotEmpty() } || syncAnchors.isNotEmpty() || syncOffset != 0f) {
            karaokeMode = true
            return
        }
        karaokeLoading = true
        val requestId = ++karaokeRequestId
        scope.launch {
            try {
                val enhanced = withContext(Dispatchers.IO) {
                    repository.fetchWordTimedLyrics(title, artist, album, duration)
                }
                if (requestId != karaokeRequestId) return@launch
                if (enhanced != null) {
                    saveLyrics(
                        enhanced.lyrics,
                        "${enhanced.source} · Word timed",
                        matchedTitle,
                        matchedArtist,
                        matchedAlbum,
                        0
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Keep line-synced lyrics if the optional word-timing source is unavailable.
            } finally {
                if (requestId == karaokeRequestId) {
                    karaokeLoading = false
                    karaokeMode = true
                }
            }
        }
    }

    fun discoverCandidates(query: String) {
        if (loading) return
        search.submit(query) { clean ->
            withContext(Dispatchers.IO) {
                // Only rank against the playing track when the listener kept the
                // default query. A manually entered song/soundtrack must rank against
                // its own query, not inherit unrelated track metadata.
                val isCurrentTrackQuery = clean.equals(
                    soundprintLyricsSearchLabel(title, artist), ignoreCase = true
                )
                repository.discover(
                    clean,
                    title = if (isCurrentTrackQuery) title else "",
                    artist = if (isCurrentTrackQuery) artist else "",
                    album = if (isCurrentTrackQuery) album else "",
                    durationMs = if (isCurrentTrackQuery) duration else 0L
                )
            }
        }
    }

    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) scope.launch {
            try {
                val imported = withContext(Dispatchers.IO) {
                    context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { reader ->
                        readBoundedSoundprintLyrics(reader)
                    }.orEmpty()
                }
                if (imported.isBlank()) {
                    error = "That file is empty or unavailable."
                } else {
                    // A late lookup or word-sync response must not overwrite an explicit import.
                    karaokeRequestId += 1
                    karaokeLoading = false
                    search.clear()
                    saveLyrics(imported, "Imported file", "", "", "", 0)
                    editorOpen = false
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                error = failure.message ?: "That lyrics file could not be imported."
            }
        }
    }

    fun saveSyncAnchor() {
        val line = lines.getOrNull(selectedSyncLine)
        if (line == null) {
            error = "Choose a lyric line to align first."
            return
        }
        if (player == null || player.currentMediaItem?.mediaId != trackId) return
        val position = player.currentPosition - (syncOffset * 1000f).toLong()
        val candidate = syncAnchors.filter { abs(it.lyricMs - line.timeMs) > 10L } + SoundprintLyricAnchor(line.timeMs, position.coerceIn(0L, duration.takeIf { it > 0L } ?: Long.MAX_VALUE))
        val next = normalizeSoundprintLyricAnchors(candidate, lines, duration)
        if (next.none { it.lyricMs == line.timeMs }) {
            error = "That sync point conflicts with another point. Choose a line whose audio position follows the previous point."
            return
        }
        syncAnchors = next
        val json = JSONArray().apply {
            next.forEach { anchor ->
                put(JSONObject().put("lyric", anchor.lyricMs).put("audio", anchor.audioMs))
            }
        }
        prefs.edit()
            .putString("$stableLyricsPrefix:anchors", json.toString())
            .putString("lyrics-anchors:$trackId", json.toString())
            .apply()
    }

    fun changeOffset(delta: Float) {
        syncOffset = (syncOffset + delta).coerceIn(-10f, 10f)
        prefs.edit()
            .putFloat("$stableLyricsPrefix:offset", syncOffset)
            .putFloat("lyrics-offset:$trackId", syncOffset)
            .apply()
    }

    Column(
        Modifier.fillMaxWidth().padding(top = 20.dp)
            .clip(RoundedCornerShape(24.dp))
            .background(MaterialTheme.colorScheme.surface)
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(top = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(
                    Modifier.size(36.dp).clip(RoundedCornerShape(12.dp))
                        .background(MaterialTheme.colorScheme.primary.copy(alpha = .12f)),
                    contentAlignment = Alignment.Center
                ) {
                    SoundprintIcon(SoundprintIcons.Music2, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(17.dp))
                }
                Column(Modifier.weight(1f)) {
                    Text("Lyrics", fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                    Text(
                        if (lyrics.isNotBlank()) "$source · saved on device" else "Synced, online and offline",
                        fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1, overflow = TextOverflow.Ellipsis
                    )
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                TextButton(
                    onClick = { importLauncher.launch(arrayOf("text/plain", "application/x-subrip", "application/octet-stream")) },
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp)
                ) {
                    SoundprintIcon(SoundprintIcons.Download, null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(5.dp))
                    Text("Import", fontSize = 12.sp, fontWeight = FontWeight.Medium)
                }
                TextButton(
                    onClick = { editorOpen = !editorOpen; draft = lyrics },
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp)
                ) {
                    Text(if (editorOpen) "Close" else "Edit", fontSize = 12.sp, fontWeight = FontWeight.Medium)
                }
            }
        }

        if (editorOpen) {
            Column(Modifier.fillMaxWidth().padding(16.dp)) {
                OutlinedTextField(
                    value = draft,
                    onValueChange = {
                        if (search.selecting) search.clear()
                        draft = it
                    },
                    modifier = Modifier.fillMaxWidth(),
                    minLines = 8,
                    placeholder = { Text("Paste lyrics here…\n\nFor karaoke sync, use LRC timestamps like [00:12.50]First line", fontSize = 12.sp) },
                    shape = RoundedCornerShape(16.dp),
                    textStyle = MaterialTheme.typography.bodySmall
                ,
                    colors = soundprintOutlinedFieldColors()
                )
                Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = {
                            if (draft.isBlank()) error = "Add some lyrics first."
                            else {
                                // Manual edits take precedence over any outstanding provider response.
                                karaokeRequestId += 1
                                karaokeLoading = false
                                search.clear()
                                saveLyrics(draft, "Edited locally", "", "", "", 0)
                                editorOpen = false
                            }
                        },
                        shape = CircleShape,
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 9.dp)
                    ) { Text("Save lyrics", fontSize = 12.sp, fontWeight = FontWeight.SemiBold) }
                    TextButton(onClick = { discoverCandidates(search.query.ifBlank { title }) }, enabled = !loading, contentPadding = PaddingValues(horizontal = 14.dp, vertical = 9.dp)) {
                        Text(if (loading) "Searching…" else "Find online", fontSize = 12.sp)
                    }
                }
                if (error.isNotBlank()) Text(error, Modifier.padding(top = 8.dp), fontSize = 12.sp, color = MaterialTheme.colorScheme.error)
                Text("LRC timestamps enable line-by-line sync. Plain text is shown as a readable lyrics sheet.", Modifier.padding(top = 8.dp), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else if (lyrics.isNotBlank() && !search.changingMatch) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(top = 12.dp, bottom = 16.dp)) {
                Row(
                    Modifier.fillMaxWidth().padding(bottom = 12.dp).clip(RoundedCornerShape(12.dp))
                        .background(MaterialTheme.colorScheme.background).padding(horizontal = 12.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("Selected lyrics", fontSize = 10.sp, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(
                            if (matchedTitle.isNotBlank()) "$matchedTitle · $matchedArtist"
                            else if (source.contains("Imported") || source.contains("Edited")) source.substringBefore(" · ")
                            else "Current track",
                            fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis
                        )
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (matchedTitle.isNotBlank()) {
                            TextButton(
                                onClick = {
                                    karaokeRequestId++
                                    karaokeLoading = false
                                    search.changingMatch = true
                                    search.query = soundprintLyricsSearchLabel(title, artist)
                                },
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 5.dp)
                            ) { Text("Change match", fontSize = 11.sp, fontWeight = FontWeight.Medium) }
                        }
                        if (lines.isNotEmpty()) {
                            ProFeatureGate(Modifier, featureKey = "lyrics_karaoke_action") {
                                IconButton(
                                    onClick = { if (SoundprintProGate.require("Synced lyrics & karaoke")) openKaraoke() },
                                    enabled = !karaokeLoading,
                                    modifier = Modifier.size(36.dp)
                                ) {
                                    if (!SoundprintProGate.hasPro) ProFeatureBadge()
                                    else if (karaokeLoading) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 1.8.dp)
                                    else SoundprintIcon(
                                        SoundprintIcons.Maximize, "Karaoke mode",
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                        }
                    }
                }

                if (lines.isNotEmpty() && SoundprintProGate.hasPro) {
                    Box(
                        Modifier.fillMaxWidth().height(lyricsViewportHeight).containVerticalScroll()
                            .clip(RoundedCornerShape(18.dp)).background(MaterialTheme.colorScheme.background)
                    ) {
                        LazyColumn(
                            state = listState,
                            modifier = Modifier.fillMaxSize().soundprintFadingVerticalEdges(),
                            contentPadding = PaddingValues(horizontal = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            // Spacers let the first and last lines reach the viewport centre too.
                            item(key = "lyrics-centre-spacer-top") {
                                Spacer(Modifier.height(centreSpacerHeight))
                            }
                            itemsIndexed(
                                lines,
                                key = { index, _ -> "lyric-$index" }
                            ) { index, line ->
                                SoundprintLyricListLine(
                                    text = line.text,
                                    relative = (index - activeIndex).coerceIn(-3, 3),
                                    startMs = lineStartMs(index),
                                    onSeek = seekToLine
                                )
                            }
                            item(key = "lyrics-centre-spacer-bottom") {
                                Spacer(Modifier.height(centreSpacerHeight))
                            }
                        }
                    }
                } else if (lines.isNotEmpty()) {
                    // Timestamped lyrics remain readable for every listener. Pro
                    // unlocks playback-following emphasis, line seeking and karaoke.
                    Column(
                        Modifier.fillMaxWidth()
                            .heightIn(max = lyricsViewportHeight)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        lines.forEach { line ->
                            Text(
                                line.text.ifBlank { "♪" },
                                Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                                fontSize = 14.sp,
                                lineHeight = 22.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = .75f),
                                textAlign = TextAlign.Center
                            )
                        }
                    }
                } else {
                    Text(
                        lyrics,
                        Modifier.fillMaxWidth().heightIn(max = if (expanded) 448.dp else 256.dp).verticalScroll(rememberScrollState()),
                        fontSize = 14.sp, lineHeight = 28.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = .85f),
                        textAlign = TextAlign.Center
                    )
                }

                TextButton(
                    onClick = { onExpandedChange(!expanded) },
                    modifier = Modifier.align(Alignment.End),
                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 4.dp)
                ) { Text(if (expanded) "Show less" else "Show more", fontSize = 12.sp, color = MaterialTheme.colorScheme.primary) }

                if (lines.isNotEmpty() && SoundprintProGate.hasPro) {
Column(
                        Modifier.fillMaxWidth().padding(top = 8.dp).clip(RoundedCornerShape(16.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant).padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text("LYRIC SYNC", fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = .8.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Text("${safeSyncAnchors.size} saved sync point${if (safeSyncAnchors.size == 1) "" else "s"}", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            if (syncAnchors.isNotEmpty()) {
                                TextButton(onClick = {
                                    syncAnchors = emptyList()
                                    prefs.edit().remove("$stableLyricsPrefix:anchors").remove("lyrics-anchors:$trackId").apply()
                                }, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)) { Text("Clear points", fontSize = 11.sp, maxLines = 1) }
                            }
                        }
                        Text("Choose the lyric line you hear, then set its position. Points must follow the song's timeline to prevent timing jumps.", fontSize = 11.sp, lineHeight = 16.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        OutlinedButton(
                            onClick = { syncLineQuery = ""; syncMenuOpen = true },
                            modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                            shape = RoundedCornerShape(12.dp),
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp)
                        ) {
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                Text("LYRIC LINE", fontSize = 9.sp, letterSpacing = .7.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Text(
                                    lines.getOrNull(selectedSyncLine.coerceIn(0, lines.lastIndex))?.let {
                                        "${soundprintLyricClock(it.timeMs)} · ${it.text}"
                                    } ?: "Choose lyric line to align",
                                    modifier = Modifier.fillMaxWidth(), fontSize = 13.sp,
                                    maxLines = 2, softWrap = true, overflow = TextOverflow.Ellipsis,
                                    textAlign = TextAlign.Start, lineHeight = 18.sp
                                )
                            }
                            Spacer(Modifier.width(8.dp))
                            SoundprintDropdownArrow(syncMenuOpen)
                        }
                        Button(
                            onClick = { saveSyncAnchor() },
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                            shape = RoundedCornerShape(12.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary.copy(alpha = .10f), contentColor = MaterialTheme.colorScheme.primary)
                        ) { Text("Set sync point · ${soundprintLyricClock(clockSeconds * 1000L)}", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis) }
                        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("GLOBAL OFFSET · " + when {
                                syncOffset > 0f -> "Delayed ${"%.1f".format(syncOffset)}s"
                                syncOffset < 0f -> "Advanced ${"%.1f".format(abs(syncOffset))}s"
                                else -> "Default"
                            }, Modifier.fillMaxWidth(), fontSize = 11.sp, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(onClick = { changeOffset(-.5f) }, modifier = Modifier.weight(1f).heightIn(min = 44.dp), shape = RoundedCornerShape(12.dp), contentPadding = PaddingValues(horizontal = 4.dp, vertical = 8.dp)) { Text("−0.5 sec", fontSize = 12.sp, maxLines = 1, softWrap = false) }
                                OutlinedButton(onClick = { changeOffset(-syncOffset) }, modifier = Modifier.weight(1f).heightIn(min = 44.dp), shape = RoundedCornerShape(12.dp), contentPadding = PaddingValues(horizontal = 4.dp, vertical = 8.dp)) { Text("Reset", fontSize = 12.sp, maxLines = 1, softWrap = false) }
                                OutlinedButton(onClick = { changeOffset(.5f) }, modifier = Modifier.weight(1f).heightIn(min = 44.dp), shape = RoundedCornerShape(12.dp), contentPadding = PaddingValues(horizontal = 4.dp, vertical = 8.dp)) { Text("+0.5 sec", fontSize = 12.sp, maxLines = 1, softWrap = false) }
                            }
                        }
                    }
                } else if (lines.isNotEmpty()) {
                    ProFeatureGate(Modifier.fillMaxWidth(), featureKey = "lyrics_sync_preview") {
                        Row(
                            Modifier.fillMaxWidth().padding(top = 8.dp).clip(RoundedCornerShape(16.dp))
                                .background(MaterialTheme.colorScheme.surfaceVariant).padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(Modifier.weight(1f)) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text("Synced lyrics & karaoke", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
                                    ProFeatureBadge()
                                }
                                Text("Follow lyrics in time with the song, align timing and open the karaoke view.", modifier = Modifier.padding(top = 4.dp),
                                    fontSize = 11.sp, lineHeight = 16.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
                if (history.isNotEmpty()) {
                    TextButton(onClick = { showHistory = true }) { Text("Previous lyrics") }
                }
                TextButton(
                    onClick = { clearLyrics() },
                    contentPadding = PaddingValues(horizontal = 2.dp, vertical = 4.dp)
                ) { Text("Remove saved lyrics", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
        } else {
            Column(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(top = 12.dp, bottom = 16.dp)
                    .clip(RoundedCornerShape(16.dp)).background(MaterialTheme.colorScheme.background)
                    .padding(horizontal = 16.dp, vertical = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                SoundprintIcon(SoundprintIcons.Music2, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(24.dp))
                if (search.changingMatch && pending == null) {
                    TextButton(onClick = { search.clear(); search.changingMatch = false }) { Text("Cancel") }
                }
                Text(if (search.changingMatch) "Change lyrics match" else "Bring this track to life", Modifier.padding(top = 8.dp), fontSize = 14.sp, fontWeight = FontWeight.Medium)
                Text(
                    "Fetch lyrics, import an .lrc file, or add your own. Lyrics are cached locally once saved.",
                    Modifier.padding(top = 4.dp), fontSize = 12.sp, lineHeight = 18.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center
                )
                SoundprintSearchField(
                    value = search.query,
                    onValueChange = { search.query = it },
                    placeholder = "Song title - Artist",
                    modifier = Modifier.fillMaxWidth().padding(top = 16.dp),
                    compact = false,
                    onSearch = { if (!loading && search.query.isNotBlank()) discoverCandidates(search.query) }
                )
                if (error.isNotBlank()) Text(error, Modifier.padding(top = 12.dp), fontSize = 11.sp, color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center)
                if (matches.isNotEmpty()) {
                    Column(Modifier.fillMaxWidth().padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        matches.forEachIndexed { index, match ->
                            Column(
                                Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                                    
                                    .background(MaterialTheme.colorScheme.surface).clickable(enabled = !loading) { findLyrics(match) }
                                    .padding(horizontal = 12.dp, vertical = 10.dp)
                            ) {
                                if (index == 0 && match.canShowTopMatch()) {
                                    Text(
                                        "Top match",
                                        Modifier.padding(bottom = 3.dp),
                                        fontSize = 10.sp,
                                        color = Color(0xFF16865B),
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                                Text(match.title, Modifier.fillMaxWidth(), fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(
                                    match.artist + (if (match.album.isNotBlank()) " · ${match.album}" else "") +
                                        (if (match.durationSeconds > 0) " · ${soundprintLyricClock((match.durationSeconds * 1000).toLong())}" else ""),
                                    Modifier.padding(top = 2.dp), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis
                                )
                                val green = if (MaterialTheme.colorScheme.surface.luminance() < .45f)
                                    Color(0xFF70E0A8) else Color(0xFF076542)
                                for (fact in match.matchEvidence.lyricCardFacts()) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        if (fact.second) SoundprintIcon(SoundprintIcons.Check, "Match",
                                            Modifier.size(15.dp), tint = green)
                                        Text(fact.first, fontSize = 11.sp, lineHeight = 16.sp,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                }
                            }
                        }
                    }
                }
                Button(
                    onClick = { discoverCandidates(search.query) },
                    enabled = !loading && search.query.isNotBlank(),
                    modifier = Modifier.padding(top = 16.dp),
                    shape = CircleShape,
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp)
                ) {
                    if (loading) {
                        CircularProgressIndicator(Modifier.size(15.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
                        Spacer(Modifier.width(8.dp))
                    } else {
                        SoundprintIcon(SoundprintIcons.Search, null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(8.dp))
                    }
                    Text(if (loading) "Finding lyrics…" else "Find lyrics online", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
                Text(
                    "Suggestions are not assumed to be correct. Confirm a song to fetch its lyrics.",
                    Modifier.padding(top = 8.dp), fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )
            }
        }

        if (syncMenuOpen && lines.isNotEmpty()) {
            val matchingSyncLines = remember(lines, syncLineQuery) {
                val query = syncLineQuery.trim()
                lines.withIndex().filter { (_, line) ->
                    query.isBlank() || line.text.contains(query, ignoreCase = true) ||
                        soundprintLyricClock(line.timeMs).contains(query, ignoreCase = true)
                }
            }
            Dialog(
                onDismissRequest = { syncMenuOpen = false },
                properties = DialogProperties(usePlatformDefaultWidth = false)
            ) {
                Surface(
                    modifier = Modifier.fillMaxWidth(.94f).clearOutsideInputFocus().widthIn(max = 520.dp)
                        .heightIn(max = 620.dp),
                    shape = RoundedCornerShape(24.dp),
                    color = MaterialTheme.colorScheme.surface,
                    tonalElevation = 8.dp
                ) {
                    Column(Modifier.fillMaxWidth().padding(18.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text("Choose sync line", fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                                Text("${lines.size} timestamped lines", fontSize = 12.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            IconButton(onClick = { syncMenuOpen = false }) {
                                SoundprintIcon(SoundprintIcons.X, "Close line picker")
                            }
                        }
                        OutlinedTextField(
                            value = syncLineQuery,
                            onValueChange = { syncLineQuery = it },
                            modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                            singleLine = true,
                            placeholder = { Text("Search lyric or timestamp") },
                            shape = RoundedCornerShape(14.dp),
                            colors = soundprintOutlinedFieldColors()
                        )
                        LazyColumn(
                            modifier = Modifier.fillMaxWidth().weight(1f, fill = false)
                                .padding(top = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            itemsIndexed(
                                matchingSyncLines,
                                key = { _, entry -> "sync-line-${entry.index}" }
                            ) { _, entry ->
                                val index = entry.index
                                val line = entry.value
                                val selected = index == selectedSyncLine
                                Surface(
                                    onClick = {
                                        selectedSyncLine = index
                                        syncMenuOpen = false
                                        syncLineQuery = ""
                                    },
                                    modifier = Modifier.fillMaxWidth(),
                                    shape = RoundedCornerShape(12.dp),
                                    color = if (selected) MaterialTheme.colorScheme.primary.copy(alpha = .12f)
                                        else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = .45f)
                                ) {
                                    Row(
                                        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 11.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            soundprintLyricClock(line.timeMs),
                                            modifier = Modifier.widthIn(min = 42.dp),
                                            fontSize = 11.sp, fontWeight = FontWeight.SemiBold,
                                            color = MaterialTheme.colorScheme.primary
                                        )
                                        Spacer(Modifier.width(10.dp))
                                        Text(
                                            line.text.ifBlank { "♪" },
                                            modifier = Modifier.weight(1f),
                                            fontSize = 13.sp, lineHeight = 19.sp,
                                            color = MaterialTheme.colorScheme.onSurface,
                                            softWrap = true, maxLines = 3,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        if (selected) {
                                            Spacer(Modifier.width(8.dp))
                                            SoundprintIcon(SoundprintIcons.Check, null,
                                                tint = MaterialTheme.colorScheme.primary,
                                                modifier = Modifier.size(17.dp))
                                        }
                                    }
                                }
                            }
                            if (matchingSyncLines.isEmpty()) {
                                item {
                                    Text("No lyric lines match that search.",
                                        Modifier.fillMaxWidth().padding(20.dp),
                                        textAlign = TextAlign.Center, fontSize = 13.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                        TextButton(
                            onClick = { syncMenuOpen = false },
                            modifier = Modifier.align(Alignment.End).padding(top = 6.dp)
                        ) { Text("Cancel") }
                    }
                }
            }
        }

        if (karaokeMode && lines.isNotEmpty()) {
            Dialog(
                onDismissRequest = { karaokeMode = false },
                properties = DialogProperties(
                    usePlatformDefaultWidth = false,
                    decorFitsSystemWindows = false,
                    dismissOnClickOutside = false
                )
            ) {
                Box(
                    Modifier.fillMaxSize()
                        .background(MaterialTheme.colorScheme.background)
                        // Keep the event interceptor outside the content padding. It must
                        // cover the full dialog window, not just the inset karaoke content.
                        .pointerInput(Unit) {
                            awaitPointerEventScope {
                                while (true) {
                                    val event = awaitPointerEvent()
                                    event.changes.forEach { change ->
                                        if (!change.isConsumed) change.consume()
                                    }
                                }
                            }
                        }
                        .clickable(interactionSource = null, indication = null) { }
                        .padding(horizontal = 20.dp, vertical = 32.dp)
                ) {
                    Text(
                        "SOUNDPRINT · KARAOKE",
                        Modifier.align(Alignment.TopCenter).padding(top = 10.dp),
                        fontSize = 10.sp, fontWeight = FontWeight.SemiBold,
                        letterSpacing = 2.sp, color = MaterialTheme.colorScheme.primary
                    )
                    IconButton(
                        onClick = { karaokeMode = false },
                        modifier = Modifier.align(Alignment.TopEnd).size(40.dp)
                    ) { SoundprintIcon(SoundprintIcons.X, "Close karaoke mode", tint = MaterialTheme.colorScheme.onSurfaceVariant) }

                    // Match Cadence's compact, content-sized karaoke stack instead of
                    // reserving three oversized fixed-height lanes.
                    Column(
                        Modifier.align(Alignment.Center).fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(
                            lines.getOrNull(activeIndex - 1)?.text ?: "♪",
                            Modifier.fillMaxWidth().padding(bottom = 40.dp, start = 12.dp, end = 12.dp),
                            fontSize = 16.sp, lineHeight = 24.sp, fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = .55f),
                            textAlign = TextAlign.Center
                        )
                        SoundprintKaraokeLine(line = activeLine, activeWordIndex = activeWordIndex)
                        Text(
                            lines.getOrNull(activeIndex + 1)?.text ?: "♪",
                            Modifier.fillMaxWidth().padding(top = 40.dp, start = 12.dp, end = 12.dp),
                            fontSize = 16.sp, lineHeight = 24.sp, fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = .55f),
                            textAlign = TextAlign.Center
                        )
                        Row(
                            Modifier.padding(top = 56.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Surface(
                                onClick = { if (activeIndex > 0) seek(lineStartMs(activeIndex - 1)) },
                                enabled = activeIndex > 0,
                                shape = CircleShape,
                                color = MaterialTheme.colorScheme.surface
                            ) {
                                Row(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                                    SoundprintIcon(SoundprintIcons.ChevronUp, null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Previous line", fontSize = 12.sp, fontWeight = FontWeight.Medium)
                                }
                            }
                            Surface(
                                onClick = { if (activeIndex >= 0 && activeIndex < lines.lastIndex) seek(lineStartMs(activeIndex + 1)) },
                                enabled = activeIndex >= 0 && activeIndex < lines.lastIndex,
                                shape = CircleShape,
                                color = MaterialTheme.colorScheme.surface
                            ) {
                                Row(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Text("Next line", fontSize = 12.sp, fontWeight = FontWeight.Medium)
                                    Spacer(Modifier.width(4.dp))
                                    SoundprintIcon(SoundprintIcons.ChevronDown, null, modifier = Modifier.size(16.dp))
                                }
                            }
                        }
                        Text(
                            if (activeIndex >= 0) "${activeIndex + 1} / ${lines.size} lines" else "Waiting for the first lyric timestamp",
                            Modifier.padding(top = 20.dp), fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }
}


@Composable
private fun SoundprintKaraokeLine(
    line: SoundprintLyricLine?,
    activeWordIndex: Int
) {
    val words = line?.words.orEmpty()
    val colors = words.mapIndexed { index, _ ->
        val target = when {
            index == activeWordIndex -> MaterialTheme.colorScheme.primary
            index < activeWordIndex -> MaterialTheme.colorScheme.primary.copy(alpha = .78f)
            else -> MaterialTheme.colorScheme.primary.copy(alpha = .42f)
        }
        target
    }
    val text = androidx.compose.ui.text.buildAnnotatedString {
        if (words.isEmpty()) {
            append(line?.text ?: "Waiting for lyrics")
        } else {
            words.forEachIndexed { index, word ->
                pushStyle(SpanStyle(color = colors[index]))
                append(word.text)
                pop()
            }
        }
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        // Keep the lyric phrase readable on narrow phones instead of letting
        // oversized karaoke type collapse into a tall, word-by-word column.
        // Cadence uses a bold 36/48/60 responsive type scale for the live line.
        // Compose soft-wrapping keeps long lyric phrases readable on narrow devices.
        val lyricFontSize = when {
            maxWidth < 600.dp -> 36.sp
            maxWidth < 840.dp -> 48.sp
            else -> 60.sp
        }
        val lyricLineHeight = when {
            maxWidth < 600.dp -> 40.sp
            maxWidth < 840.dp -> 53.sp
            else -> 66.sp
        }
        Text(
            text = text,
            modifier = Modifier.fillMaxWidth().widthIn(min = 0.dp).padding(horizontal = 2.dp),
            fontSize = lyricFontSize,
            lineHeight = lyricLineHeight,
            fontWeight = FontWeight.ExtraBold,
            color = MaterialTheme.colorScheme.primary,
            textAlign = TextAlign.Center,
            softWrap = true
        )
    }
}

internal fun List<LyricsMatchEvidence>.lyricCardFacts(): List<Pair<String, Boolean>> {
    val title = firstOrNull { it.label == "Title" }
    val duration = firstOrNull { it.label == "Duration" }
    val lyrics = firstOrNull { it.label == "Lyrics" }
    return listOf(
        "Title · ${title?.result ?: "Unavailable"}" to (title?.points == 5),
        "Duration · ${duration?.result ?: "Unavailable"}" to (duration?.points == 2),
        (lyrics?.result ?: "Lyrics unavailable") to (lyrics?.result == "Synced lyrics attached")
    )
}
