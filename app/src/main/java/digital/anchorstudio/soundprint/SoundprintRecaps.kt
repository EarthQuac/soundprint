package digital.anchorstudio.soundprint

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.text.TextPaint
import android.text.TextUtils
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

/* ------------------------------------------------------------------------------------------
 * Listening recaps: monthly and yearly summaries built only from the on-device history.
 * Nothing here touches the network. Shared images are drawn with android.graphics and
 * handed to the share sheet through a cache-dir FileProvider.
 * ------------------------------------------------------------------------------------------ */

internal enum class RecapType { MONTH, YEAR }

internal data class RecapPeriod(
    val key: String,
    val type: RecapType,
    val label: String,
    val totalMs: Long
) {
    val id: String get() = (if (type == RecapType.MONTH) "M:" else "Y:") + key
}

internal data class RecapSong(val track: MusicTrack, val listenedMs: Long, val plays: Int)
internal data class RecapArtist(val name: String, val listenedMs: Long)

internal data class RecapSummary(
    val key: String,
    val type: RecapType,
    val label: String,
    val totalMs: Long,
    val plays: Int,
    val topSongs: List<RecapSong>,
    val topArtists: List<RecapArtist>,
    val topGenre: String,
    val topMood: String,
    val peakHour: Int?,
    val newSongs: List<MusicTrack>
)

private const val RECAP_NONE = "\u2014"

/** One reusable Calendar so scanning tens of thousands of events stays cheap. Single-thread use only. */
private class RecapClock {
    private val calendar: Calendar = Calendar.getInstance()
    fun year(timestamp: Long): String {
        calendar.timeInMillis = timestamp
        return calendar.get(Calendar.YEAR).toString()
    }
    fun month(timestamp: Long): String {
        calendar.timeInMillis = timestamp
        return String.format(Locale.US, "%04d-%02d", calendar.get(Calendar.YEAR), calendar.get(Calendar.MONTH) + 1)
    }
    fun hour(timestamp: Long): Int {
        calendar.timeInMillis = timestamp
        return calendar.get(Calendar.HOUR_OF_DAY)
    }
}

private fun recapLabel(type: RecapType, key: String): String {
    if (type == RecapType.YEAR) return key
    val year = key.substringBefore('-').toIntOrNull() ?: return key
    val month = key.substringAfter('-').toIntOrNull() ?: return key
    val calendar = Calendar.getInstance().apply {
        clear()
        set(year, month - 1, 1)
    }
    return SimpleDateFormat("MMMM yyyy", Locale.getDefault()).format(calendar.time)
}

private fun recapClean(value: String?): String? =
    value?.trim()?.takeIf { it.isNotEmpty() && !it.startsWith("unknown", ignoreCase = true) }

private fun recapMoodTitle(id: String): String = when (id) {
    "chill" -> "Chill"
    "party" -> "Pre-Game Hype"
    "workout" -> "Gym Beast Mode"
    "sleep" -> "Sleep & Wind Down"
    "focus" -> "Deep Focus"
    "sad" -> "Sad & Rainy"
    "intense" -> "Heavy & Aggressive"
    "confident" -> "Boss Mode"
    else -> SoundprintMood.entries.firstOrNull { it.id == id }?.title ?: id
}

internal fun recapFormatTime(ms: Long): String {
    val minutes = (ms.coerceAtLeast(0L) / 60000L).toInt()
    val hours = minutes / 60
    val remainder = minutes % 60
    return when {
        hours == 0 -> "$minutes min"
        remainder == 0 -> "$hours hr"
        else -> "$hours hr $remainder min"
    }
}

private fun recapFormatHour(hour: Int?): String =
    if (hour == null) RECAP_NONE else String.format(Locale.US, "%02d:00", hour)

private fun recapHue(key: String): Float {
    var hash = 0
    key.forEach { character -> hash = (hash * 31 + character.code) and 0x7fffffff }
    return (hash % 360).toFloat()
}

