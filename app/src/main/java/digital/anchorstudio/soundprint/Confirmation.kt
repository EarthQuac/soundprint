package digital.anchorstudio.soundprint

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.sp
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

/** Destructive or otherwise consequential actions that require an explicit user decision. */
internal enum class SoundprintConfirmationAction {
    MOVE_TRACK_TO_RECYCLE_BIN,
    MOVE_TRACKS_TO_RECYCLE_BIN,
    REMOVE_FROM_PLAYLIST,
    REMOVE_FROM_ALBUM,
    ADD_TRACK_TO_PLAYLIST,
    ADD_TRACKS_TO_PLAYLIST,
    MOVE_TRACK_TO_PLAYLIST,
    CREATE_PLAYLIST,
    CREATE_PLAYLIST_WITH_TRACK,
    CREATE_PLAYLIST_WITH_TRACKS,
    CREATE_NAMED_PLAYLIST_WITH_TRACKS,
    ADD_TRACK_TO_ALBUM,
    MOVE_TRACK_TO_ALBUM,
    RENAME_PLAYLIST,
    SAVE_AUDIO_COPY,
    OVERWRITE_AUDIO_METADATA_BATCH,
    SAVE_SONG_METADATA,
    SAVE_EQ_PRESET,
    SAVE_SMART_PLAYLIST,
    OVERWRITE_AUDIO_METADATA,
    OVERWRITE_EQ_PRESET,
    SAVE_SMART_PLAYLIST_CHANGES,
    DELETE_PLAYLIST,
    DELETE_SMART_PLAYLIST,
    EMPTY_RECYCLE_BIN,
    CLEAR_LIBRARY,
    CLEAR_HISTORY,
    REMOVE_MUSIC_LOCATION,
    FORGET_WATCHED_FOLDER,
    DELETE_EQ_PRESET,
    CLEAR_PLAYBACK_QUEUE,
    RESTORE_LIBRARY_BACKUP,
    TWIN_SENSE_CLEANUP
}

private data class ConfirmationCopy(
    val title: String,
    val message: String,
    val confirmLabel: String,
    val icon: Int = SoundprintIcons.CircleAlert
)

