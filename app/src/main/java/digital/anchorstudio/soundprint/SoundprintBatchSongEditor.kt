package digital.anchorstudio.soundprint

import androidx.compose.foundation.layout.heightIn
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.combinedClickable
import androidx.compose.material3.Checkbox
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun SoundprintSongsLibraryScreen(
    library: MusicLibraryManager,
    playback: SoundprintPlaybackConnection,
    onImport: () -> Unit,
    onBack: () -> Unit,
    twinSenseController: TwinSenseScanController,
    initialRecycleBinOpen: Boolean = false,
    onInitialRecycleBinConsumed: () -> Unit = {},
    onRecycleBinBack: (() -> Unit)? = null
) {
    val proAccess = LocalSoundprintProUiAccess.current
    val scope = rememberCoroutineScope()
    var query by remember { mutableStateOf("") }
    var tracks by remember { mutableStateOf(emptyList<MusicTrack>()) }
    var recycleItems by remember { mutableStateOf(emptyList<RecycleBinEntry>()) }
    var loading by remember { mutableStateOf(true) }
    var sortBy by remember { mutableStateOf("Title") }
    var descending by remember { mutableStateOf(false) }
    val songsListState = rememberLazyListState()
    var pendingScrollAnchorId by remember { mutableStateOf<String?>(null) }
    var sortMenuExpanded by remember { mutableStateOf(false) }
    var recycleOpen by remember { mutableStateOf(initialRecycleBinOpen) }
    var confirmEmptyBin by remember { mutableStateOf(false) }
    var confirmRestoreEntry by remember { mutableStateOf<RecycleBinEntry?>(null) }
    var confirmRestoreAll by remember { mutableStateOf(false) }
    var recycleActionBusy by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    var informationTrack by remember { mutableStateOf<MusicTrack?>(null) }
    var playlistTrack by remember { mutableStateOf<MusicTrack?>(null) }
    var playlistBatchIds by remember { mutableStateOf<List<String>>(emptyList()) }
    var playlistChoices by remember { mutableStateOf(emptyList<ManagedPlaylist>()) }
    var newPlaylistName by remember { mutableStateOf("") }
    var pendingPlaylistAddition by remember { mutableStateOf<Pair<List<String>, ManagedPlaylist>?>(null) }
    var pendingPlaylistCreation by remember { mutableStateOf<Pair<List<String>, String>?>(null) }
    var editTrack by remember { mutableStateOf<MusicTrack?>(null) }
    var pendingSongInfoSave by remember { mutableStateOf<Pair<MusicTrack, MusicTrack>?>(null) }
    var editTitle by remember { mutableStateOf("") }
    var editArtist by remember { mutableStateOf("") }
    var editAlbum by remember { mutableStateOf("") }
    var editGenre by remember { mutableStateOf("") }
    var artistTrack by remember { mutableStateOf<MusicTrack?>(null) }
    var artistTracks by remember { mutableStateOf(emptyList<MusicTrack>()) }
    var recycleTrackToConfirm by remember { mutableStateOf<MusicTrack?>(null) }
    val actions = LocalSongActions.current
    var selection by actions::selection
    val selectedIds = selection.ids
    var confirmBatchDelete by remember { mutableStateOf<List<String>?>(null) }
    var editTargets by remember { mutableStateOf(emptyList<MusicTrack>()) }
    var batchEditOpen by remember { mutableStateOf(false) }
    var pendingBatchChanges by remember { mutableStateOf<SoundprintBatchChanges?>(null) }
    var batchBusy by remember { mutableStateOf(false) }
    var batchProgress by remember { mutableStateOf(0f) }
    var confirmFileEdit by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val artworkRevision by library.artworkRevision.collectAsState()
    val metadataRevision by library.metadataRevision.collectAsState()
    val selectionMode = selection.active
    val selectedTracks = remember(tracks, selectedIds) { tracks.filter { it.id in selectedIds } }
    fun toggleSelection(track: MusicTrack) {
        if (!actions.busy) selection = selection.toggle(track.id)
    }

    fun runBatch(block: suspend () -> Unit) {
        if (actions.busy) return
        actions.busy = true
        actions.scope.launch {
            try {
                block()
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                SoundprintNotificationCenter.error("Song action failed", "Please try again.")
            } finally {
                batchBusy = false
                actions.busy = false
            }
        }
    }

    fun choosePlaylist(targets: List<MusicTrack>) {
        if (targets.isEmpty()) return
        runBatch {
            playlistChoices = withContext(Dispatchers.IO) { library.playlists() }
            newPlaylistName = ""
            playlistBatchIds = targets.map { it.id }
            playlistTrack = targets.first()
        }
    }

    suspend fun refreshLibrary() {
        val loaded = withContext(Dispatchers.IO) {
            library.allSongs() to library.recycleBin()
        }
        tracks = loaded.first
        if (selection.active) selection = selection.retain(tracks.mapTo(hashSetOf()) { it.id })
        recycleItems = loaded.second
    }

    // Keep the complete library in memory and filter it with the shared search
    // matcher. This avoids query-dependent database refresh races while typing.
    LaunchedEffect(library, artworkRevision, metadataRevision, actions.busy) {
        if (!actions.busy) {
            refreshLibrary()
            loading = false
        }
    }
    BackHandler(enabled = selectionMode && !recycleOpen) {
        if (!actions.busy) selection = SoundprintSongSelection()
    }
    LaunchedEffect(initialRecycleBinOpen) {
        if (initialRecycleBinOpen) {
            recycleOpen = true
            recycleItems = withContext(Dispatchers.IO) { library.recycleBin() }
            onInitialRecycleBinConsumed()
        }
    }

    LaunchedEffect(twinSenseController.resultsRequested) {
        if (twinSenseController.resultsRequested) recycleOpen = false
    }

    fun leaveRecycleBin() {
        if (onRecycleBinBack != null) onRecycleBinBack() else recycleOpen = false
    }
    BackHandler(enabled = recycleOpen) { leaveRecycleBin() }

    val matchingTracks = remember(tracks, query) {
        tracks.filter { track ->
            soundprintSearchMatches(
                query,
                track.title,
                track.artist,
                track.album,
                track.albumArtist,
                track.genre,
                track.folder,
                track.fileName
            )
        }
    }
    val visibleTracks = remember(matchingTracks, sortBy, descending, query) {
        val phrase = query.trim().replace(Regex("\\s+"), " ")
        val sorted = when {
            query.isNotBlank() && sortBy == "Title" -> matchingTracks.sortedWith(
                compareBy<MusicTrack> {
                    when {
                        it.title.equals(phrase, ignoreCase = true) -> 0
                        it.title.startsWith(phrase, ignoreCase = true) -> 1
                        it.title.contains(phrase, ignoreCase = true) -> 2
                        soundprintSearchMatches(query, it.title) -> 3
                        else -> 4
                    }
                }.thenBy { it.title.lowercase() }
            )
            sortBy == "Artist" -> matchingTracks.sortedWith(compareBy<MusicTrack> { it.artist.lowercase() }.thenBy { it.title.lowercase() })
            sortBy == "Album" -> matchingTracks.sortedWith(compareBy<MusicTrack> { it.album.lowercase() }.thenBy { it.trackNumber })
            sortBy == "Date added" -> matchingTracks.sortedBy { it.addedAt }
            sortBy == "Duration" -> matchingTracks.sortedBy { it.durationMs }
            else -> matchingTracks.sortedBy { it.title.lowercase() }
        }
        if (descending) sorted.asReversed() else sorted
    }

    LaunchedEffect(visibleTracks, pendingScrollAnchorId) {
        val anchorId = pendingScrollAnchorId ?: return@LaunchedEffect
        val anchorIndex = visibleTracks.indexOfFirst { it.id == anchorId }
        if (anchorIndex >= 0) songsListState.scrollToItem(anchorIndex)
        pendingScrollAnchorId = null
    }


    val shown = remember(visibleTracks) { visibleTracks.mapTo(linkedSetOf()) { it.id } }
    SoundprintPullToRefresh(
        hintKey = "songs",
        tracks = tracks,
        modifier = Modifier.fillMaxSize(),
        onRefresh = { refreshLibrary() }
    ) {
    if (recycleOpen) {
        SoundprintRecycleBinPage(
            items = recycleItems,
            onBack = { leaveRecycleBin() },
            onRestore = { entry -> confirmRestoreEntry = entry },
            onRestoreAll = { confirmRestoreAll = true },
            onEmpty = { confirmEmptyBin = true },
            actionsEnabled = !recycleActionBusy
        )
    } else androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxSize()) {
        val toolbarLimit = maxHeight * .65f
        Column(Modifier.fillMaxSize()) {
            // Keep part of the list reachable when a keyboard or large type crowds the toolbar.
            Column(Modifier.fillMaxWidth().heightIn(max = toolbarLimit).verticalScroll(rememberScrollState())) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        androidx.compose.material3.IconButton(onClick = { if (selectionMode) selection = SoundprintSongSelection() else onBack() }, enabled = !actions.busy, modifier = Modifier.size(38.dp)) {
                            SoundprintIcon(if (selectionMode) SoundprintIcons.X else SoundprintIcons.ArrowLeft, if (selectionMode) "Exit selection" else "Back")
                        }
                        Spacer(Modifier.width(8.dp))
                        Column(Modifier.weight(1f)) {
                            Text(if (selectionMode) "${selectedIds.size} selected" else "Songs", fontSize = 20.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onBackground)
                            Text(if (selectionMode) "Select songs to edit or organize" else if (tracks.size == 1) "1 song" else "${tracks.size} songs", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (!selectionMode) TextButton(enabled = tracks.isNotEmpty() && !actions.busy, onClick = { selection = selection.clear() }) { Text("Select") }
                    }
                    if (selectionMode) {
                        SoundprintSelectionControls(selection, shown, !actions.busy) { selection = it }
                    } else Button(
                        onClick = onImport,
                        modifier = Modifier.padding(start = 12.dp, top = 10.dp).heightIn(min = 42.dp),
                        shape = RoundedCornerShape(50),
                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.surface, contentColor = MaterialTheme.colorScheme.onSurface)
                    ) {
                        SoundprintIcon(SoundprintIcons.AddMusic, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Add music", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    }
                }

                Column(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(top = 8.dp, bottom = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    SoundprintSearchField(
                        value = query,
                        onValueChange = { query = it },
                        placeholder = "Search songs, artists, albums",
                        modifier = Modifier.fillMaxWidth(),
                        compact = true
                    )
                    SoundprintControlGroup(134.dp, 2, gap = 8.dp) {
                        Box(Modifier.weight(1f)) {
                            OutlinedButton(onClick = { sortMenuExpanded = true }, modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp), shape = RoundedCornerShape(24.dp), contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 7.dp, vertical = 4.dp)) {
                                SoundprintIcon(SoundprintIcons.ArrowDownUp, null, Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Sort: $sortBy", fontSize = 12.sp)
                            }
                            SoundprintDropdownMenu(expanded = sortMenuExpanded, onDismissRequest = { sortMenuExpanded = false }) {
                                listOf("Title", "Artist", "Album", "Date added", "Duration").forEach { option ->
                                    SoundprintMenuItem(label = if (sortBy == option) "✓ $option" else option) { sortBy = option; sortMenuExpanded = false }
                                }
                            }
                        }
                        OutlinedButton(onClick = {
                            pendingScrollAnchorId = songsListState.layoutInfo.visibleItemsInfo.firstOrNull()
                                ?.let { visibleTracks.getOrNull(it.index)?.id }
                            descending = !descending
                        }, modifier = Modifier.weight(1f).heightIn(min = 44.dp), shape = RoundedCornerShape(24.dp), contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 7.dp, vertical = 4.dp)) {
                            SoundprintIcon(SoundprintIcons.ArrowDownUp, null, Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(if (descending) "Descending" else "Ascending", fontSize = 12.sp)
                        }
                    }
                    if (!selectionMode || twinSenseController.resultsRequested) TwinSenseDropdown(
                        library = library,
                        controller = twinSenseController,
                        onLibraryChanged = { scope.launch { refreshLibrary() } },
                        onOpenRecycleBin = {
                            recycleOpen = true
                            scope.launch { recycleItems = withContext(Dispatchers.IO) { library.recycleBin() } }
                        }
                    )
                    if (selectionMode) {
                        val ready = selectedTracks.isNotEmpty() && !actions.busy
                        SoundprintControlGroup(99.dp, 3, gap = 6.dp) {
                            val inset = androidx.compose.foundation.layout.PaddingValues(horizontal = 4.dp)
                            Button(enabled = ready, onClick = { editTargets = selectedTracks; batchEditOpen = true },
                                modifier = Modifier.weight(1f), contentPadding = inset) { Text("Edit") }
                            OutlinedButton(enabled = ready, onClick = { choosePlaylist(selectedTracks) },
                                modifier = Modifier.weight(1.6f), contentPadding = inset) { Text("Add to playlist", fontSize = 12.sp) }
                            OutlinedButton(enabled = ready, onClick = { confirmBatchDelete = selectedTracks.map { it.id } },
                                modifier = Modifier.weight(1f), contentPadding = inset) {
                                Text("Delete", color = if (ready) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    } else SoundprintControlGroup(113.dp, 2, gap = 8.dp) {
                        Button(
                            onClick = { if (visibleTracks.isNotEmpty()) playback.playTracks(visibleTracks) },
                            enabled = visibleTracks.isNotEmpty(), modifier = Modifier.weight(1f).heightIn(min = 48.dp), shape = RoundedCornerShape(28.dp),
                            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary, contentColor = MaterialTheme.colorScheme.onPrimary)
                        ) {
                            SoundprintIcon(SoundprintIcons.Play, null, Modifier.size(17.dp))
                            Spacer(Modifier.width(5.dp))
                            Text("Play all", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
                        }
                        Button(
                            onClick = { if (visibleTracks.isNotEmpty()) playback.playTracks(visibleTracks, shuffle = true, randomStart = true) },
                            enabled = visibleTracks.isNotEmpty(), modifier = Modifier.weight(1f).heightIn(min = 48.dp), shape = RoundedCornerShape(28.dp),
                            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.surface, contentColor = MaterialTheme.colorScheme.onSurface)
                        ) {
                            SoundprintIcon(SoundprintIcons.Shuffle, null, Modifier.size(17.dp))
                            Spacer(Modifier.width(5.dp))
                            Text("Shuffle", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    if (status.isNotBlank()) Text(status, Modifier.padding(start = 3.dp), fontSize = 11.sp, color = MaterialTheme.colorScheme.primary)
                    if (query.isNotBlank()) Text(if (visibleTracks.size == 1) "1 match" else "${visibleTracks.size} matches", Modifier.padding(start = 3.dp), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (loading) {
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) { androidx.compose.material3.CircularProgressIndicator() }
            } else if (visibleTracks.isEmpty()) {
                Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 28.dp, vertical = 34.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SoundprintIcon(SoundprintIcons.Music2, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(32.dp))
                    Text(if (query.isBlank()) "No music found" else "No matches", fontWeight = FontWeight.SemiBold)
                    Text(if (query.isBlank()) "Add music to your device to see your songs here." else "Try another title, artist or album.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            } else {
                LazyColumn(
                    state = songsListState,
                    modifier = Modifier.weight(1f),
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(start = 12.dp, end = 12.dp, top = 4.dp, bottom = 28.dp),
                    verticalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    items(visibleTracks, key = { it.id }) { track ->
                        var menuExpanded by remember(track.id) { mutableStateOf(false) }
                        Row(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                                .background(androidx.compose.ui.graphics.Color.Transparent)
                                .then(if (selectionMode) Modifier.toggleable(
                                    value = track.id in selectedIds, enabled = !actions.busy, role = Role.Checkbox,
                                    onValueChange = { toggleSelection(track) }
                                ) else Modifier.combinedClickable(
                                    enabled = !actions.busy,
                                    onClick = { playback.playTracks(visibleTracks, visibleTracks.indexOfFirst { it.id == track.id }.coerceAtLeast(0), openNowPlayingIfSameTrackIsPlaying = true) },
                                    onLongClickLabel = "Select song", onLongClick = { toggleSelection(track) }
                                ))
                                .background(if (track.id in selectedIds) MaterialTheme.colorScheme.primary.copy(alpha = 0.12f) else androidx.compose.ui.graphics.Color.Transparent)
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (selectionMode) {
                                Checkbox(checked = track.id in selectedIds, onCheckedChange = null)
                                Spacer(Modifier.width(4.dp))
                            }
                            NativeArtwork(track.artworkUri, track.id, Modifier.size(48.dp), 10)
                            Column(Modifier.weight(1f).padding(start = 12.dp, end = 8.dp)) {
                                Text(track.title, fontSize = 14.sp, fontWeight = FontWeight.Medium, color = if (query.isNotBlank() && soundprintSearchMatches(query, track.title)) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(track.artist.ifBlank { "Unknown artist" } + if (track.album.isNotBlank() && track.album != "Unknown album") " · ${track.album}" else "", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            SoundprintFavoriteIcon(filled = track.isFavorite, modifier = Modifier.size(14.dp), tint = MaterialTheme.colorScheme.primary, hideWhenEmpty = true)
    if (track.isFavorite) Spacer(Modifier.width(8.dp))
                            run {
                                Text(formatBatchDuration(track.durationMs), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                if (!selectionMode) SoundprintThreeDotMenu(track = track) { action ->
                                    when (action) {
                                        "Play next" -> playback.enqueue(listOf(track), next = true)
                                        "Add to queue" -> playback.enqueue(listOf(track))
                                        "Favorite" -> scope.launch {
                                            withContext(Dispatchers.IO) { library.toggleFavorite(track.id) }
                                            refreshLibrary()
                                        }
                                        "Playlist" -> choosePlaylist(listOf(track))
                                        "Edit" -> {
                                            editTitle = track.title
                                            editArtist = track.artist
                                            editAlbum = track.album
                                            editGenre = track.genre
                                            editTrack = track
                                        }
                                        "Artist" -> scope.launch {
                                            artistTracks = withContext(Dispatchers.IO) {
                                                library.allSongs().filter { it.artist.equals(track.artist, ignoreCase = true) }
                                            }
                                            artistTrack = track
                                        }
                                        "Recycle" -> recycleTrackToConfirm = track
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

    val requestWriteAccess = rememberBatchWriteAccess()
    fun saveBatch(
        targets: List<BatchUndo>,
        changes: SoundprintBatchChanges,
        overwrite: Boolean,
        undo: Boolean = false
    ) {
        if (actions.busy) {
            SoundprintNotificationCenter.info("Wait for the current action to finish")
            return
        }
        // Undo can outlive this screen. The original grant belongs to the activity.
        val launchScope = if (undo) actions.scope else scope
        launchScope.launch {
            if (overwrite && !undo) {
                val allowed = try {
                    requestWriteAccess(targets.map { it.original })
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    SoundprintNotificationCenter.error("Couldn’t request file access", "Check access to the selected songs.")
                    return@launch
                }
                if (!allowed) {
                    SoundprintNotificationCenter.info("File access declined", "No changes made.")
                    return@launch
                }
            }
            runBatch {
                batchEditOpen = false
                batchBusy = true
                batchProgress = 0f
                val result = applySoundprintBatchMetadata(context, library, targets, changes, overwrite, undo) { done, total ->
                    batchProgress = done.toFloat() / total.coerceAtLeast(1)
                }
                val saved = result.saved
                if (!undo) selection = selection.completed(saved.mapTo(hashSetOf()) { it.original.id })
                val note = when {
                    result.recoveryNeeded -> "Check recovery backups in Audio Tag Editor."
                    result.needsRefresh -> "Rescan to refresh the library."
                    result.failed > 0 && overwrite -> "Check file access and format."
                    result.failed > 0 -> "Check the song details and try again."
                    else -> null
                }
                val summary = "${saved.size} updated" + if (result.failed > 0) " · ${result.failed} failed" else ""
                when {
                    saved.isEmpty() && result.failed == 0 -> SoundprintNotificationCenter.info("No matching changes")
                    saved.isEmpty() -> SoundprintNotificationCenter.warning(summary, note)
                    undo && note != null -> SoundprintNotificationCenter.warning("Undo · $summary", note)
                    undo -> SoundprintNotificationCenter.success("Batch edit undone")
                    else -> {
                        val undoAction = { saveBatch(saved, changes, overwrite, undo = true) }
                        if (note != null) SoundprintNotificationCenter.infoWithAction(summary, note, "Undo", undoAction)
                        else SoundprintNotificationCenter.successWithAction(
                            if (overwrite) "${saved.size} files updated" else "$summary in Soundprint", "Undo", undoAction
                        )
                    }
                }
            }
        }
    }

    if (batchEditOpen) SoundprintBatchEditSheet(editTargets, onDismiss = { batchEditOpen = false }) { changes ->
        pendingBatchChanges = changes
    }
    pendingBatchChanges?.let { changes ->
        val targets = editTargets.map { BatchUndo(it, null) }
        if (confirmFileEdit) SoundprintConfirmationDialog(
            action = SoundprintConfirmationAction.OVERWRITE_AUDIO_METADATA_BATCH,
            itemCount = targets.size,
            context = SoundprintTabContext.LIBRARY,
            onDismiss = { confirmFileEdit = false },
            onConfirm = {
                confirmFileEdit = false
                pendingBatchChanges = null
                saveBatch(targets, changes, overwrite = true)
            }
        ) else SoundprintTab(
            title = "Where should we save your edits?",
            context = SoundprintTabContext.AUDIO_EDITOR,
            onDismissRequest = { pendingBatchChanges = null },
            content = {
                Text("Soundprint only leaves your files untouched. Overwriting changes the tags other players can read.")
            },
            actionsContent = {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                    SoundprintTabActionButton(
                        SoundprintTabAction("Soundprint only", {
                            pendingBatchChanges = null
                            saveBatch(targets, changes, overwrite = false)
                        }, SoundprintTabActionStyle.PRIMARY), Modifier.fillMaxWidth()
                    )
                    SoundprintTabActionButton(
                        SoundprintTabAction("Overwrite file metadata", { confirmFileEdit = true }),
                        Modifier.fillMaxWidth()
                    )
                }
            }
        )
    }
    if (batchBusy) SoundprintTab(
        title = "Updating songs", subtitle = "Please keep Soundprint open.",
        context = SoundprintTabContext.LIBRARY, onDismissRequest = {}, dismissEnabled = false,
        content = {
            SoundprintLinearProgressIndicator(progress = { batchProgress }, modifier = Modifier.fillMaxWidth())
            Text((batchProgress * 100).toInt().toString() + "%", color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    )

    pendingSongInfoSave?.let { (previous, updated) ->
        SoundprintConfirmationDialog(
            action = SoundprintConfirmationAction.SAVE_SONG_METADATA,
            itemName = previous.title,
            context = SoundprintTabContext.LIBRARY,
            onDismiss = { pendingSongInfoSave = null },
            onConfirm = {
                pendingSongInfoSave = null
                scope.launch {
                    saving = true
                    runCatching { withContext(Dispatchers.IO) { library.updateSongMetadata(updated) } }
                        .onSuccess {
                            editTrack = null
                            refreshLibrary()
                            SoundprintNotificationCenter.successWithAction("Song information updated", "Undo") {
                                scope.launch {
                                    runCatching { withContext(Dispatchers.IO) { library.updateSongMetadata(previous) } }
                                        .onSuccess { refreshLibrary(); SoundprintNotificationCenter.success("Previous song information restored") }
                                        .onFailure { SoundprintNotificationCenter.error("Undo failed", "Could not restore song information.") }
                                }
                            }
                        }
                        .onFailure { status = "Could not save song information." }
                    saving = false
                }
            }
        )
    }
    editTrack?.let { track ->
        SoundprintEditSongInfoPanel(
            track = track,
            busy = saving,
            onDismiss = { if (!saving) editTrack = null },
            onSave = { updated -> pendingSongInfoSave = track to updated }
        )
    }

    playlistTrack?.let { track ->
        SoundprintAlertTab(
            context = SoundprintTabContext.LIBRARY,
            onDismissRequest = { playlistTrack = null },
            title = { Text("Add to playlist") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (playlistChoices.isEmpty()) {
                        Text("Create a playlist to add this song.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    } else {
                        playlistChoices.forEach { playlist ->
                            TextButton(
                                onClick = {
                                    pendingPlaylistAddition = (playlistBatchIds.ifEmpty { listOf(track.id) }) to playlist
                                    playlistTrack = null
                                },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                SoundprintIcon(SoundprintIcons.ListMusic, null, Modifier.size(16.dp))
                                Spacer(Modifier.width(8.dp))
                                Text(playlist.name, modifier = Modifier.weight(1f))
                            }
                        }
                    }
                    OutlinedTextField(
                        value = newPlaylistName,
                        onValueChange = { newPlaylistName = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("New playlist") },
                        singleLine = true
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = newPlaylistName.isNotBlank(),
                    onClick = {
                        pendingPlaylistCreation = (playlistBatchIds.ifEmpty { listOf(track.id) }) to newPlaylistName.trim()
                        playlistTrack = null
                    }
                ) { Text("Create and add") }
            },
            dismissButton = { TextButton(onClick = { playlistTrack = null }) { Text("Cancel") } }
        )
    }

    pendingPlaylistAddition?.let { (ids, playlist) ->
        SoundprintConfirmationDialog(
            action = if (ids.size == 1) SoundprintConfirmationAction.ADD_TRACK_TO_PLAYLIST else SoundprintConfirmationAction.ADD_TRACKS_TO_PLAYLIST,
            itemName = if (ids.size == 1) selectedTracks.firstOrNull { it.id == ids.first() }?.title ?: "selected song" else "your selection",
            itemCount = ids.size,
            context = SoundprintTabContext.LIBRARY,
            onDismiss = { pendingPlaylistAddition = null },
            onConfirm = {
                pendingPlaylistAddition = null
                runBatch {
                    runCatching { withContext(Dispatchers.IO) { library.addToPlaylist(playlist.id, ids) } }
                        .onSuccess { newlyAddedIds ->
                            if (newlyAddedIds.isNotEmpty()) selection = selection.completed(ids.toSet())
                            refreshLibrary()
                            if (newlyAddedIds.isNotEmpty()) {
                                SoundprintNotificationCenter.successWithAction(
                                    if (newlyAddedIds.size == 1) "Song added to playlist" else "${newlyAddedIds.size} songs added to playlist",
                                    "Undo"
                                ) {
                                    actions.scope.launch {
                                        runCatching { withContext(Dispatchers.IO) { newlyAddedIds.forEach { id -> library.removeFromPlaylist(playlist.id, id) } } }
                                            .onSuccess { refreshLibrary(); SoundprintNotificationCenter.success("Playlist additions undone") }
                                            .onFailure { SoundprintNotificationCenter.error("Undo failed", "Could not undo playlist additions.") }
                                    }
                                }
                            } else SoundprintNotificationCenter.info("Those songs are already in this playlist")
                        }
                        .onFailure { status = "Could not add songs to playlist." }
                }
            }
        )
    }
    pendingPlaylistCreation?.let { (ids, name) ->
        SoundprintConfirmationDialog(
            action = SoundprintConfirmationAction.CREATE_NAMED_PLAYLIST_WITH_TRACKS,
            itemName = name,
            itemCount = ids.size,
            context = SoundprintTabContext.LIBRARY,
            onDismiss = { pendingPlaylistCreation = null },
            onConfirm = {
                pendingPlaylistCreation = null
                runBatch {
                    runCatching { withContext(Dispatchers.IO) { library.createPlaylist(name, ids) } }
                        .onSuccess { createdId ->
                            selection = selection.completed(ids.toSet())
                            refreshLibrary()
                            SoundprintNotificationCenter.successWithAction("Playlist created", "Undo") {
                                actions.scope.launch {
                                    runCatching { withContext(Dispatchers.IO) { library.deletePlaylist(createdId) } }
                                        .onSuccess { refreshLibrary(); SoundprintNotificationCenter.success("Playlist creation undone") }
                                        .onFailure { SoundprintNotificationCenter.error("Undo failed", "Could not remove the created playlist.") }
                                }
                            }
                        }
                        .onFailure { status = "Could not create playlist." }
                }
            }
        )
    }

    artistTrack?.let { track ->
        AlertDialog(
            onDismissRequest = { artistTrack = null },
            title = { Text(track.artist.ifBlank { "Unknown artist" }) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("${artistTracks.size} songs in your library", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    artistTracks.take(8).forEach { artistSong ->
                        Text("${artistSong.title} · ${formatBatchDuration(artistSong.durationMs)}", fontSize = 12.sp)
                    }
                    if (artistTracks.size > 8) Text("And ${artistTracks.size - 8} more…", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    if (artistTracks.isNotEmpty()) playback.playTracks(artistTracks)
                    artistTrack = null
                }) { Text("Play artist") }
            },
            dismissButton = { TextButton(onClick = { artistTrack = null }) { Text("Close") } }
        )
    }

    recycleTrackToConfirm?.let { track ->
        SoundprintConfirmationDialog(
            action = SoundprintConfirmationAction.MOVE_TRACK_TO_RECYCLE_BIN,
            itemName = track.title,
            context = SoundprintTabContext.LIBRARY,
            onDismiss = { recycleTrackToConfirm = null },
            onConfirm = {
                recycleTrackToConfirm = null
                playback.removeTrackFromQueue(track.id)
                scope.launch {
                    withContext(Dispatchers.IO) { library.moveToRecycleBin(track.id, "Removed from song menu") }
                    refreshLibrary()
                    SoundprintNotificationCenter.successWithAction("Moved to Recycle Bin", "Undo") {
                        scope.launch {
                            runCatching { withContext(Dispatchers.IO) { library.restoreFromRecycleBin(track.id) } }
                                .onSuccess { refreshLibrary(); SoundprintNotificationCenter.success("Song restored") }
                                .onFailure { SoundprintNotificationCenter.error("Undo failed", "Could not restore the song.") }
                        }
                    }
                }
            }
        )
    }
    confirmBatchDelete?.let { targets ->
        SoundprintConfirmationDialog(
            action = SoundprintConfirmationAction.MOVE_TRACKS_TO_RECYCLE_BIN,
            itemCount = targets.size,
            context = SoundprintTabContext.LIBRARY,
            onDismiss = { confirmBatchDelete = null },
            onConfirm = {
                confirmBatchDelete = null
                runBatch {
                    val ids = withContext(Dispatchers.IO) {
                        targets.filter { id -> runCatching { library.moveToRecycleBin(id, "Batch delete") }.isSuccess }
                    }
                    playback.removeTracksFromQueue(ids.toSet())
                    selection = selection.completed(ids.toSet())
                    refreshLibrary()
                    val failures = targets.size - ids.size
                    if (ids.isEmpty()) SoundprintNotificationCenter.error("Could not move the selected songs")
                    else SoundprintNotificationCenter.successWithAction(
                        "${ids.size} moved to Recycle Bin" + if (failures > 0) " · $failures failed" else "", "Undo"
                    ) {
                        actions.scope.launch {
                            val restored = mutableListOf<String>()
                            val failed = mutableListOf<String>()
                            ids.forEach { id ->
                                runCatching { withContext(Dispatchers.IO) { library.restoreFromRecycleBin(id) } }
                                    .onSuccess { restored += id }
                                    .onFailure { failed += id }
                            }
                            refreshLibrary()
                            if (failed.isEmpty()) SoundprintNotificationCenter.success("${restored.size} songs restored")
                            else SoundprintNotificationCenter.error("Undo incomplete", "${restored.size} restored · ${failed.size} could not be restored")
                        }
                    }
                }
            }
        )
    }

    confirmRestoreEntry?.let { entry ->
        SoundprintTab(
            title = "Restore song?",
            subtitle = entry.track.title,
            context = SoundprintTabContext.LIBRARY,
            onDismissRequest = { if (!recycleActionBusy) confirmRestoreEntry = null },
            dismissEnabled = !recycleActionBusy,
            content = {
                Text(
                    "Restore this song to your Soundprint library? It will be removed from the Recycle Bin and become available in your library again.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 13.sp,
                    lineHeight = 19.sp
                )
            },
            actions = listOf(
                SoundprintTabAction(
                    label = "Cancel",
                    onClick = { confirmRestoreEntry = null },
                    style = SoundprintTabActionStyle.SECONDARY,
                    enabled = !recycleActionBusy
                ),
                SoundprintTabAction(
                    label = if (recycleActionBusy) "Restoring…" else "Restore song",
                    onClick = {
                        confirmRestoreEntry = null
                        recycleActionBusy = true
                        scope.launch {
                            runCatching {
                                withContext(Dispatchers.IO) { library.restoreFromRecycleBin(entry.track.id) }
                                refreshLibrary()
                            }.onSuccess {
                                SoundprintNotificationCenter.success("Song restored", "${entry.track.title} is back in your Soundprint library.")
                            }.onFailure { error ->
                                SoundprintNotificationCenter.error("Could not restore song", "Please try again.")
                            }
                            recycleActionBusy = false
                        }
                    },
                    style = SoundprintTabActionStyle.PRIMARY,
                    enabled = !recycleActionBusy,
                    icon = SoundprintIcons.ArchiveRestore
                )
            )
        )
    }

    if (confirmRestoreAll) {
        val restoreCount = recycleItems.size
        SoundprintTab(
            title = "Restore all songs?",
            context = SoundprintTabContext.LIBRARY,
            onDismissRequest = { if (!recycleActionBusy) confirmRestoreAll = false },
            dismissEnabled = !recycleActionBusy,
            content = {
                Text(
                    "Restore all $restoreCount songs to your Soundprint library? They will be removed from the Recycle Bin and available in your library again.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 13.sp,
                    lineHeight = 19.sp
                )
            },
            actions = listOf(
                SoundprintTabAction("Cancel", { confirmRestoreAll = false }, SoundprintTabActionStyle.SECONDARY, enabled = !recycleActionBusy),
                SoundprintTabAction(
                    label = if (recycleActionBusy) "Restoring…" else "Restore all",
                    onClick = {
                        confirmRestoreAll = false
                        val entries = recycleItems.toList()
                        recycleActionBusy = true
                        scope.launch {
                            try {
                                val results = withContext(Dispatchers.IO) {
                                    entries.map { entry ->
                                        entry to runCatching { library.restoreFromRecycleBin(entry.track.id) }
                                    }
                                }
                                val refreshResult = runCatching { refreshLibrary() }
                                if (refreshResult.isFailure) {
                                    SoundprintNotificationCenter.error(
                                        "Songs restored, but library refresh failed",
                                        "Reopen the Recycle Bin to refresh its contents."
                                    )
                                } else {
                                    val restored = results.count { it.second.isSuccess }
                                    val failed = results.size - restored
                                    when {
                                        failed == 0 -> SoundprintNotificationCenter.success("All songs restored", "$restored songs are back in your Soundprint library.")
                                        restored == 0 -> SoundprintNotificationCenter.error("Could not restore songs", "None of the $failed songs could be restored.")
                                        else -> SoundprintNotificationCenter.warning("Some songs were restored", "$restored restored; $failed could not be restored. Check the Recycle Bin for remaining songs.")
                                    }
                                }
                            } catch (error: Exception) {
                                SoundprintNotificationCenter.error("Could not restore all songs", "Please try again.")
                            } finally {
                                recycleActionBusy = false
                            }
                        }
                    },
                    style = SoundprintTabActionStyle.PRIMARY,
                    enabled = !recycleActionBusy,
                    icon = SoundprintIcons.ArchiveRestore
                )
            )
        )
    }

    if (confirmEmptyBin) {
        val deleteCount = recycleItems.size
        SoundprintConfirmationDialog(
            action = SoundprintConfirmationAction.EMPTY_RECYCLE_BIN,
            itemCount = deleteCount,
            context = SoundprintTabContext.LIBRARY,
            onDismiss = { if (!recycleActionBusy) confirmEmptyBin = false },
            confirmEnabled = !recycleActionBusy,
            busy = recycleActionBusy,
            busyLabel = "Deleting…",
            onConfirm = {
                confirmEmptyBin = false
                recycleActionBusy = true
                scope.launch {
                    val snapshot = runCatching {
                        withContext(Dispatchers.IO) { captureRecycleBinUndoSnapshot(library, recycleItems) }
                    }
                    runCatching {
                        val backup = snapshot.getOrThrow()
                        withContext(Dispatchers.IO) { library.emptyRecycleBin() }
                        refreshLibrary()
                        backup
                    }.onSuccess { backup ->
                        SoundprintNotificationCenter.successWithAction("Recycle Bin emptied", "Undo") {
                            scope.launch {
                                runCatching {
                                    withContext(Dispatchers.IO) {
                                        java.io.ByteArrayInputStream(backup).use { library.restoreRecycleBinUndoBackup(it) }
                                    }
                                }
                                    .onSuccess { refreshLibrary(); SoundprintNotificationCenter.success("Recycle Bin restored") }
                                    .onFailure { SoundprintNotificationCenter.error("Undo failed", "Could not restore the Recycle Bin.") }
                            }
                        }
                    }.onFailure { error ->
                        SoundprintNotificationCenter.error("Could not empty Recycle Bin", "Please try again.")
                    }
                    recycleActionBusy = false
                }
            }
        )
    }
}

@Composable
private fun SoundprintRecycleBinPage(
    items: List<RecycleBinEntry>,
    onBack: () -> Unit,
    onRestore: (RecycleBinEntry) -> Unit,
    onRestoreAll: () -> Unit,
    onEmpty: () -> Unit,
    actionsEnabled: Boolean
) {
    val sortedItems = remember(items) { items.sortedByDescending { it.removedAt } }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        item {
            Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    androidx.compose.material3.IconButton(onClick = onBack, modifier = Modifier.size(38.dp)) {
                        SoundprintIcon(SoundprintIcons.ArrowLeft, "Back")
                    }
                    Spacer(Modifier.width(8.dp))
                    Column(Modifier.weight(1f)) {
                        Text("Recycle Bin", fontSize = 20.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onBackground)
                        Text("${sortedItems.size} ${if (sortedItems.size == 1) "song" else "songs"} · kept for 30 days",
                            fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            Surface(
                Modifier.padding(horizontal = 16.dp).fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surface
            ) {
                Row(Modifier.padding(15.dp), verticalAlignment = Alignment.Top) {
                    Box(Modifier.size(40.dp).clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.primary.copy(alpha = 0.10f)), contentAlignment = Alignment.Center) {
                        SoundprintIcon(SoundprintIcons.Trash, null, Modifier.size(20.dp), MaterialTheme.colorScheme.primary)
                    }
                    Column(Modifier.weight(1f).padding(start = 12.dp, end = 4.dp)) {
                        Text("Your deleted songs", fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                        Text("Restore songs to your library within 30 days. Original audio files on your device are never deleted.",
                            Modifier.padding(top = 4.dp), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            if (sortedItems.isNotEmpty()) {
                SoundprintControlGroup(132.dp, 2, Modifier.padding(horizontal = 16.dp, vertical = 10.dp), gap = 10.dp) {
                    OutlinedButton(
                        onClick = onRestoreAll,
                        enabled = actionsEnabled,
                        modifier = Modifier.weight(1f).heightIn(min = 44.dp),
                        shape = RoundedCornerShape(24.dp),
                        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 8.dp)
                    ) {
                        SoundprintIcon(SoundprintIcons.ArchiveRestore, null, Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Restore all", fontSize = 12.sp)
                    }
                    Button(
                        onClick = onEmpty,
                        enabled = actionsEnabled,
                        modifier = Modifier.weight(1f).heightIn(min = 44.dp),
                        shape = RoundedCornerShape(24.dp),
                        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 8.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.errorContainer,
                            contentColor = MaterialTheme.colorScheme.onErrorContainer
                        )
                    ) {
                        SoundprintIcon(SoundprintIcons.Trash, null, Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Delete all", fontSize = 12.sp)
                    }
                }
            }
        }
        if (sortedItems.isEmpty()) {
            item {
                Column(
                    Modifier.fillMaxWidth().padding(horizontal = 28.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Box(
                        Modifier.size(76.dp).clip(RoundedCornerShape(24.dp))
                            .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.10f)),
                        contentAlignment = Alignment.Center
                    ) {
                        SoundprintIcon(SoundprintIcons.Trash, null, Modifier.size(34.dp), MaterialTheme.colorScheme.primary)
                    }
                    Text("Recycle Bin is empty", Modifier.padding(top = 18.dp),
                        fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                    Text("Songs you remove from your library will show up here.",
                        Modifier.padding(top = 6.dp), fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                    Button(
                        onClick = onBack,
                        modifier = Modifier.padding(top = 20.dp).heightIn(min = 46.dp),
                        shape = RoundedCornerShape(16.dp),
                        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 22.dp)
                    ) {
                        SoundprintIcon(SoundprintIcons.Music2, null, Modifier.size(17.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Browse songs", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        } else {
            items(sortedItems, key = { it.track.id }) { entry ->
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 12.dp).clip(RoundedCornerShape(16.dp)).background(MaterialTheme.colorScheme.surface).padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    NativeArtwork(entry.track.artworkUri, entry.track.id, Modifier.size(48.dp), 10)
                    Column(Modifier.weight(1f).padding(start = 12.dp, end = 8.dp)) {
                        Text(entry.track.title, fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text("${entry.track.artist} · ${formatBatchDuration(entry.track.durationMs)}",
                            fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text("${entry.reason} · ${batchDaysRemaining(entry.removedAt)} days left",
                            Modifier.padding(top = 3.dp), fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                    TextButton(onClick = { onRestore(entry) }, enabled = actionsEnabled) {
                        SoundprintIcon(SoundprintIcons.ArchiveRestore, null, Modifier.size(15.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Restore", fontSize = 11.sp)
                    }
                }
            }
        }
    }
}


private fun formatBatchDuration(durationMs: Long): String {
    val seconds = (durationMs / 1000L).coerceAtLeast(0L)
    return "${seconds / 60}:${(seconds % 60).toString().padStart(2, '0')}"
}

private fun batchDaysRemaining(removedAt: Long): Int =
    maxOf(0, 30 - ((System.currentTimeMillis() - removedAt) / 86_400_000L).toInt())