/** Every month and year that has at least some listening time, newest first (months, then years). */
internal fun listRecapPeriods(events: List<LibraryHistoryEvent>): List<RecapPeriod> {
    val clock = RecapClock()
    val monthMs = HashMap<String, Long>()
    val yearMs = HashMap<String, Long>()
    for (event in events) {
        if (event.type != HistoryEventType.LISTEN || event.positionMs <= 0L || event.timestamp <= 0L) continue
        val month = clock.month(event.timestamp)
        monthMs[month] = (monthMs[month] ?: 0L) + event.positionMs
        val year = clock.year(event.timestamp)
        yearMs[year] = (yearMs[year] ?: 0L) + event.positionMs
    }
    val months = monthMs.entries.sortedByDescending { it.key }
        .map { RecapPeriod(it.key, RecapType.MONTH, recapLabel(RecapType.MONTH, it.key), it.value) }
    val years = yearMs.entries.sortedByDescending { it.key }
        .map { RecapPeriod(it.key, RecapType.YEAR, recapLabel(RecapType.YEAR, it.key), it.value) }
    return months + years
}

internal fun buildRecap(
    period: RecapPeriod,
    events: List<LibraryHistoryEvent>,
    tracks: List<MusicTrack>,
    moods: Map<String, ClapMoodProfile>
): RecapSummary {
    val clock = RecapClock()
    val byId = tracks.associateBy { it.id }
    val songMs = HashMap<String, Long>()
    val songPlays = HashMap<String, Int>()
    val artistMs = HashMap<String, Long>()
    val genreMs = HashMap<String, Long>()
    val moodScores = HashMap<String, Double>()
    val hourMs = HashMap<Int, Long>()
    var totalMs = 0L
    var plays = 0
    for (event in events) {
        if (event.timestamp <= 0L) continue
        val inside = if (period.type == RecapType.MONTH) clock.month(event.timestamp) == period.key
        else clock.year(event.timestamp) == period.key
        if (!inside) continue
        if (event.type == HistoryEventType.PLAY) {
            plays += 1
            songPlays[event.trackId] = (songPlays[event.trackId] ?: 0) + 1
        } else if (event.type == HistoryEventType.LISTEN && event.positionMs > 0L) {
            val ms = event.positionMs
            totalMs += ms
            songMs[event.trackId] = (songMs[event.trackId] ?: 0L) + ms
            hourMs[clock.hour(event.timestamp)] = (hourMs[clock.hour(event.timestamp)] ?: 0L) + ms
            val track = byId[event.trackId]
            if (track != null) {
                recapClean(track.artist)?.let { artistMs[it] = (artistMs[it] ?: 0L) + ms }
                recapClean(track.genre)?.let { genreMs[it] = (genreMs[it] ?: 0L) + ms }
                val profile = moods[track.id]
                if (profile != null) {
                    val weight = maxOf(1.0, ms / 1000.0)
                    for ((mood, storedScore) in profile.scores) {
                        // Profiles store (cosine + 1) / 2 to fit the SQLite 0..1 contract.
                        // Recap frequency should weight actual positive cosine affinity, not the offset.
                        val similarity = ((storedScore * 2f) - 1f).coerceIn(0f, 1f)
                        if (similarity > 0f) {
                            moodScores[mood] = (moodScores[mood] ?: 0.0) + similarity * weight
                        }
                    }
                }
            }
        }
    }
    val topSongs = songMs.entries
        .mapNotNull { (id, ms) -> byId[id]?.let { RecapSong(it, ms, songPlays[id] ?: 0) } }
        .sortedByDescending { it.listenedMs }
        .take(5)
    val topArtists = artistMs.entries
        .map { RecapArtist(it.key, it.value) }
        .sortedByDescending { it.listenedMs }
        .take(3)
    val topGenre = genreMs.entries.maxByOrNull { it.value }?.key ?: RECAP_NONE
    val topMood = moodScores.entries.maxByOrNull { it.value }?.key?.let(::recapMoodTitle) ?: RECAP_NONE
    val peakHour = hourMs.entries.maxByOrNull { it.value }?.key
    val newSongs = tracks
        .filter { track ->
            track.addedAt > 0L &&
                (if (period.type == RecapType.MONTH) clock.month(track.addedAt) == period.key
                else clock.year(track.addedAt) == period.key)
        }
        .sortedBy { it.addedAt }
    return RecapSummary(
        key = period.key,
        type = period.type,
        label = period.label,
        totalMs = totalMs,
        plays = plays,
        topSongs = topSongs,
        topArtists = topArtists,
        topGenre = topGenre,
        topMood = topMood,
        peakHour = peakHour,
        newSongs = newSongs
    )
}

/* ------------------------------------------------------------------------------------------
 * Screen
 * ------------------------------------------------------------------------------------------ */