private fun confirmationCopy(
    action: SoundprintConfirmationAction,
    itemName: String?,
    itemCount: Int?
): ConfirmationCopy {
    val name = itemName?.takeIf { it.isNotBlank() } ?: "this item"
    val count = itemCount?.coerceAtLeast(0)
    return when (action) {
        SoundprintConfirmationAction.MOVE_TRACK_TO_RECYCLE_BIN -> ConfirmationCopy(
            "Move song to Recycle Bin?",
            "“$name” will leave your Soundprint library and playback queue. You can restore it for 30 days. The original audio file will remain untouched.",
            "Move to Recycle Bin", SoundprintIcons.Trash
        )
        SoundprintConfirmationAction.MOVE_TRACKS_TO_RECYCLE_BIN -> ConfirmationCopy(
            "Move selected songs to Recycle Bin?",
            "Move ${count ?: 0} selected songs out of your library? You can restore them for 30 days. Original audio files will remain untouched.",
            "Move selected songs", SoundprintIcons.Trash
        )
        SoundprintConfirmationAction.REMOVE_FROM_PLAYLIST -> ConfirmationCopy(
            "Remove song from playlist?",
            "Remove “$name” from this playlist? The song stays in your library and can be added back at any time.",
            "Remove from playlist", SoundprintIcons.ListMusic
        )
        SoundprintConfirmationAction.REMOVE_FROM_ALBUM -> ConfirmationCopy(
            "Remove song from album?",
            "Remove “$name” from this album by clearing its album tags? The audio file and song remain in your library.",
            "Remove from album", SoundprintIcons.Disc3
        )
        SoundprintConfirmationAction.ADD_TRACK_TO_PLAYLIST -> ConfirmationCopy(
            "Add song to playlist?",
            "Add “$name” to this playlist? The song will stay in your library and can be removed again at any time.",
            "Add to playlist", SoundprintIcons.ListMusic
        )
        SoundprintConfirmationAction.CREATE_PLAYLIST_WITH_TRACK -> ConfirmationCopy(
            "Create playlist with this song?",
            "Create a new playlist and add “$name” to it? You can rename or delete the playlist later.",
            "Create playlist", SoundprintIcons.ListMusic
        )
        SoundprintConfirmationAction.ADD_TRACKS_TO_PLAYLIST -> ConfirmationCopy(
            "Add songs to playlist?",
            "Add ${count ?: 0} songs from “$name” to this playlist? They will remain in your library.",
            "Add songs", SoundprintIcons.ListMusic
        )
        SoundprintConfirmationAction.MOVE_TRACK_TO_PLAYLIST -> ConfirmationCopy(
            "Move song to this playlist?",
            "Move “$name” into this playlist and remove it from any other playlists? The song will remain in your library.",
            "Move to playlist", SoundprintIcons.ListMusic
        )
        SoundprintConfirmationAction.CREATE_PLAYLIST -> ConfirmationCopy(
            "Create playlist?",
            "Create “$name” in your library? You can edit or delete it later.",
            "Create playlist", SoundprintIcons.ListMusic
        )
        SoundprintConfirmationAction.CREATE_PLAYLIST_WITH_TRACKS -> ConfirmationCopy(
            "Create playlist with these songs?",
            "Create a new playlist and add ${count ?: 0} songs from “$name” to it? The songs will remain in your library.",
            "Create playlist", SoundprintIcons.ListMusic
        )
        SoundprintConfirmationAction.CREATE_NAMED_PLAYLIST_WITH_TRACKS -> ConfirmationCopy(
            "Create playlist “$name”?",
            "Create a playlist with this name and add ${count ?: 0} selected songs to it? The songs will remain in your library.",
            "Create playlist", SoundprintIcons.ListMusic
        )
        SoundprintConfirmationAction.ADD_TRACK_TO_ALBUM -> ConfirmationCopy(
            "Add song to album?",
            "Update the album tags for “$name” so it appears in this album? The audio file itself will not be changed.",
            "Add to album", SoundprintIcons.Disc3
        )
        SoundprintConfirmationAction.RENAME_PLAYLIST -> ConfirmationCopy(
            "Save playlist name?",
            "Change this playlist's name to “$name”? You can undo the rename from the notification.",
            "Save name", SoundprintIcons.Pencil
        )
        SoundprintConfirmationAction.SAVE_AUDIO_COPY -> ConfirmationCopy(
            "Save a separate audio copy?",
            "Create a new file named “$name” with the edited metadata. The original audio file will remain unchanged.",
            "Continue to save copy", SoundprintIcons.Copy
        )
        SoundprintConfirmationAction.OVERWRITE_AUDIO_METADATA_BATCH -> ConfirmationCopy(
            "Replace metadata in selected original files?",
            "Write the edited metadata into ${count ?: 0} original audio files on your device. Soundprint will keep protected recovery backups for the writes; the audio itself is not re-encoded.",
            "Replace metadata", SoundprintIcons.Save
        )
        SoundprintConfirmationAction.MOVE_TRACK_TO_ALBUM -> ConfirmationCopy(
            "Move song to this album?",
            "Change the album tags for “$name” to this album? The original audio file's metadata in Soundprint will be updated.",
            "Move to album", SoundprintIcons.Disc3
        )
        SoundprintConfirmationAction.SAVE_SONG_METADATA -> ConfirmationCopy(
            "Save song information?",
            "Apply the edited title, artist, album and other details for “$name” to Soundprint's library? The original audio file will not be changed.",
            "Save changes", SoundprintIcons.Save
        )
        SoundprintConfirmationAction.OVERWRITE_AUDIO_METADATA -> ConfirmationCopy(
            "Replace metadata in the original file?",
            "This writes the edited tags into “$name” on your device. The song audio is not re-encoded, but the file's existing metadata will be replaced. Soundprint creates a protected backup before writing.",
            "Replace metadata", SoundprintIcons.Save
        )
        SoundprintConfirmationAction.SAVE_EQ_PRESET -> ConfirmationCopy(
            "Save EQ preset?",
            "Save the current equalizer settings as “$name” so you can apply them again later?",
            "Save preset", SoundprintIcons.Save
        )
        SoundprintConfirmationAction.OVERWRITE_EQ_PRESET -> ConfirmationCopy(
            "Overwrite saved EQ preset?",
            "A preset named “$name” already exists. Replace its saved equalizer settings with the current settings?",
            "Overwrite preset", SoundprintIcons.Save
        )
        SoundprintConfirmationAction.SAVE_SMART_PLAYLIST -> ConfirmationCopy(
            "Save smart playlist?",
            "Create “$name” with these rules and matching settings? You can edit or delete it later.",
            "Save playlist", SoundprintIcons.Save
        )
        SoundprintConfirmationAction.SAVE_SMART_PLAYLIST_CHANGES -> ConfirmationCopy(
            "Save changes to smart playlist?",
            "This replaces the saved rules and matching settings for “$name”.",
            "Save changes", SoundprintIcons.Save
        )
        SoundprintConfirmationAction.DELETE_PLAYLIST -> ConfirmationCopy(
            "Delete playlist?",
            "Delete “$name”? Its songs will remain in your Soundprint library.",
            "Delete playlist", SoundprintIcons.Trash
        )
        SoundprintConfirmationAction.DELETE_SMART_PLAYLIST -> ConfirmationCopy(
            "Delete smart playlist?",
            "Delete “$name”? This removes its saved rules and Playlist Intelligence profile. Your songs remain in the library.",
            "Delete smart playlist", SoundprintIcons.Trash
        )
        SoundprintConfirmationAction.EMPTY_RECYCLE_BIN -> ConfirmationCopy(
            "Permanently delete all recycled songs?",
            "This permanently removes ${count ?: 0} songs from Soundprint. They cannot be restored in the app afterward. Original audio files on your device will not be deleted.",
            "Delete permanently", SoundprintIcons.Trash
        )
        SoundprintConfirmationAction.CLEAR_LIBRARY -> ConfirmationCopy(
            "Clear your library?",
            "This removes imported song entries, playlists, favourites, listening history and library analysis data. Saved music locations and Android access grants are kept so you can rescan. Original audio files are never deleted or moved. Folder auto-watch is paused.",
            "Clear everything", SoundprintIcons.Trash
        )
        SoundprintConfirmationAction.CLEAR_HISTORY -> ConfirmationCopy(
            "Clear playback history?",
            "This clears recently played songs, play counts, listening time and streaks on this device. Your audio files, library, playlists and favourites will remain.",
            "Clear history", SoundprintIcons.Trash
        )
        SoundprintConfirmationAction.REMOVE_MUSIC_LOCATION -> ConfirmationCopy(
            "Remove music location?",
            "Remove “$name” from Soundprint's saved locations? Soundprint will stop using this location during rescans. The original files will not be deleted.",
            "Remove location", SoundprintIcons.FolderOpen
        )
        SoundprintConfirmationAction.FORGET_WATCHED_FOLDER -> ConfirmationCopy(
            "Forget watched folder?",
            "Stop monitoring “$name” for new music and remove its saved watch settings. Songs already imported from it will stay in your library, and the original files will not be deleted.",
            "Forget folder", SoundprintIcons.FolderOpen
        )
        SoundprintConfirmationAction.DELETE_EQ_PRESET -> ConfirmationCopy(
            "Delete EQ preset?",
            "Delete the saved preset “$name”? This cannot be undone.",
            "Delete preset", SoundprintIcons.Trash
        )
        SoundprintConfirmationAction.CLEAR_PLAYBACK_QUEUE -> ConfirmationCopy(
            "Clear playback queue?",
            "Remove all ${count ?: 0} queued songs from the current playback queue? Your library and playlists will not be changed.",
            "Clear queue", SoundprintIcons.ListMusic
        )
        SoundprintConfirmationAction.RESTORE_LIBRARY_BACKUP -> ConfirmationCopy(
            "Restore library backup?",
            "Import the library records, playlists, favourites and listening history from this backup. Existing records are kept where possible; matching items may be skipped. You can undo the restore immediately afterward.",
            "Restore backup", SoundprintIcons.RefreshCw
        )
        SoundprintConfirmationAction.TWIN_SENSE_CLEANUP -> ConfirmationCopy(
            "Run TwinSense Smart Cleanup?",
            "Move ${count ?: 0} likely duplicate tracks to Recycle Bin? TwinSense keeps the best-quality original. Possible alternatives are not auto-removed, and original audio files are never deleted.",
            "Clean up duplicates", SoundprintIcons.Trash
        )
    }
}

