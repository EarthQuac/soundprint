package digital.anchorstudio.soundprint

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

private const val BUILDER_KEY = "discover.radio_builder"
private const val BUILDER = "Radio Builder"

private enum class RadioPage(val title: String) {
    HOME("SoundPrint Radio"), ARTIST("Artist radio"), SEEDS("Choose inspiration"),
    ATMOSPHERE("Set the atmosphere"), TUNE("Tune your station"),
    SAVE("Save station"), PLAYLIST("Save queue as playlist"), REMOVE("Remove station?")
}

@Composable
internal fun SoundprintRadioPanel(
    library: MusicLibraryManager,
    playback: SoundprintPlaybackConnection,
    close: () -> Unit
) {
    val context = LocalContext.current
    val active by SoundprintRadio.active.collectAsState()
    val busy by SoundprintRadio.busy.collectAsState()
    val currentId by SoundprintRadio.currentId.collectAsState()
    val revision by library.metadataRevision.collectAsState()
    val account = SoundprintProAccess.currentUserId()
    val pro = LocalSoundprintProUiAccess.current.entitled
    var saved by remember(account, pro) { mutableStateOf(SoundprintRadio.saved(context)) }
    var page by remember(account, pro) { mutableStateOf(RadioPage.HOME) }
    var draft by remember(account, pro) { mutableStateOf(RadioStation()) }
    var name by remember(account) { mutableStateOf("") }
    var retune by remember { mutableStateOf(false) }
    val playing = active
    val history = remember(context) { SoundprintListeningPreferences.historyEnabled(context) }
    fun begin(station: RadioStation, update: Boolean = false) {
        if (busy || (station.requiresPro && !SoundprintProGate.require(BUILDER))) return
        SoundprintRadio.start(context, library, playback, station, retune = update)
        if (update) page = RadioPage.HOME else close()
    }
    fun edit(station: RadioStation, update: Boolean, advanced: Boolean) {
        if (advanced && !SoundprintProGate.require(BUILDER)) return
        draft = station
        retune = update
        page = if (advanced) RadioPage.SEEDS else RadioPage.ARTIST
    }
    fun back() {
        page = when (page) {
            RadioPage.ATMOSPHERE -> RadioPage.SEEDS
            RadioPage.TUNE -> RadioPage.ATMOSPHERE
            else -> RadioPage.HOME
        }
    }
    val subtitle = when (page) {
        RadioPage.HOME -> "Personal stations from your offline library"
        RadioPage.ARTIST -> "Pick one artist for around an hour of related music."
        RadioPage.SEEDS -> "1 of 3 · Combine artists, songs, albums, genres and playlists."
        RadioPage.ATMOSPHERE -> "2 of 3 · Optional mood preferences"
        RadioPage.TUNE -> "3 of 3 · " + draft.summary()
        RadioPage.SAVE -> "Keep these settings and feedback on this device."
        RadioPage.PLAYLIST -> "Capture the songs currently in your station queue."
        RadioPage.REMOVE -> "Remove “$name” from saved stations? Your songs will stay in your library."
    }
    val actions = buildList<SoundprintTabAction> {
        if (page != RadioPage.HOME) add(SoundprintTabAction("Back", ::back))
        when (page) {
            RadioPage.HOME -> Unit
            RadioPage.SEEDS, RadioPage.ATMOSPHERE -> add(SoundprintTabAction(
                "Next", { page = if (page == RadioPage.SEEDS) RadioPage.ATMOSPHERE else RadioPage.TUNE },
                SoundprintTabActionStyle.PRIMARY, enabled = draft.hasSeeds
            ))
            RadioPage.ARTIST, RadioPage.TUNE -> add(SoundprintTabAction(
                if (retune) "Apply" else "Start radio",
                { begin(draft, retune) }, SoundprintTabActionStyle.PRIMARY,
                enabled = !busy && draft.hasSeeds && (!retune || playing != null)
            ))
            RadioPage.SAVE, RadioPage.PLAYLIST -> add(SoundprintTabAction(
                if (page == RadioPage.SAVE && name.trim() in saved) "Replace" else "Save",
                {
                    if (page == RadioPage.PLAYLIST) {
                        SoundprintRadio.saveQueue(library, name.trim())
                        close()
                    } else if (SoundprintRadio.save(context, name.trim(), draft)) {
                        saved = SoundprintRadio.saved(context)
                        page = RadioPage.HOME
                    }
                },
                SoundprintTabActionStyle.PRIMARY,
                enabled = name.isNotBlank() && !busy && (page != RadioPage.PLAYLIST || playing != null)
            ))
            RadioPage.REMOVE -> add(SoundprintTabAction(
                "Remove", {
                    SoundprintRadio.delete(context, name)
                    saved = SoundprintRadio.saved(context)
                    page = RadioPage.HOME
                }, SoundprintTabActionStyle.DESTRUCTIVE
            ))
        }
    }
    // A new step starts at the top of its own tab, retaining the station between steps.
    key(page) {
        SoundprintTab(
            title = page.title, subtitle = subtitle, icon = SoundprintIcons.Waves,
            context = SoundprintTabContext.LIBRARY, onDismissRequest = close,
            actions = actions,
            content = {
                when (page) {
                    RadioPage.HOME -> {
                        if (playing != null) {
                            var song by remember(currentId) { mutableStateOf<MusicTrack?>(null) }
                            LaunchedEffect(currentId, revision) {
                                val id = currentId ?: return@LaunchedEffect
                                try {
                                    song = withContext(Dispatchers.IO) { library.activeTracksByIds(listOf(id))[id] }
                                } catch (cancel: CancellationException) {
                                    throw cancel
                                } catch (_: Exception) {
                                    SoundprintNotificationCenter.error("Couldn't read the current song")
                                }
                            }
                            ActiveRadio(playing, song, busy, onFeedback = { begin(it, true) })
                            SoundprintMenuItem("Adjust station", SoundprintIcons.Settings2, enabled = !busy,
                                proKey = BUILDER_KEY.takeIf { playing.requiresPro }) {
                                edit(playing, true, pro)
                            }
                            SoundprintMenuItem("Save station", SoundprintIcons.Save, enabled = !busy) {
                                draft = playing
                                name = ""
                                page = RadioPage.SAVE
                            }
                            SoundprintMenuItem("Save queue as playlist", SoundprintIcons.ListMusic, enabled = !busy) {
                                name = ""
                                page = RadioPage.PLAYLIST
                            }
                        }
                        RadioHeading("Create your radio")
                        SoundprintMenuItem("Artist radio", SoundprintIcons.UserRound, enabled = !busy) {
                            edit(RadioStation(), false, false)
                        }
                        SoundprintMenuItem(BUILDER, SoundprintIcons.SlidersHorizontal, enabled = !busy, proKey = BUILDER_KEY) {
                            edit(RadioStation(), false, true)
                        }
                        if (saved.isNotEmpty()) RadioHeading("Saved stations")
                        saved.forEach { (label, station) ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Box(Modifier.weight(1f)) {
                                    SoundprintMenuItem(label, SoundprintIcons.Play, enabled = !busy,
                                        proKey = BUILDER_KEY.takeIf { station.requiresPro }) {
                                        begin(station)
                                    }
                                }
                                IconButton(onClick = { name = label; page = RadioPage.REMOVE }) {
                                    SoundprintIcon(SoundprintIcons.Trash2, "Remove $label", Modifier.size(17.dp))
                                }
                            }
                        }
                    }
                    RadioPage.SEEDS, RadioPage.ARTIST ->
                        RadioSeeds(library, revision, page == RadioPage.ARTIST, draft) { draft = it }
                    RadioPage.ATMOSPHERE -> RadioMoods(draft) { draft = it }
                    RadioPage.TUNE -> RadioTuning(draft, history) { draft = it }
                    RadioPage.SAVE, RadioPage.PLAYLIST -> {
                        OutlinedTextField(
                            value = name, onValueChange = { name = it.take(60) }, singleLine = true,
                            label = { Text(if (page == RadioPage.SAVE) "Station name" else "Playlist name") },
                            colors = soundprintOutlinedFieldColors(), modifier = Modifier.fillMaxWidth()
                        )
                        if (page == RadioPage.SAVE && name.trim() in saved) {
                            RadioCaption("Saving will replace the existing station with this name.")
                        }
                    }
                    RadioPage.REMOVE -> Unit
                }
            }
        )
    }
}