private class RecapData(
    val tracks: List<MusicTrack>,
    val events: List<LibraryHistoryEvent>,
    val moods: Map<String, ClapMoodProfile>,
    val periods: List<RecapPeriod>
)

private enum class RecapShareFormat { STORY, SQUARE }

private val RecapAmber = Color(0xFFFFBD72)
private val RecapNight = Color(0xFF0B1026)

@Composable
fun SoundprintRecapScreen(libraryManager: MusicLibraryManager, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val historyRevision by libraryManager.historyRevision.collectAsState()
    val loaded by produceState<RecapData?>(initialValue = null, historyRevision) {
        value = withContext(Dispatchers.IO) {
            try {
                val events = libraryManager.allListeningEvents()
                RecapData(
                    tracks = libraryManager.allSongs(),
                    events = events,
                    moods = runCatching { libraryManager.clapMoodProfiles() }.getOrDefault(emptyMap()),
                    periods = listRecapPeriods(events)
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                RecapData(emptyList(), emptyList(), emptyMap(), emptyList())
            }
        }
    }
    val data = loaded
    var selectedId by rememberSaveable { mutableStateOf<String?>(null) }
    val selectedPeriod = data?.periods?.firstOrNull { it.id == selectedId }
    val recap = remember(selectedPeriod, data) {
        if (selectedPeriod != null && data != null) buildRecap(selectedPeriod, data.events, data.tracks, data.moods) else null
    }
    var sharing by remember { mutableStateOf(false) }

    BackHandler(enabled = selectedId != null) { selectedId = null }

    fun share(summary: RecapSummary, format: RecapShareFormat) {
        if (sharing) return
        sharing = true
        scope.launch {
            val file = try {
                withContext(Dispatchers.IO) { renderRecapFile(context, summary, format) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                null
            }
            sharing = false
            val shared = file != null && launchRecapShare(context, file, summary.label)
            if (!shared) SoundprintNotificationCenter.error("Couldn't create the recap image.")
        }
    }

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(start = 18.dp, end = 18.dp, top = 14.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                Modifier.size(40.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surface)
                    .clickable { if (selectedId != null) selectedId = null else onBack() },
                contentAlignment = Alignment.Center
            ) {
                SoundprintIcon(
                    icon = SoundprintIcons.ChevronLeft,
                    contentDescription = "Back",
                    modifier = Modifier.size(20.dp),
                    tint = MaterialTheme.colorScheme.onSurface
                )
            }
            Column(Modifier.weight(1f).padding(start = 12.dp)) {
                Text(
                    "YOUR LISTENING", fontSize = 10.sp, letterSpacing = 1.8.sp,
                    fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary
                )
                Text(
                    if (recap != null) recap.label else "Listening recaps",
                    fontSize = 22.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    color = MaterialTheme.colorScheme.onBackground
                )
            }
        }
        when {
            data == null -> RecapMessage("Loading your recaps\u2026", "")
            recap != null -> RecapDetail(recap, sharing) { format -> share(recap, format) }
            data.periods.isEmpty() -> RecapMessage(
                "No recaps yet",
                "Listen to some music and your monthly and yearly recaps will appear here."
            )
            else -> RecapList(data.periods) { selectedId = it.id }
        }
    }
}

@Composable
private fun RecapMessage(title: String, body: String) {
    Column(
        Modifier.fillMaxSize().padding(28.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(title, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface, textAlign = TextAlign.Center)
        if (body.isNotEmpty()) {
            Text(
                body, modifier = Modifier.padding(top = 6.dp), fontSize = 12.sp, lineHeight = 18.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center
            )
        }
    }
}

@Composable
private fun RecapList(periods: List<RecapPeriod>, onSelect: (RecapPeriod) -> Unit) {
    val months = periods.filter { it.type == RecapType.MONTH }.chunked(2)
    val years = periods.filter { it.type == RecapType.YEAR }.chunked(2)
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 18.dp, end = 18.dp, top = 8.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            Text(
                "Your music, month by month and year by year. Tap a recap to open it and share it as a card.",
                fontSize = 12.sp, lineHeight = 18.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(bottom = 6.dp)
            )
        }
        if (months.isNotEmpty()) {
            item { RecapSectionTitle("Monthly recaps") }
            items(months) { pair -> RecapCardRow(pair, onSelect) }
        }
        if (years.isNotEmpty()) {
            item { RecapSectionTitle("Yearly recaps", Modifier.padding(top = 10.dp)) }
            items(years) { pair -> RecapCardRow(pair, onSelect) }
        }
    }
}