/**
 * Shared confirmation surface. Copy is selected by action; all dialog actions are
 * rendered by SoundprintTab/SoundprintButton so sizing, borders and destructive
 * treatment remain consistent throughout the app.
 */
private fun isDestructiveConfirmation(action: SoundprintConfirmationAction): Boolean = action in setOf(
    SoundprintConfirmationAction.MOVE_TRACK_TO_RECYCLE_BIN,
    SoundprintConfirmationAction.MOVE_TRACKS_TO_RECYCLE_BIN,
    SoundprintConfirmationAction.REMOVE_FROM_PLAYLIST,
    SoundprintConfirmationAction.MOVE_TRACK_TO_PLAYLIST,
    SoundprintConfirmationAction.REMOVE_FROM_ALBUM,
    SoundprintConfirmationAction.OVERWRITE_AUDIO_METADATA_BATCH,
    SoundprintConfirmationAction.OVERWRITE_AUDIO_METADATA,
    SoundprintConfirmationAction.OVERWRITE_EQ_PRESET,
    SoundprintConfirmationAction.SAVE_SMART_PLAYLIST_CHANGES,
    SoundprintConfirmationAction.DELETE_PLAYLIST,
    SoundprintConfirmationAction.DELETE_SMART_PLAYLIST,
    SoundprintConfirmationAction.EMPTY_RECYCLE_BIN,
    SoundprintConfirmationAction.CLEAR_LIBRARY,
    SoundprintConfirmationAction.CLEAR_HISTORY,
    SoundprintConfirmationAction.REMOVE_MUSIC_LOCATION,
    SoundprintConfirmationAction.FORGET_WATCHED_FOLDER,
    SoundprintConfirmationAction.DELETE_EQ_PRESET,
    SoundprintConfirmationAction.CLEAR_PLAYBACK_QUEUE,
    SoundprintConfirmationAction.TWIN_SENSE_CLEANUP
)

