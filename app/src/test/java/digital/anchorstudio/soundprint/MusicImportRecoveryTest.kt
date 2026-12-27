package digital.anchorstudio.soundprint

import android.content.Context
import android.net.Uri
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MusicImportRecoveryTest {
    private lateinit var context: Context
    private lateinit var db: MusicLibraryDatabase

    @Before fun create() {
        context = RuntimeEnvironment.getApplication()
        context.deleteDatabase("soundprint_music_library.db")
        db = MusicLibraryDatabase(context)
    }

    @After fun close() {
        db.close()
        context.deleteDatabase("soundprint_music_library.db")
    }

    @Test fun shortTrackChoicePersistsAcrossPreferenceReads() {
        val prefs = context.getSharedPreferences("soundprint_native_preferences", Context.MODE_PRIVATE)
        prefs.edit().remove("skip_short_import_tracks").commit()
        try {
            assertFalse(SoundprintImportPreferences.skipShortTracks(context))
            SoundprintImportPreferences.setSkipShortTracks(context, true)
            assertTrue(SoundprintImportPreferences.skipShortTracks(context.applicationContext))
            SoundprintImportPreferences.setSkipShortTracks(context, false)
            assertFalse(SoundprintImportPreferences.skipShortTracks(context))
        } finally {
            prefs.edit().remove("skip_short_import_tracks").commit()
        }
    }

    @Test fun sourcePagesDoNotDropRowsWithIdenticalDisplayNames() {
        val expected = (0 until 1_003).map { "content://example/$it" }
        expected.forEach { uri ->
            db.saveSource(uri, "Music")
            db.saveFileSource(uri, "Music")
        }
        for (files in listOf(true, false)) {
            val seen = mutableListOf<String>()
            do {
                val page = db.scanSourcePage(files, seen.lastOrNull().orEmpty())
                assertTrue(page.size <= 100)
                seen.addAll(page.map { it.uri })
                assertTrue(seen.size <= expected.size)
            } while (page.isNotEmpty())
            assertEquals(expected.sorted(), seen)
        }
    }

    @Test fun scanErrorRetentionAppliesToPersistedRowsToo() {
        repeat(703) { index -> db.recordScanError("folder", "uri-$index", "denied") }
        val count = db.readableDatabase.rawQuery("SELECT COUNT(*) FROM library_scan_errors", null).use {
            it.moveToFirst()
            it.getInt(0)
        }
        assertEquals(500, count)
        assertEquals(100, db.scanErrors().size)
        val errors = db.scanErrors(Int.MAX_VALUE)
        assertEquals(500, errors.size)
        assertEquals("uri-702", errors.first().uri)
        assertEquals("uri-203", errors.last().uri)
    }

    @Test fun reimportReusesStableIdAndOnlyMissingRowsBecomeUnavailable() {
        fun track(id: String) = MusicTrack(
            id, "content://music/$id", "Title", "Artist", "Album", "", "",
            1_000, 1, 2026, "audio/mpeg", 4096, 10, "Music", null, 20, true, 3, null,
            sourceUri = "folder"
        )
        val first = track("first")
        db.upsert(first, "old")
        db.upsert(track("second"), "old")
        assertFalse(db.upsert(first.copy(id = "restored-id", isFavorite = false), "new"))
        assertEquals(1, db.completeSourceScan("folder", "new", true))
        assertTrue(db.findById("first")!!.isFavorite)
        assertTrue(db.findById("first")!!.isAvailable)
        assertFalse(db.findById("second")!!.isAvailable)
        assertNull(db.findById("restored-id"))
        assertEquals(0, db.completeSourceScan("folder", "new", true))
    }

    @Test fun restartReusesMediaStoreUrisAndKeepsArchivesSeparate() {
        val directory = File(context.cacheDir, UUID.randomUUID().toString())
        try {
            val output = ImportMediaCheckpoint.Output(
                List(999) { Uri.parse("content://media/external/audio/media/$it") }, 1
            )
            ImportMediaCheckpoint(directory, 1).save(output)
            assertNull(ImportMediaCheckpoint(directory, 2).read())
            val restarted = ImportMediaCheckpoint(directory, 1)
            assertEquals(output, restarted.read())
            restarted.clear()
            assertNull(ImportMediaCheckpoint(directory, 1).read())
        } finally {
            directory.deleteRecursively()
        }
    }
}