@Composable
private fun RecapSectionTitle(title: String, modifier: Modifier = Modifier) {
    Text(title, modifier = modifier, fontSize = 16.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onBackground)
}

@Composable
private fun RecapCardRow(pair: List<RecapPeriod>, onSelect: (RecapPeriod) -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        pair.forEach { period ->
            RecapPeriodCard(period, Modifier.weight(1f)) { onSelect(period) }
        }
        if (pair.size == 1) Spacer(Modifier.weight(1f))
    }
}

@Composable
private fun RecapPeriodCard(period: RecapPeriod, modifier: Modifier, onClick: () -> Unit) {
    val hue = recapHue(period.key)
    Column(
        modifier.clip(RoundedCornerShape(20.dp))
            .background(Brush.linearGradient(listOf(Color.hsl(hue, 0.55f, 0.24f), RecapNight)))
            .clickable(onClick = onClick)
            .padding(16.dp)
    ) {
        Text(
            if (period.type == RecapType.MONTH) "MONTH" else "YEAR",
            fontSize = 9.sp, letterSpacing = 1.6.sp, fontWeight = FontWeight.SemiBold, color = RecapAmber
        )
        Text(
            period.label, modifier = Modifier.padding(top = 6.dp), fontSize = 17.sp, fontWeight = FontWeight.Bold,
            color = Color.White, maxLines = 2, overflow = TextOverflow.Ellipsis
        )
        Text(
            recapFormatTime(period.totalMs), modifier = Modifier.padding(top = 4.dp), fontSize = 11.sp,
            color = Color.White.copy(alpha = 0.78f), maxLines = 1
        )
    }
}