@Composable
internal fun SoundprintConfirmationDialog(
    action: SoundprintConfirmationAction,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    itemName: String? = null,
    itemCount: Int? = null,
    context: SoundprintTabContext = SoundprintTabContext.GENERAL,
    confirmEnabled: Boolean = true,
    busy: Boolean = false,
    busyLabel: String? = null
) {
    val copy = confirmationCopy(action, itemName, itemCount)
    SoundprintTab(
        title = copy.title,
        context = context,
        icon = copy.icon,
        onDismissRequest = onDismiss,
        dismissEnabled = !busy,
        content = {
            Text(
                copy.message,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 13.sp,
                lineHeight = 19.sp
            )
        },
        actions = listOf(
            SoundprintTabAction(
                label = "Cancel",
                onClick = onDismiss,
                style = SoundprintTabActionStyle.SECONDARY,
                enabled = !busy
            ),
            SoundprintTabAction(
                label = if (busy) (busyLabel ?: "Working…") else copy.confirmLabel,
                onClick = onConfirm,
                style = if (isDestructiveConfirmation(action)) SoundprintTabActionStyle.DESTRUCTIVE else SoundprintTabActionStyle.PRIMARY,
                enabled = confirmEnabled && !busy,
                icon = copy.icon
            )
        )
    )
}

/** Captures the app's existing native library backup format for short-lived undo actions. */
internal fun captureSoundprintUndoSnapshot(library: MusicLibraryManager): ByteArray {
    val output = ByteArrayOutputStream()
    library.writeBackup(output)
    return output.toByteArray()
}

/**
 * Captures only records that Empty Recycle Bin will delete. Undo merges these rows back
 * instead of replacing the user's entire library with a stale full-library snapshot.
 */
/**
 * Captures only listening-history events and the per-track counters that Clear History resets.
 * The restore path updates those fields only, leaving song metadata and all other library rows alone.
 */
