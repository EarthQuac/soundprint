package digital.anchorstudio.soundprint

import android.content.Context
import kotlinx.coroutines.runBlocking
import org.jaudiotagger.tag.FieldKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class BatchDestinationTest {
    private val song = MusicTrack(
        UUID.randomUUID().toString(), "content://media/external/audio/media/1000054390",
        "Private title", "Artist", "Album", "Artist", "Genre", 120000L, 8, 2024,
        "audio/mpeg", 1234L, 1L, "Music", null, 1L, false, 0, null
    )

    @Test fun libraryOnlyAndUndoWorkWithoutAFileProvider() = runBlocking {
        val context: Context = RuntimeEnvironment.getApplication()
        val library = MusicLibraryManager(context)
        MusicLibraryDatabase.getInstance(context).upsert(song)
        val changes = SoundprintBatchChanges(artist = "New artist", autoNumber = true)
        val result = applySoundprintBatchMetadata(context, library, listOf(BatchUndo(song, null)),
            changes, overwrite = false, undo = false) { _, _ -> }
        assertEquals(0, result.failed)
        assertEquals(1, result.saved.size)
        assertEquals("New artist", library.song(song.id)?.artist)
        assertEquals(1, library.song(song.id)?.trackNumber)
        assertEquals(1234L, library.song(song.id)?.sizeBytes)
        val undo = applySoundprintBatchMetadata(context, library, result.saved,
            changes, overwrite = false, undo = true) { _, _ -> }
        assertEquals(0, undo.failed)
        assertEquals("Artist", library.song(song.id)?.artist)
        assertEquals(8, library.song(song.id)?.trackNumber)
    }

    @Test fun overwriteOnlyTouchesChosenFields() {
        val edit = SoundprintBatchChanges(year = 0, artist = "New artist", autoNumber = true)
        val fields = edit.fieldsFor(song, edit.apply(song, 2))
        assertEquals(mapOf(FieldKey.YEAR to "", FieldKey.ARTIST to "New artist", FieldKey.TRACK to "3"), fields)
        val noMatch = SoundprintBatchChanges(findText = "nonexistent")
        assertTrue(noMatch.fieldsFor(song, noMatch.apply(song, 0)).isEmpty())
    }

    @Test fun fileErrorsNeverShowInternalIdentifiers() {
        val message = readableFeedback("com.anchorstudios.soundprint has no access to ${song.uri}")
        assertTrue(message.contains("Access denied"))
        assertFalse(message.contains("soundprint"))
        assertFalse(message.contains("content://"))
        assertFalse(readableFeedback("java.io.IOException: /storage/emulated/0/Song.mp3").contains("Song.mp3"))
        assertEquals("3 songs restored", readableFeedback("3 songs restored"))
    }
}
