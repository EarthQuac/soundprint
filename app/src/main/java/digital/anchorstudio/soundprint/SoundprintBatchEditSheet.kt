package digital.anchorstudio.soundprint

import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale

internal data class SoundprintBatchChanges(
    val title: String? = null, val artist: String? = null, val album: String? = null,
    val albumArtist: String? = null, val genre: String? = null, val year: Int? = null,
    val findText: String = "", val replaceText: String = "",
    val capitalize: Boolean = false, val autoNumber: Boolean = false
) {
    fun apply(track: MusicTrack, index: Int): MusicTrack {
        var nextTitle = title ?: track.title
        if (findText.isNotEmpty()) nextTitle = nextTitle.replace(findText, replaceText, ignoreCase = true)
        if (capitalize) nextTitle = nextTitle.split(Regex("\\s+")).joinToString(" ") { word ->
            word.lowercase(Locale.ROOT).replaceFirstChar { it.titlecase(Locale.ROOT) }
        }
        return track.copy(title = nextTitle, artist = artist ?: track.artist,
            album = album ?: track.album, albumArtist = albumArtist ?: track.albumArtist,
            genre = genre ?: track.genre, year = year ?: track.year,
            trackNumber = if (autoNumber) index + 1 else track.trackNumber)
    }
}

private const val BATCH_MULTIPLE = "Multiple values"
private fun batchValue(values: List<String>): String =
    values.distinct().let { if (it.size == 1) it.first() else BATCH_MULTIPLE }

