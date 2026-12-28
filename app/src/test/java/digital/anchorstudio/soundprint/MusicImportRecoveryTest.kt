package digital.anchorstudio.soundprint

import android.content.Context
import android.net.Uri
import org.json.JSONObject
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
        val settings = SoundprintImportPreferences
        val prefs = settings.prefs(context)
        val playback = context.getSharedPreferences("soundprint_playback_options", Context.MODE_PRIVATE)
        prefs.edit().remove(settings.CUTOFF_KEY).putBoolean("skip_short_import_tracks", true).commit()
        playback.edit().putBoolean("ignore_short_tracks", true).commit()
        try {
            assertEquals(5, settings.importCutoffSeconds(context))
            assertEquals(30, settings.playbackCutoffSeconds(context))
            for (seconds in listOf(15, 25, 0, 5, 10, 20, 30)) {
                settings.setCutoffSeconds(context, seconds)
                assertEquals(seconds, settings.importCutoffSeconds(context.applicationContext))
                assertEquals(seconds, settings.playbackCutoffSeconds(context.applicationContext))
            }
        } finally {
            prefs.edit().remove(settings.CUTOFF_KEY).remove("skip_short_import_tracks").commit()
            playback.edit().remove("ignore_short_tracks").commit()
        }
    }

    @Test fun pendingRequestsKeepTheirOriginalLimitIncludingLegacyBooleans() {
        assertEquals(0, JSONObject().importCutoffSeconds())
        assertEquals(5, JSONObject().put("skipShortTracks", true).importCutoffSeconds())
        assertEquals(25, JSONObject().put("shortTrackCutoffSeconds", 25).importCutoffSeconds())
        assertEquals(0, JSONObject().put("shortTrackCutoffSeconds", 60).importCutoffSeconds())
    }

    @Test fun shortTrackFilterAppliesToNewImportsButPreservesExistingRows() {
        val clip = MusicTrack(
            "clip", "content://music/clip", "Clip", "Artist", "Album", "", "",
            15_000L, 1, 2026, "audio/mpeg", 4096, 10, "Music", null, 20, true, 3, null
        )
        assertTrue(db.shouldSkipImport(clip, 25))
        assertFalse(db.shouldSkipImport(clip, 15))
        assertFalse(db.shouldSkipImport(clip, 0))
        assertFalse(db.shouldSkipImport(clip.copy(durationMs = 0L), 25))
        db.upsert(clip, "old")
        assertFalse(db.shouldSkipImport(clip, 25))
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