@Composable
private fun RadioHeading(text: String) {
    Text(text, Modifier.padding(top = 12.dp, bottom = 6.dp), fontWeight = FontWeight.SemiBold,
        fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurface)
}

@Composable
private fun RadioCaption(text: String) {
    Text(text, fontSize = 12.sp, lineHeight = 17.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

private fun Set<String>.flipped(value: String) = if (value in this) this - value else this + value

@Composable
private fun ActiveRadio(
    station: RadioStation, track: MusicTrack?, busy: Boolean, onFeedback: (RadioStation) -> Unit
) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp))
        .background(MaterialTheme.colorScheme.primaryContainer.copy(alpha = .42f)).padding(vertical = 6.dp)) {
        Row(Modifier.padding(horizontal = 14.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            if (track != null) {
                TrackArtwork(track.artworkUri, track.title, Modifier.size(48.dp).clip(RoundedCornerShape(10.dp)), seed = track.id)
                Spacer(Modifier.width(12.dp))
            }
            Column(Modifier.weight(1f)) {
                Text(track?.title ?: "Current station", maxLines = 1, overflow = TextOverflow.Ellipsis,
                    fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
                RadioCaption(listOfNotNull(track?.artist, radioDuration(station.minutes)).joinToString(" · "))
            }
        }
        if (track != null) {
            val artist = track.artist.trim().lowercase()
            val liked = track.id in station.likedIds
            val similar = track.id in station.similarIds
            val reduced = artist in station.reducedArtists
            SoundprintMenuItem(if (liked) "Unlike recommendation" else "Like recommendation",
                icon = if (liked) SoundprintIcons.Check else SoundprintIcons.Smile, enabled = !busy) {
                onFeedback(station.copy(likedIds = station.likedIds.flipped(track.id)))
            }
            SoundprintMenuItem(if (similar) "Undo more like this" else "More like this",
                icon = if (similar) SoundprintIcons.Check else SoundprintIcons.AudioLines, enabled = !busy) {
                onFeedback(station.copy(similarIds = station.similarIds.flipped(track.id)))
            }
            if (artist.isNotEmpty()) SoundprintMenuItem(
                if (reduced) "Undo less from this artist" else "Less from this artist",
                icon = if (reduced) SoundprintIcons.Check else SoundprintIcons.ArrowDown, enabled = !busy
            ) {
                onFeedback(station.copy(reducedArtists = station.reducedArtists.flipped(artist)))
            }
        }
    }
}

private enum class RadioSource(val label: String) {
    ARTIST("Artists"), SONG("Songs"), ALBUM("Albums"), GENRE("Genres"), PLAYLIST("Playlists");

    fun selected(s: RadioStation) = when (this) {
        ARTIST -> s.artists
        SONG -> s.trackIds
        ALBUM -> s.albums
        GENRE -> s.genres
        PLAYLIST -> s.playlistIds
    }

    fun applyTo(s: RadioStation, ids: Set<String>) = when (this) {
        ARTIST -> s.copy(artists = ids)
        SONG -> s.copy(trackIds = ids)
        ALBUM -> s.copy(albums = ids)
        GENRE -> s.copy(genres = ids)
        PLAYLIST -> s.copy(playlistIds = ids)
    }
}

private fun RadioStation.summary(): String {
    val count = RadioSource.entries.sumOf { it.selected(this).size }
    return if (count == 1) "1 selection" else "$count selections"
}

private data class RadioChoice(val id: String, val title: String, val detail: String = "")

private fun radioChoices(library: MusicLibraryManager, source: RadioSource, cutoff: Int): List<RadioChoice> {
    val tracks = library.allSongs().filter {
        it.isAvailable && it.uri.isNotBlank() && !isShortTrack(it.durationMs, cutoff)
    }
    if (source == RadioSource.PLAYLIST) {
        val playable = tracks.mapTo(hashSetOf<String>()) { it.id }
        return library.playlists().mapNotNull { playlist ->
            val count = playlist.trackIds.count { it in playable }
            if (count == 0) null else RadioChoice(playlist.id, playlist.name, if (count == 1) "1 song" else "$count songs")
        }
    }
    if (source == RadioSource.SONG) return tracks.map { RadioChoice(it.id, it.title, "${it.artist} · ${it.album}") }
    return tracks.asSequence().map {
        when (source) {
            RadioSource.ARTIST -> it.artist
            RadioSource.ALBUM -> it.album
            RadioSource.GENRE -> it.genre
            else -> error("Unexpected radio source")
        }.trim()
    }.filter { it.isNotEmpty() }.distinctBy { it.lowercase() }.sortedWith(String.CASE_INSENSITIVE_ORDER)
        .map { RadioChoice(it, it) }.toList()
}

@Composable
private fun RadioSeeds(
    library: MusicLibraryManager, revision: Int, basic: Boolean, station: RadioStation, update: (RadioStation) -> Unit
) {
    val context = LocalContext.current
    var source by remember { mutableStateOf(RadioSource.ARTIST) }
    var query by remember(source) { mutableStateOf("") }
    var search by remember { mutableStateOf(false) }
    var retry by remember { mutableIntStateOf(0) }
    var failed by remember(source, retry) { mutableStateOf(false) }
    var choices by remember(source, revision, retry) { mutableStateOf<List<RadioChoice>?>(null) }
    LaunchedEffect(source, revision, retry) {
        failed = false
        try {
            val category = source
            choices = withContext(Dispatchers.IO) {
                radioChoices(library, category, SoundprintImportPreferences.playbackCutoffSeconds(context))
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            failed = true
            SoundprintNotificationCenter.error("Couldn't load radio choices")
        }
    }
    val all = choices
    val term = query.trim()
    val selected = source.selected(station)
    var matches by remember(all, term) { mutableStateOf<List<RadioChoice>?>(null) }
    LaunchedEffect(all, term) {
        if (all == null || term.isBlank()) return@LaunchedEffect
        delay(140)
        matches = withContext(Dispatchers.Default) {
            all.filter { soundprintSearchMatches(term, it.title, it.detail) }.sortedBy {
                when {
                    it.title.equals(term, true) -> 0
                    it.title.startsWith(term, true) -> 1
                    else -> 2
                }
            }
        }
    }
    val visible = if (term.isEmpty()) all else matches
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (basic) Text("Artists", fontWeight = FontWeight.SemiBold) else {
            RadioChoiceMenu("Source", source, RadioSource.entries,
                { "${it.label} · ${it.selected(station).size}" }) { source = it }
        }
        Spacer(Modifier.weight(1f))
        IconButton(onClick = { search = !search; query = "" }) {
            SoundprintIcon(if (search) SoundprintIcons.X else SoundprintIcons.Search,
                if (search) "Close search" else "Search ${source.label}", Modifier.size(18.dp))
        }
    }
    if (search) SoundprintSearchField(query, { query = it }, "Search ${source.label.lowercase()}", compact = true)
    when {
        failed -> TextButton(onClick = { retry++ }) { Text("Try again") }
        visible == null -> androidx.compose.material3.CircularProgressIndicator(Modifier.padding(12.dp).size(22.dp))
        visible.isEmpty() -> RadioCaption(when {
            term.isNotEmpty() -> "No matches. Try a different search."
            source == RadioSource.PLAYLIST -> "Create a playlist with songs to use it here."
            else -> "No ${source.label.lowercase()} available in your library."
        })
        else -> key(source, term) {
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 292.dp).containVerticalScroll()) {
                items(visible, key = { it.id }) { item ->
                    val checked = item.id in selected
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 48.dp)
                            .toggleable(checked, role = if (basic) Role.RadioButton else Role.Checkbox) {
                                val ids = if (basic) setOf(item.id) else selected.flipped(item.id)
                                update(source.applyTo(station, ids))
                            }.padding(horizontal = 6.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(item.title, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                color = if (checked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
                            if (item.detail.isNotBlank()) Text(item.detail, fontSize = 11.sp, maxLines = 1,
                                overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (checked) SoundprintIcon(SoundprintIcons.Check, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
                    }
                }
            }
        }
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(if (basic) (station.artists.firstOrNull() ?: "Choose an artist") else station.summary(),
            Modifier.weight(1f), fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (station.hasSeeds) TextButton(onClick = {
            update(RadioSource.entries.fold(station) { s, category -> category.applyTo(s, emptySet()) })
        }) { Text("Clear all") }
    }
}

@Composable
private fun <T> RadioChoiceMenu(
    title: String, selected: T, options: List<T>, label: (T) -> String, choose: (T) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        TextButton(onClick = { expanded = true }) {
            Text(label(selected), fontSize = 12.sp)
            SoundprintDropdownArrow(expanded, Modifier.padding(start = 6.dp), description = title)
        }
        SoundprintDropdownMenu(expanded, { expanded = false }, width = 200.dp) {
            options.forEach { option ->
                SoundprintMenuItem(label(option), icon = if (option == selected) SoundprintIcons.Check else null) {
                    choose(option)
                    expanded = false
                }
            }
        }
    }
}

@Composable
private fun RadioMoods(station: RadioStation, update: (RadioStation) -> Unit) {
    RadioCaption("Choose any moods, then adjust how strongly each shapes your station. Only analysed or corrected songs have mood matches.")
    val weights = station.moods
    discoverMainMoods.chunked(3).forEach { group ->
        Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            group.forEach { mood ->
                SoundprintMoodTile(mood.title, discoverChoiceIcon(mood.id), mood.id in weights, {
                    update(station.copy(moods = if (mood.id in weights) weights - mood.id else weights + (mood.id to .5f)))
                }, Modifier.weight(1f))
            }
        }
    }
    discoverMainMoods.forEach { mood ->
        val intensity = weights[mood.id] ?: return@forEach
        RadioHeading("${mood.title} · ${(intensity * 100).roundToInt()}%")
        Slider(intensity, { update(station.copy(moods = weights + (mood.id to it))) },
            Modifier.semantics { contentDescription = "${mood.title} intensity" }, valueRange = .1f..1f, steps = 8)
    }
}

private fun radioDuration(minutes: Int) = when (minutes) {
    0 -> "Continuous"
    60 -> "1 hour"
    120 -> "2 hours"
    else -> "$minutes min"
}

@Composable
private fun RadioTuning(s: RadioStation, history: Boolean, update: (RadioStation) -> Unit) {
    if (history) {
        RadioScale("Familiarity", "Favourites", "Forgotten gems", s.familiarity) { update(s.copy(familiarity = it)) }
    } else {
        RadioCaption("Turn on Listening history in Settings to tune familiarity and exclude recent plays.")
    }
    RadioScale("Variety", "Similar", "Adventurous", s.variety) { update(s.copy(variety = it)) }
    RadioScale("Energy", "Low", "High", s.energy) { update(s.copy(energy = it)) }
    RadioCaption("Energy is estimated from available Discover mood profiles.")
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("Artist repetition", Modifier.weight(1f), fontSize = 13.sp)
        RadioChoiceMenu("Artist repetition", s.repetition, RadioRepetition.entries,
            { it.name.lowercase().replaceFirstChar { c -> c.uppercase() } }) { update(s.copy(repetition = it)) }
    }
    if (history) Row(verticalAlignment = Alignment.CenterVertically) {
        Text("Exclude last 24 hours", Modifier.weight(1f), fontSize = 13.sp)
        SoundprintSwitch(s.excludeRecent, { update(s.copy(excludeRecent = it)) },
            Modifier.semantics { contentDescription = "Exclude songs played in the last 24 hours" })
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("Duration", Modifier.weight(1f), fontSize = 13.sp)
        RadioChoiceMenu("Duration", s.minutes, listOf(30, 60, 120, 0), ::radioDuration) { update(s.copy(minutes = it)) }
    }
    RadioCaption("Timed stations finish the last song and may end early if matches run out.")
}

@Composable
private fun RadioScale(title: String, left: String, right: String, value: Float, update: (Float) -> Unit) {
    RadioHeading(title)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        RadioCaption(left)
        RadioCaption(right)
    }
    Slider(value, update, Modifier.semantics { contentDescription = "$title, $left to $right" }, steps = 9)
}