@Composable
internal fun SoundprintBatchEditSheet(tracks: List<MusicTrack>, onDismiss: () -> Unit, onApply: (SoundprintBatchChanges) -> Unit) {
    var title by remember(tracks) { mutableStateOf(batchValue(tracks.map { it.title })) }
    var artist by remember(tracks) { mutableStateOf(batchValue(tracks.map { it.artist })) }
    var album by remember(tracks) { mutableStateOf(batchValue(tracks.map { it.album })) }
    var albumArtist by remember(tracks) { mutableStateOf(batchValue(tracks.map { it.albumArtist })) }
    var genre by remember(tracks) { mutableStateOf(batchValue(tracks.map { it.genre })) }
    var year by remember(tracks) { mutableStateOf(batchValue(tracks.map { it.year.takeIf { y -> y > 0 }?.toString().orEmpty() })) }
    var find by remember { mutableStateOf("") }; var replace by remember { mutableStateOf("") }
    var capitalize by remember { mutableStateOf(false) }; var autoNumber by remember { mutableStateOf(false) }
    val yearValue = year.toIntOrNull()
    val validYear = year.isBlank() || year == BATCH_MULTIPLE || (yearValue != null && yearValue in 1000..2100)
    val changedTitle = title.takeIf { it != batchValue(tracks.map { t -> t.title }) && it != BATCH_MULTIPLE }
    val changedArtist = artist.takeIf { it != batchValue(tracks.map { t -> t.artist }) && it != BATCH_MULTIPLE }
    val changedAlbum = album.takeIf { it != batchValue(tracks.map { t -> t.album }) && it != BATCH_MULTIPLE }
    val changedAlbumArtist = albumArtist.takeIf { it != batchValue(tracks.map { t -> t.albumArtist }) && it != BATCH_MULTIPLE }
    val changedGenre = genre.takeIf { it != batchValue(tracks.map { t -> t.genre }) && it != BATCH_MULTIPLE }
    val originalYear = batchValue(tracks.map { t -> t.year.takeIf { y -> y > 0 }?.toString().orEmpty() })
    val changedYear = if (year != originalYear && year != BATCH_MULTIPLE) (yearValue ?: 0) else null
    SoundprintTab(title = "Edit " + tracks.size + " songs", subtitle = "Only edited fields are written. Artwork is not included.", context = SoundprintTabContext.AUDIO_EDITOR, onDismissRequest = onDismiss, content = {
        @Composable fun field(label: String, value: String, update: (String) -> Unit, edited: Boolean = false) {
            OutlinedTextField(value = if (value == BATCH_MULTIPLE) "" else value, onValueChange = update, modifier = Modifier.fillMaxWidth(), label = { Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) { Text(label); if (edited) Box(Modifier.padding(start = 5.dp).size(6.dp).background(MaterialTheme.colorScheme.primary, CircleShape)) } }, singleLine = true,
                placeholder = { if (value == BATCH_MULTIPLE) Text(BATCH_MULTIPLE) }, colors = soundprintOutlinedFieldColors())
        }
        Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
            field("Title", title, { title = it }, changedTitle != null); field("Artist", artist, { artist = it }, changedArtist != null)
            field("Album", album, { album = it }, changedAlbum != null); field("Album artist", albumArtist, { albumArtist = it }, changedAlbumArtist != null)
            field("Genre", genre, { genre = it }, changedGenre != null); field("Year", year, { year = it.filter(Char::isDigit).take(4) }, changedYear != null)
            Text("Extras", color = MaterialTheme.colorScheme.primary)
            field("Find and replace in titles", find, { find = it })
            field("Replace with", replace, { replace = it })
            Row { Checkbox(capitalize, { capitalize = it }); Text("Fix title capitalization") }
            Row { Checkbox(autoNumber, { autoNumber = it }); Text("Auto-number tracks") }
            val sample = tracks.firstOrNull()
            if (sample != null) {
                val preview = SoundprintBatchChanges(changedTitle, changedArtist, changedAlbum, changedAlbumArtist, changedGenre, changedYear, find, replace, capitalize, autoNumber).apply(sample, 0)
                if (preview.title != sample.title) Text(sample.title + " → " + preview.title, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }, actions = listOf(
        SoundprintTabAction("Cancel", onDismiss, SoundprintTabActionStyle.SECONDARY),
        SoundprintTabAction("Apply to " + tracks.size + " songs", {
            onApply(SoundprintBatchChanges(changedTitle, changedArtist, changedAlbum, changedAlbumArtist, changedGenre, changedYear, find, replace, capitalize, autoNumber))
        }, SoundprintTabActionStyle.PRIMARY, enabled = validYear && (changedTitle != null || changedArtist != null || changedAlbum != null || changedAlbumArtist != null || changedGenre != null || changedYear != null || find.isNotEmpty() || capitalize || autoNumber))
    ))
}

internal suspend fun applySoundprintBatchMetadata(context: Context, library: MusicLibraryManager, tracks: List<MusicTrack>, changes: SoundprintBatchChanges, progress: (Int, Int) -> Unit): Pair<List<MusicTrack>, List<Pair<MusicTrack, String>>> = withContext(Dispatchers.IO) {
    val succeeded = mutableListOf<MusicTrack>()
    val failed = mutableListOf<Pair<MusicTrack, String>>()
    tracks.forEachIndexed { index, original ->
        try {
            val next = changes.apply(original, index)
            require(next.title.isNotBlank()) { "Title cannot be blank." }
            val request = SoundprintTagWriteRequest(original, next.title, next.artist, next.album, next.albumArtist, next.year, next.genre, false, if (changes.autoNumber) next.trackNumber else null)
            overwriteOriginalAudioTags(context.applicationContext, request, false)
            library.updateSongMetadata(next, updateTrackNumber = changes.autoNumber)
            succeeded.add(original)
        } catch (error: Exception) {
            failed.add(original to (error.message ?: "Android could not write this file."))
        }
        progress(index + 1, tracks.size)
    }
    succeeded to failed
}

internal suspend fun restoreSoundprintBatchMetadata(context: Context, library: MusicLibraryManager, originals: List<MusicTrack>): List<Pair<MusicTrack, String>> = withContext(Dispatchers.IO) {
    val failures = mutableListOf<Pair<MusicTrack, String>>()
    originals.forEach { original ->
        try {
            val request = SoundprintTagWriteRequest(original, original.title, original.artist, original.album, original.albumArtist, original.year, original.genre, false, original.trackNumber)
            overwriteOriginalAudioTags(context.applicationContext, request, false)
            library.updateSongMetadata(original, updateTrackNumber = true)
        } catch (error: Exception) {
            failures += original to (error.message ?: "Could not undo this file.")
        }
    }
    failures
}
