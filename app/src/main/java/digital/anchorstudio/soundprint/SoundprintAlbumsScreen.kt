package digital.anchorstudio.soundprint

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch

@Composable
fun SoundprintAlbumsScreen(
    libraryManager: MusicLibraryManager,
    playback: SoundprintPlaybackConnection,
    onImportFiles: () -> Unit,
    libraryTrackCount: Int,
    initialAlbumId: String? = null,
    onInitialAlbumConsumed: () -> Unit = {},
    onBackToHome: (() -> Unit)? = null,
    selectedAlbumId: String? = null,
    onSelectedAlbumIdChange: (String?) -> Unit = {}
) {
    var albums by remember { mutableStateOf(emptyList<LibraryAlbum>()) }
    var query by remember { mutableStateOf("") }
    var albumsRefreshKey by remember { mutableStateOf(0) }

    // Keep the selected album at app-navigation scope so it survives Now Playing.
    // Android system Back closes the album detail first; the next Back leaves Albums.
    BackHandler(enabled = selectedAlbumId != null) {
        onSelectedAlbumIdChange(null)
        albumsRefreshKey++
    }

    LaunchedEffect(initialAlbumId) {
        if (initialAlbumId != null) {
            onSelectedAlbumIdChange(initialAlbumId)
            onInitialAlbumConsumed()
        }
    }
    LaunchedEffect(libraryTrackCount, albumsRefreshKey) {
        albums = withContext(Dispatchers.IO) { libraryManager.albums() }
    }

    val openAlbumId = selectedAlbumId
    if (openAlbumId != null) {
        AlbumDetailNative(
            albumId = openAlbumId,
            libraryManager = libraryManager,
            playback = playback,
            onBack = { onSelectedAlbumIdChange(null); albumsRefreshKey++ }
        )
        return
    }

    val filtered = albums.filter {
        soundprintSearchMatches(query, it.name, it.artist)
    }

    Column(Modifier.fillMaxSize()) {
        AlbumPageHeader("Albums", "${albums.size} ${if (albums.size == 1) "album" else "albums"}", onBackToHome)
        if (albums.isEmpty()) {
            Column(
                Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 28.dp, vertical = 54.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Box(Modifier.size(64.dp).clip(RoundedCornerShape(22.dp)).background(MaterialTheme.colorScheme.surfaceVariant), contentAlignment = Alignment.Center) {
                    SoundprintIcon(SoundprintIcons.Disc3, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(29.dp))
                }
                Text("No albums yet", Modifier.padding(top = 15.dp), fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onBackground)
                Text("Add music to your device and scan your library — albums are grouped from your files' tags.",
                    Modifier.padding(top = 5.dp), fontSize = 12.sp, lineHeight = 18.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
                Button(onClick = onImportFiles, modifier = Modifier.padding(top = 16.dp), shape = CircleShape) {
                    SoundprintIcon(SoundprintIcons.AddMusic, null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Add music")
                }
            }
        } else {
            AlbumSearchBox(query, { query = it })
            if (filtered.isEmpty()) {
                Text("No albums match “$query”.", Modifier.fillMaxWidth().padding(vertical = 32.dp), textAlign = TextAlign.Center, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(2),
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 15.dp, bottom = 28.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalArrangement = Arrangement.spacedBy(20.dp)
                ) {
                    items(filtered, key = { it.id }) { album ->
                        Column(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).clickable { onSelectedAlbumIdChange(album.id) }
                        ) {
                            NativeArtwork(album.artworkUri, album.id, Modifier.fillMaxWidth().aspectRatio(1f), 15)
                            Text(album.name, Modifier.padding(top = 8.dp), fontSize = 13.sp, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text("${album.artist} · ${album.tracks.size} ${if (album.tracks.size == 1) "song" else "songs"}",
                                Modifier.padding(top = 2.dp), fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AlbumDetailNative(
    albumId: String,
    libraryManager: MusicLibraryManager,
    playback: SoundprintPlaybackConnection,
    onBack: () -> Unit
) {
    var album by remember { mutableStateOf<LibraryAlbum?>(null) }
    var loaded by remember { mutableStateOf(false) }
    var albumMenuExpanded by remember { mutableStateOf(false) }
    var showAlbumInfo by remember { mutableStateOf(false) }
    var playlistTarget by remember { mutableStateOf<List<MusicTrack>?>(null) }
    var playlistChoices by remember { mutableStateOf(emptyList<ManagedPlaylist>()) }
    var pendingPlaylistAddition by remember { mutableStateOf<Pair<List<MusicTrack>, ManagedPlaylist>?>(null) }
    var pendingPlaylistCreation by remember { mutableStateOf<Pair<List<MusicTrack>, String>?>(null) }
    var newPlaylistName by remember { mutableStateOf("") }
    var editTrack by remember { mutableStateOf<MusicTrack?>(null) }
    var pendingSongInfoSave by remember { mutableStateOf<Pair<MusicTrack, MusicTrack>?>(null) }
    var editTitle by remember { mutableStateOf("") }
    var editArtist by remember { mutableStateOf("") }
    var editAlbum by remember { mutableStateOf("") }
    var editGenre by remember { mutableStateOf("") }
    var recycleTrack by remember { mutableStateOf<MusicTrack?>(null) }
    var removeFromAlbumTrack by remember { mutableStateOf<MusicTrack?>(null) }
    var moveToAlbumTrack by remember { mutableStateOf<MusicTrack?>(null) }
    var artistTrack by remember { mutableStateOf<MusicTrack?>(null) }
    var actionError by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    fun reloadAlbum() { scope.launch { runCatching { withContext(Dispatchers.IO) { libraryManager.albums().firstOrNull { it.id == albumId } } }.onSuccess { updated -> if (updated == null) onBack() else album = updated }.onFailure { actionError = it.message ?: "Could not refresh album." } } }
    fun openPlaylistPicker(target: List<MusicTrack>) { scope.launch { busy = true; runCatching { withContext(Dispatchers.IO) { libraryManager.playlists() } }.onSuccess { playlistChoices = it; playlistTarget = target; newPlaylistName = "" }.onFailure { actionError = it.message ?: "Could not load playlists." }; busy = false } }
    LaunchedEffect(albumId) {
        album = withContext(Dispatchers.IO) { libraryManager.albums().firstOrNull { it.id == albumId } }
        loaded = true
    }
    val selected = album
    if (selected == null) {
        Column(Modifier.fillMaxSize()) {
            AlbumPageHeader("Album", "", onBack)
            Text(if (loaded) "Album not found" else "Loading album…", Modifier.padding(24.dp), fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        return
    }
    val tracks = selected.tracks.sortedWith(compareBy<MusicTrack> { if (it.discNumber > 0) it.discNumber else 1 }.thenBy { if (it.trackNumber > 0) it.trackNumber else Int.MAX_VALUE }.thenBy { it.title.lowercase() })
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(36.dp).clip(CircleShape).clickable(onClick = onBack), contentAlignment = Alignment.Center) {
                SoundprintIcon(SoundprintIcons.ArrowLeft, "Back to albums", tint = MaterialTheme.colorScheme.onSurface)
            }
            Column(Modifier.weight(1f).padding(start = 8.dp)) {
                Text("ALBUM", fontSize = 9.sp, letterSpacing = 1.5.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                Text(selected.name, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Box {
                Box(Modifier.size(36.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = .65f)).clickable { albumMenuExpanded = true }, contentAlignment = Alignment.Center) {
                    SoundprintIcon(SoundprintIcons.EllipsisVertical, "Album options", tint = MaterialTheme.colorScheme.onSurface)
                }
                SoundprintDropdownMenu(expanded = albumMenuExpanded, onDismissRequest = { albumMenuExpanded = false }, width = 224.dp) {
                    SoundprintMenuItem("Play album", SoundprintIcons.Play) { albumMenuExpanded = false; playback.playTracks(tracks) }
                    SoundprintMenuItem("Shuffle album", SoundprintIcons.Shuffle) { albumMenuExpanded = false; playback.playTracks(tracks, shuffle = true, randomStart = true) }
                    SoundprintMenuItem("Add album to queue", SoundprintIcons.ListMusic) { albumMenuExpanded = false; playback.enqueue(tracks) }
                    SoundprintMenuItem("Add album to playlist", SoundprintIcons.Plus) { albumMenuExpanded = false; openPlaylistPicker(tracks) }
                    SoundprintMenuDivider()
                    SoundprintMenuItem("Album information", SoundprintIcons.Info) { albumMenuExpanded = false; showAlbumInfo = true }
                }
            }
        }
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 26.dp)) {
            Spacer(Modifier.height(18.dp))
            NativeArtwork(selected.artworkUri, selected.id, Modifier.fillMaxWidth(.72f).aspectRatio(1f).align(Alignment.CenterHorizontally), 20)
            Text(selected.name, Modifier.fillMaxWidth().padding(top = 14.dp), textAlign = TextAlign.Center, fontSize = 19.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(selected.artist.ifBlank { "Unknown artist" }, Modifier.fillMaxWidth().padding(top = 4.dp), textAlign = TextAlign.Center, fontSize = 12.sp, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.primary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(listOfNotNull(tracks.map { it.year }.filter { it in 1000..2100 }.minOrNull()?.toString(), "${tracks.size} ${if (tracks.size == 1) "song" else "songs"}", albumDuration(selected.durationMs)).joinToString("  ·  "),
                Modifier.fillMaxWidth().padding(top = 5.dp), textAlign = TextAlign.Center, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(
                Modifier.fillMaxWidth().padding(top = 18.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    Modifier.weight(1f).height(38.dp).clip(CircleShape)
                        .background(if (tracks.isNotEmpty()) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant)
                        .clickable(enabled = tracks.isNotEmpty()) { playback.playTracks(tracks) },
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    SoundprintIcon(SoundprintIcons.Play, null, modifier = Modifier.size(16.dp), tint = if (tracks.isNotEmpty()) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.width(6.dp))
                    Text("Play all", fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = if (tracks.isNotEmpty()) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Row(
                    Modifier.weight(1f).height(38.dp).clip(CircleShape)
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                        .clickable(enabled = tracks.isNotEmpty()) { playback.playTracks(tracks, shuffle = true, randomStart = true) },
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    SoundprintIcon(SoundprintIcons.Shuffle, null, modifier = Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurface)
                    Spacer(Modifier.width(6.dp))
                    Text("Shuffle", fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
                }
                Row(
                    Modifier.weight(0.82f).height(38.dp).clip(CircleShape)
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                        .clickable(enabled = tracks.isNotEmpty()) { playback.enqueue(tracks); SoundprintNotificationCenter.success("Album added to queue") },
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    SoundprintIcon(SoundprintIcons.ListPlus, "Add album to queue", modifier = Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurface)
                    Spacer(Modifier.width(5.dp))
                    Text("Queue", fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
                }
            }
            Spacer(Modifier.height(17.dp))
            tracks.forEachIndexed { index, track ->
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(11.dp)).clickable { playback.playTracks(tracks, index, openNowPlayingIfSameTrackIsPlaying = true) }.padding(horizontal = 8.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text((index + 1).toString(), Modifier.width(27.dp), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
                    Column(Modifier.weight(1f).padding(start = 7.dp, end = 8.dp)) {
                        Text(track.title, fontSize = 12.sp, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(track.artist, fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    SoundprintFavoriteIcon(filled = track.isFavorite, modifier = Modifier.size(14.dp), tint = MaterialTheme.colorScheme.primary, hideWhenEmpty = true)
if (track.isFavorite) Spacer(Modifier.width(7.dp))
                    Text(albumDuration(track.durationMs), fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    SoundprintThreeDotMenu(track = track, context = SoundprintSongMenuContext.ALBUM) { action ->
                        when (action) {
                            "Play next" -> playback.enqueue(listOf(track), next = true)
                            "Add to queue" -> playback.enqueue(listOf(track))
                            "Favorite" -> scope.launch { runCatching { withContext(Dispatchers.IO) { libraryManager.toggleFavorite(track.id) } }.onSuccess { reloadAlbum() }.onFailure { actionError = it.message ?: "Could not update favorite." } }
                            "Playlist" -> openPlaylistPicker(listOf(track))
                            "Remove from album" -> removeFromAlbumTrack = track
                            "Move to this album" -> moveToAlbumTrack = track
                            "Edit" -> { editTitle = track.title; editArtist = track.artist; editAlbum = track.album; editGenre = track.genre; editTrack = track }
                            "Artist" -> artistTrack = track
                            "Recycle" -> recycleTrack = track
                        }
                    }
                }
            }
        }
    }
    playlistTarget?.let { target ->
        SoundprintDialog(
            context = SoundprintTabContext.LIBRARY,
            title = "Add to playlist",
            icon = SoundprintIcons.ListMusic,
            onDismissRequest = { if (!busy) playlistTarget = null },
            subtitle = "Choose a playlist or create a new one.",
            content = {
                Column(Modifier.fillMaxWidth()) {
                    if (playlistChoices.isEmpty()) {
                        Text("No playlists yet. Create one below.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    playlistChoices.forEach { playlist ->
                        Row(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                                .clickable(enabled = !busy) {
                                    pendingPlaylistAddition = target to playlist
                                    playlistTarget = null
                                }.padding(horizontal = 10.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            SoundprintIcon(SoundprintIcons.ListMusic, null, tint = MaterialTheme.colorScheme.primary)
                            Text(playlist.name, Modifier.weight(1f).padding(start = 10.dp), fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurface)
                            Text(playlist.trackIds.size.toString(), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    androidx.compose.material3.OutlinedTextField(
                        value = newPlaylistName, onValueChange = { newPlaylistName = it },
                        modifier = Modifier.fillMaxWidth().padding(top = 10.dp), singleLine = true,
                        label = { Text("New playlist name") }, colors = soundprintOutlinedFieldColors()
                    )
                }
            },
            actions = {
                androidx.compose.material3.TextButton(enabled = !busy, onClick = { playlistTarget = null }) { Text("Cancel") }
                androidx.compose.material3.TextButton(enabled = !busy && newPlaylistName.isNotBlank(), onClick = {
                    pendingPlaylistCreation = target to newPlaylistName.trim()
                    playlistTarget = null
                }) { Text("Create", fontWeight = FontWeight.SemiBold) }
            }
        )
    }
    pendingPlaylistAddition?.let { (target, playlist) ->
        SoundprintConfirmationDialog(
            action = SoundprintConfirmationAction.ADD_TRACKS_TO_PLAYLIST,
            itemName = selected.name,
            itemCount = target.size,
            context = SoundprintTabContext.LIBRARY,
            onDismiss = { pendingPlaylistAddition = null },
            onConfirm = {
                pendingPlaylistAddition = null
                scope.launch {
                    busy = true
                    runCatching { withContext(Dispatchers.IO) { libraryManager.addToPlaylist(playlist.id, target.map { it.id }) } }
                        .onSuccess {
                            reloadAlbum()
                            val newlyAddedIds = target.map { it.id }.filterNot { it in playlist.trackIds }
                            if (newlyAddedIds.isNotEmpty()) {
                                SoundprintNotificationCenter.successWithAction("Added songs to playlist", "Undo") {
                                    scope.launch {
                                        runCatching {
                                            withContext(Dispatchers.IO) { newlyAddedIds.forEach { libraryManager.removeFromPlaylist(playlist.id, it) } }
                                        }.onSuccess { reloadAlbum(); SoundprintNotificationCenter.success("Playlist additions undone") }
                                            .onFailure { SoundprintNotificationCenter.error("Undo failed", it.message ?: "Could not remove the added songs.") }
                                    }
                                }
                            } else SoundprintNotificationCenter.info("Those songs are already in this playlist")
                        }
                        .onFailure { actionError = it.message ?: "Could not add songs to playlist." }
                    busy = false
                }
            }
        )
    }
    pendingPlaylistCreation?.let { (target, name) ->
        SoundprintConfirmationDialog(
            action = SoundprintConfirmationAction.CREATE_PLAYLIST_WITH_TRACKS,
            itemName = selected.name,
            itemCount = target.size,
            context = SoundprintTabContext.LIBRARY,
            onDismiss = { pendingPlaylistCreation = null },
            onConfirm = {
                pendingPlaylistCreation = null
                scope.launch {
                    busy = true
                    runCatching { withContext(Dispatchers.IO) { libraryManager.createPlaylist(name, target.map { it.id }) } }
                        .onSuccess { createdId ->
                            reloadAlbum()
                            SoundprintNotificationCenter.successWithAction("Playlist created", "Undo") {
                                scope.launch {
                                    runCatching { withContext(Dispatchers.IO) { libraryManager.deletePlaylist(createdId) } }
                                        .onSuccess { reloadAlbum(); SoundprintNotificationCenter.success("Playlist creation undone") }
                                        .onFailure { SoundprintNotificationCenter.error("Undo failed", it.message ?: "Could not remove the playlist.") }
                                }
                            }
                        }
                        .onFailure { actionError = it.message ?: "Could not create playlist." }
                    busy = false
                }
            }
        )
    }
    pendingSongInfoSave?.let { (previous, updated) ->
        SoundprintConfirmationDialog(
            action = SoundprintConfirmationAction.SAVE_SONG_METADATA,
            itemName = previous.title,
            context = SoundprintTabContext.LIBRARY,
            onDismiss = { pendingSongInfoSave = null },
            onConfirm = {
                pendingSongInfoSave = null
                scope.launch {
                    busy = true
                    runCatching { withContext(Dispatchers.IO) { libraryManager.updateSongMetadata(updated) } }
                        .onSuccess {
                            editTrack = null
                            reloadAlbum()
                            SoundprintNotificationCenter.successWithAction("Song information updated", "Undo") {
                                scope.launch {
                                    runCatching { withContext(Dispatchers.IO) { libraryManager.updateSongMetadata(previous) } }
                                        .onSuccess { reloadAlbum(); SoundprintNotificationCenter.success("Previous song information restored") }
                                        .onFailure { SoundprintNotificationCenter.error("Undo failed", it.message ?: "Could not restore song information.") }
                                }
                            }
                        }
                        .onFailure { actionError = it.message ?: "Could not save song information." }
                    busy = false
                }
            }
        )
    }
    editTrack?.let { track ->
        SoundprintEditSongInfoPanel(
            track = track,
            busy = busy,
            onDismiss = { if (!busy) editTrack = null },
            onSave = { updated -> pendingSongInfoSave = track to updated }
        )
    }
    removeFromAlbumTrack?.let { track ->
        SoundprintConfirmationDialog(
            action = SoundprintConfirmationAction.REMOVE_FROM_ALBUM,
            itemName = track.title,
            context = SoundprintTabContext.LIBRARY,
            onDismiss = { removeFromAlbumTrack = null },
            onConfirm = {
                removeFromAlbumTrack = null
                scope.launch {
                    busy = true
                    runCatching { withContext(Dispatchers.IO) { libraryManager.updateSongMetadata(track.copy(album = "", albumArtist = "")) } }
                        .onSuccess {
                            reloadAlbum()
                            SoundprintNotificationCenter.successWithAction("Removed from album", "Undo") {
                                scope.launch {
                                    runCatching { withContext(Dispatchers.IO) { libraryManager.updateSongMetadata(track) } }
                                        .onSuccess { reloadAlbum(); SoundprintNotificationCenter.success("Song restored to album") }
                                        .onFailure { SoundprintNotificationCenter.error("Undo failed", it.message ?: "Could not restore the album tags.") }
                                }
                            }
                        }
                        .onFailure { actionError = it.message ?: "Could not remove song from album." }
                    busy = false
                }
            }
        )
    }
    moveToAlbumTrack?.let { track ->
        SoundprintConfirmationDialog(
            action = SoundprintConfirmationAction.MOVE_TRACK_TO_ALBUM,
            itemName = track.title,
            context = SoundprintTabContext.LIBRARY,
            onDismiss = { moveToAlbumTrack = null },
            onConfirm = {
                moveToAlbumTrack = null
                scope.launch {
                    busy = true
                    runCatching { withContext(Dispatchers.IO) { libraryManager.updateSongMetadata(track.copy(album = selected.name, albumArtist = selected.artist)) } }
                        .onSuccess {
                            reloadAlbum()
                            SoundprintNotificationCenter.successWithAction("Moved to " + selected.name, "Undo") {
                                scope.launch {
                                    runCatching { withContext(Dispatchers.IO) { libraryManager.updateSongMetadata(track) } }
                                        .onSuccess { reloadAlbum(); SoundprintNotificationCenter.success("Album change undone") }
                                        .onFailure { SoundprintNotificationCenter.error("Undo failed", it.message ?: "Could not restore the previous album.") }
                                }
                            }
                        }
                        .onFailure { actionError = it.message ?: "Could not move song to this album." }
                    busy = false
                }
            }
        )
    }
    recycleTrack?.let { track ->
        SoundprintConfirmationDialog(
            action = SoundprintConfirmationAction.MOVE_TRACK_TO_RECYCLE_BIN,
            itemName = track.title,
            context = SoundprintTabContext.LIBRARY,
            onDismiss = { if (!busy) recycleTrack = null },
            confirmEnabled = !busy,
            busy = busy,
            onConfirm = {
                scope.launch {
                    busy = true
                    runCatching { withContext(Dispatchers.IO) { libraryManager.moveToRecycleBin(track.id, "Removed from album") } }
                        .onSuccess {
                            playback.removeTrackFromQueue(track.id)
                            recycleTrack = null
                            reloadAlbum()
                            SoundprintNotificationCenter.successWithAction("Moved to Recycle Bin", "Undo") {
                                scope.launch {
                                    runCatching { withContext(Dispatchers.IO) { libraryManager.restoreFromRecycleBin(track.id) } }
                                        .onSuccess { reloadAlbum(); SoundprintNotificationCenter.success("Song restored") }
                                        .onFailure { SoundprintNotificationCenter.error("Undo failed", it.message ?: "Could not restore the song.") }
                                }
                            }
                        }
                        .onFailure { actionError = it.message ?: "Could not move song to Recycle Bin." }
                    busy = false
                }
            }
        )
    }
    artistTrack?.let { track ->
        val artistName = track.albumArtist.ifBlank { track.artist }.ifBlank { "Unknown artist" }
        var artistSongs by remember(track.id) { mutableStateOf(emptyList<MusicTrack>()) }
        LaunchedEffect(track.id) { artistSongs = withContext(Dispatchers.IO) { libraryManager.artistTracks(artistName) } }
        SoundprintDialog(
            context = SoundprintTabContext.LIBRARY,
            title = artistName,
            icon = SoundprintIcons.User,
            onDismissRequest = { artistTrack = null },
            subtitle = "${artistSongs.size} songs by this artist.",
            content = { Spacer(Modifier.height(1.dp)) },
            actions = {
                androidx.compose.material3.TextButton(onClick = { artistTrack = null }) { Text("Close") }
                androidx.compose.material3.TextButton(enabled = artistSongs.isNotEmpty(), onClick = { playback.playTracks(artistSongs); artistTrack = null }) { Text("Play artist", fontWeight = FontWeight.SemiBold) }
            }
        )
    }
    actionError?.let { message ->
        SoundprintDialog(
            context = SoundprintTabContext.LIBRARY,
            title = "Could not complete that action",
            icon = SoundprintIcons.CircleAlert,
            onDismissRequest = { actionError = null },
            subtitle = message,
            content = { Spacer(Modifier.height(1.dp)) },
            actions = { androidx.compose.material3.TextButton(onClick = { actionError = null }) { Text("OK", fontWeight = FontWeight.SemiBold) } }
        )
    }
    if (showAlbumInfo) {
        SoundprintDialog(
            context = SoundprintTabContext.LIBRARY,
            title = "Album information",
            icon = SoundprintIcons.Info,
            onDismissRequest = { showAlbumInfo = false },
            content = {
                Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
                    Text(selected.name, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
                    Text("Artist: " + selected.artist, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text("Tracks: " + tracks.size, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text("Duration: " + albumDuration(selected.durationMs), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text("Year: " + (tracks.map { it.year }.filter { it in 1000..2100 }.minOrNull()?.toString() ?: "Unknown"), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            },
            actions = { androidx.compose.material3.TextButton(onClick = { showAlbumInfo = false }) { Text("Done", fontWeight = FontWeight.SemiBold) } }
        )
    }
}

@Composable
private fun AlbumPageHeader(title: String, subtitle: String, onBack: (() -> Unit)? = null) {
    Column {
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            if (onBack != null) {
                Box(Modifier.size(36.dp).clip(CircleShape).clickable(onClick = onBack), contentAlignment = Alignment.Center) {
                    SoundprintIcon(SoundprintIcons.ArrowLeft, null, tint = MaterialTheme.colorScheme.onSurface)
                }
                Spacer(Modifier.width(8.dp))
            }
            Column(Modifier.weight(1f)) {
                Text(title, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.3).sp, color = MaterialTheme.colorScheme.onBackground, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (subtitle.isNotBlank()) Text(subtitle, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        Spacer(Modifier.height(0.dp))
    }
}

@Composable
private fun AlbumSearchBox(value: String, onValueChange: (String) -> Unit) {
    SoundprintSearchField(
        value = value,
        onValueChange = onValueChange,
        placeholder = "Filter albums or artists…",
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
        compact = true
    )
}

private fun albumDuration(durationMs: Long): String {
    val seconds = (durationMs / 1000L).coerceAtLeast(0L)
    return if (seconds >= 3600L) "${seconds / 3600}:${((seconds % 3600) / 60).toString().padStart(2, '0')}:${(seconds % 60).toString().padStart(2, '0')}" else "${seconds / 60}:${(seconds % 60).toString().padStart(2, '0')}"
}

