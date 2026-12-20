package digital.anchorstudio.soundprint

import android.content.Context
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MusicLibraryDatabaseTest {
    private lateinit var context: Context

    @Before fun setUp() {
        context = RuntimeEnvironment.getApplication()
        context.deleteDatabase("soundprint_music_library.db")
    }

    @After fun tearDown() {
        context.deleteDatabase("soundprint_music_library.db")
    }

    private fun track(uri: String, source: String? = null) = MusicTrack(
        id = UUID.nameUUIDFromBytes(uri.toByteArray()).toString(),
        uri = uri, title = "Track", artist = "Artist", album = "Album",
        albumArtist = "Artist", genre = "Electronic", durationMs = 180_000,
        trackNumber = 1, year = 2025, mimeType = "audio/mpeg", sizeBytes = 1024,
        modifiedAt = 100, folder = "Music", artworkUri = null,
        addedAt = 100, isFavorite = false, playCount = 0, lastPlayedAt = null,
        contentHash = "sha256-test", sourceUri = source
    )

    @Test fun songSearchKeepsCommonLeadingWordsAndRanksExactTitles() {
        val db = MusicLibraryDatabase(context)
        val exact = track("content://music/the-search").copy(title = "The Search", artist = "NF")
        val reordered = track("content://music/search-the-sky").copy(title = "Search the Sky", artist = "NF")
        val unrelated = track("content://music/the-story").copy(title = "The Story", artist = "NF")
        db.upsert(exact)
        db.upsert(reordered)
        db.upsert(unrelated)

        val matches = db.tracks(query = "The Search")
        assertEquals(listOf(exact.id, reordered.id), matches.map { it.id })
        assertEquals(setOf(exact.id, reordered.id, unrelated.id), db.tracks(query = "the").map { it.id }.toSet())
        assertEquals(setOf(exact.id, reordered.id), db.tracks(query = "the-search").map { it.id }.toSet())

        db.close()
    }

    @Test fun upsertPreservesUserStateAndSupportsOverlappingSources() {
        val db = MusicLibraryDatabase(context)
        val original = track("content://music/one", "folder-A")
        db.upsert(original, "scan-A")
        db.setFavorite(original.id, true)
        db.markPlayed(original.id)

        db.upsert(original.copy(title = "Updated title", sourceUri = "folder-B"), "scan-B")
        val updated = db.findById(original.id)!!
        assertEquals("Updated title", updated.title)
        assertTrue(updated.isFavorite)
        assertEquals(1, updated.playCount)

        val sourceLossCount = db.completeSourceScan("folder-A", "scan-A-next", true)
        assertEquals("A still-available overlapping source must not count as missing.", 0, sourceLossCount)
        assertTrue("The second source still makes this track available.", db.findById(original.id)!!.isAvailable)

        db.removeSource("folder-B")
        assertFalse("Removing the last readable source marks the track unavailable.", db.findById(original.id)!!.isAvailable)
        db.close()
    }

    @Test fun backupRestorePreservesTracksPlaylistsAndListeningState() {
        val db = MusicLibraryDatabase(context)
        val item = track("content://music/backup", "folder-backup")
        db.upsert(item, "scan-1")
        db.setFavorite(item.id, true)
        db.markPlayed(item.id)
        val playlistId = db.createPlaylist("Road trip")
        db.addToPlaylist(playlistId, item.id)

        val output = ByteArrayOutputStream()
        db.writeBackup(output)
        db.clearLibrary()
        val restored = db.restoreBackup(ByteArrayInputStream(output.toByteArray()), true)

        assertTrue(restored > 0)
        val copy = db.findById(item.id)!!
        assertEquals("Track", copy.title)
        assertTrue(copy.isFavorite)
        assertEquals(1, copy.playCount)
        assertFalse("Restored file permissions must be revalidated before playback.", copy.isAvailable)
        assertEquals(listOf(item.id), db.playlists().single().trackIds)
        db.close()
    }

    @Test fun undoRestorePreservesPreviouslyAvailableTracks() {
        val db = MusicLibraryDatabase(context)
        val item = track("content://music/undo-restore", "folder-undo")
        db.upsert(item, "scan-undo")
        val backup = ByteArrayOutputStream().also { db.writeBackup(it) }.toByteArray()

        db.clearLibrary()
        db.restoreBackup(ByteArrayInputStream(backup), replaceExisting = true, preserveAvailability = true)

        assertTrue("An in-app undo snapshot must restore the track's previous availability.", db.findById(item.id)!!.isAvailable)
        db.close()
    }

    @Test fun clearingLibraryKeepsSavedLocationsForRescanRecovery() {
        val db = MusicLibraryDatabase(context)
        val item = track("content://music/clear-recovery", "folder-recovery")
        db.upsert(item, "scan-recovery")
        db.saveSource("folder-recovery", "My Music", "scan-recovery")
        db.saveFileSource("content://media/external/audio/media/42", "Single song.mp3")
        db.createPlaylist("Keep out of cleared library")

        db.clearLibrary()

        assertEquals(0, db.count())
        assertTrue("Folder source remains available as a rescan bookmark.", db.sources().any { it.uri == "folder-recovery" })
        assertTrue("Individual file source remains available as a rescan bookmark.", db.fileSources().any { it.first == "content://media/external/audio/media/42" })
        assertTrue("Playlists are cleared with the library.", db.playlists().isEmpty())
        db.close()
    }

    @Test fun incompleteFolderScanNeverMarksUnseenTracksMissing() {
        val db = MusicLibraryDatabase(context)
        val item = track("content://music/interrupted", "folder-interrupted")
        db.upsert(item, "scan-before")

        val unavailableAfterFailure = db.completeSourceScan("folder-interrupted", "scan-failed", false)
        assertEquals(0, unavailableAfterFailure)
        assertTrue(db.findById(item.id)!!.isAvailable)

        val unavailableAfterCompleteScan = db.completeSourceScan("folder-interrupted", "scan-complete", true)
        assertEquals(1, unavailableAfterCompleteScan)
        assertFalse(db.findById(item.id)!!.isAvailable)
        db.close()
    }

    @Test fun mergingBackupDoesNotInvalidateExistingTracksOrTrustNewPermissions() {
        val db = MusicLibraryDatabase(context)
        val existing = track("content://music/existing", "folder-existing")
        val incoming = track("content://music/incoming", "folder-incoming")
        db.upsert(existing, "scan-existing")
        db.upsert(incoming, "scan-incoming")
        val bytes = ByteArrayOutputStream().also { db.writeBackup(it) }.toByteArray()

        db.clearLibrary()
        db.upsert(existing, "scan-existing")
        db.restoreBackup(ByteArrayInputStream(bytes), false)
        assertTrue("A track already available in this install stays available during merge.", db.findById(existing.id)!!.isAvailable)
        assertFalse("A newly restored URI must be revalidated before it is treated as playable.", db.findById(incoming.id)!!.isAvailable)
        db.close()
    }

    @Test fun repositoryFacadeReadsAndMutatesThePersistentLibrary() {
        val repository = MusicLibraryRepository(context)
        val database = MusicLibraryDatabase(context)
        val item = track("content://music/repository", "folder-repository")
        database.upsert(item, "scan-repository")
        database.saveSource("folder-repository", "Music", "scan-repository")

        assertEquals(1, repository.count())
        assertEquals(item.id, repository.tracks().single().id)
        assertTrue(repository.toggleFavorite(item.id))
        assertEquals(1, repository.favorites().size)
        assertEquals("Music", repository.sources().single().displayName)

        val backup = ByteArrayOutputStream()
        repository.writeBackup(backup)
        repository.clearLibrary()
        assertEquals(0, repository.count())
        repository.restoreBackup(ByteArrayInputStream(backup.toByteArray()), true)
        assertEquals(item.id, repository.track(item.id)!!.id)
        database.close()
    }


    @Test fun twinSenseFingerprintsPersistAndInvalidateWhenTheSourceChanges() {
        val db = MusicLibraryDatabase(context)
        val item = track("content://music/soundprint-cache")
        db.upsert(item)
        val fingerprint = TwinSenseFingerprint(
            trackId = item.id, sourceSize = item.sizeBytes, sourceModifiedAt = item.modifiedAt,
            durationMs = item.durationMs, sampleRate = 22_050, frameCount = 8, featureBands = 24,
            compressedFeatures = byteArrayOf(1, 2, 3, 4), generatedAt = 500L
        )

        db.saveTwinSenseFingerprint(fingerprint)

        val cached = db.twinSenseFingerprint(item.id, item.sizeBytes, item.modifiedAt)!!
        assertEquals(fingerprint.frameCount, cached.frameCount)
        assertArrayEquals(fingerprint.compressedFeatures, cached.compressedFeatures)
        assertNull(db.twinSenseFingerprint(item.id, item.sizeBytes, item.modifiedAt + 1L))

        db.removeTrackRecord(item.id)
        assertNull(db.twinSenseFingerprint(item.id, item.sizeBytes, item.modifiedAt))
        db.close()
    }

    @Test fun twinSenseFingerprintsAreIncludedInLibraryBackups() {
        val db = MusicLibraryDatabase(context)
        val item = track("content://music/soundprint-backup")
        db.upsert(item)
        val fingerprint = TwinSenseFingerprint(
            trackId = item.id, sourceSize = item.sizeBytes, sourceModifiedAt = item.modifiedAt,
            durationMs = item.durationMs, sampleRate = 22_050, frameCount = 8, featureBands = 24,
            compressedFeatures = byteArrayOf(9, 8, 7, 6), generatedAt = 600L
        )
        db.saveTwinSenseFingerprint(fingerprint)
        val backup = ByteArrayOutputStream()
        db.writeBackup(backup)
        db.clearLibrary()
        db.restoreBackup(ByteArrayInputStream(backup.toByteArray()), true)

        val restored = db.twinSenseFingerprint(item.id, item.sizeBytes, item.modifiedAt)
        assertNotNull(restored)
        assertArrayEquals(fingerprint.compressedFeatures, restored!!.compressedFeatures)
        db.close()
    }

    @Test fun mergeRestoreIncludesClapEmbeddings() {
        val db = MusicLibraryDatabase(context)
        val item = track("content://music/clap-backup")
        db.upsert(item)
        db.saveClapEmbedding(item, "test-model", floatArrayOf(0.6f, 0.8f))
        val backup = ByteArrayOutputStream()
        db.writeBackup(backup)

        db.deleteClapEmbedding(item.id)
        db.restoreBackup(ByteArrayInputStream(backup.toByteArray()), replaceExisting = false)

        assertArrayEquals(floatArrayOf(0.6f, 0.8f), db.clapEmbedding(item, "test-model")!!, 0.0001f)
        db.close()
    }

    @Test fun malformedReplacementBackupDoesNotClearExistingLibrary() {
        val db = MusicLibraryDatabase(context)
        val item = track("content://music/keep-on-invalid-backup")
        db.upsert(item)

        val malformed = org.json.JSONObject()
            .put("format", "soundprint-native-library")
            .put("formatVersion", 1)
            .put("tables", org.json.JSONObject())
        try {
            db.restoreBackup(malformed, replaceExisting = true)
            fail("A backup missing its tables must be rejected.")
        } catch (_: IllegalArgumentException) {
            // Validation happens before the replacement transaction starts.
        }

        assertNotNull(db.findById(item.id))
        db.close()
    }

    @Test fun persistsOriginalAudioFileNameForDuplicateCleanup() {
        val db = MusicLibraryDatabase(context)
        val original = track("content://music/numbered-copy").copy(fileName = "Song (1).mp3")
        db.upsert(original)

        assertEquals("Song (1).mp3", db.findById(original.id)!!.fileName)
        db.close()
    }

    @Test fun versionOneDatabaseMigratesThroughEverySchemaVersion() {
        val raw = context.openOrCreateDatabase("soundprint_music_library.db", Context.MODE_PRIVATE, null)
        raw.execSQL("""CREATE TABLE tracks(
            id TEXT PRIMARY KEY, uri TEXT NOT NULL UNIQUE, title TEXT NOT NULL, artist TEXT NOT NULL,
            album TEXT NOT NULL, album_artist TEXT NOT NULL, genre TEXT NOT NULL, duration_ms INTEGER NOT NULL,
            track_number INTEGER NOT NULL, year INTEGER NOT NULL, mime_type TEXT NOT NULL, size_bytes INTEGER NOT NULL,
            modified_at INTEGER NOT NULL, folder TEXT NOT NULL, artwork_uri TEXT, added_at INTEGER NOT NULL,
            is_favorite INTEGER NOT NULL DEFAULT 0, play_count INTEGER NOT NULL DEFAULT 0, last_played_at INTEGER)""")
        raw.execSQL("CREATE TABLE library_sources(uri TEXT PRIMARY KEY,display_name TEXT NOT NULL,last_scanned_at INTEGER NOT NULL)")
        raw.execSQL("CREATE TABLE playlist_tracks(playlist_id TEXT NOT NULL,track_id TEXT NOT NULL,position INTEGER NOT NULL,PRIMARY KEY(playlist_id,track_id))")
        raw.execSQL("CREATE TABLE playlists(id TEXT PRIMARY KEY,name TEXT NOT NULL,created_at INTEGER NOT NULL,updated_at INTEGER NOT NULL)")
        raw.execSQL("CREATE TABLE soundprint_trash(track_id TEXT PRIMARY KEY,removed_at INTEGER NOT NULL,reason TEXT NOT NULL)")
        raw.execSQL("CREATE TABLE audio_analysis_cache(fingerprint TEXT PRIMARY KEY,profile_json TEXT NOT NULL,source_size INTEGER NOT NULL,source_mime TEXT NOT NULL,created_at INTEGER NOT NULL)")
        raw.execSQL("""INSERT INTO tracks(id,uri,title,artist,album,album_artist,genre,duration_ms,track_number,year,mime_type,size_bytes,modified_at,folder,added_at)
            VALUES('v1','content://legacy/v1','Version one track','Artist','Album','Artist','','1000',1,2020,'audio/mpeg',100,1,'Music',1)""")
        raw.version = 1
        raw.close()

        val migrated = MusicLibraryDatabase(context)
        assertEquals("Version one track", migrated.findById("v1")!!.title)
        assertEquals(10, migrated.readableDatabase.version)
        assertTrue(migrated.readableDatabase.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name='clap_audio_embeddings'", null).use { it.moveToFirst() })
        val sourceColumns = mutableSetOf<String>()
        migrated.readableDatabase.rawQuery("PRAGMA table_info(library_sources)", null).use { cursor ->
            while (cursor.moveToNext()) sourceColumns += cursor.getString(cursor.getColumnIndexOrThrow("name"))
        }
        assertTrue(sourceColumns.contains("last_scan_id"))
        val trackColumns = mutableSetOf<String>()
        migrated.readableDatabase.rawQuery("PRAGMA table_info(tracks)", null).use { cursor ->
            while (cursor.moveToNext()) trackColumns += cursor.getString(cursor.getColumnIndexOrThrow("name"))
        }
        assertTrue(trackColumns.contains("file_name"))
        migrated.close()
    }

    @Test fun versionTwoDatabaseMigratesWithoutDroppingExistingTracks() {
        val raw = context.openOrCreateDatabase("soundprint_music_library.db", Context.MODE_PRIVATE, null)
        raw.execSQL("""CREATE TABLE tracks(
            id TEXT PRIMARY KEY, uri TEXT NOT NULL UNIQUE, title TEXT NOT NULL, artist TEXT NOT NULL,
            album TEXT NOT NULL, album_artist TEXT NOT NULL, genre TEXT NOT NULL, duration_ms INTEGER NOT NULL,
            track_number INTEGER NOT NULL, year INTEGER NOT NULL, mime_type TEXT NOT NULL, size_bytes INTEGER NOT NULL,
            modified_at INTEGER NOT NULL, folder TEXT NOT NULL, artwork_uri TEXT, added_at INTEGER NOT NULL,
            is_favorite INTEGER NOT NULL DEFAULT 0, play_count INTEGER NOT NULL DEFAULT 0, last_played_at INTEGER,
            bitrate INTEGER NOT NULL DEFAULT 0, sample_rate INTEGER NOT NULL DEFAULT 0, channel_count INTEGER NOT NULL DEFAULT 0,
            disc_number INTEGER NOT NULL DEFAULT 0, content_hash TEXT, duplicate_of TEXT, source_uri TEXT,
            is_available INTEGER NOT NULL DEFAULT 1, last_seen_scan_id TEXT)""")
        raw.execSQL("CREATE TABLE library_sources(uri TEXT PRIMARY KEY,display_name TEXT NOT NULL,last_scanned_at INTEGER NOT NULL,last_scan_id TEXT)")
        raw.execSQL("CREATE TABLE playlist_tracks(playlist_id TEXT NOT NULL,track_id TEXT NOT NULL,position INTEGER NOT NULL,PRIMARY KEY(playlist_id,track_id))")
        raw.execSQL("CREATE TABLE playlists(id TEXT PRIMARY KEY,name TEXT NOT NULL,created_at INTEGER NOT NULL,updated_at INTEGER NOT NULL)")
        raw.execSQL("CREATE TABLE soundprint_trash(track_id TEXT PRIMARY KEY,removed_at INTEGER NOT NULL,reason TEXT NOT NULL)")
        raw.execSQL("CREATE TABLE audio_analysis_cache(fingerprint TEXT PRIMARY KEY,profile_json TEXT NOT NULL,source_size INTEGER NOT NULL,source_mime TEXT NOT NULL,created_at INTEGER NOT NULL)")
        raw.execSQL("""INSERT INTO tracks(id,uri,title,artist,album,album_artist,genre,duration_ms,track_number,year,mime_type,size_bytes,modified_at,folder,added_at,source_uri,is_available,last_seen_scan_id)
            VALUES('legacy','content://legacy/1','Legacy track','Artist','Album','Artist','','1000',1,2020,'audio/mpeg',100,1,'Music',1,'legacy-folder',1,'old-scan')""")
        raw.version = 2
        raw.close()

        val migrated = MusicLibraryDatabase(context)
        val item = migrated.findById("legacy")!!
        assertEquals("Legacy track", item.title)
        assertEquals(10, migrated.readableDatabase.version)
        assertTrue(migrated.readableDatabase.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name='clap_audio_embeddings'", null).use { it.moveToFirst() })
        assertTrue(migrated.readableDatabase.rawQuery("SELECT 1 FROM track_sources WHERE track_id='legacy' AND source_uri='legacy-folder'", null).use { it.moveToFirst() })
        migrated.close()
    }
    @Test fun batchMetadataEditUpdatesOnlySelectedTracksAndOnlyFilledFields() {
        val db = MusicLibraryDatabase(context)
        val first = track("content://music/batch-one")
        val second = track("content://music/batch-two")
        val untouched = track("content://music/batch-three")
        db.upsert(first)
        db.upsert(second)
        db.upsert(untouched)
        db.setFavorite(first.id, true)
        db.markPlayed(first.id)

        val changed = db.updateTracksMetadata(
            ids = listOf(first.id, second.id, first.id),
            artist = "NF",
            album = "The Search",
            genre = null
        )

        assertEquals(2, changed)
        listOf(first.id, second.id).forEach { id ->
            val updated = db.findById(id)!!
            assertEquals("NF", updated.artist)
            assertEquals("The Search", updated.album)
            assertEquals("Track", updated.title)
            assertEquals("Electronic", updated.genre)
        }
        val unchanged = db.findById(untouched.id)!!
        assertEquals("Artist", unchanged.artist)
        assertEquals("Album", unchanged.album)
        assertTrue(db.findById(first.id)!!.isFavorite)
        assertEquals(1, db.findById(first.id)!!.playCount)
        db.close()
    }


    @Test fun twinSenseRecycleBinHidesTracksAndRestoresThem() {
        val database = MusicLibraryDatabase(context)
        val item = track("content://music/twinsense-trash-restore")
        database.upsert(item)

        database.moveToTrash(item.id, "TwinSense duplicate review")

        assertTrue("Trashed tracks must disappear from the active library.", database.tracks().isEmpty())
        assertEquals(item.id, database.recycleBinRecords().single().first)
        assertEquals("TwinSense duplicate review", database.recycleBinRecords().single().third)

        database.restoreFromTrash(item.id)

        assertEquals(item.id, database.tracks().single().id)
        assertTrue(database.recycleBinRecords().isEmpty())
        database.close()
    }

    @Test fun expiringTwinSenseTrashDeletesOnlyLibraryRecords() {
        val database = MusicLibraryDatabase(context)
        val expired = track("content://music/twinsense-trash-expired")
        val pending = track("content://music/twinsense-trash-empty")
        database.upsert(expired)
        database.upsert(pending)
        database.moveToTrash(expired.id, "expired test")
        database.moveToTrash(pending.id, "empty test")

        val expiredIds = database.purgeExpiredTrashAndDeleteTracks(System.currentTimeMillis() + 1L)

        assertEquals(listOf(expired.id, pending.id).toSet(), expiredIds.toSet())
        assertNull(database.findById(expired.id))
        assertNull(database.findById(pending.id))
        assertTrue(database.recycleBinRecords().isEmpty())
        database.close()
    }



    @Test fun twinSenseRecycleBinKeepsAudioRecoverableIfTheOriginalFileDisappears() {
        val repository = MusicLibraryRepository(context)
        val database = MusicLibraryDatabase.getInstance(context)
        val source = java.io.File(context.cacheDir, "twinsense-recovery-source.mp3")
        source.writeBytes(ByteArray(4096) { (it % 251).toByte() })
        val uri = source.toURI().toString()
        val item = track(uri).copy(sizeBytes = source.length(), modifiedAt = source.lastModified())
        database.upsert(item)

        repository.moveToTwinSenseTrash(item.id, "recovery test")
        source.delete()
        repository.restoreFromTwinSenseTrash(item.id)

        val restored = database.findById(item.id)!!
        assertTrue("Restore should fall back to the private recovery copy.", restored.uri.startsWith("file:"))
        val restoredFile = java.io.File(java.net.URI(restored.uri))
        assertTrue(restoredFile.isFile)
        assertEquals(4096L, restoredFile.length())
        repository.removeTrackRecord(item.id)
        restoredFile.delete()
        database.close()
    }



    @Test fun emptyingTwinSenseTrashLeavesActiveLibraryTracksAlone() {
        val database = MusicLibraryDatabase(context)
        val active = track("content://music/twinsense-trash-active")
        val trashed = track("content://music/twinsense-trash-empty-only")
        database.upsert(active)
        database.upsert(trashed)
        database.moveToTrash(trashed.id, "empty test")

        val removed = database.emptyTrashAndDeleteTracks()

        assertEquals(listOf(trashed.id), removed)
        assertNotNull(database.findById(active.id))
        assertNull(database.findById(trashed.id))
        assertTrue(database.recycleBinRecords().isEmpty())
        database.close()
    }


    @Test fun clapAudioEmbeddingsPersistAndCanBeEnumerated() {
        val db = MusicLibraryDatabase(context)
        val first = floatArrayOf(0.5f, 0.5f, 0.7071067f)
        val second = floatArrayOf(1f, 0f, 0f)
        val firstTrack = track("content://music/clap-first")
        val secondTrack = track("content://music/clap-second")
        db.upsert(firstTrack)
        db.upsert(secondTrack)
        db.saveClapEmbedding(firstTrack, CLAP_MODEL_VERSION, first)
        db.saveClapEmbedding(secondTrack, CLAP_MODEL_VERSION, second)

        assertArrayEquals(first, db.clapEmbedding(firstTrack, CLAP_MODEL_VERSION)!!, 0.000001f)
        val all = db.clapEmbeddings(CLAP_MODEL_VERSION)
        assertEquals(setOf(firstTrack.id, secondTrack.id), all.keys)
        assertArrayEquals(second, all[secondTrack.id]!!, 0.000001f)
        assertTrue(db.clapEmbeddings("different-model").isEmpty())
        db.close()
    }

    @Test fun deletingTracksAndClearingTheLibraryAlsoDeleteTheirClapEmbeddings() {
        val db = MusicLibraryDatabase(context)
        val removed = track("content://music/clap-delete")
        db.upsert(removed)
        db.saveClapEmbedding(removed, CLAP_MODEL_VERSION, floatArrayOf(1f, 0f))
        db.removeTrackRecord(removed.id)
        assertNull(db.clapEmbedding(removed, CLAP_MODEL_VERSION))

        val remaining = track("content://music/clap-clear")
        db.upsert(remaining)
        db.saveClapEmbedding(remaining, CLAP_MODEL_VERSION, floatArrayOf(0f, 1f))
        db.clearLibrary()
        assertTrue(db.clapEmbeddings(CLAP_MODEL_VERSION).isEmpty())
        db.close()
    }


    @Test fun changedSourceMetadataInvalidatesCachedClapEmbedding() {
        val db = MusicLibraryDatabase(context)
        val original = track("content://music/clap-source-version")
        db.upsert(original)
        db.saveClapEmbedding(original, CLAP_MODEL_VERSION, floatArrayOf(1f, 0f))
        assertNotNull(db.clapEmbedding(original, CLAP_MODEL_VERSION))

        val changed = original.copy(sizeBytes = original.sizeBytes + 1, modifiedAt = original.modifiedAt + 1)
        db.upsert(changed)
        assertNull("A cached vector from the old audio bytes must never classify the updated track.",
            db.clapEmbedding(changed, CLAP_MODEL_VERSION))
        assertTrue(db.clapEmbeddings(CLAP_MODEL_VERSION).isEmpty())
        db.close()
    }

    @Test fun versionEightEmbeddingRowsAreInvalidatedWhenSourceFingerprintColumnsAreAdded() {
        val raw = context.openOrCreateDatabase("soundprint_music_library.db", Context.MODE_PRIVATE, null)
        raw.execSQL("CREATE TABLE tracks(id TEXT PRIMARY KEY, uri TEXT NOT NULL UNIQUE, title TEXT NOT NULL, artist TEXT NOT NULL, album TEXT NOT NULL, album_artist TEXT NOT NULL, genre TEXT NOT NULL, duration_ms INTEGER NOT NULL, track_number INTEGER NOT NULL, year INTEGER NOT NULL, mime_type TEXT NOT NULL, size_bytes INTEGER NOT NULL, modified_at INTEGER NOT NULL, folder TEXT NOT NULL, artwork_uri TEXT, added_at INTEGER NOT NULL, is_favorite INTEGER NOT NULL DEFAULT 0, play_count INTEGER NOT NULL DEFAULT 0, last_played_at INTEGER, bitrate INTEGER NOT NULL DEFAULT 0, sample_rate INTEGER NOT NULL DEFAULT 0, channel_count INTEGER NOT NULL DEFAULT 0, encoding TEXT NOT NULL DEFAULT '', disc_number INTEGER NOT NULL DEFAULT 0, content_hash TEXT, duplicate_of TEXT, source_uri TEXT, is_available INTEGER NOT NULL DEFAULT 1, last_seen_scan_id TEXT, file_name TEXT NOT NULL DEFAULT '')")
        raw.execSQL("INSERT INTO tracks(id,uri,title,artist,album,album_artist,genre,duration_ms,track_number,year,mime_type,size_bytes,modified_at,folder,added_at,content_hash) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)", arrayOf("legacy-clap", "content://legacy/clap", "Legacy", "Artist", "Album", "Artist", "", "1000", "1", "2025", "audio/mpeg", "1024", "100", "Music", "100", "sha256-test"))
        raw.execSQL("CREATE TABLE clap_audio_embeddings(track_id TEXT PRIMARY KEY, model_version TEXT NOT NULL, dimension INTEGER NOT NULL, embedding BLOB NOT NULL, updated_at INTEGER NOT NULL)")
        raw.execSQL("INSERT INTO clap_audio_embeddings(track_id,model_version,dimension,embedding,updated_at) VALUES(?,?,?,?,?)", arrayOf("legacy-clap", CLAP_MODEL_VERSION, 2, java.nio.ByteBuffer.allocate(8).order(java.nio.ByteOrder.LITTLE_ENDIAN).putFloat(1f).putFloat(0f).array(), 1))
        raw.version = 8
        raw.close()

        val migrated = MusicLibraryDatabase(context)
        val legacyTrack = migrated.findById("legacy-clap")!!
        assertNull("Unbound legacy embeddings must not be trusted for a current audio file.", migrated.clapEmbedding(legacyTrack, CLAP_MODEL_VERSION))
        migrated.saveClapEmbedding(legacyTrack, CLAP_MODEL_VERSION, floatArrayOf(1f, 0f))
        assertNotNull(migrated.clapEmbedding(legacyTrack, CLAP_MODEL_VERSION))
        assertTrue(migrated.readableDatabase.rawQuery(
            "SELECT 1 FROM sqlite_master WHERE type='index' AND name='clap_embedding_model_track_idx'", null
        ).use { it.moveToFirst() })
        migrated.close()
    }

}
