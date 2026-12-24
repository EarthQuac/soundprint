package digital.anchorstudio.soundprint

import android.text.format.DateUtils

import androidx.activity.compose.BackHandler
import androidx.compose.ui.res.painterResource
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import androidx.compose.material3.Checkbox
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

private data class PlaylistPageData(
    val tracks: List<MusicTrack> = emptyList(),
    val playlists: List<ManagedPlaylist> = emptyList(),
    val smartPlaylists: List<NativeSmartPlaylist> = emptyList(),
    val smartResults: Map<String, List<MusicTrack>> = emptyMap(),
    val liked: List<MusicTrack> = emptyList(),
    val recent: List<MusicTrack> = emptyList(),
    val added: List<MusicTrack> = emptyList()
)

private data class PlaylistMixItem(val id: String, val title: String, val tracks: List<MusicTrack>, val icon: Int)

private val smartOperators = listOf(
    SmartOperator.EQ to "is",
    SmartOperator.NEQ to "is not",
    SmartOperator.CONTAINS to "contains",
    SmartOperator.NOT_CONTAINS to "doesn't contain",
    SmartOperator.GT to "greater than",
    SmartOperator.GTE to "at least",
    SmartOperator.LT to "less than",
    SmartOperator.LTE to "at most"
)

private val smartFields = listOf(
    SmartField.PLAY_COUNT to ("Play count" to "number"),
    SmartField.LAST_PLAYED_DAYS_AGO to ("Last played (days ago)" to "number"),
    SmartField.NEVER_PLAYED to ("Never played" to "boolean"),
    SmartField.SKIP_COUNT to ("Skip count" to "number"),
    SmartField.USUAL_HOUR to ("Usual listening hour" to "number"),
    SmartField.DATE_ADDED to ("Date added (days ago)" to "number"),
    SmartField.GENRE to ("Genre" to "text"),
    SmartField.ARTIST to ("Artist" to "text"),
    SmartField.ALBUM to ("Album" to "text"),
    SmartField.FOLDER to ("Folder" to "text"),
    SmartField.YEAR to ("Year" to "number"),
    SmartField.DURATION to ("Duration (seconds)" to "number"),
    SmartField.FAVORITE to ("Favorite" to "boolean"),
    SmartField.HAS_LYRICS to ("Has lyrics" to "boolean"),
    SmartField.MOOD_LABEL to ("Mood" to "text"),
    SmartField.ENERGY to ("Energy (0–100)" to "number"),
    SmartField.TEMPO to ("Tempo (BPM)" to "number")
)

internal val smartPlaylistMoodOptions: List<Pair<String, String>> =
    SoundprintMood.entries.map { it.id to it.title }

private fun smartFieldLabel(field: SmartField) = smartFields.first { it.first == field }.second.first
private fun smartFieldType(field: SmartField) = smartFields.first { it.first == field }.second.second
private fun operatorLabel(operator: SmartOperator) = smartOperators.first { it.first == operator }.second
private fun freshSmartPlaylist() = NativeSmartPlaylist(
    name = "New smart playlist",
    groups = listOf(SmartConditionGroup(conditions = listOf(SmartCondition(field = SmartField.GENRE, operator = SmartOperator.CONTAINS, value = ""))))
)
private fun freshCondition() = SmartCondition(field = SmartField.GENRE, operator = SmartOperator.CONTAINS, value = "")
private fun freshGroup() = SmartConditionGroup(conditions = listOf(freshCondition()))

