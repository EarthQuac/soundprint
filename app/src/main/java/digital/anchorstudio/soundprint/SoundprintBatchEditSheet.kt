package digital.anchorstudio.soundprint

import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale
import org.jaudiotagger.tag.FieldKey
import kotlinx.coroutines.CancellationException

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

internal fun SoundprintBatchChanges.fieldsFor(original: MusicTrack, next: MusicTrack): Map<FieldKey, String> = buildMap {
    if (title != null || capitalize || next.title != original.title) put(FieldKey.TITLE, next.title)
    if (artist != null) put(FieldKey.ARTIST, next.artist)
    if (album != null) put(FieldKey.ALBUM, next.album)
    if (albumArtist != null) put(FieldKey.ALBUM_ARTIST, next.albumArtist)
    if (genre != null) put(FieldKey.GENRE, next.genre)
    if (year != null) put(FieldKey.YEAR, next.year.takeIf { it > 0 }?.toString().orEmpty())
    if (autoNumber) put(FieldKey.TRACK, next.trackNumber.toString())
}

internal data class BatchUndo(val original: MusicTrack, val fileFields: Map<FieldKey, String>?)
internal data class BatchResult(
    val saved: List<BatchUndo>,
    val failed: Int,
    val needsRefresh: Boolean,
    val recoveryNeeded: Boolean
)

private suspend fun writeBatchFields(context: Context, track: MusicTrack, fields: Map<FieldKey, String>) =
    overwriteOriginalAudioTags(
        context.applicationContext,
        SoundprintTagWriteRequest(track, track.title, track.artist, track.album, track.albumArtist,
            track.year, track.genre, batchFields = fields),
        canEmbedArtwork = false
    )

// A null field map means library only, including when undoing a previous edit.
internal suspend fun applySoundprintBatchMetadata(
    context: Context,
    library: MusicLibraryManager,
    targets: List<BatchUndo>,
    changes: SoundprintBatchChanges,
    overwrite: Boolean,
    undo: Boolean,
    progress: (Int, Int) -> Unit
): BatchResult = withContext(Dispatchers.IO) {
    val saved = mutableListOf<BatchUndo>()
    var failed = 0
    var needsRefresh = false
    var recoveryNeeded = false
    targets.forEachIndexed { index, target ->
        try {
            val current = requireNotNull(library.song(target.original.id))
            require(current.uri == target.original.uri)
            val next = if (undo) {
                val old = target.original
                current.copy(
                    title = if (changes.title != null || changes.capitalize || changes.findText.isNotEmpty()) old.title else current.title,
                    artist = if (changes.artist != null) old.artist else current.artist,
                    album = if (changes.album != null) old.album else current.album,
                    albumArtist = if (changes.albumArtist != null) old.albumArtist else current.albumArtist,
                    genre = if (changes.genre != null) old.genre else current.genre,
                    year = if (changes.year != null) old.year else current.year,
                    trackNumber = if (changes.autoNumber) old.trackNumber else current.trackNumber
                )
            } else changes.apply(current, index)
            require(next.title.isNotBlank())
            val fields = when {
                !overwrite -> null
                undo -> requireNotNull(target.fileFields)
                else -> changes.fieldsFor(current, next)
            }
            if (fields?.isEmpty() == true || (fields == null && next == current)) return@forEachIndexed
            val written = fields?.let { writeBatchFields(context, next, it) }
            try {
                library.updateSongMetadata(next, updateTrackNumber = changes.autoNumber)
                if (written != null) library.updateAudioTagFileStats(current.id, written.bytesWritten)
            } catch (error: Exception) {
                if (written == null || error is CancellationException) throw error
                // The verified file write succeeded. Keep Undo available even if the DB failed.
                needsRefresh = true
            }
            saved += BatchUndo(current, written?.previousFields)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            failed++
            if (error.message?.contains("recovery backup", ignoreCase = true) == true) recoveryNeeded = true
        } finally {
            progress(index + 1, targets.size)
        }
    }
    BatchResult(saved, failed, needsRefresh, recoveryNeeded)
}