@Composable
private fun RecapDetail(recap: RecapSummary, sharing: Boolean, onShare: (RecapShareFormat) -> Unit) {
    val hue = recapHue(recap.key)
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 18.dp, end = 18.dp, top = 8.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(26.dp))
                    .background(Brush.linearGradient(listOf(Color.hsl(hue, 0.55f, 0.24f), RecapNight)))
                    .padding(22.dp)
            ) {
                Text("SOUNDPRINT  /  YOUR LISTENING RECAP", fontSize = 10.sp, letterSpacing = 1.6.sp, fontWeight = FontWeight.SemiBold, color = RecapAmber)
                Text(recap.label, modifier = Modifier.padding(top = 10.dp), fontSize = 30.sp, lineHeight = 34.sp, fontWeight = FontWeight.Bold, color = Color.White)
                Text(
                    "${recap.totalMs / 60000L} minutes listened",
                    modifier = Modifier.padding(top = 6.dp), fontSize = 14.sp, color = Color.White.copy(alpha = 0.8f)
                )
                Text(
                    "${recapFormatTime(recap.totalMs)} \u00B7 ${recap.plays} plays",
                    modifier = Modifier.padding(top = 2.dp), fontSize = 12.sp, color = Color.White.copy(alpha = 0.62f)
                )
            }
        }
        item {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    RecapStat("Top artist", recap.topArtists.firstOrNull()?.name ?: RECAP_NONE, Modifier.weight(1f))
                    RecapStat("Top genre", recap.topGenre, Modifier.weight(1f))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    RecapStat("Top mood", recap.topMood, Modifier.weight(1f))
                    RecapStat("Peak hour", recapFormatHour(recap.peakHour), Modifier.weight(1f))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    RecapStat("New songs added", recap.newSongs.size.toString(), Modifier.weight(1f))
                    RecapStat("Plays counted", recap.plays.toString(), Modifier.weight(1f))
                }
            }
        }
        item {
            RecapRankBlock(
                "Top tracks",
                recap.topSongs.mapIndexed { index, song ->
                    Triple(index + 1, song.track.title, "${recapClean(song.track.artist) ?: "Unknown artist"} \u00B7 ${recapFormatTime(song.listenedMs)}")
                },
                "Your top tracks will appear here after you listen."
            )
        }
        item {
            RecapRankBlock(
                "Top artists",
                recap.topArtists.mapIndexed { index, artist -> Triple(index + 1, artist.name, recapFormatTime(artist.listenedMs)) },
                "Your top artists will appear here after you listen."
            )
        }
        if (recap.newSongs.isNotEmpty()) {
            item {
                val shown = recap.newSongs.take(3)
                RecapRankBlock(
                    "New discoveries",
                    shown.mapIndexed { index, track -> Triple(index + 1, track.title, recapClean(track.artist) ?: "Unknown artist") },
                    "",
                    footer = if (recap.newSongs.size > shown.size) "+ ${recap.newSongs.size - shown.size} more added" else null
                )
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                RecapShareButton("Share story", !sharing, Modifier.weight(1f), true) { onShare(RecapShareFormat.STORY) }
                RecapShareButton("Share square", !sharing, Modifier.weight(1f), false) { onShare(RecapShareFormat.SQUARE) }
            }
        }
        item {
            Text(
                "1080 \u00D7 1920 story \u00B7 1080 \u00D7 1080 square \u00B7 made on your device",
                modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center, fontSize = 10.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun RecapStat(label: String, value: String, modifier: Modifier = Modifier) {
    Column(modifier.clip(RoundedCornerShape(18.dp)).background(MaterialTheme.colorScheme.surface).padding(14.dp)) {
        Text(label.uppercase(Locale.getDefault()), fontSize = 9.sp, letterSpacing = 1.2.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary, maxLines = 1)
        Text(
            value, modifier = Modifier.padding(top = 6.dp), fontSize = 16.sp, fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun RecapRankBlock(
    title: String,
    rows: List<Triple<Int, String, String>>,
    emptyText: String,
    footer: String? = null
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, fontSize = 16.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onBackground)
        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(MaterialTheme.colorScheme.surface)
                .padding(horizontal = 14.dp, vertical = 6.dp)
        ) {
            if (rows.isEmpty()) {
                Text(emptyText, modifier = Modifier.padding(vertical = 12.dp), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            rows.forEach { row ->
                Row(Modifier.fillMaxWidth().padding(vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        row.first.toString().padStart(2, '0'), modifier = Modifier.width(28.dp), fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary
                    )
                    Column(Modifier.weight(1f)) {
                        Text(row.second, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(row.third, fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            if (footer != null) {
                Text(footer, modifier = Modifier.padding(vertical = 8.dp), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun RecapShareButton(label: String, enabled: Boolean, modifier: Modifier, primary: Boolean, onClick: () -> Unit) {
    val background = if (primary) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surface
    val foreground = if (primary) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface
    Box(
        modifier.clip(RoundedCornerShape(50)).background(background.copy(alpha = if (enabled) 1f else 0.5f))
            .clickable(enabled = enabled, onClick = onClick).padding(vertical = 14.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(if (enabled) label else "Preparing\u2026", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = foreground)
    }
}

/* ------------------------------------------------------------------------------------------
 * Shareable image (drawn offline with android.graphics; no remote artwork is ever fetched)
 * ------------------------------------------------------------------------------------------ */

private fun launchRecapShare(context: Context, file: File, label: String): Boolean = try {
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.recapshare", file)
    val send = Intent(Intent.ACTION_SEND).apply {
        type = "image/png"
        putExtra(Intent.EXTRA_STREAM, uri)
        putExtra(Intent.EXTRA_SUBJECT, "Soundprint recap \u00B7 $label")
        clipData = ClipData.newRawUri("Soundprint recap", uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    val chooser = Intent.createChooser(send, "Share recap")
    if (context !is android.app.Activity) chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    context.startActivity(chooser)
    true
} catch (error: Exception) {
    false
}

private fun renderRecapFile(context: Context, recap: RecapSummary, format: RecapShareFormat): File {
    val story = format == RecapShareFormat.STORY
    val width = 1080
    val height = if (story) 1920 else 1080
    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    try {
        drawRecap(Canvas(bitmap), recap, story, width.toFloat(), height.toFloat())
        val directory = File(context.cacheDir, "recaps")
        directory.mkdirs()
        directory.listFiles()?.forEach { old -> runCatching { old.delete() } }
        val file = File(directory, "soundprint-recap-${recap.key}-${format.name.lowercase(Locale.US)}.png")
        file.outputStream().use { stream ->
            if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream)) error("The recap image could not be saved.")
        }
        return file
    } finally {
        bitmap.recycle()
    }
}

private fun drawRecap(canvas: Canvas, recap: RecapSummary, story: Boolean, width: Float, height: Float) {
    val hue = recapHue(recap.key)
    val start = android.graphics.Color.HSVToColor(floatArrayOf(hue, 0.62f, 0.36f))
    val background = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = LinearGradient(0f, 0f, width, height, start, 0xFF0B1026.toInt(), Shader.TileMode.CLAMP)
    }
    canvas.drawRect(0f, 0f, width, height, background)

    val amber = 0xFFFFBD72.toInt()
    val white = android.graphics.Color.WHITE
    val soft = android.graphics.Color.argb(228, 255, 255, 255)
    val tile = android.graphics.Color.argb(34, 255, 255, 255)
    fun text(size: Float, color: Int, bold: Boolean) = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = size
        this.color = color
        typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
    }
    fun fit(value: String, paint: TextPaint, maxWidth: Float): String =
        TextUtils.ellipsize(value, paint, maxWidth, TextUtils.TruncateAt.END).toString()

    val left = if (story) 88f else 72f
    val contentWidth = width - left * 2
    var y = if (story) 190f else 110f

    canvas.drawText("SOUNDPRINT  /  YOUR LISTENING RECAP", left, y, text(if (story) 30f else 26f, amber, true))
    y += if (story) 112f else 84f
    val titlePaint = text(if (story) 84f else 64f, white, true)
    canvas.drawText(fit(recap.label, titlePaint, contentWidth), left, y, titlePaint)
    y += if (story) 66f else 52f
    canvas.drawText("${recap.totalMs / 60000L} MINUTES LISTENED", left, y, text(if (story) 36f else 28f, soft, false))
    y += if (story) 84f else 56f

    // Stat tiles in a two-column grid.
    val tiles = if (story) listOf(
        "TOP ARTIST" to (recap.topArtists.firstOrNull()?.name ?: RECAP_NONE),
        "TOP GENRE" to recap.topGenre,
        "TOP MOOD" to recap.topMood,
        "PEAK HOUR" to recapFormatHour(recap.peakHour),
        "NEW SONGS" to recap.newSongs.size.toString(),
        "PLAYS" to recap.plays.toString()
    ) else listOf(
        "TOP ARTIST" to (recap.topArtists.firstOrNull()?.name ?: RECAP_NONE),
        "TOP GENRE" to recap.topGenre,
        "TOP MOOD" to recap.topMood,
        "PEAK HOUR" to recapFormatHour(recap.peakHour)
    )
    val gap = 20f
    val tileWidth = (contentWidth - gap) / 2f
    val tileHeight = if (story) 132f else 112f
    val tileFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = tile }
    val labelPaint = text(if (story) 22f else 20f, amber, true)
    val valuePaint = text(if (story) 36f else 30f, white, true)
    tiles.forEachIndexed { index, (label, value) ->
        val column = index % 2
        val row = index / 2
        val x = left + column * (tileWidth + gap)
        val top = y + row * (tileHeight + gap)
        canvas.drawRoundRect(RectF(x, top, x + tileWidth, top + tileHeight), 28f, 28f, tileFill)
        canvas.drawText(label, x + 28f, top + tileHeight * 0.38f, labelPaint)
        canvas.drawText(fit(value, valuePaint, tileWidth - 56f), x + 28f, top + tileHeight * 0.78f, valuePaint)
    }
    val rows = (tiles.size + 1) / 2
    y += rows * (tileHeight + gap) + (if (story) 36f else 28f)

    fun section(title: String, lines: List<String>, titleSize: Float, lineSize: Float, lineHeight: Float) {
        if (lines.isEmpty()) return
        canvas.drawText(title, left, y, text(titleSize, white, true))
        y += titleSize * 1.5f
        val linePaint = text(lineSize, soft, false)
        lines.forEachIndexed { index, line ->
            canvas.drawText(fit("${index + 1}.  $line", linePaint, contentWidth), left, y, linePaint)
            y += lineHeight
        }
        y += titleSize * 0.6f
    }

    val songLines = recap.topSongs.take(if (story) 5 else 3).map { "${it.track.title} \u2014 ${recapClean(it.track.artist) ?: "Unknown artist"}" }
    section("YOUR TOP TRACKS", songLines, if (story) 34f else 28f, if (story) 30f else 26f, if (story) 54f else 44f)
    if (story) {
        section("TOP ARTISTS", recap.topArtists.take(3).map { it.name }, 34f, 30f, 54f)
    }

    val footer = text(if (story) 24f else 22f, amber, true)
    canvas.drawText("MADE WITH SOUNDPRINT  \u2022  MUSIC THAT MOVES WITH YOU", left, height - (if (story) 90f else 56f), footer)
}