@Composable
fun SoundprintPlaylistsScreen(
    libraryManager: MusicLibraryManager,
    playback: SoundprintPlaybackConnection,
    clapScanner: ClapLibraryScanner,
    selectedPlaylistId: String? = null,
    onSelectedPlaylistIdChange: (String?) -> Unit = {},
    selectedSmartId: String? = null,
    onSelectedSmartIdChange: (String?) -> Unit = {},
    selectedSmartIntelligence: Boolean = false,
    onSelectedSmartIntelligenceChange: (Boolean) -> Unit = {}
) {
    val proAccess = LocalSoundprintProUiAccess.current
    val context = androidx.compose.ui.platform.LocalContext.current
    val scan by clapScanner.state.collectAsState()
    var refreshVersion by remember { mutableIntStateOf(0) }
    DisposableEffect(context) {
        val prefs = SoundprintListeningPreferences.preferences(context)
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key in setOf(
                    SoundprintListeningPreferences.KEY_HISTORY_ENABLED,
                    SoundprintListeningPreferences.KEY_PLAYLIST_RECOMMENDATIONS_ENABLED,
                    SoundprintListeningPreferences.KEY_AUTOMATIC_PLAYLISTS_ENABLED
                )
            ) refreshVersion++
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    var data by remember { mutableStateOf<PlaylistPageData?>(null) }
    var query by remember { mutableStateOf("") }
    var createPlaylistOpen by remember { mutableStateOf(false) }
    var confirmCreatePlaylist by remember { mutableStateOf(false) }
    var playlistName by remember { mutableStateOf("") }
    var newPlaylistStyle by remember { mutableStateOf("custom") }
    var deletePlaylistId by remember { mutableStateOf<String?>(null) }
    var deleteSmartPlaylistId by remember { mutableStateOf<String?>(null) }
    val playlistPresetStore = remember(context) { PlaylistPlaybackPresetStore(context) }
    var editorOpen by remember { mutableStateOf(false) }
    var editingId by remember { mutableStateOf<String?>(null) }
    var confirmSaveSmartPlaylist by remember { mutableStateOf(false) }
    var draft by remember { mutableStateOf(freshSmartPlaylist()) }

    // Both ordinary and smart detail destinations are owned by MainActivity, so they
    // survive Now Playing replacing this tab and are restored when the player closes.
    BackHandler(enabled = selectedPlaylistId != null || selectedSmartId != null) {
        if (selectedPlaylistId != null) onSelectedPlaylistIdChange(null)
        else {
            onSelectedSmartIdChange(null)
            onSelectedSmartIntelligenceChange(false)
        }
    }

    LaunchedEffect(SoundprintProGate.isResolved, SoundprintProGate.hasPro) {
        if (!SoundprintProGate.isResolved || !SoundprintProGate.hasPro) {
            editorOpen = false
            onSelectedSmartIdChange(null)
            onSelectedSmartIntelligenceChange(false)
        }
    }

    LaunchedEffect(Unit) { clapScanner.refreshSummary() }
    LaunchedEffect(scan.running, scan.failed, scan.moodRevision, refreshVersion) {
        kotlinx.coroutines.delay(1200L)
        data = withContext(Dispatchers.IO) {
            val tracks = libraryManager.allSongs()
            val smart = libraryManager.smartPlaylists()
            val smartContext = libraryManager.smartPlaylistContext(tracks)
            val results = libraryManager.evaluateSmartPlaylists(smartContext)
            val historyEnabled = SoundprintListeningPreferences.historyEnabled(context)
            val recent = if (historyEnabled) {
                libraryManager.listeningHistory(500).mapNotNull { it.second }.distinctBy { it.id }.take(30)
            } else emptyList()
            PlaylistPageData(
                tracks = tracks,
                playlists = libraryManager.playlists(),
                smartPlaylists = smart,
                smartResults = results,
                liked = tracks.filter { it.isFavorite },
                recent = recent,
                added = tracks.sortedByDescending { it.addedAt }.take(20)
            )
        }
    }

    val current = data
    val openPlaylistId = selectedPlaylistId
    if (openPlaylistId != null) {
        PlaylistDetailNative(
            playlistId = openPlaylistId,
            libraryManager = libraryManager,
            playback = playback,
            onBack = { onSelectedPlaylistIdChange(null) },
            onChanged = { refreshVersion++ }
        )
        return
    }
    val openSmartId = selectedSmartId
    if (openSmartId != null) {
        SmartPlaylistDetailNative(
            smartId = openSmartId,
            libraryManager = libraryManager,
            playback = playback,
            clapScanner = clapScanner,
            onBack = {
                onSelectedSmartIdChange(null)
                onSelectedSmartIntelligenceChange(false)
            },
            refreshVersion = refreshVersion,
            showIntelligenceOnOpen = selectedSmartIntelligence,
            onEditRules = {
                val rule = libraryManager.smartPlaylists().firstOrNull { it.id == openSmartId }
                if (rule != null && !rule.preset) {
                    editingId = rule.id
                    draft = rule.copy(groups = rule.groups.map { it.copy(conditions = it.conditions.toList()) })
                    editorOpen = true
                }
            },
            onDelete = { deleteSmartPlaylistId = openSmartId }
        )
        return
    }

    val playlists = current?.playlists.orEmpty()
    val searchTerm = query.trim()
    val filtered = playlists.filter { soundprintSearchMatches(searchTerm, it.name) }
    val matchingSongs = if (searchTerm.isBlank()) emptyList() else current?.tracks.orEmpty()
        .filter { soundprintSearchMatches(searchTerm, it.title, it.artist) }
    val matchingSmartPlaylists = if (searchTerm.isBlank()) emptyList() else current?.smartPlaylists.orEmpty()
        .filter { soundprintSearchMatches(searchTerm, it.name) }
    val showPlaylistRecommendations = SoundprintListeningPreferences.playlistRecommendationsEnabled(androidx.compose.ui.platform.LocalContext.current)
    val mixes = current?.let {
        listOf(
            PlaylistMixItem("liked", "Liked Songs", it.liked, SoundprintIcons.Heart),
            PlaylistMixItem("recent", "Recently Played", it.recent, SoundprintIcons.Clock),
            PlaylistMixItem("added", "Recently Added", it.added, SoundprintIcons.ListMusic)
        )
    }.orEmpty()
    val matchingMixes = if (searchTerm.isBlank()) emptyList() else mixes
        .filter { soundprintSearchMatches(searchTerm, it.title) }

    Column(Modifier.fillMaxSize()) {
        PlaylistPageHeader(
            title = "Playlists",
            subtitle = "${playlists.size} ${if (playlists.size == 1) "playlist" else "playlists"}",
            action = { createPlaylistOpen = true }
        )
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(top = 14.dp, bottom = if (LocalSoundprintDarkTheme.current) 26.dp else 54.dp),
            verticalArrangement = Arrangement.spacedBy(22.dp)
        ) {
            SoundprintSearchField(query, { query = it }, "Search any song or playlist", compact = true)
            if (searchTerm.isBlank() && showPlaylistRecommendations) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("SMART MIXES", fontSize = 11.sp, letterSpacing = 1.4.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    mixes.forEach { mix ->
                        Row(
                            Modifier.fillMaxWidth()
                                .then(if (LocalSoundprintDarkTheme.current) Modifier else Modifier.shadow(4.dp, RoundedCornerShape(16.dp), ambientColor = LocalSoundprintThemeTokens.current.shadow, spotColor = LocalSoundprintThemeTokens.current.shadow))
                                .clip(RoundedCornerShape(16.dp)).background(LocalSoundprintThemeTokens.current.card)
                                .then(if (LocalSoundprintDarkTheme.current) Modifier else Modifier.border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.62f), RoundedCornerShape(16.dp)))
                                .clickable { onSelectedSmartIdChange(mix.id) }.padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(Modifier.size(40.dp).clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)), contentAlignment = Alignment.Center) {
                                SoundprintIcon(mix.icon, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                            }
                            Column(Modifier.weight(1f).padding(start = 11.dp)) {
                                Text(mix.title, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
                                Text("${mix.tracks.size} songs", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            SoundprintIcon(SoundprintIcons.ChevronRight, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(17.dp))
                        }
                    }
                }
            }
            if (searchTerm.isBlank()) {
                val proUi = LocalSoundprintProUiAccess.current
                val hasPro = proUi.entitled
                val darkTheme = LocalSoundprintDarkTheme.current
                ProFeatureGate(Modifier.fillMaxWidth(), featureKey = "smart_playlists") {
                Box(Modifier.fillMaxWidth()) {
                    Column(
                        Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Column(Modifier.weight(1f, fill = true)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Text(
                                        "Smart playlists",
                                        modifier = Modifier.weight(1f, fill = true),
                                        fontSize = 16.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        maxLines = 1,
                                        softWrap = false,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    ProFeatureBadge()
                                }
                                Text(
                                    if (SoundprintListeningPreferences.automaticPlaylistsEnabled(androidx.compose.ui.platform.LocalContext.current)) "Auto-updating" else "Paused in Settings · rules saved",
                                    fontSize = 10.sp,
                                    lineHeight = 13.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Button(
                                onClick = { if (SoundprintProGate.require("Smart playlists")) { editingId = null; draft = freshSmartPlaylist(); editorOpen = true } },
                                modifier = Modifier.height(36.dp),
                                shape = CircleShape,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = MaterialTheme.colorScheme.primary,
                                    contentColor = MaterialTheme.colorScheme.onPrimary
                                ),
                                contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 14.dp, vertical = 0.dp)
                            ) {
                                if (hasPro) SoundprintIcon(SoundprintIcons.Plus, null, modifier = Modifier.size(14.dp)) else ProFeatureBadge()
                                Spacer(Modifier.width(4.dp))
                                Text("New smart playlist", fontSize = 12.sp, maxLines = 1, softWrap = false)
                            }
                        }
                        current?.smartPlaylists.orEmpty().forEach { rule ->
                            val count = current?.smartResults?.get(rule.id)?.size ?: 0
                            var ruleMenuExpanded by remember(rule.id) { mutableStateOf(false) }
                            Row(
                                Modifier.fillMaxWidth()
                                    .then(if (darkTheme) Modifier else Modifier.shadow(3.dp, RoundedCornerShape(18.dp), ambientColor = LocalSoundprintThemeTokens.current.shadow, spotColor = LocalSoundprintThemeTokens.current.shadow))
                                    .clip(RoundedCornerShape(18.dp))
                                    .background(LocalSoundprintThemeTokens.current.card)
                                    .then(
                                        if (darkTheme) Modifier else Modifier.border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.5f), RoundedCornerShape(18.dp))
                                    )
                                    .padding(start = 13.dp, end = 7.dp, top = 13.dp, bottom = 13.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(Modifier.weight(1f).clip(RoundedCornerShape(12.dp)).clickable { onSelectedSmartIdChange(rule.id) }, verticalAlignment = Alignment.CenterVertically) {
                                    Box(Modifier.size(42.dp).clip(RoundedCornerShape(13.dp)).background(MaterialTheme.colorScheme.primary.copy(alpha = 0.10f)), contentAlignment = Alignment.Center) {
                                        SoundprintIcon(SoundprintIcons.ListMusic, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                                    }
                                    Column(Modifier.weight(1f).padding(start = 12.dp, end = 8.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                        Text(rule.name, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text("$count songs", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                }
                                ProFeatureBadge()
                                if (rule.preset) {
                                    Text("PRESET", fontSize = 9.sp, letterSpacing = 0.7.sp, fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.clip(RoundedCornerShape(8.dp)).background(MaterialTheme.colorScheme.primary.copy(alpha = 0.10f)).padding(horizontal = 9.dp, vertical = 6.dp))
                                }
                                Box {
                                    Box(Modifier.size(42.dp).clip(CircleShape).clickable { ruleMenuExpanded = true }, contentAlignment = Alignment.Center) {
                                        SoundprintIcon(SoundprintIcons.EllipsisVertical, "More options for ${rule.name}", tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(20.dp))
                                    }
                                    SoundprintDropdownMenu(
                                        expanded = ruleMenuExpanded,
                                        onDismissRequest = { ruleMenuExpanded = false },
                                        width = 238.dp
                                    ) {
                                        SoundprintMenuItem("Open playlist", SoundprintIcons.FolderOpen) {
                                            ruleMenuExpanded = false
                                            onSelectedSmartIdChange(rule.id)
                                            onSelectedSmartIntelligenceChange(false)
                                        }
                                        if (!rule.preset) {
                                            SoundprintMenuItem("Add more songs", SoundprintIcons.Plus) {
                                                ruleMenuExpanded = false
                                                editingId = rule.id
                                                draft = rule.copy(groups = rule.groups.map { it.copy(conditions = it.conditions.toList()) })
                                                editorOpen = true
                                            }
                                            SoundprintMenuItem("Duplicate playlist", SoundprintIcons.Copy) {
                                                ruleMenuExpanded = false
                                                val copy = rule.copy(
                                                    id = UUID.randomUUID().toString(),
                                                    name = "${rule.name} copy",
                                                    preset = false,
                                                    groups = rule.groups.map { group -> group.copy(id = UUID.randomUUID().toString(), conditions = group.conditions.map { it.copy(id = UUID.randomUUID().toString()) }) }
                                                )
                                                draft = copy
                                                editingId = null
                                                confirmSaveSmartPlaylist = true
                                            }
                                        }
                                        SoundprintMenuItem("Playlist Intelligence", SoundprintIcons.SlidersHorizontal, proKey = "playlist_intelligence_menu") {
                                            ruleMenuExpanded = false
                                            onSelectedSmartIdChange(rule.id)
                                            onSelectedSmartIntelligenceChange(true)
                                        }
                                        if (!rule.preset) {
                                            SoundprintMenuDivider()
                                            SoundprintMenuItem("Delete playlist", SoundprintIcons.Trash2, destructive = true) {
                                                ruleMenuExpanded = false
                                                deleteSmartPlaylistId = rule.id
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                }
            }
            if (current == null) {
                Text("Loading your playlists…", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else if (searchTerm.isNotBlank()) {
                val hasPro = proAccess.entitled
                if (filtered.isEmpty() && matchingSongs.isEmpty() && matchingMixes.isEmpty() && matchingSmartPlaylists.isEmpty()) {
                    Text(
                        "No songs or playlists match this search.",
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
                            .background(MaterialTheme.colorScheme.surface).padding(20.dp)
                    )
                } else {
                    Column(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
                            .background(MaterialTheme.colorScheme.surface).padding(9.dp),
                        verticalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        filtered.forEach { playlist ->
                            Row(
                                Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                                    .clickable { onSelectedPlaylistIdChange(playlist.id) }
                                    .padding(horizontal = 5.dp, vertical = 9.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                NativeArtwork(
                                    playlist.trackIds.firstNotNullOfOrNull { id -> current?.tracks?.firstOrNull { it.id == id }?.artworkUri },
                                    playlist.id,
                                    Modifier.size(42.dp),
                                    9
                                )
                                Column(Modifier.weight(1f).padding(start = 10.dp)) {
                                    Text(playlist.name, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text("${playlist.trackIds.size} songs · Playlist", fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                SoundprintIcon(SoundprintIcons.ChevronRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(16.dp))
                            }
                        }
                        matchingSongs.forEach { track ->
                            NativeTrackRow(
                                track = track,
                                onClick = {
                                    val index = current?.tracks.orEmpty().indexOfFirst { it.id == track.id }
                                    if (index >= 0) playback.playTracks(current?.tracks.orEmpty(), index, openNowPlayingIfSameTrackIsPlaying = true)
                                }
                            )
                        }
                        matchingMixes.forEach { mix ->
                            Row(
                                Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                                    .clickable { onSelectedSmartIdChange(mix.id) }
                                    .padding(horizontal = 8.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(Modifier.size(40.dp).clip(RoundedCornerShape(11.dp)).background(MaterialTheme.colorScheme.primary.copy(alpha = 0.10f)), contentAlignment = Alignment.Center) {
                                    SoundprintIcon(mix.icon, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(19.dp))
                                }
                                Column(Modifier.weight(1f).padding(start = 10.dp)) {
                                    Text(mix.title, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
                                    Text("${mix.tracks.size} songs · Smart mix", fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                SoundprintIcon(SoundprintIcons.ChevronRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(16.dp))
                            }
                        }
                        if (matchingSmartPlaylists.isNotEmpty()) {
                            HorizontalDivider(Modifier.padding(vertical = 5.dp), color = MaterialTheme.colorScheme.outline.copy(alpha = 0.22f))
                            Text(
                                "SMART PLAYLISTS",
                                Modifier.padding(start = 8.dp, top = 3.dp, bottom = 2.dp),
                                fontSize = 10.sp,
                                letterSpacing = 1.1.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            matchingSmartPlaylists.forEach { smart ->
                                ProFeatureGate(Modifier.fillMaxWidth(), featureKey = "smart_playlist_search") {
                                    Row(
                                        Modifier.fillMaxWidth()
                                            .clip(RoundedCornerShape(12.dp))
                                            .clickable { if (hasPro) onSelectedSmartIdChange(smart.id) else proAccess.onOpenPro() }
                                            .padding(horizontal = 8.dp, vertical = 10.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Box(
                                            Modifier.size(40.dp).clip(RoundedCornerShape(11.dp))
                                                .background(MaterialTheme.colorScheme.surfaceVariant),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            SoundprintIcon(SoundprintIcons.ListMusic, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(19.dp))
                                        }
                                        Column(Modifier.weight(1f).padding(start = 10.dp)) {
                                            Text(smart.name, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                            Text("${current?.smartResults?.get(smart.id)?.size ?: 0} songs · Smart playlist", fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        }
                                        ProFeatureBadge()
                                        SoundprintIcon(SoundprintIcons.ChevronRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(16.dp))
                                    }
                                }
                            }
                        }
                    }
                }
            } else {
                if (searchTerm.isBlank()) {
                    Text("YOUR PLAYLISTS", fontSize = 11.sp, letterSpacing = 1.4.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (filtered.isEmpty()) {
                    Text("No playlists yet", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(MaterialTheme.colorScheme.surface).padding(20.dp))
                    Text("Your playlists live here. Create one to collect songs and give it its own sound profile.", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        filtered.forEach { playlist ->
                            val cover = playlist.trackIds.firstNotNullOfOrNull { id -> current?.tracks?.firstOrNull { it.id == id }?.artworkUri }
                            var menuExpanded by remember(playlist.id) { mutableStateOf(false) }
                            Row(
                                Modifier.fillMaxWidth()
                                    .then(
                                        if (LocalSoundprintDarkTheme.current) Modifier
                                        else Modifier.shadow(
                                            3.dp,
                                            RoundedCornerShape(18.dp),
                                            ambientColor = LocalSoundprintThemeTokens.current.shadow,
                                            spotColor = LocalSoundprintThemeTokens.current.shadow
                                        )
                                    )
                                    .clip(RoundedCornerShape(18.dp))
                                    .background(LocalSoundprintThemeTokens.current.card)
                                    .then(
                                        if (LocalSoundprintDarkTheme.current) Modifier
                                        else Modifier.border(
                                            1.dp,
                                            MaterialTheme.colorScheme.outline.copy(alpha = 0.5f),
                                            RoundedCornerShape(18.dp)
                                        )
                                    )
                                    .padding(start = 13.dp, end = 7.dp, top = 13.dp, bottom = 13.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(
                                    Modifier.weight(1f).clip(RoundedCornerShape(12.dp))
                                        .clickable { onSelectedPlaylistIdChange(playlist.id) },
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Box(
                                        Modifier.size(42.dp).clip(RoundedCornerShape(13.dp))
                                            .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.10f)),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        SoundprintIcon(
                                            SoundprintIcons.ListMusic,
                                            null,
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(20.dp)
                                        )
                                    }
                                    Column(
                                        Modifier.weight(1f).padding(start = 12.dp, end = 8.dp),
                                        verticalArrangement = Arrangement.spacedBy(3.dp)
                                    ) {
                                        Text(
                                            playlist.name,
                                            fontSize = 14.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = MaterialTheme.colorScheme.onSurface,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            "${playlist.trackIds.size} songs",
                                            fontSize = 11.sp,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                                Box {
                                    Box(
                                        Modifier.size(42.dp).clip(CircleShape)
                                            .clickable { menuExpanded = true },
                                        contentAlignment = Alignment.Center
                                    ) {
                                        SoundprintIcon(
                                            SoundprintIcons.EllipsisVertical,
                                            "More options for ${playlist.name}",
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.size(20.dp)
                                        )
                                    }
                                    SoundprintDropdownMenu(
                                        expanded = menuExpanded,
                                        onDismissRequest = { menuExpanded = false },
                                        width = 238.dp
                                    ) {
                                        SoundprintMenuItem("Open playlist", SoundprintIcons.FolderOpen) {
                                            menuExpanded = false
                                            onSelectedPlaylistIdChange(playlist.id)
                                        }
                                        SoundprintMenuItem("Delete playlist", SoundprintIcons.Trash2, destructive = true) {
                                            menuExpanded = false
                                            deletePlaylistId = playlist.id
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (createPlaylistOpen) {
        SoundprintAlertTab(
            context = SoundprintTabContext.PLAYLIST,
            onDismissRequest = { createPlaylistOpen = false },
            title = { Text("Create playlist") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedTextField(value = playlistName, onValueChange = { playlistName = it }, modifier = Modifier.fillMaxWidth(), singleLine = true, label = { Text("Playlist name") }, placeholder = { Text("e.g. Gym rotation") }, colors = soundprintOutlinedFieldColors())
                    Text("PLAYBACK STYLE", fontSize = 10.sp, letterSpacing = 1.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    NativeChoice(newPlaylistStyle, listOf("custom" to "No preset", "workout" to "Workout · Bass + energy", "party" to "Party · High energy", "chill" to "Chill · Smooth", "focus" to "Focus · Consistent level", "night-drive" to "Night drive", "sleep" to "Sleep · Gentle"), paidPresets = true) { style -> if (style == "custom" || proAccess.entitled) newPlaylistStyle = style else proAccess.onOpenPro() }
                    Text("You can change or disable Playlist Intelligence at any time from the playlist.", fontSize = 10.sp, lineHeight = 15.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            },
            confirmButton = {
                TextButton(enabled = playlistName.isNotBlank(), onClick = {
                    createPlaylistOpen = false
                    confirmCreatePlaylist = true
                }) { Text("Create playlist") }
            },
            dismissButton = { TextButton(onClick = { createPlaylistOpen = false }) { Text("Cancel") } }
        )
    }
    if (confirmCreatePlaylist) SoundprintConfirmationDialog(
        action = SoundprintConfirmationAction.CREATE_PLAYLIST,
        itemName = playlistName.trim(),
        context = SoundprintTabContext.PLAYLIST,
        onDismiss = { confirmCreatePlaylist = false },
        onConfirm = {
            val createdId = libraryManager.createPlaylist(playlistName.trim())
            if (newPlaylistStyle != "custom" && proAccess.entitled) playlistPresetStore.set(createdId, playlistPresetForStyle(newPlaylistStyle))
            playlistName = ""
            newPlaylistStyle = "custom"
            confirmCreatePlaylist = false
            refreshVersion++
            SoundprintNotificationCenter.successWithAction("Playlist created", "Undo") {
                runCatching {
                    playlistPresetStore.delete(createdId)
                    libraryManager.deletePlaylist(createdId)
                }.onSuccess { refreshVersion++; SoundprintNotificationCenter.success("Playlist creation undone") }
                    .onFailure { SoundprintNotificationCenter.error("Undo failed", it.message ?: "Could not remove the playlist.") }
            }
        }
    )
    deletePlaylistId?.let { id ->
        val target = playlists.firstOrNull { it.id == id }
        SoundprintConfirmationDialog(
            action = SoundprintConfirmationAction.DELETE_PLAYLIST,
            itemName = target?.name,
            context = SoundprintTabContext.PLAYLIST,
            onDismiss = { deletePlaylistId = null },
            onConfirm = {
                val playlistToRestore = libraryManager.playlists().firstOrNull { it.id == id } ?: run {
                    SoundprintNotificationCenter.error("Could not delete playlist", "This playlist is no longer available.")
                    return@SoundprintConfirmationDialog
                }
                val previousPreset = playlistPresetStore.get(id)
                playlistPresetStore.delete(id)
                libraryManager.deletePlaylist(id)
                deletePlaylistId = null
                refreshVersion++
                SoundprintNotificationCenter.successWithAction("Playlist deleted", "Undo") {
                    runCatching {
                        libraryManager.restorePlaylist(playlistToRestore)
                        if (previousPreset != null) playlistPresetStore.set(id, previousPreset)
                    }.onSuccess { refreshVersion++; SoundprintNotificationCenter.success("Playlist restored") }
                        .onFailure { SoundprintNotificationCenter.error("Undo failed", it.message ?: "Could not restore the playlist.") }
                }
            }
        )
    }
    deleteSmartPlaylistId?.let { id ->
        val target = current?.smartPlaylists?.firstOrNull { it.id == id }
        SoundprintConfirmationDialog(
            action = SoundprintConfirmationAction.DELETE_SMART_PLAYLIST,
            itemName = target?.name,
            context = SoundprintTabContext.PLAYLIST,
            onDismiss = { deleteSmartPlaylistId = null },
            onConfirm = {
                val smartPlaylistToRestore = libraryManager.smartPlaylists().firstOrNull { it.id == id } ?: run {
                    SoundprintNotificationCenter.error("Could not delete smart playlist", "This smart playlist is no longer available.")
                    return@SoundprintConfirmationDialog
                }
                val previousPreset = playlistPresetStore.get(id)
                playlistPresetStore.delete(id)
                libraryManager.deleteSmartPlaylist(id)
                deleteSmartPlaylistId = null
                refreshVersion++
                SoundprintNotificationCenter.successWithAction("Smart playlist deleted", "Undo") {
                    runCatching {
                        libraryManager.saveSmartPlaylist(smartPlaylistToRestore)
                        if (previousPreset != null) playlistPresetStore.set(id, previousPreset)
                    }.onSuccess { refreshVersion++; SoundprintNotificationCenter.success("Smart playlist restored") }
                        .onFailure { SoundprintNotificationCenter.error("Undo failed", it.message ?: "Could not restore the smart playlist.") }
                }
            }
        )
    }
    if (editorOpen) {
        SmartPlaylistEditorDialog(
            draft = draft,
            onDraftChange = { draft = it },
            editing = editingId != null,
            onDismiss = { editorOpen = false },
            onSave = { confirmSaveSmartPlaylist = true }
        )
    }
    if (confirmSaveSmartPlaylist) {
        val previous = editingId?.let { id -> current?.smartPlaylists?.firstOrNull { it.id == id } }
        SoundprintConfirmationDialog(
            action = if (editingId != null) SoundprintConfirmationAction.SAVE_SMART_PLAYLIST_CHANGES else SoundprintConfirmationAction.SAVE_SMART_PLAYLIST,
            itemName = draft.name,
            context = SoundprintTabContext.PLAYLIST,
            onDismiss = { confirmSaveSmartPlaylist = false },
            onConfirm = {
                val updated = draft.copy(name = draft.name.trim(), preset = false)
                libraryManager.saveSmartPlaylist(updated)
                confirmSaveSmartPlaylist = false
                editorOpen = false
                refreshVersion++
                if (previous != null) {
                    SoundprintNotificationCenter.successWithAction("Smart playlist updated", "Undo") {
                        runCatching { libraryManager.saveSmartPlaylist(previous) }
                            .onSuccess { refreshVersion++; SoundprintNotificationCenter.success("Previous smart playlist restored") }
                            .onFailure { SoundprintNotificationCenter.error("Undo failed", it.message ?: "Could not restore the previous rules.") }
                    }
                } else {
                    SoundprintNotificationCenter.successWithAction("Smart playlist saved", "Undo") {
                        runCatching { libraryManager.deleteSmartPlaylist(updated.id) }
                            .onSuccess { refreshVersion++; SoundprintNotificationCenter.success("Smart playlist save undone") }
                            .onFailure { SoundprintNotificationCenter.error("Undo failed", it.message ?: "Could not undo the saved playlist.") }
                    }
                }
            }
        )
    }
}

@Composable
private fun PlaylistPresetSwitch(
    title: String,
    description: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        Modifier.fillMaxWidth().padding(top = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, fontSize = 13.sp, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onSurface)
            Text(description, modifier = Modifier.padding(top = 3.dp), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, lineHeight = 15.sp)
        }
        SoundprintSwitch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun PlaylistDetailNative(
    playlistId: String,
    libraryManager: MusicLibraryManager,
    playback: SoundprintPlaybackConnection,
    onBack: () -> Unit,
    onChanged: () -> Unit
) {
    var refresh by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val proAccess = LocalSoundprintProUiAccess.current
    val presetStore = remember(context) { PlaylistPlaybackPresetStore(context) }
    var preset by remember(playlistId) { mutableStateOf(presetStore.get(playlistId)) }
    LaunchedEffect(playlistId) { preset = presetStore.get(playlistId) }
    fun updatePreset(next: PlaylistPlaybackPreset) {
        if (!proAccess.entitled) {
            proAccess.onOpenPro()
            return
        }
        preset = next
        presetStore.set(playlistId, next)
    }
    var renameOpen by remember { mutableStateOf(false) }
    var confirmRenameOpen by remember { mutableStateOf(false) }
    var deleteConfirmOpen by remember { mutableStateOf(false) }
    var playlistMenuExpanded by remember { mutableStateOf(false) }
    var intelligenceOpen by remember(playlistId) { mutableStateOf(false) }
    var addOpen by remember { mutableStateOf(false) }
    var name by remember { mutableStateOf("") }
    var candidateQuery by remember { mutableStateOf("") }
    var tracks by remember { mutableStateOf(emptyList<MusicTrack>()) }
    var libraryTracks by remember { mutableStateOf(emptyList<MusicTrack>()) }
    var detailLoaded by remember { mutableStateOf(false) }
    var playlist by remember { mutableStateOf<ManagedPlaylist?>(null) }
    var albumChoices by remember { mutableStateOf(emptyList<LibraryAlbum>()) }
    var albumPickerTrack by remember { mutableStateOf<MusicTrack?>(null) }
    val appScope = LocalSongActions.current.scope
    var pendingAdd by remember(playlistId) { mutableStateOf<List<MusicTrack>?>(null) }
    var picks by remember(playlistId) { mutableStateOf(SoundprintSongSelection(active = true)) }
    var pendingAlbumAddition by remember { mutableStateOf<Pair<MusicTrack, LibraryAlbum>?>(null) }
    var editTrack by remember { mutableStateOf<MusicTrack?>(null) }
    var pendingSongInfoSave by remember { mutableStateOf<Pair<MusicTrack, MusicTrack>?>(null) }
    var recycleTrack by remember { mutableStateOf<MusicTrack?>(null) }
    var removeFromPlaylistTrack by remember { mutableStateOf<MusicTrack?>(null) }
    var pendingMoveTrackToPlaylist by remember { mutableStateOf<MusicTrack?>(null) }
    var artistTrack by remember { mutableStateOf<MusicTrack?>(null) }
    var artistSongs by remember { mutableStateOf(emptyList<MusicTrack>()) }
    var actionError by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    LaunchedEffect(playlistId, refresh) {
        val loaded = withContext(Dispatchers.IO) {
            val item = libraryManager.playlists().firstOrNull { it.id == playlistId }
            Triple(item, libraryManager.playlistTracks(playlistId), libraryManager.allSongs())
        }
        playlist = loaded.first
        tracks = loaded.second
        libraryTracks = loaded.third
        detailLoaded = true
    }
    val selected = playlist
    if (selected == null) {
        Column(Modifier.fillMaxSize()) {
            PlaylistPageHeader("Playlist", "", back = onBack)
            Text(if (detailLoaded) "Playlist not found" else "Loading playlist…", Modifier.padding(24.dp), fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        return
    }
    Column(Modifier.fillMaxSize()) {
        PlaylistPageHeader(
            selected.name,
            "${selected.trackIds.size} songs",
            back = onBack,
            trailing = {
                Box {
                    Box(
                        Modifier.size(38.dp).clip(CircleShape)
                            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.72f))
                            .clickable { playlistMenuExpanded = true },
                        contentAlignment = Alignment.Center
                    ) {
                        SoundprintIcon(
                            SoundprintIcons.EllipsisVertical,
                            "Playlist options",
                            modifier = Modifier.size(20.dp),
                            tint = MaterialTheme.colorScheme.onSurface
                        )
                    }
                    SoundprintDropdownMenu(
                        expanded = playlistMenuExpanded,
                        onDismissRequest = { playlistMenuExpanded = false },
                        width = 238.dp
                    ) {
                        SoundprintMenuItem("Playlist Intelligence", SoundprintIcons.SlidersHorizontal, proKey = "playlist_intelligence_menu") {
                            playlistMenuExpanded = false
                            intelligenceOpen = true
                        }
                        SoundprintMenuDivider()
                        SoundprintMenuItem("Rename playlist", SoundprintIcons.Pencil) {
                            playlistMenuExpanded = false
                            name = selected.name
                            renameOpen = true
                        }
                        SoundprintMenuItem("Delete playlist", SoundprintIcons.Trash2, destructive = true) {
                            playlistMenuExpanded = false
                            deleteConfirmOpen = true
                        }
                    }
                }
            }
        )
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 24.dp)) {
            Spacer(Modifier.height(18.dp))
            val cover = tracks.firstNotNullOfOrNull { it.artworkUri }
            NativeArtwork(cover, selected.id, Modifier.size(160.dp).align(Alignment.CenterHorizontally), 24)
            Text(selected.name, Modifier.fillMaxWidth().padding(top = 13.dp), textAlign = androidx.compose.ui.text.style.TextAlign.Center, fontSize = 19.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
            Text("${tracks.size} songs", Modifier.fillMaxWidth().padding(top = 3.dp), textAlign = androidx.compose.ui.text.style.TextAlign.Center, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(Modifier.fillMaxWidth().padding(top = 16.dp), horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                Button(
                    onClick = {
                        if (preset.enabled && proAccess.entitled) {
                            playback.playTracks(tracks, playlistPreset = preset)
                        } else playback.playTracks(tracks)
                    },
                    enabled = tracks.isNotEmpty(),
                    modifier = Modifier.weight(1f),
                    shape = CircleShape,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary
                    )
                ) {
                    SoundprintIcon(SoundprintIcons.Play, null); Spacer(Modifier.width(5.dp)); Text("Play")
                }
                Button(
                    onClick = {
                        if (!proAccess.entitled || !preset.enabled) {
                            playback.playTracks(tracks, shuffle = true, randomStart = true)
                        } else {
                            val shuffledPreset = preset.copy(shuffle = true)
                            playback.playTracks(tracks, shuffle = true, playlistPreset = shuffledPreset, randomStart = true)
                        }
                    },
                    enabled = tracks.isNotEmpty(),
                    modifier = Modifier.weight(1f),
                    shape = CircleShape,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.surfaceVariant,
                        contentColor = MaterialTheme.colorScheme.onSurface
                    )
                ) {
                    SoundprintIcon(SoundprintIcons.Shuffle, null); Spacer(Modifier.width(5.dp)); Text("Shuffle")
                }
            }
            Button(
                enabled = !busy,
                onClick = { candidateQuery = ""; picks = picks.clear(); addOpen = true },
                modifier = Modifier.fillMaxWidth().padding(top = 7.dp),
                shape = CircleShape,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant,
                    contentColor = MaterialTheme.colorScheme.onSurface
                )
            ) {
                SoundprintIcon(SoundprintIcons.AddMusic, null)
                Spacer(Modifier.width(6.dp))
                Text("Add songs")
            }
            Spacer(Modifier.height(10.dp))
            if (tracks.isEmpty()) {
                EmptyPlaylistState()
            } else {
                tracks.forEachIndexed { index, track ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                        NativeTrackRow(
                            track = track,
                            onClick = { if (preset.enabled && proAccess.entitled) playback.playTracks(tracks, index, playlistPreset = preset, openNowPlayingIfSameTrackIsPlaying = true) else playback.playTracks(tracks, index, openNowPlayingIfSameTrackIsPlaying = true) },
                            modifier = Modifier.weight(1f),
                            trailing = {
                                SoundprintThreeDotMenu(track = track, context = SoundprintSongMenuContext.PLAYLIST) { action ->
                                    try {
                                        when (action) {
                                            "Play next" -> playback.enqueue(listOf(track), next = true)
                                            "Add to queue" -> playback.enqueue(listOf(track))
                                            "Favorite" -> { libraryManager.toggleFavorite(track.id); refresh++ }
                                            "Remove from playlist" -> removeFromPlaylistTrack = track
                                            "Move to this playlist" -> pendingMoveTrackToPlaylist = track
                                            "Add to album" -> {
                                                albumChoices = libraryManager.albums()
                                                albumPickerTrack = track
                                            }
                                            "Edit" -> editTrack = track
                                            "Artist" -> {
                                                artistTrack = track
                                                val artistName = track.albumArtist.ifBlank { track.artist }
                                                artistSongs = libraryManager.artistTracks(artistName)
                                            }
                                            "Recycle" -> recycleTrack = track
                                        }
                                    } catch (error: Exception) {
                                        actionError = error.message ?: "Could not complete that song action."
                                    }
                                }
                            }
                        )
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            SoundprintIcon(SoundprintIcons.ArrowUp, "Move up", Modifier.size(16.dp).clickable(enabled = index > 0) { libraryManager.reorderPlaylist(selected.id, index, index - 1); refresh++ }.padding(1.dp), tint = if (index > 0) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.outline)
                            SoundprintIcon(SoundprintIcons.ArrowDown, "Move down", Modifier.size(16.dp).clickable(enabled = index < tracks.lastIndex) { libraryManager.reorderPlaylist(selected.id, index, index + 1); refresh++ }.padding(1.dp), tint = if (index < tracks.lastIndex) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.outline)
                        }
                    }
                }
            }
        }
    }
    if (intelligenceOpen && proAccess.entitled) {
        ProFeatureGate(Modifier, featureKey = "playlist_intelligence") {
            SoundprintTab(
                title = "Playlist Intelligence",
                subtitle = "Tune how this playlist sounds whenever you play it",
                icon = SoundprintIcons.SlidersHorizontal,
                context = SoundprintTabContext.PLAYLIST,
                onDismissRequest = { intelligenceOpen = false },
                content = {
                    Column(verticalArrangement = Arrangement.spacedBy(11.dp)) {
                        Text("Sound profile", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
                        NativeChoice(preset.style, listOf(
                            "custom" to "Custom",
                            "workout" to "Workout · Bass + energy",
                            "party" to "Party · High energy",
                            "chill" to "Chill · Smooth",
                            "focus" to "Focus · Consistent level",
                            "night-drive" to "Night drive",
                            "sleep" to "Sleep · Gentle"
                        )) { style ->
                            updatePreset(if (style == "custom") preset.copy(enabled = true, style = "custom") else playlistPresetForStyle(style))
                        }
                        PlaylistPresetSwitch("Use intelligence", "Apply this sound profile whenever you play this playlist", preset.enabled) {
                            updatePreset(preset.copy(enabled = it))
                        }
                        PlaylistPresetSwitch("Bass enhancement", "Strengthen low frequencies in the actual audio", preset.extraBass) {
                            updatePreset(preset.copy(enabled = true, extraBass = it))
                        }
                        PlaylistPresetSwitch("Loudness leveling", "Reduce volume jumps between tracks", preset.loudnessLeveling) {
                            updatePreset(preset.copy(enabled = true, loudnessLeveling = it))
                        }
                        Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text("Repeat", fontSize = 13.sp, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onSurface)
                                Text("Choose what repeats during playback", fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            TextButton(onClick = {
                                updatePreset(preset.copy(enabled = true, repeat = when (preset.repeat) {
                                    PlaylistRepeatPreset.OFF -> PlaylistRepeatPreset.ALL
                                    PlaylistRepeatPreset.ALL -> PlaylistRepeatPreset.ONE
                                    PlaylistRepeatPreset.ONE -> PlaylistRepeatPreset.OFF
                                }))
                            }) {
                                Text(when (preset.repeat) {
                                    PlaylistRepeatPreset.OFF -> "Off"
                                    PlaylistRepeatPreset.ALL -> "Playlist"
                                    PlaylistRepeatPreset.ONE -> "One"
                                })
                            }
                        }
                    }
                },
                actions = listOf(
                    SoundprintTabAction("Done", { intelligenceOpen = false }, SoundprintTabActionStyle.PRIMARY, icon = SoundprintIcons.Check)
                )
            )
        }
    }
    if (deleteConfirmOpen) SoundprintConfirmationDialog(
        action = SoundprintConfirmationAction.DELETE_PLAYLIST,
        itemName = selected.name,
        context = SoundprintTabContext.PLAYLIST,
        onDismiss = { deleteConfirmOpen = false },
        onConfirm = {
            val playlistToRestore = libraryManager.playlists().firstOrNull { it.id == selected.id } ?: run {
                SoundprintNotificationCenter.error("Could not delete playlist", "This playlist is no longer available.")
                return@SoundprintConfirmationDialog
            }
            val previousPreset = presetStore.get(selected.id)
            presetStore.delete(selected.id)
            libraryManager.deletePlaylist(selected.id)
            deleteConfirmOpen = false
            onBack()
            onChanged()
            SoundprintNotificationCenter.successWithAction("Playlist deleted", "Undo") {
                runCatching {
                    libraryManager.restorePlaylist(playlistToRestore)
                    if (previousPreset != null) presetStore.set(selected.id, previousPreset)
                }.onSuccess { onChanged(); SoundprintNotificationCenter.success("Playlist restored") }
                    .onFailure { SoundprintNotificationCenter.error("Undo failed", it.message ?: "Could not restore the playlist.") }
            }
        }
    )
    if (renameOpen) SoundprintAlertTab(
            context = SoundprintTabContext.PLAYLIST,
        onDismissRequest = { renameOpen = false }, title = { Text("Rename playlist") },
        text = { OutlinedTextField(value = name, onValueChange = { name = it }, singleLine = true,
            colors = soundprintOutlinedFieldColors()
        ) },
        confirmButton = { TextButton(enabled = name.isNotBlank(), onClick = { renameOpen = false; confirmRenameOpen = true }) { Text("Save") } },
        dismissButton = { TextButton(onClick = { renameOpen = false }) { Text("Cancel") } }
    )
    if (confirmRenameOpen) SoundprintConfirmationDialog(
        action = SoundprintConfirmationAction.RENAME_PLAYLIST,
        itemName = name.trim(),
        context = SoundprintTabContext.PLAYLIST,
        onDismiss = { confirmRenameOpen = false },
        onConfirm = {
            val previousName = selected.name
            libraryManager.renamePlaylist(playlistId, name.trim())
            confirmRenameOpen = false
            refresh++
            onChanged()
            SoundprintNotificationCenter.successWithAction("Playlist renamed", "Undo") {
                runCatching { libraryManager.renamePlaylist(playlistId, previousName) }
                    .onSuccess { refresh++; onChanged(); SoundprintNotificationCenter.success("Previous playlist name restored") }
                    .onFailure { SoundprintNotificationCenter.error("Undo failed", it.message ?: "Could not restore the playlist name.") }
            }
        }
    )
    if (addOpen) AddSongsDialog(
        allTracks = libraryTracks,
        existingIds = selected?.trackIds.orEmpty(),
        query = candidateQuery,
        onQuery = { candidateQuery = it },
        selection = picks,
        onChange = { picks = it },
        onAdd = { pendingAdd = it; addOpen = false },
        onDismiss = { picks = picks.clear(); addOpen = false }
    )
    albumPickerTrack?.let { target ->
        SoundprintDialog(
            context = SoundprintTabContext.PLAYLIST,
            title = "Add to album",
            icon = SoundprintIcons.Disc3,
            onDismissRequest = { if (!busy) albumPickerTrack = null },
            subtitle = "Choose an album for “" + target.title + "”. This updates its album tags; the audio file is unchanged.",
            content = {
                Column(Modifier.fillMaxWidth().heightIn(max = 340.dp).verticalScroll(rememberScrollState())) {
                    if (albumChoices.isEmpty()) {
                        Text("No albums exist yet. Add another song to your library first.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    albumChoices.forEach { albumChoice ->
                        Row(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(11.dp))
                                .clickable(enabled = !busy) {
                                    pendingAlbumAddition = target to albumChoice
                                    albumPickerTrack = null
                                }.padding(horizontal = 9.dp, vertical = 11.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            NativeArtwork(albumChoice.artworkUri, albumChoice.id, Modifier.size(38.dp), 8)
                            Column(Modifier.weight(1f).padding(start = 10.dp)) {
                                Text(albumChoice.name, fontSize = 12.sp, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(albumChoice.artist, fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            Text(albumChoice.tracks.size.toString(), fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            },
            actions = {
                TextButton(enabled = !busy, onClick = { albumPickerTrack = null }) { Text("Cancel") }
            }
        )
    }
    pendingAdd?.let { targets ->
        SoundprintConfirmationDialog(
            action = if (targets.size == 1) SoundprintConfirmationAction.ADD_TRACK_TO_PLAYLIST else SoundprintConfirmationAction.ADD_TRACKS_TO_PLAYLIST,
            itemName = targets.singleOrNull()?.title ?: selected.name,
            itemCount = targets.size,
            context = SoundprintTabContext.PLAYLIST,
            onDismiss = { pendingAdd = null; addOpen = true },
            onConfirm = {
                if (!busy && pendingAdd != null) {
                    pendingAdd = null
                    busy = true
                    appScope.launch {
                        try {
                            val added = withContext(Dispatchers.IO) { libraryManager.addToPlaylist(playlistId, targets.map { it.id }) }
                            picks = picks.clear()
                            refresh++
                            onChanged()
                            if (added.isEmpty()) SoundprintNotificationCenter.info("Already in this playlist")
                            else SoundprintNotificationCenter.successWithAction("Added ${added.size} to playlist", "Undo") {
                                appScope.launch {
                                    runCatching { withContext(Dispatchers.IO) { added.forEach { libraryManager.removeFromPlaylist(playlistId, it) } } }
                                        .onSuccess { refresh++; onChanged(); SoundprintNotificationCenter.success("Playlist additions undone") }
                                        .onFailure { SoundprintNotificationCenter.error("Undo failed", it.message.orEmpty()) }
                                }
                            }
                        } catch (error: Exception) {
                            if (error is kotlinx.coroutines.CancellationException) throw error
                            refresh++
                            addOpen = true
                            SoundprintNotificationCenter.error("Could not add songs", error.message.orEmpty())
                        } finally {
                            busy = false
                        }
                    }
                }
            }
        )
    }
    pendingAlbumAddition?.let { (target, albumChoice) ->
        SoundprintConfirmationDialog(
            action = SoundprintConfirmationAction.ADD_TRACK_TO_ALBUM,
            itemName = target.title,
            context = SoundprintTabContext.PLAYLIST,
            onDismiss = { pendingAlbumAddition = null },
            onConfirm = {
                pendingAlbumAddition = null
                val updated = target.copy(album = albumChoice.name, albumArtist = albumChoice.artist)
                runCatching { libraryManager.updateSongMetadata(updated) }
                    .onSuccess {
                        refresh++
                        onChanged()
                        SoundprintNotificationCenter.successWithAction("Added to " + albumChoice.name, "Undo") {
                            runCatching { libraryManager.updateSongMetadata(target) }
                                .onSuccess { refresh++; onChanged(); SoundprintNotificationCenter.success("Previous album restored") }
                                .onFailure { SoundprintNotificationCenter.error("Undo failed", it.message ?: "Could not restore the previous album.") }
                        }
                    }
                    .onFailure { actionError = it.message ?: "Could not add song to album." }
            }
        )
    }
    pendingSongInfoSave?.let { (previous, updated) ->
        SoundprintConfirmationDialog(
            action = SoundprintConfirmationAction.SAVE_SONG_METADATA,
            itemName = previous.title,
            context = SoundprintTabContext.PLAYLIST,
            onDismiss = { pendingSongInfoSave = null },
            onConfirm = {
                pendingSongInfoSave = null
                busy = true
                runCatching { libraryManager.updateSongMetadata(updated) }
                    .onSuccess {
                        editTrack = null
                        refresh++
                        onChanged()
                        SoundprintNotificationCenter.successWithAction("Song information updated", "Undo") {
                            runCatching { libraryManager.updateSongMetadata(previous) }
                                .onSuccess { refresh++; onChanged(); SoundprintNotificationCenter.success("Previous song information restored") }
                                .onFailure { SoundprintNotificationCenter.error("Undo failed", it.message ?: "Could not restore song information.") }
                        }
                    }
                    .onFailure { actionError = it.message ?: "Could not save song information." }
                busy = false
            }
        )
    }
    editTrack?.let { target ->
        SoundprintEditSongInfoPanel(
            track = target,
            busy = busy,
            onDismiss = { if (!busy) editTrack = null },
            onSave = { updated -> pendingSongInfoSave = target to updated }
        )
    }
    pendingMoveTrackToPlaylist?.let { target ->
        SoundprintConfirmationDialog(
            action = SoundprintConfirmationAction.MOVE_TRACK_TO_PLAYLIST,
            itemName = target.title,
            context = SoundprintTabContext.PLAYLIST,
            onDismiss = { pendingMoveTrackToPlaylist = null },
            onConfirm = {
                pendingMoveTrackToPlaylist = null
                scope.launch {
                    val previousMemberships = withContext(Dispatchers.IO) { libraryManager.playlistMemberships(target.id) }
                    runCatching { withContext(Dispatchers.IO) { libraryManager.moveTrackToPlaylist(selected.id, target.id) } }
                        .onSuccess {
                            refresh++
                            onChanged()
                            SoundprintNotificationCenter.successWithAction("Song moved to playlist", "Undo") {
                                scope.launch {
                                    runCatching { withContext(Dispatchers.IO) { libraryManager.restorePlaylistMemberships(target.id, previousMemberships) } }
                                        .onSuccess { refresh++; onChanged(); SoundprintNotificationCenter.success("Previous playlist memberships restored") }
                                        .onFailure { SoundprintNotificationCenter.error("Undo failed", it.message ?: "Could not restore the previous playlists.") }
                                }
                            }
                        }
                        .onFailure { actionError = it.message ?: "Could not move song to this playlist." }
                }
            }
        )
    }
    removeFromPlaylistTrack?.let { target ->
        SoundprintConfirmationDialog(
            action = SoundprintConfirmationAction.REMOVE_FROM_PLAYLIST,
            itemName = target.title,
            context = SoundprintTabContext.PLAYLIST,
            onDismiss = { removeFromPlaylistTrack = null },
            onConfirm = {
                removeFromPlaylistTrack = null
                scope.launch {
                    val previousMemberships = withContext(Dispatchers.IO) { libraryManager.playlistMemberships(target.id) }
                    runCatching { withContext(Dispatchers.IO) { libraryManager.removeFromPlaylist(selected.id, target.id) } }
                        .onSuccess {
                            playback.removeTrackFromQueue(target.id)
                            refresh++
                            onChanged()
                            SoundprintNotificationCenter.successWithAction("Removed from playlist", "Undo") {
                                scope.launch {
                                    runCatching { withContext(Dispatchers.IO) { libraryManager.restorePlaylistMemberships(target.id, previousMemberships) } }
                                        .onSuccess { refresh++; onChanged(); SoundprintNotificationCenter.success("Song restored to playlist") }
                                        .onFailure { SoundprintNotificationCenter.error("Undo failed", it.message ?: "Could not restore the song.") }
                                }
                            }
                        }
                        .onFailure { actionError = it.message ?: "Could not remove song from playlist." }
                }
            }
        )
    }
    recycleTrack?.let { target ->
        SoundprintConfirmationDialog(
            action = SoundprintConfirmationAction.MOVE_TRACK_TO_RECYCLE_BIN,
            itemName = target.title,
            context = SoundprintTabContext.PLAYLIST,
            onDismiss = { if (!busy) recycleTrack = null },
            confirmEnabled = !busy,
            busy = busy,
            onConfirm = {
                busy = true
                scope.launch {
                    val previousMemberships = withContext(Dispatchers.IO) { libraryManager.playlistMemberships(target.id) }
                    runCatching {
                        withContext(Dispatchers.IO) {
                            libraryManager.removeFromPlaylist(selected.id, target.id)
                            libraryManager.moveToRecycleBin(target.id, "Removed from playlist")
                        }
                        playback.removeTrackFromQueue(target.id)
                    }.onSuccess {
                        recycleTrack = null
                        refresh++
                        onChanged()
                        SoundprintNotificationCenter.successWithAction("Moved to Recycle Bin", "Undo") {
                            scope.launch {
                                runCatching {
                                    withContext(Dispatchers.IO) {
                                        libraryManager.restoreFromRecycleBin(target.id)
                                        libraryManager.restorePlaylistMemberships(target.id, previousMemberships)
                                    }
                                }
                                    .onSuccess {
                                        refresh++
                                        onChanged()
                                        SoundprintNotificationCenter.success("Song restored to playlist")
                                    }.onFailure {
                                        SoundprintNotificationCenter.error("Undo failed", it.message ?: "Could not restore the song.")
                                    }
                            }
                        }
                    }.onFailure {
                        actionError = it.message ?: "Could not move song to Recycle Bin."
                    }
                    busy = false
                }
            }
        )
    }
    artistTrack?.let { target ->
        val artistName = target.albumArtist.ifBlank { target.artist }.ifBlank { "Unknown artist" }
        SoundprintDialog(
            context = SoundprintTabContext.PLAYLIST,
            title = artistName,
            icon = SoundprintIcons.User,
            onDismissRequest = { artistTrack = null },
            subtitle = artistSongs.size.toString() + " songs by this artist.",
            content = { Spacer(Modifier.height(1.dp)) },
            actions = {
                TextButton(onClick = { artistTrack = null }) { Text("Close") }
                TextButton(enabled = artistSongs.isNotEmpty(), onClick = { playback.playTracks(artistSongs); artistTrack = null }) { Text("Play artist", fontWeight = FontWeight.SemiBold) }
            }
        )
    }
    actionError?.let { message ->
        SoundprintDialog(
            context = SoundprintTabContext.PLAYLIST,
            title = "Could not complete that action",
            icon = SoundprintIcons.CircleAlert,
            onDismissRequest = { actionError = null },
            subtitle = message,
            content = { Spacer(Modifier.height(1.dp)) },
            actions = { TextButton(onClick = { actionError = null }) { Text("OK", fontWeight = FontWeight.SemiBold) } }
        )
    }
}

@Composable
private fun SmartPlaylistDetailNative(
    smartId: String,
    libraryManager: MusicLibraryManager,
    playback: SoundprintPlaybackConnection,
    clapScanner: ClapLibraryScanner,
    onBack: () -> Unit,
    refreshVersion: Int,
    showIntelligenceOnOpen: Boolean,
    onEditRules: () -> Unit,
    onDelete: () -> Unit
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val proAccess = LocalSoundprintProUiAccess.current
    val automaticUpdatesEnabled = SoundprintListeningPreferences.automaticPlaylistsEnabled(context)
    val presetStore = remember(context) { PlaylistPlaybackPresetStore(context) }
    val defaultPreset = remember(smartId) { defaultSmartPlaylistPreset(smartId) }
    var preset by remember(smartId) { mutableStateOf(presetStore.get(smartId, defaultPreset ?: PlaylistPlaybackPreset())) }
    LaunchedEffect(smartId) { preset = presetStore.get(smartId, defaultPreset ?: PlaylistPlaybackPreset()) }
    fun updateSmartPreset(next: PlaylistPlaybackPreset) {
        if (!proAccess.entitled) { proAccess.onOpenPro(); return }
        preset = next
        presetStore.set(smartId, next)
    }
    val scan by clapScanner.state.collectAsState()
    var tracks by remember { mutableStateOf(emptyList<MusicTrack>()) }
    var playbackStats by remember { mutableStateOf(emptyMap<String, LibraryListeningStats>()) }
    var title by remember { mutableStateOf("") }
    var isRule by remember { mutableStateOf(false) }
    var canManageRule by remember { mutableStateOf(false) }
    var intelligenceOpen by remember(smartId) { mutableStateOf(showIntelligenceOnOpen) }
    var menuExpanded by remember(smartId) { mutableStateOf(false) }
    LaunchedEffect(showIntelligenceOnOpen) {
        if (showIntelligenceOnOpen) intelligenceOpen = true
    }
    LaunchedEffect(smartId, refreshVersion, scan.running, scan.failed, scan.moodRevision) {
        val loaded = withContext(Dispatchers.IO) {
            val detail = when (smartId) {
                "liked" -> Triple("Liked Songs", libraryManager.allSongs().filter { it.isFavorite }, false)
                "recent" -> Triple("Recently Played", if (SoundprintListeningPreferences.historyEnabled(context)) libraryManager.listeningHistory(500).mapNotNull { it.second }.distinctBy { it.id }.take(30) else emptyList(), false)
                "added" -> Triple("Recently Added", libraryManager.allSongs().sortedByDescending { it.addedAt }.take(20), false)
                else -> {
                    val rule = libraryManager.smartPlaylists().firstOrNull { it.id == smartId }
                    Triple(rule?.name ?: "Smart playlist", libraryManager.evaluateSmartPlaylist(smartId), rule != null)
                }
            }
            detail to libraryManager.listeningStats()
        }
        title = loaded.first.first
        tracks = loaded.first.second
        isRule = loaded.first.third
        playbackStats = loaded.second
        canManageRule = if (loaded.first.third) withContext(Dispatchers.IO) {
            libraryManager.smartPlaylists().firstOrNull { it.id == smartId }?.preset == false
        } else false
    }
    Column(Modifier.fillMaxSize()) {
        PlaylistPageHeader(
            title,
            "${tracks.size} songs",
            back = onBack,
            trailing = {
                Box {
                    Box(
                        Modifier.size(38.dp).clip(CircleShape)
                            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.72f))
                            .clickable { menuExpanded = true },
                        contentAlignment = Alignment.Center
                    ) {
                        SoundprintIcon(SoundprintIcons.EllipsisVertical, "Smart playlist options", modifier = Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurface)
                    }
                    SoundprintDropdownMenu(
                        expanded = menuExpanded,
                        onDismissRequest = { menuExpanded = false },
                        width = 238.dp
                    ) {
                        SoundprintMenuItem("Playlist Intelligence", SoundprintIcons.SlidersHorizontal, proKey = "playlist_intelligence_menu") {
                            menuExpanded = false
                            intelligenceOpen = true
                        }
                        if (canManageRule) {
                            SoundprintMenuItem("Add more songs", SoundprintIcons.Plus) {
                                menuExpanded = false
                                onEditRules()
                            }
                            SoundprintMenuDivider()
                            SoundprintMenuItem("Delete playlist", SoundprintIcons.Trash2, destructive = true) {
                                menuExpanded = false
                                onDelete()
                            }
                        }
                    }
                }
            }
        )
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 24.dp)) {
            Spacer(Modifier.height(18.dp))
            NativeArtwork(tracks.firstNotNullOfOrNull { it.artworkUri }, smartId, Modifier.size(160.dp).align(Alignment.CenterHorizontally), 24)
            Text(title, Modifier.fillMaxWidth().padding(top = 13.dp), textAlign = androidx.compose.ui.text.style.TextAlign.Center, fontSize = 19.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
            Text(
                "${tracks.size} songs${if (isRule) if (automaticUpdatesEnabled) " · Auto-updating" else " · Updates paused in Settings" else ""}",
                Modifier.fillMaxWidth().padding(top = 3.dp),
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Row(Modifier.fillMaxWidth().padding(top = 16.dp), horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                Button(onClick = { if (preset.enabled && proAccess.entitled) playback.playTracks(tracks, shuffle = preset.shuffle, playlistPreset = preset, randomStart = preset.shuffle) else playback.playTracks(tracks) }, enabled = tracks.isNotEmpty(), modifier = Modifier.weight(1f), shape = CircleShape) {
                    SoundprintIcon(SoundprintIcons.Play, null); Spacer(Modifier.width(5.dp)); Text("Play")
                }
                Button(
                    onClick = { if (preset.enabled && proAccess.entitled) playback.playTracks(tracks, shuffle = true, playlistPreset = preset.copy(shuffle = true), randomStart = true) else playback.playTracks(tracks, shuffle = true, randomStart = true) },
                    enabled = tracks.isNotEmpty(),
                    modifier = Modifier.weight(1f),
                    shape = CircleShape,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.surfaceVariant,
                        contentColor = MaterialTheme.colorScheme.onSurface
                    )
                ) {
                    SoundprintIcon(SoundprintIcons.Shuffle, null); Spacer(Modifier.width(5.dp)); Text("Shuffle")
                }
            }
            Spacer(Modifier.height(12.dp))
            if (tracks.isEmpty()) {
                Text(
                    if (isRule && !automaticUpdatesEnabled) "Automatic updates are paused" else "No matching songs yet",
                    Modifier.fillMaxWidth().padding(top = 32.dp),
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    if (isRule && !automaticUpdatesEnabled) "Your smart playlist and rules are saved. Turn Automatic playlists back on in Settings to refresh its matches."
                    else "This playlist updates automatically when songs in your library match its rules.",
                    Modifier.fillMaxWidth().padding(top = 6.dp),
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    fontSize = 12.sp,
                    lineHeight = 18.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else tracks.forEachIndexed { index, track ->
                NativeTrackRow(
                    track,
                    onClick = { if (preset.enabled && proAccess.entitled) playback.playTracks(tracks, index, shuffle = preset.shuffle, playlistPreset = preset, openNowPlayingIfSameTrackIsPlaying = true) else playback.playTracks(tracks, index, openNowPlayingIfSameTrackIsPlaying = true) },
                    playbackMarker = smartPlaylistPlaybackMarker(track, playbackStats[track.id])
                )
            }
        }
    }
    if (intelligenceOpen && proAccess.entitled && (isRule || defaultPreset != null)) {
        ProFeatureGate(Modifier, featureKey = "playlist_intelligence") {
            SoundprintTab(
                title = "Playlist Intelligence",
                subtitle = "Tune how this smart mix sounds whenever you play it",
                icon = SoundprintIcons.SlidersHorizontal,
                context = SoundprintTabContext.PLAYLIST,
                onDismissRequest = { intelligenceOpen = false },
                content = {
                    Column(verticalArrangement = Arrangement.spacedBy(11.dp)) {
                        Text("Sound profile", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
                        NativeChoice(preset.style, listOf(
                            "custom" to "Custom",
                            "workout" to "Workout · Bass + energy",
                            "party" to "Party · High energy",
                            "chill" to "Chill · Smooth",
                            "focus" to "Focus · Consistent level",
                            "night-drive" to "Night drive",
                            "sleep" to "Sleep · Gentle"
                        )) { style ->
                            updateSmartPreset(if (style == "custom") preset.copy(enabled = true, style = "custom") else playlistPresetForStyle(style))
                        }
                        PlaylistPresetSwitch("Use intelligence", "Apply this sound profile whenever you play this smart playlist", preset.enabled) {
                            updateSmartPreset(preset.copy(enabled = it))
                        }
                        PlaylistPresetSwitch("Bass enhancement", "Strengthen low frequencies in the actual audio", preset.extraBass) {
                            updateSmartPreset(preset.copy(enabled = true, extraBass = it))
                        }
                        PlaylistPresetSwitch("Shuffle", "Shuffle the matching songs when this playlist plays", preset.shuffle) {
                            updateSmartPreset(preset.copy(enabled = true, shuffle = it))
                        }
                        PlaylistPresetSwitch("Loudness leveling", "Reduce volume jumps between tracks", preset.loudnessLeveling) {
                            updateSmartPreset(preset.copy(enabled = true, loudnessLeveling = it))
                        }
                        Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text("Repeat", fontSize = 13.sp, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onSurface)
                                Text("Choose what repeats during playback", fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            TextButton(onClick = {
                                updateSmartPreset(preset.copy(enabled = true, repeat = when (preset.repeat) {
                                    PlaylistRepeatPreset.OFF -> PlaylistRepeatPreset.ALL
                                    PlaylistRepeatPreset.ALL -> PlaylistRepeatPreset.ONE
                                    PlaylistRepeatPreset.ONE -> PlaylistRepeatPreset.OFF
                                }))
                            }) {
                                Text(when (preset.repeat) {
                                    PlaylistRepeatPreset.OFF -> "Off"
                                    PlaylistRepeatPreset.ALL -> "Playlist"
                                    PlaylistRepeatPreset.ONE -> "One"
                                })
                            }
                        }
                    }
                },
                actions = listOf(SoundprintTabAction("Done", { intelligenceOpen = false }, SoundprintTabActionStyle.PRIMARY, icon = SoundprintIcons.Check))
            )
        }
    }
}

@Composable
private fun SmartPlaylistEditorDialog(
    draft: NativeSmartPlaylist,
    onDraftChange: (NativeSmartPlaylist) -> Unit,
    editing: Boolean,
    onDismiss: () -> Unit,
    onSave: () -> Unit
) {
    var advancedOpen by remember(draft.id) { mutableStateOf(false) }
    var limitText by remember(draft.id) { mutableStateOf(draft.limit?.toString().orEmpty()) }

    fun updateCondition(groupId: String, conditionId: String, patch: SmartCondition) {
        onDraftChange(draft.copy(groups = draft.groups.map { group ->
            if (group.id != groupId) group else group.copy(
                conditions = group.conditions.map { if (it.id == conditionId) patch else it }
            )
        }))
    }

    fun chooseTemplate(template: String) {
        val base = draft.groups.firstOrNull()?.conditions?.firstOrNull() ?: freshCondition()
        val (field, operator, value, name) = when (template) {
            "never" -> listOf(SmartField.NEVER_PLAYED, SmartOperator.EQ, "true", "Never played")
            "recent" -> listOf(SmartField.DATE_ADDED, SmartOperator.LTE, "7", "Recently added")
            "favorite" -> listOf(SmartField.FAVORITE, SmartOperator.EQ, "true", "Favorites")
            "energy" -> listOf(SmartField.ENERGY, SmartOperator.GTE, "70", "High energy")
            else -> listOf(SmartField.GENRE, SmartOperator.CONTAINS, "", draft.name.ifBlank { "My smart playlist" })
        }
        val condition = base.copy(field = field as SmartField, operator = operator as SmartOperator, value = value as String)
        val group = (draft.groups.firstOrNull() ?: freshGroup()).copy(conditions = listOf(condition))
        onDraftChange(draft.copy(name = name as String, groups = listOf(group), limit = null))
        limitText = ""
    }

    val valid = draft.name.isNotBlank() && draft.groups.isNotEmpty() &&
        draft.groups.all { group -> group.conditions.isNotEmpty() && group.conditions.all { it.value.isNotBlank() } }

    SoundprintTab(
        title = if (editing) "Edit smart playlist" else "Create smart playlist",
        subtitle = "Build a playlist that updates as your library changes",
        icon = SoundprintIcons.ListMusic,
        context = SoundprintTabContext.PLAYLIST,
        onDismissRequest = onDismiss,
        content = {
                            Column(
                                Modifier.fillMaxWidth()
                                    .padding(horizontal = 2.dp, vertical = 4.dp),
                                verticalArrangement = Arrangement.spacedBy(15.dp)
                            ) {
                                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text("PLAYLIST NAME", fontSize = 10.sp, letterSpacing = 1.1.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    OutlinedTextField(
                                        value = draft.name,
                                        onValueChange = { onDraftChange(draft.copy(name = it)) },
                                        modifier = Modifier.fillMaxWidth(),
                                        singleLine = true,
                                        placeholder = { Text("e.g. Late night favorites") },
                                        colors = soundprintOutlinedFieldColors()
                                    )
                                }
            
                                Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                                    Text("START WITH", fontSize = 10.sp, letterSpacing = 1.1.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    Text("Choose a ready-made rule, then adjust it below.", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    NativeChoice(
                                        "Choose a starting point",
                                        listOf(
                                            "never" to "Never played",
                                            "recent" to "Added in the last 7 days",
                                            "favorite" to "Favorites",
                                            "energy" to "High energy",
                                            "custom" to "Start from scratch"
                                        )
                                    ) { chooseTemplate(it) }
                                }
            
                                Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
                                    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                        Text("MATCH THESE RULES", fontSize = 10.sp, letterSpacing = 1.1.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        Text(
                                            "Your playlist includes songs that match the rules below.",
                                            fontSize = 11.sp,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    draft.groups.forEachIndexed { groupIndex, group ->
                                        Column(
                                            Modifier.fillMaxWidth().clip(RoundedCornerShape(17.dp))
                                                .background(MaterialTheme.colorScheme.surface)
                                                .border(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = .7f), RoundedCornerShape(17.dp))
                                                .padding(12.dp),
                                            verticalArrangement = Arrangement.spacedBy(10.dp)
                                        ) {
                                            Row(verticalAlignment = Alignment.CenterVertically) {
                                                Text(
                                                    if (draft.groups.size == 1) "Rules" else "Rule group ${groupIndex + 1}",
                                                    Modifier.weight(1f),
                                                    fontSize = 13.sp,
                                                    fontWeight = FontWeight.SemiBold,
                                                    color = MaterialTheme.colorScheme.onSurface
                                                )
                                                if (advancedOpen && draft.groups.size > 1) {
                                                    TextButton(onClick = {
                                                        onDraftChange(draft.copy(groups = draft.groups.filterNot { it.id == group.id }))
                                                    }) { Text("Remove", color = MaterialTheme.colorScheme.error) }
                                                } else if (groupIndex == 0) {
                                                    Text("MATCH", fontSize = 9.sp, letterSpacing = .8.sp, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
                                                }
                                            }
                                            group.conditions.forEachIndexed { conditionIndex, condition ->
                                                Column(
                                                    Modifier.fillMaxWidth().clip(RoundedCornerShape(13.dp))
                                                        .background(MaterialTheme.colorScheme.background)
                                                        .padding(10.dp),
                                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                                ) {
                                                    if (conditionIndex > 0) {
                                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                                            Text("AND / OR", Modifier.weight(1f), fontSize = 9.sp, letterSpacing = .8.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, fontWeight = FontWeight.SemiBold)
                                                            NativeChoice(group.join.name, listOf("AND" to "And", "OR" to "Or")) { value ->
                                                                onDraftChange(draft.copy(groups = draft.groups.map { if (it.id == group.id) it.copy(join = SmartJoin.valueOf(value)) else it }))
                                                            }
                                                        }
                                                    }
                                                    NativeChoice(
                                                        condition.field.name,
                                                        smartFields.map { it.first.name to it.second.first }
                                                    ) { value ->
                                                        val field = SmartField.valueOf(value)
                                                        val type = smartFieldType(field)
                                                        updateCondition(
                                                            group.id,
                                                            condition.id,
                                                            condition.copy(
                                                                field = field,
                                                                operator = if (type == "text") SmartOperator.CONTAINS else SmartOperator.EQ,
                                                                value = if (type == "boolean") "true" else ""
                                                            )
                                                        )
                                                    }
                                                    NativeChoice(
                                                        condition.operator.name,
                                                        (if (smartFieldType(condition.field) == "boolean") {
                                                            listOf(SmartOperator.EQ to "is", SmartOperator.NEQ to "is not")
                                                        } else if (smartFieldType(condition.field) == "text") {
                                                            smartOperators.filter { it.first in setOf(SmartOperator.EQ, SmartOperator.NEQ, SmartOperator.CONTAINS, SmartOperator.NOT_CONTAINS) }
                                                        } else smartOperators).map { it.first.name to it.second }
                                                    ) { value ->
                                                        updateCondition(group.id, condition.id, condition.copy(operator = SmartOperator.valueOf(value)))
                                                    }
                                                    if (smartFieldType(condition.field) == "boolean") {
                                                        NativeChoice(
                                                            condition.value,
                                                            listOf("true" to "Yes", "false" to "No")
                                                        ) { value ->
                                                            updateCondition(group.id, condition.id, condition.copy(value = value))
                                                        }
                                                    } else if (condition.field == SmartField.MOOD_LABEL) {
                                                        NativeChoice(
                                                            condition.value,
                                                            smartPlaylistMoodOptions
                                                        ) { value ->
                                                            updateCondition(group.id, condition.id, condition.copy(value = value))
                                                        }
                                                    } else {
                                                        OutlinedTextField(
                                                            value = condition.value,
                                                            onValueChange = { value -> updateCondition(group.id, condition.id, condition.copy(value = value)) },
                                                            modifier = Modifier.fillMaxWidth(),
                                                            singleLine = true,
                                                            placeholder = {
                                                                Text(
                                                                    when (smartFieldType(condition.field)) {
                                                                        "number" -> "Enter a number"
                                                                        else -> "Type a value"
                                                                    }
                                                                )
                                                            },
                                                            colors = soundprintOutlinedFieldColors()
                                                        )
                                                    }
                                                    if (group.conditions.size > 1) {
                                                        TextButton(
                                                            onClick = {
                                                                onDraftChange(draft.copy(groups = draft.groups.map { if (it.id == group.id) it.copy(conditions = it.conditions.filterNot { item -> item.id == condition.id }) else it }))
                                                            }
                                                        ) { Text("Remove this rule", color = MaterialTheme.colorScheme.error) }
                                                    }
                                                }
                                            }
                                            OutlinedButton(
                                                onClick = {
                                                    onDraftChange(draft.copy(groups = draft.groups.map { if (it.id == group.id) it.copy(conditions = it.conditions + freshCondition()) else it }))
                                                },
                                                modifier = Modifier.fillMaxWidth(),
                                                shape = RoundedCornerShape(12.dp)
                                            ) {
                                                SoundprintIcon(SoundprintIcons.Plus, null, modifier = Modifier.size(15.dp))
                                                Spacer(Modifier.width(6.dp))
                                                Text("Add another rule", fontSize = 12.sp)
                                            }
                                        }
                                    }
                                }
            
                                Column(
                                    Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
                                        .background(MaterialTheme.colorScheme.surface)
                                        .border(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = .7f), RoundedCornerShape(16.dp))
                                ) {
                                    Row(
                                        Modifier.fillMaxWidth().clickable { advancedOpen = !advancedOpen }.padding(14.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column(Modifier.weight(1f)) {
                                            Text("Advanced options", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
                                            Text("Combine groups, sort songs and set a limit", fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        }
                                        Text(if (advancedOpen) "Hide" else "Show", fontSize = 11.sp, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
                                    }
                                    if (advancedOpen) {
                                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .6f))
                                        Column(Modifier.fillMaxWidth().padding(13.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                            Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                                                Text("When there are multiple groups", fontSize = 11.sp, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onSurface)
                                                NativeChoice(draft.groupsJoin.name, listOf("AND" to "Match every group", "OR" to "Match any group")) { value ->
                                                    onDraftChange(draft.copy(groupsJoin = SmartJoin.valueOf(value)))
                                                }
                                            }
                                            OutlinedButton(
                                                onClick = { onDraftChange(draft.copy(groups = draft.groups + freshGroup())) },
                                                modifier = Modifier.fillMaxWidth(),
                                                shape = RoundedCornerShape(12.dp)
                                            ) {
                                                SoundprintIcon(SoundprintIcons.Plus, null, modifier = Modifier.size(15.dp))
                                                Spacer(Modifier.width(6.dp))
                                                Text("Add a separate rule group", fontSize = 12.sp)
                                            }
                                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .6f))
                                            Text("SORT SONGS", fontSize = 10.sp, letterSpacing = 1.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                            NativeChoice(
                                                draft.sortField.name,
                                                SmartSortField.entries.map { it.name to it.name.lowercase().replace('_', ' ').replaceFirstChar(Char::uppercase) }
                                            ) { value -> onDraftChange(draft.copy(sortField = SmartSortField.valueOf(value))) }
                                            NativeChoice(
                                                if (draft.ascending) "asc" else "desc",
                                                listOf("asc" to "Ascending · A to Z / lowest first", "desc" to "Descending · Z to A / highest first")
                                            ) { value -> onDraftChange(draft.copy(ascending = value == "asc")) }
                                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .6f))
                                            Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                                                Text("MAXIMUM SONGS", fontSize = 10.sp, letterSpacing = 1.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                                OutlinedTextField(
                                                    value = limitText,
                                                    onValueChange = {
                                                        limitText = it.filter(Char::isDigit).take(4)
                                                        onDraftChange(draft.copy(limit = limitText.toIntOrNull()?.coerceIn(1, 1000)))
                                                    },
                                                    modifier = Modifier.fillMaxWidth(),
                                                    singleLine = true,
                                                    placeholder = { Text("No limit") },
                                                    colors = soundprintOutlinedFieldColors()
                                                )
                                                Text("Leave empty to include every matching song.", fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                            }
                                            Text(
                                                "Mood and energy rules use saved music analysis. Tempo and lyrics filters only match songs with those details available.",
                                                fontSize = 10.sp,
                                                lineHeight = 15.sp,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    }
                                }
                                if (!valid) {
                                    Text(
                                        if (draft.name.isBlank()) "Add a playlist name to continue." else "Complete every rule value before saving.",
                                        fontSize = 11.sp,
                                        color = MaterialTheme.colorScheme.error
                                    )
                                }
                            }
        },
        actions = listOf(
            SoundprintTabAction("Cancel", onDismiss, SoundprintTabActionStyle.SECONDARY),
            SoundprintTabAction(
                if (editing) "Save changes" else "Create playlist",
                onSave,
                SoundprintTabActionStyle.PRIMARY,
                enabled = valid
            )
        )
    )
}

@Composable
private fun NativeChoice(value: String, options: List<Pair<String, String>>, paidPresets: Boolean = false, onSelect: (String) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    val label = options.firstOrNull { it.first == value }?.second ?: value
    Box {
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(9.dp)).background(MaterialTheme.colorScheme.surface)
            
            .clickable { expanded = true }.padding(horizontal = 10.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(label, Modifier.weight(1f), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
            SoundprintDropdownArrow(expanded)
        }
        SoundprintDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            options.forEach { (key, text) ->
                if (paidPresets) {
                    SoundprintMenuItem(text, proKey = if (key == "custom") null else "playlist_style:$key") {
                        expanded = false
                        onSelect(key)
                    }
                } else DropdownMenuItem(text = { Text(text, fontSize = 12.sp) }, onClick = { onSelect(key); expanded = false })
            }
        }
    }
}

@Composable
private fun AddSongsDialog(
    allTracks: List<MusicTrack>,
    existingIds: List<String>,
    query: String,
    onQuery: (String) -> Unit,
    selection: SoundprintSongSelection,
    onChange: (SoundprintSongSelection) -> Unit,
    onAdd: (List<MusicTrack>) -> Unit,
    onDismiss: () -> Unit
) {
    val available = remember(allTracks, existingIds) {
        val excluded = existingIds.toHashSet()
        allTracks.filterNot { it.id in excluded }.associateBy { it.id }
    }
    val current = remember(available, selection) { selection.retain(available.keys) }
    val candidates = remember(available, query) {
        available.values.filter { soundprintSearchMatches(query, it.title, it.artist, it.album) }
    }
    val shown = remember(candidates) { candidates.mapTo(linkedSetOf()) { it.id } }
    SoundprintAlertTab(
        context = SoundprintTabContext.PLAYLIST,
        onDismissRequest = onDismiss,
        title = { Text("Add songs · ${current.ids.size} selected") },
        text = {
            Column(Modifier.fillMaxWidth().heightIn(max = 480.dp)) {
                PlaylistSearchBox(query, onQuery, "Search songs to add…")
                SoundprintSelectionControls(current, shown, true, onChange)
                LazyColumn(Modifier.weight(1f, fill = false)) {
                    items(candidates, key = { it.id }) { track ->
                        val checked = track.id in current.ids
                        Row(Modifier.fillMaxWidth().toggleable(value = checked, role = Role.Checkbox, onValueChange = {
                            onChange(current.toggle(track.id))
                        }).padding(vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
                            NativeArtwork(track.artworkUri, track.id, Modifier.size(42.dp), 8)
                            Column(Modifier.weight(1f).padding(start = 9.dp)) {
                                Text(track.title, fontSize = 12.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(track.artist, fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            SoundprintFavoriteIcon(filled = track.isFavorite, modifier = Modifier.size(13.dp), tint = MaterialTheme.colorScheme.primary, hideWhenEmpty = true)
if (track.isFavorite) Spacer(Modifier.width(6.dp))
                            Checkbox(checked, onCheckedChange = null)
                        }
                    }
                    if (candidates.isEmpty()) item {
                        Text(if (available.isEmpty()) "No more songs to add." else "No songs match this search.", Modifier.padding(14.dp))
                    }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = current.ids.isNotEmpty(), onClick = { onAdd(current.ids.mapNotNull(available::get)) }) {
                Text("Add ${current.ids.size}")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

@Composable
private fun EmptyPlaylistState() {
    Column(Modifier.fillMaxWidth().padding(vertical = 34.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(60.dp).clip(RoundedCornerShape(20.dp)).background(MaterialTheme.colorScheme.surfaceVariant), contentAlignment = Alignment.Center) {
            SoundprintIcon(SoundprintIcons.ListMusic, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(26.dp))
        }
        Text("This playlist is empty", Modifier.padding(top = 12.dp), fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        Text("Add songs from your library to start building it.", Modifier.padding(top = 4.dp), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun NativeTrackRow(
    track: MusicTrack,
    onClick: () -> Unit,
    onRemove: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    trailing: (@Composable () -> Unit)? = null,
    playbackMarker: String? = null
) {
    Row(modifier.weightlessClickRow(onClick), verticalAlignment = Alignment.CenterVertically) {
        NativeArtwork(track.artworkUri, track.id, Modifier.size(44.dp), 8)
        Column(Modifier.weight(1f).padding(start = 10.dp, end = 7.dp)) {
            Text(track.title, fontSize = 12.sp, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text("${track.artist}${if (track.album.isNotBlank()) " · ${track.album}" else ""}", fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (playbackMarker != null) {
                Text(playbackMarker, modifier = Modifier.padding(top = 3.dp), fontSize = 9.sp, color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.86f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        SoundprintFavoriteIcon(filled = track.isFavorite, modifier = Modifier.size(14.dp), tint = MaterialTheme.colorScheme.primary, hideWhenEmpty = true)
if (track.isFavorite) Spacer(Modifier.width(7.dp))
        Text(formatNativeDuration(track.durationMs), fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (onRemove != null) {
            SoundprintIcon(SoundprintIcons.X, "Remove", Modifier.padding(start = 7.dp).size(17.dp).clickable(onClick = onRemove), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        trailing?.invoke()
    }
}

internal fun smartPlaylistPlaybackMarker(
    track: MusicTrack,
    stats: LibraryListeningStats?,
    now: Long = System.currentTimeMillis()
): String {
    val lastPlayedAt = stats?.lastPlayedAt ?: track.lastPlayedAt?.takeIf { it > 0L }
    val plays = maxOf(stats?.plays ?: 0, track.playCount)
    return when {
        lastPlayedAt != null -> "Last played · " + DateUtils.getRelativeTimeSpanString(lastPlayedAt, now, DateUtils.DAY_IN_MILLIS).toString()
        plays <= 0 -> "Never played"
        else -> "Last played"
    }
}

private fun Modifier.weightlessClickRow(onClick: () -> Unit): Modifier = this.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable(onClick = onClick).padding(horizontal = 8.dp, vertical = 8.dp)

@Composable
private fun PlaylistPageHeader(
    title: String,
    subtitle: String,
    action: (() -> Unit)? = null,
    back: (() -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null
) {
    Column {
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            if (back != null) {
                Box(Modifier.size(36.dp).clip(CircleShape).clickable(onClick = back), contentAlignment = Alignment.Center) {
                    SoundprintIcon(SoundprintIcons.ArrowLeft, null, tint = MaterialTheme.colorScheme.onSurface)
                }
                Spacer(Modifier.width(8.dp))
            }
            Column(Modifier.weight(1f)) {
                Text(title, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.3).sp, color = MaterialTheme.colorScheme.onBackground, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (subtitle.isNotBlank()) Text(subtitle, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (action != null) Box(Modifier.size(36.dp).clip(CircleShape).clickable(onClick = action), contentAlignment = Alignment.Center) {
                SoundprintIcon(SoundprintIcons.Plus, "New playlist", tint = MaterialTheme.colorScheme.onSurface, modifier = Modifier.size(20.dp))
            }
            trailing?.invoke()
        }
        Spacer(Modifier.height(0.dp))
    }
}

@Composable
private fun PlaylistSearchBox(value: String, onValueChange: (String) -> Unit, placeholder: String) {
    SoundprintSearchField(value, onValueChange, placeholder, compact = true)
}

@Composable
internal fun NativeArtwork(uri: String?, seed: String, modifier: Modifier = Modifier, radius: Int = 12) {
    val context = LocalContext.current
    val access = LocalSoundprintProUiAccess.current
    // Embedded covers cached as local files remain visible to everyone. Soundprint-generated
    // and user-selected artwork use content/resource URIs and are Pro-only in the app UI.
    val visibleUri = uri?.takeIf { access.entitled || it.startsWith("/") }
    val bitmap by produceState<ImageBitmap?>(null, visibleUri, seed) {
        value = withContext(Dispatchers.IO) {
            try {
                if (visibleUri.isNullOrBlank()) return@withContext null
                fun open() = if (visibleUri.startsWith("/")) {
                    File(visibleUri).inputStream()
                } else {
                    context.contentResolver.openInputStream(Uri.parse(visibleUri))
                }
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                open()?.use { BitmapFactory.decodeStream(it, null, bounds) }
                if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@withContext null
                // Playlist covers are thumbnails; never decode the original full-size image.
                var sampleSize = 1
                while (maxOf(bounds.outWidth, bounds.outHeight) / sampleSize > 1_024) {
                    sampleSize *= 2
                }
                val options = BitmapFactory.Options().apply {
                    inSampleSize = sampleSize
                    inPreferredConfig = android.graphics.Bitmap.Config.RGB_565
                }
                open()?.use { BitmapFactory.decodeStream(it, null, options)?.asImageBitmap() }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
        }
    }
    Box(modifier.clip(RoundedCornerShape(radius.dp)).background(MaterialTheme.colorScheme.surfaceVariant), contentAlignment = Alignment.Center) {
        val loadedBitmap = bitmap
        if (loadedBitmap != null) {
            Image(loadedBitmap, contentDescription = null, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        } else {
            // Missing or unavailable artwork uses the Lucide track-note placeholder.
            // Bundled custom covers are only stored as artwork when the Pro feature is enabled.
            SoundprintIcon(
                SoundprintIcons.Music2,
                contentDescription = "No artwork",
                modifier = Modifier.size(26.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

private fun formatNativeDuration(durationMs: Long): String {
    val total = (durationMs / 1000L).coerceAtLeast(0L)
    return "${total / 60}:${(total % 60).toString().padStart(2, '0')}"
}