internal fun captureSoundprintHistoryUndoSnapshot(library: MusicLibraryManager): ByteArray {
    val output = ByteArrayOutputStream()
    library.writeBackup(output)
    val root = org.json.JSONObject(output.toByteArray().toString(Charsets.UTF_8))
    val tables = root.getJSONObject("tables")
    val tracks = tables.optJSONArray("tracks") ?: org.json.JSONArray()
    val stats = org.json.JSONArray()
    for (index in 0 until tracks.length()) {
        val row = tracks.getJSONObject(index)
        val plays = row.optInt("play_count")
        val lastPlayed = if (row.isNull("last_played_at")) org.json.JSONObject.NULL else row.opt("last_played_at")
        if (plays > 0 || lastPlayed != org.json.JSONObject.NULL) {
            stats.put(org.json.JSONObject().put("id",row.getString("id")).put("play_count",plays).put("last_played_at",lastPlayed))
        }
    }
    tables.put("tracks",stats)
    val management = root.optJSONObject("managementTables") ?: org.json.JSONObject()
    val history = management.optJSONArray("history_events") ?: org.json.JSONArray()
    val onlyHistory = org.json.JSONObject().put("history_events",history)
    management.keys().asSequence().toList().forEach { key -> if(key!="history_events") onlyHistory.put(key,org.json.JSONArray()) }
    root.put("managementTables",onlyHistory)
    return root.toString().toByteArray(Charsets.UTF_8)
}

internal fun captureRecycleBinUndoSnapshot(library: MusicLibraryManager, entries: List<RecycleBinEntry>): ByteArray {
    val output = ByteArrayOutputStream()
    library.writeBackup(output)
    val root = org.json.JSONObject(output.toByteArray().toString(Charsets.UTF_8))
    val ids = entries.map { it.track.id }.toSet()
    fun filterRows(container: org.json.JSONObject, table: String, keep: (org.json.JSONObject) -> Boolean) {
        val source = container.optJSONArray(table) ?: org.json.JSONArray()
        val filtered = org.json.JSONArray()
        for (index in 0 until source.length()) {
            val row = source.getJSONObject(index)
            if (keep(row)) filtered.put(row)
        }
        container.put(table, filtered)
    }
    val tables = root.getJSONObject("tables")
    filterRows(tables, "tracks") { it.optString("id") in ids }
    filterRows(tables, "track_sources") { it.optString("track_id") in ids }
    filterRows(tables, "soundprint_trash") { it.optString("track_id") in ids }
    filterRows(tables, "soundprint_fingerprints") { it.optString("track_id") in ids }
    filterRows(tables, "clap_audio_embeddings") { it.optString("track_id") in ids }
    filterRows(tables, "playlist_tracks") { it.optString("track_id") in ids }
    filterRows(tables, "audio_analysis_cache") { row ->
        val fingerprint = row.optString("fingerprint")
        ids.any { fingerprint.startsWith("clap:$it:") || fingerprint.startsWith("twinsense:$it:") }
    }
    listOf("library_sources", "library_file_sources", "playlists", "library_scan_errors").forEach { table ->
        filterRows(tables, table) { false }
    }
    root.optJSONObject("managementTables")?.let { management ->
        filterRows(management, "history_events") { it.optString("track_id") in ids }
        filterRows(management, "managed_playlist_tracks") { it.optString("track_id") in ids }
        filterRows(management, "rediscovery_session_tracks") { it.optString("track_id") in ids }
        filterRows(management, "recycle_bin") { it.optString("track_id") in ids }
        listOf("managed_playlists", "smart_playlists", "rediscovery_sessions", "rediscovery_daily_state", "rediscovery_meta").forEach { table ->
            filterRows(management, table) { false }
        }
    }
    return root.toString().toByteArray(Charsets.UTF_8)
}

/** Restores a snapshot captured immediately before a reversible library operation. */
internal fun restoreSoundprintUndoSnapshot(library: MusicLibraryManager, snapshot: ByteArray) {
    ByteArrayInputStream(snapshot).use { input -> library.restoreUndoBackup(input) }
}

internal fun restoreSoundprintHistoryUndoSnapshot(library: MusicLibraryManager, snapshot: ByteArray) {
    ByteArrayInputStream(snapshot).use { input -> library.restoreListeningHistoryUndoBackup(input) }
}
