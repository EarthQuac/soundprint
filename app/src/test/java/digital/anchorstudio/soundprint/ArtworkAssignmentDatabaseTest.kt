package digital.anchorstudio.soundprint

import android.content.Context
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ArtworkAssignmentDatabaseTest {
    private lateinit var context: Context
    private val catalogue = (1..300).map { "android.resource://test/drawable/art_$it" }

    @Before fun create() {
        context = RuntimeEnvironment.getApplication()
        context.deleteDatabase("soundprint_music_library.db")
    }

    @After fun remove() {
        context.deleteDatabase("soundprint_music_library.db")
    }

    private fun track(id: String, artwork: String? = null) = MusicTrack(
        id = id, uri = "content://music/$id", title = id, artist = "Artist", album = "Album",
        albumArtist = "", genre = "", durationMs = 6_000, trackNumber = 1, year = 2026,
        mimeType = "audio/wav", sizeBytes = 96_044, modifiedAt = 1, folder = "Music",
        artworkUri = artwork, addedAt = 1, isFavorite = false, playCount = 0, lastPlayedAt = null
    )

    @Test fun sevenHundredTwentyImportsKeepCycleAcrossReopenAndReimport() {
        val picks = mutableListOf<String>()
        var db = MusicLibraryDatabase(context)
        try {
            repeat(720) { index ->
                if (index == 175 || index == 450) {
                    db.close()
                    db = MusicLibraryDatabase(context)
                }
                val song = track("song-$index")
                assertTrue(db.upsertImportedTrack(song, catalogue = catalogue) { true })
                val uri = requireNotNull(db.findById(song.id)?.artworkUri)
                picks.add(uri)
                // Updating the same track must not allocate another cover.
                assertFalse(db.upsertImportedTrack(song.copy(title = "Updated"), catalogue = catalogue) { true })
                assertEquals(uri, db.findById(song.id)?.artworkUri)
            }
            assertEquals(720, db.count())
            assertEquals(catalogue.toSet(), picks.take(300).toSet())
            assertEquals(catalogue.toSet(), picks.drop(300).take(300).toSet())
            assertEquals(120, picks.drop(600).toSet().size)
            assertNotEquals(picks[299], picks[300])
            assertNotEquals(picks[599], picks[600])
            assertEquals(720, db.tracks().count { it.artworkUri in catalogue })
        } finally { db.close() }
    }

    @Test fun manualEmbeddedDeniedAndStaleWritesNeverConsumeOrRemoveCovers() {
        val db = MusicLibraryDatabase(context)
        try {
            val manual = track("manual", catalogue[0])
            val embedded = track("embedded", "/data/embedded.jpg")
            val denied = track("denied")
            db.upsertImportedTrack(manual, catalogue = catalogue) { true }
            db.upsertImportedTrack(embedded, catalogue = catalogue) { true }
            db.upsertImportedTrack(denied, catalogue = catalogue) { false }
            assertEquals(manual.artworkUri, db.findById(manual.id)?.artworkUri)
            assertEquals(embedded.artworkUri, db.findById(embedded.id)?.artworkUri)
            assertNull(db.findById(denied.id)?.artworkUri)
            assertFalse(db.hideGeneratedArtwork(manual))
            assertFalse(db.hideGeneratedArtwork(embedded))
            val stale = track("stale")
            db.upsert(stale)
            db.updateTrack(stale.copy(artworkUri = catalogue[1]))
            assertNull(db.assignGeneratedArtworkIfUnchanged(stale, catalogue) { true })
            assertEquals(catalogue[1], db.findById(stale.id)?.artworkUri)
            assertFalse(db.readableDatabase.rawQuery("SELECT 1 FROM generated_artwork_cycle", null).use { it.moveToFirst() })
        } finally { db.close() }
    }

    @Test fun toggleRestoresPreviousUriAndReusesCoverWithoutConsumingAnother() {
        val db = MusicLibraryDatabase(context)
        try {
            val prior = track("unavailable-cover", "content://storage/previous")
            db.upsert(prior)
            val auto = requireNotNull(db.assignGeneratedArtworkIfUnchanged(prior, catalogue) { true })
            val generated = requireNotNull(db.findById(prior.id))
            assertEquals(prior.artworkUri, db.previousArtworkForGenerated(generated))
            val stateBefore = db.readableDatabase.rawQuery("SELECT remaining_names FROM generated_artwork_cycle", null)
                .use { it.moveToFirst(); it.getString(0) }
            assertTrue(db.hideGeneratedArtwork(generated))
            assertEquals(prior.artworkUri, db.findById(prior.id)?.artworkUri)
            assertEquals(auto, db.assignGeneratedArtworkIfUnchanged(prior, catalogue) { true })
            val stateAfter = db.readableDatabase.rawQuery("SELECT remaining_names FROM generated_artwork_cycle", null)
                .use { it.moveToFirst(); it.getString(0) }
            assertEquals(stateBefore, stateAfter)
            val edited = requireNotNull(db.findById(prior.id)).copy(artworkUri = catalogue.first { it != auto })
            db.updateTrack(edited)
            assertFalse(db.hideGeneratedArtwork(edited))
            assertEquals(edited.artworkUri, db.findById(prior.id)?.artworkUri)
        } finally { db.close() }
    }

    @Test fun bulkProgressCountsAvailableTracksSeparatelyFromChangedCovers() = runBlocking {
        val db = MusicLibraryDatabase.getInstance(context)
        try {
            db.upsert(track("manual", "/data/manual.jpg"))
            db.upsert(track("unavailable").copy(isAvailable = false))
            db.upsertImportedTrack(track("automatic"), catalogue = catalogue) { true }
            db.upsert(track("no-cover"))
            val events = mutableListOf<LibraryScanProgress>()
            val changed = MusicLibraryRepository(context).setCustomArtworkEnabled(false,
                onProgress = { events.add(it) })
            assertEquals(1, changed)
            assertEquals(0, events.first().visited)
            assertTrue(events.all { it.total == 3 })
            assertEquals(3, events.last().visited)
            assertEquals(1, events.last().updated)
            assertEquals("/data/manual.jpg", db.findById("manual")?.artworkUri)
        } finally { db.close() }
    }

    @Test fun migrationDoesNotInferLegacyArtworkProvenance() {
        val old = MusicLibraryDatabase(context)
        val legacy = track("legacy", catalogue[42])
        old.upsert(legacy)
        val sql = old.writableDatabase
        sql.execSQL("DROP TABLE generated_artwork_assignments")
        sql.execSQL("DROP TABLE generated_artwork_cycle")
        sql.version = 11
        old.close()
        val migrated = MusicLibraryDatabase(context)
        try {
            assertEquals(12, migrated.readableDatabase.version)
            assertEquals(legacy.artworkUri, migrated.findById(legacy.id)?.artworkUri)
            assertFalse(migrated.hideGeneratedArtwork(legacy))
            assertNull(migrated.previousArtworkForGenerated(legacy))
        } finally { migrated.close() }
    }
}
