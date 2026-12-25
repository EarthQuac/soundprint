package digital.anchorstudio.soundprint

import android.app.Activity
import android.app.RecoverableSecurityException
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

@Composable
fun SoundprintTagEditorScreen(library: MusicLibraryManager, onBack: () -> Unit, initialTrack: MusicTrack? = null) {
    val context = LocalContext.current
    val access = LocalSoundprintProUiAccess.current
    val scope = rememberCoroutineScope()
    var query by remember { mutableStateOf("") }
    var selectedId by remember(initialTrack?.id) { mutableStateOf(initialTrack?.id) }
    var refresh by remember { mutableIntStateOf(0) }
    var title by remember { mutableStateOf("") }
    var artist by remember { mutableStateOf("") }
    var album by remember { mutableStateOf("") }
    var albumArtist by remember { mutableStateOf("") }
    var year by remember { mutableStateOf("") }
    var genre by remember { mutableStateOf("") }
    var embedArt by remember { mutableStateOf(false) }
    var artworkUri by remember(initialTrack?.id) { mutableStateOf(initialTrack?.artworkUri) }
    var showArtworkPicker by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }
    var chooseSave by remember { mutableStateOf(false) }
    var confirmOverwrite by remember { mutableStateOf(false) }
    var confirmSaveCopy by remember { mutableStateOf(false) }
    var pendingCopy by remember { mutableStateOf<SoundprintTagWriteRequest?>(null) }
    var pendingFormatExport by remember { mutableStateOf<MusicTrack?>(null) }
    var pendingExportFormat by remember { mutableStateOf(SoundprintAudioExportFormat.WAV) }
    var availableExportFormats by remember { mutableStateOf(listOf(SoundprintAudioExportFormat.WAV)) }
    var exportFormatMenuExpanded by remember { mutableStateOf(false) }
    var savedCopyForLibrary by remember { mutableStateOf<MusicTrack?>(null) }
    var pendingWrite by remember { mutableStateOf<SoundprintTagWriteRequest?>(null) }
    var recoveryBackups by remember { mutableStateOf(emptyList<SoundprintAudioTagRecoveryBackup>()) }
    var pendingRecoveryBackup by remember { mutableStateOf<SoundprintAudioTagRecoveryBackup?>(null) }

    suspend fun showSuccessAndClose(message: String) {
        status = null
        SoundprintNotificationCenter.success(message)
        onBack()
    }

    fun finishTaggedCopy(copyTrack: MusicTrack, addedToLibrary: Boolean) {
        status = null
        SoundprintNotificationCenter.successWithAction(
            if (addedToLibrary) "Tagged copy saved and added to your library" else "Tagged copy saved",
            "Undo"
        ) {
            scope.launch {
                runCatching {
                    val deleted = withContext(Dispatchers.IO) {
                        context.contentResolver.delete(Uri.parse(copyTrack.uri), null, null)
                    }
                    check(deleted > 0) { "Android could not delete the saved copy." }
                    if (addedToLibrary) withContext(Dispatchers.IO) { library.removeTaggedCopyFromLibrary(copyTrack.id) }
                }.onSuccess {
                    refresh++
                    SoundprintNotificationCenter.success("Tagged copy deleted")
                }.onFailure {
                    SoundprintNotificationCenter.error("Undo failed", it.message ?: "Could not delete the saved copy.")
                }
            }
        }
        onBack()
    }

    fun notifyResult(message: String, isError: Boolean = false) {
        status = message // Also refreshes recovery-backup state when a recovery warning is reported.
        if (isError) SoundprintNotificationCenter.error(message)
        else SoundprintNotificationCenter.info(message)
    }

    LaunchedEffect(Unit) {
        recoveryBackups = withContext(Dispatchers.IO) {
            listSoundprintAudioTagRecoveryBackups(context.applicationContext)
        }
        availableExportFormats = withContext(Dispatchers.IO) {
            availableSoundprintAudioExportFormats(context.applicationContext)
        }
    }
    LaunchedEffect(status) {
        if (status?.contains("recovery backup", ignoreCase = true) == true) {
            recoveryBackups = withContext(Dispatchers.IO) {
                listSoundprintAudioTagRecoveryBackups(context.applicationContext)
            }
        }
    }

    val artworkPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val persisted = runCatching {
                context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            if (persisted.isSuccess) {
                artworkUri = uri.toString()
                embedArt = access.canWriteSoundprintArtworkToFile
            } else {
                SoundprintNotificationCenter.error("Could not keep access to that image. Please choose another.")
            }
        }
    }

    val tracks = remember(query, refresh) { library.searchSongs(query).take(100) }
    val selected = tracks.firstOrNull { it.id == selectedId } ?: initialTrack?.takeIf { it.id == selectedId }
    val hasTagChanges = selected?.let { original ->
        title.trim() != original.title ||
            artist.trim() != original.artist ||
            album.trim() != original.album ||
            albumArtist.trim() != original.albumArtist ||
            (year.toIntOrNull()?.takeIf { it in 1000..2100 } ?: 0) != original.year ||
            genre.trim() != original.genre ||
            artworkUri != original.artworkUri ||
            embedArt != (!original.artworkUri.isNullOrBlank() && access.canWriteSoundprintArtworkToFile)
    } ?: false
    LaunchedEffect(selectedId, selected?.title, selected?.artist, selected?.album, selected?.albumArtist, selected?.year, selected?.genre, selected?.artworkUri) {
        selected?.let {
            title = it.title; artist = it.artist; album = it.album; albumArtist = it.albumArtist
            year = it.year.takeIf { y -> y in 1000..2100 }?.toString().orEmpty(); genre = it.genre
            artworkUri = it.artworkUri
            embedArt = !it.artworkUri.isNullOrBlank() && access.canWriteSoundprintArtworkToFile
        }
    }

    suspend fun writeOriginal(
        request: SoundprintTagWriteRequest,
        libraryTrack: MusicTrack = request.track
    ) {
        saving = true
        status = "Preparing a protected update…"
        SoundprintNotificationCenter.loading("Preparing audio tag update")
        try {
            val result = withContext(Dispatchers.IO) {
                overwriteOriginalAudioTags(context.applicationContext, request, access.canWriteSoundprintArtworkToFile, retainRecoveryBackupOnSuccess = true)
            }
            val metadataSync = try {
                withContext(Dispatchers.IO) {
                    library.updateSongMetadata(libraryTrack.copy(
                        title = request.title.trim(), artist = request.artist.trim(), album = request.album.trim(),
                        albumArtist = request.albumArtist.trim(), year = request.year.takeIf { it in 1000..2100 } ?: 0,
                        genre = request.genre.trim(),
                        artworkUri = if (request.embedArtwork) request.track.artworkUri else libraryTrack.artworkUri
                    ))
                }
                Result.success(Unit)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                Result.failure(failure)
            }
            // Tag blocks can change the file size. Refresh the library's file identity
            // so future scans and duplicate checks do not use stale size/hash data.
            val fileStatsSync = try {
                withContext(Dispatchers.IO) {
                    library.updateAudioTagFileStats(libraryTrack.id, result.bytesWritten)
                }
                Result.success(Unit)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                Result.failure(failure)
            }
            refresh++
            val successCopy = (if (result.embeddedArtwork) {
                "Audio file and embedded Soundprint artwork updated."
            } else {
                "Audio metadata on your phone has been updated."
            }) + " The song audio was not changed." +
                if (metadataSync.isFailure || fileStatsSync.isFailure) " The library may need a rescan." else ""
            val recovery = result.recoveryBackup
            if (recovery != null) {
                status = null
                SoundprintNotificationCenter.successWithAction(successCopy, "Undo") {
                    scope.launch {
                        runCatching {
                            withContext(Dispatchers.IO) {
                                val restoredBytes = restoreSoundprintAudioTagRecoveryBackup(context.applicationContext, recovery)
                                library.updateSongMetadata(libraryTrack)
                                library.updateAudioTagFileStats(libraryTrack.id, restoredBytes)
                            }
                        }.onSuccess {
                            refresh++
                            SoundprintNotificationCenter.success("Original audio metadata restored")
                        }.onFailure {
                            SoundprintNotificationCenter.error("Undo failed", it.message ?: "Could not restore the original audio metadata.")
                        }
                    }
                }
                onBack()
            } else {
                showSuccessAndClose(successCopy)
            }
        } finally { saving = false }
    }

    val copySaver = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("*/*")) { uri ->
        val request = pendingCopy; pendingCopy = null
        if (uri != null && request != null) scope.launch {
            saving = true; status = "Creating a separate copy…"
            SoundprintNotificationCenter.loading("Creating audio copy")
            try {
                val result = withContext(Dispatchers.IO) {
                    saveTaggedAudioCopy(context.applicationContext, request, uri, access.canWriteSoundprintArtworkToFile)
                }
                val now = System.currentTimeMillis()
                savedCopyForLibrary = request.track.copy(
                    id = UUID.randomUUID().toString(),
                    uri = uri.toString(),
                    title = request.title.trim(),
                    artist = request.artist.trim(),
                    album = request.album.trim(),
                    albumArtist = request.albumArtist.trim(),
                    year = request.year.takeIf { it in 1000..2100 } ?: 0,
                    genre = request.genre.trim(),
                    sizeBytes = result.bytesWritten,
                    modifiedAt = now,
                    addedAt = now,
                    isFavorite = false,
                    playCount = 0,
                    lastPlayedAt = null,
                    contentHash = null,
                    duplicateOf = null,
                    sourceUri = uri.toString(),
                    isAvailable = true,
                    fileName = request.track.fileName.ifBlank { request.track.title }
                )
                SoundprintNotificationCenter.success(
                    if (result.embeddedArtwork) "Tagged copy saved with your selected artwork. The original was left untouched."
                    else "Tagged copy saved. The original was left untouched."
                )
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (e: Exception) { notifyResult(e.message ?: "The tagged copy could not be saved.", isError = true) }
            finally { saving = false }
        } else if (request != null) notifyResult("Copy export cancelled. The original was not changed.")
    }

    val audioExporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("*/*")) { destination ->
        val track = pendingFormatExport
        val format = pendingExportFormat
        pendingFormatExport = null
        if (destination != null && track != null) scope.launch {
            saving = true
            SoundprintNotificationCenter.loading("Converting audio to " + format.label)
            try {
                val bytes = withContext(Dispatchers.IO) {
                    convertAudio(context.applicationContext, Uri.parse(track.uri), destination, format)
                }
                SoundprintNotificationCenter.success(
                    format.label + " copy exported (" + String.format(java.util.Locale.ROOT, "%.1f", bytes / (1024.0 * 1024.0)) + " MB). The original audio was left untouched."
                )
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) {
                notifyResult(failure.message ?: ("The audio could not be converted to " + format.label + "."), isError = true)
            } finally {
                saving = false
            }
        } else if (track != null) {
            notifyResult(format.label + " export cancelled. The original audio was left untouched.")
        }
    }

    val recoverySaver = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("*/*")) { destination ->
        val recovery = pendingRecoveryBackup
        pendingRecoveryBackup = null
        if (destination != null && recovery != null) scope.launch {
            saving = true
            try {
                withContext(Dispatchers.IO) {
                    exportSoundprintAudioTagRecoveryBackup(context.applicationContext, recovery, destination)
                    discardSoundprintAudioTagRecoveryBackup(recovery)
                }
                recoveryBackups = withContext(Dispatchers.IO) {
                    listSoundprintAudioTagRecoveryBackups(context.applicationContext)
                }
                notifyResult("Recovery copy saved. Keep it somewhere safe in case you need to restore the original audio file.")
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) {
                notifyResult(error.message ?: "The recovery copy could not be exported.", isError = true)
            } finally {
                saving = false
            }
        }
    }

    val mediaWritePermission = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        val request = pendingWrite
        if (result.resultCode == Activity.RESULT_OK && request != null) scope.launch {
            try { writeOriginal(request) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (e: Exception) { notifyResult(e.message ?: "Android could not update the original file.", isError = true) }
            finally { pendingWrite = null }
        } else { pendingWrite = null; notifyResult("Permission not granted. The original was not changed.") }
    }

    val sourceWritePicker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val request = pendingWrite
        val uri = result.data?.data
        if (result.resultCode == Activity.RESULT_OK && request != null && uri != null) scope.launch {
            saving = true
            try {
                val name = withContext(Dispatchers.IO) {
                    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                        ?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
                }
                val expected = request.track.fileName
                require(expected.isBlank() || name.equals(expected, true)) {
                    "Choose the same original audio file (" + expected + "). Nothing was changed."
                }
                val sameFile = withContext(Dispatchers.IO) {
                    isSameAudioFile(context, Uri.parse(request.track.uri), uri)
                }
                require(sameFile) { "The selected file does not match the original song. Nothing was changed." }
                val flags = result.data?.flags?.and(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) ?: 0
                if (flags != 0) runCatching { context.contentResolver.takePersistableUriPermission(uri, flags) }
                // Use the alternate SAF URI only for the physical write. Keep the original
                // library URI when syncing Soundprint's database after the file is updated.
                writeOriginal(
                    request.copy(track = request.track.copy(uri = uri.toString())),
                    libraryTrack = request.track
                )
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (e: Exception) { notifyResult(e.message ?: "The selected original file could not be updated.", isError = true) }
            finally { pendingWrite = null; saving = false }
        } else { pendingWrite = null; notifyResult("File access cancelled. The original was not changed.") }
    }

    fun launchOverwrite(request: SoundprintTagWriteRequest) {
        pendingWrite = request
        if (Build.VERSION.SDK_INT >= 30 && Uri.parse(request.track.uri).authority == MediaStore.AUTHORITY) {
            runCatching {
                val permission = MediaStore.createWriteRequest(context.contentResolver, listOf(Uri.parse(request.track.uri)))
                mediaWritePermission.launch(IntentSenderRequest.Builder(permission.intentSender).build())
            }.onFailure { pendingWrite = null; notifyResult(it.message ?: "Could not request file-write permission.", isError = true) }
        } else scope.launch {
            try { writeOriginal(request); pendingWrite = null }
            catch (e: RecoverableSecurityException) {
                if (Build.VERSION.SDK_INT >= 29) mediaWritePermission.launch(
                    IntentSenderRequest.Builder(e.userAction.actionIntent.intentSender).build()
                ) else { pendingWrite = null; notifyResult("Android requires write access to this file.") }
            } catch (e: SecurityException) {
                val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = request.track.mimeType.takeIf { it.startsWith("audio/") } ?: "audio/*"
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
                }
                sourceWritePicker.launch(intent)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (e: Exception) { pendingWrite = null; notifyResult(e.message ?: "The original file could not be updated.", isError = true) }
        }
    }

    fun request(track: MusicTrack) = SoundprintTagWriteRequest(
        track.copy(artworkUri = if (embedArt && access.canWriteSoundprintArtworkToFile) artworkUri else track.artworkUri),
        title, artist, album, albumArtist, year.toIntOrNull() ?: 0, genre,
        embedArt && access.canWriteSoundprintArtworkToFile
    )
    fun copyName(track: MusicTrack): String {
        val original = track.fileName.ifBlank { Uri.parse(track.uri).lastPathSegment ?: (title.ifBlank { "Audio" } + ".mp3") }
        val dot = original.lastIndexOf('.')
        val base = if (dot > 0) original.substring(0, dot) else original
        val ext = if (dot > 0) original.substring(dot) else ".mp3"
        return (if (base.endsWith(" copy", true)) base else "$base Copy") + ext
    }

    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            TextButton(onClick = onBack, enabled = !saving) {
                SoundprintIcon(SoundprintIcons.X, "Close editor", Modifier.size(18.dp))
            }
            Column(Modifier.weight(1f)) {
                Text("Audio Tag Editor", fontSize = 20.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onBackground)
                Text("Edit information stored inside your audio files", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Column(Modifier.fillMaxSize().padding(horizontal = 16.dp).verticalScroll(rememberScrollState())) {
            if (recoveryBackups.isNotEmpty()) {
                Card(
                    Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.35f)),
                    shape = RoundedCornerShape(16.dp)
                ) {
                    Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Audio recovery backup available", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
                        Text(
                            "A previous tag update could not be fully rolled back or was interrupted. Export this original-file backup and keep it safe before trying another edit.",
                            fontSize = 11.sp, lineHeight = 16.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        recoveryBackups.forEach { recovery ->
                            Row(
                                Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    recovery.originalFileName.ifBlank { "Audio file recovery backup" },
                                    Modifier.weight(1f),
                                    fontSize = 12.sp,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                TextButton(
                                    enabled = !saving,
                                    onClick = {
                                        pendingRecoveryBackup = recovery
                                        val original = recovery.originalFileName.ifBlank { "Audio" }
                                        val dot = original.lastIndexOf('.')
                                        val base = if (dot > 0) original.substring(0, dot) else original
                                        val ext = if (dot > 0) original.substring(dot) else ".audio"
                                        recoverySaver.launch("$base Recovery Copy$ext")
                                    }
                                ) { Text("Export backup") }
                            }
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
            }
            SoundprintSearchField(
                value = query,
                onValueChange = { query = it; selectedId = null; status = null },
                placeholder = "Find a track…",
                compact = true
            )
            Spacer(Modifier.height(10.dp))
            Card(Modifier.fillMaxWidth().heightIn(max = 240.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface), shape = RoundedCornerShape(16.dp)) {
                if (tracks.isEmpty()) {
                    val emptyLibrary = remember(refresh, query) { library.trackCount() == 0 }
                    Text(
                        if (emptyLibrary) "No tracks found. Import music first." else "No matching tracks. Try another search.",
                        Modifier.padding(18.dp), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp
                    )
                } else LazyColumn {
                    items(tracks, key = { it.id }) { track ->
                        Column(Modifier.fillMaxWidth()
                            .background(if (selectedId == track.id) MaterialTheme.colorScheme.primary.copy(alpha = .10f) else MaterialTheme.colorScheme.surface)
                            .clickable { selectedId = track.id; status = null }.padding(horizontal = 14.dp, vertical = 11.dp)) {
                            Text(track.title, fontSize = 13.sp, fontWeight = FontWeight.Medium,
                                color = if (selectedId == track.id) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(track.artist + " · " + track.album, modifier = Modifier.weight(1f), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                SoundprintFavoriteIcon(filled = track.isFavorite, modifier = Modifier.size(13.dp), tint = MaterialTheme.colorScheme.primary, hideWhenEmpty = true)
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(14.dp))
            if (selected != null) Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface), shape = RoundedCornerShape(18.dp)) {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Edit file metadata", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
                    Text("These changes are written into the selected audio file on your phone. They do not re-record or replace the song itself: its sound, beat, duration and audio content stay intact.",
                        fontSize = 11.sp, lineHeight = 16.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    OutlinedTextField(title, { title = it }, Modifier.fillMaxWidth(), label = { Text("Title") }, singleLine = true, shape = RoundedCornerShape(12.dp), colors = soundprintOutlinedFieldColors())
                    OutlinedTextField(artist, { artist = it }, Modifier.fillMaxWidth(), label = { Text("Artist") }, singleLine = true, shape = RoundedCornerShape(12.dp), colors = soundprintOutlinedFieldColors())
                    OutlinedTextField(album, { album = it }, Modifier.fillMaxWidth(), label = { Text("Album") }, singleLine = true, shape = RoundedCornerShape(12.dp), colors = soundprintOutlinedFieldColors())
                    OutlinedTextField(albumArtist, { albumArtist = it }, Modifier.fillMaxWidth(), label = { Text("Album artist") }, singleLine = true, shape = RoundedCornerShape(12.dp), colors = soundprintOutlinedFieldColors())
                    OutlinedTextField(year, { year = it.filter(Char::isDigit).take(4) }, Modifier.fillMaxWidth(), label = { Text("Release year") }, singleLine = true, shape = RoundedCornerShape(12.dp), colors = soundprintOutlinedFieldColors())
                    SoundprintGenreMenu(
                        value = genre,
                        suggestions = emptyList(),
                        onSelect = { genre = it },
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (access.canWriteSoundprintArtworkToFile) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(11.dp)) {
                            NativeArtwork(artworkUri, selected.id, Modifier.size(54.dp), 11)
                            Column(Modifier.weight(1f)) {
                                Text("Artwork to embed", fontSize = 13.sp, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onSurface)
                                Text(
                                    if (artworkUri.isNullOrBlank()) "Choose a SoundPrint cover or an image from your device"
                                    else if (SoundprintArtwork.isBundledUri(context, artworkUri)) "SoundPrint catalogue cover selected"
                                    else "Your device artwork selected",
                                    fontSize = 11.sp, lineHeight = 15.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            OutlinedButton(
                                enabled = !saving,
                                onClick = { showArtworkPicker = true },
                                shape = RoundedCornerShape(50),
                                contentPadding = PaddingValues(horizontal = 15.dp, vertical = 8.dp)
                            ) { Text("Choose", fontWeight = FontWeight.SemiBold, fontSize = 12.sp) }
                        }
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text("Embed artwork in audio file", fontSize = 13.sp, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onSurface)
                                Text("Replaces the existing embedded cover when saved", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            SoundprintSwitch(checked = embedArt, onCheckedChange = { embedArt = it }, enabled = !saving && !artworkUri.isNullOrBlank())
                        }
                        } else {
                        Text(
                            "Embedding artwork into the audio file requires verified Founder or Lifetime access. Existing embedded artwork will be preserved.",
                            fontSize = 11.sp, lineHeight = 16.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    OutlinedButton(
                        onClick = { exportFormatMenuExpanded = true },
                        enabled = !saving,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 46.dp),
                        shape = RoundedCornerShape(50)
                    ) {
                        SoundprintIcon(SoundprintIcons.FileMusic, null, Modifier.size(17.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Format: " + pendingExportFormat.label, modifier = Modifier.weight(1f))
                        SoundprintDropdownArrow(exportFormatMenuExpanded)
                    }
                    SoundprintDropdownMenu(
                        expanded = exportFormatMenuExpanded,
                        onDismissRequest = { exportFormatMenuExpanded = false },
                        width = 300.dp
                    ) {
                        availableExportFormats.forEach { format ->
                            DropdownMenuItem(
                                text = {
                                    Column {
                                        Text(format.label, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                                        Text(
                                            when (format) {
                                                SoundprintAudioExportFormat.WAV -> "Uncompressed PCM · largest files"
                                                SoundprintAudioExportFormat.FLAC -> "Lossless compression · smaller than WAV"
                                                SoundprintAudioExportFormat.MP3 -> "MP3 · 192 kbps · compact, lossy"
                                                SoundprintAudioExportFormat.M4A -> "AAC-LC · compact, lossy"
                                            },
                                            fontSize = 10.sp,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                },
                                trailingIcon = if (pendingExportFormat == format) {
                                    { SoundprintIcon(SoundprintIcons.Check, null, Modifier.size(16.dp)) }
                                } else null,
                                onClick = {
                                    pendingExportFormat = format
                                    exportFormatMenuExpanded = false
                                }
                            )
                        }
                    }
                    Button(
                        onClick = {
                            val original = selected.fileName.ifBlank { selected.title.ifBlank { "Audio" } }
                            val base = original.substringBeforeLast('.', original)
                            pendingFormatExport = selected
                            audioExporter.launch(base + "." + pendingExportFormat.extension)
                        },
                        enabled = !saving,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 46.dp),
                        shape = RoundedCornerShape(50)
                    ) {
                        SoundprintIcon(SoundprintIcons.FileMusic, null, Modifier.size(17.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Export " + pendingExportFormat.extension.uppercase() + " copy")
                    }
                    Text(
                        "The original is never modified. Converting a lossy source to WAV or FLAC cannot restore audio information that was already removed.",
                        fontSize = 10.sp,
                        lineHeight = 15.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Button(
                        onClick = { chooseSave = true },
                        enabled = !saving && title.isNotBlank() && hasTagChanges,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        shape = RoundedCornerShape(50),
                        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp)
                    ) {
                        SoundprintIcon(SoundprintIcons.Save, null)
                        Text(if (saving) "Writing…" else "Save audio tag changes")
                    }
                }
            } else Text("Choose a song to edit the metadata stored inside its audio file. Soundprint's separate Edit Song Info screen changes only the information shown in the app.",
                Modifier.fillMaxWidth().padding(vertical = 18.dp), fontSize = 13.sp, lineHeight = 18.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }

    if (showArtworkPicker) {
        SoundprintArtworkPickerDialog(
            currentUri = artworkUri,
            onDismiss = { showArtworkPicker = false },
            onChooseFromDevice = {
                showArtworkPicker = false
                artworkPicker.launch(arrayOf("image/*"))
            },
            onSelect = { selectedUri ->
                artworkUri = selectedUri
                embedArt = access.canWriteSoundprintArtworkToFile
                showArtworkPicker = false
            }
        )
    }

    savedCopyForLibrary?.let { copyTrack ->
        SoundprintTab(
            title = "Add this copy to Soundprint?",
            icon = SoundprintIcons.Library,
            context = SoundprintTabContext.AUDIO_EDITOR,
            onDismissRequest = {
                savedCopyForLibrary = null
                finishTaggedCopy(copyTrack, addedToLibrary = false)
            },
            content = {
                Text(
                    "Your tagged copy has been saved. The original file is untouched. Would you also like this copy to appear in your Soundprint library?",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 13.sp,
                    lineHeight = 19.sp
                )
            },
            actions = listOf(
                SoundprintTabAction(
                    "Not now",
                    onClick = {
                        savedCopyForLibrary = null
                        finishTaggedCopy(copyTrack, addedToLibrary = false)
                    }
                ),
                SoundprintTabAction(
                    "Add to library",
                    style = SoundprintTabActionStyle.PRIMARY,
                    icon = SoundprintIcons.AddMusic,
                    onClick = {
                        val addResult = runCatching { library.addTaggedCopyToLibrary(copyTrack) }
                        savedCopyForLibrary = null
                        if (addResult.isSuccess) {
                            refresh++
                            finishTaggedCopy(copyTrack, addedToLibrary = true)
                        } else {
                            notifyResult(addResult.exceptionOrNull()?.message ?: "The copy was saved, but could not be added to the library.", isError = true)
                        }
                    }
                )
            )
        )
    }

    if (chooseSave && selected != null) SoundprintTab(
        title = "Save audio tag changes?",
        icon = SoundprintIcons.Save,
        subtitle = "Choose how to save the metadata",
        context = SoundprintTabContext.AUDIO_EDITOR,
        onDismissRequest = { chooseSave = false },
        content = {
            Text(
                "Save a separate copy or update the metadata in the original audio file. Neither option re-encodes or replaces the song itself.",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 13.sp,
                lineHeight = 19.sp
            )
        },
        actionsContent = {
            Column(
                Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(9.dp)
            ) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(9.dp)
                ) {
                    SoundprintTabActionButton(
                        SoundprintTabAction("Cancel", onClick = { chooseSave = false }),
                        Modifier.weight(1f)
                    )
                    SoundprintTabActionButton(
                        SoundprintTabAction(
                            "Save original",
                            onClick = {
                                chooseSave = false
                                confirmOverwrite = true
                            }
                        ),
                        Modifier.weight(1f)
                    )
                }
                SoundprintTabActionButton(
                    SoundprintTabAction(
                        "Save as copy",
                        style = SoundprintTabActionStyle.PRIMARY,
                        icon = SoundprintIcons.Copy,
                        onClick = {
                            chooseSave = false
                            pendingCopy = request(selected)
                            confirmSaveCopy = true
                        }
                    ),
                    Modifier.fillMaxWidth()
                )
            }
        }
    )

    if (confirmOverwrite && selected != null) SoundprintConfirmationDialog(
        action = SoundprintConfirmationAction.OVERWRITE_AUDIO_METADATA,
        itemName = selected.fileName.ifBlank { selected.title },
        context = SoundprintTabContext.AUDIO_EDITOR,
        onDismiss = { confirmOverwrite = false },
        onConfirm = {
            confirmOverwrite = false
            launchOverwrite(request(selected))
        }
    )
    if (confirmSaveCopy && selected != null) SoundprintConfirmationDialog(
        action = SoundprintConfirmationAction.SAVE_AUDIO_COPY,
        itemName = copyName(selected),
        context = SoundprintTabContext.AUDIO_EDITOR,
        onDismiss = {
            confirmSaveCopy = false
            pendingCopy = null
        },
        onConfirm = {
            confirmSaveCopy = false
            copySaver.launch(copyName(selected))
        }
    )
}
