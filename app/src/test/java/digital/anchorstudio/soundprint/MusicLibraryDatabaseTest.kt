package digital.anchorstudio.soundprint

import android.content.Context
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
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
        context.deleteDatabase("soundprint_library_management.db")
    }

    @After fun tearDown() {
        context.deleteDatabase("soundprint_music_library.db")
        context.deleteDatabase("soundprint_library_management.db")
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

    @Test fun importInvalidatesThePreviewAndRebuildsItOnlyAfterTheLastPage() {
        val db = MusicLibraryDatabase.getInstance(context)
        val manager = MusicLibraryManager(context)
        val count = SoundprintLimits.BATCH_SIZE + 3
        ClapLibraryScanner(context, manager, false, initiallyImporting = true).use { scanner ->
            db.upsert(track("content://music/first"))
            scanner.refreshSummary()
            scanner.startScanAutomatically()
            assertNull(scanner.state.value.preview)
            assertFalse(scanner.state.value.running)
            scanner.setImporting(false)
            runBlocking { withTimeout(10_000) { scanner.state.first { it.preview?.count == 1 } } }
            scanner.setImporting(true)
            assertNull(scanner.state.value.preview)
            repeat(count - 1) { index ->
                db.upsert(track("content://music/next/$index"))
                if (index == 10) scanner.refreshSummary()
            }
            assertNull(scanner.state.value.preview)
            scanner.setImporting(false)
            val settled = runBlocking { withTimeout(10_000) { scanner.state.first { it.preview != null } } }
            assertEquals(count, settled.total)
            assertEquals(count, settled.pending)
            assertEquals(count, settled.preview?.count)
            assertFalse(settled.running)
            assertFalse(scanner.autoScanEnabled())
        }
    }

    @Test fun shortLinkCommitsItsSourceAndReplaysAsAnUpdate() {
        val repo = MusicLibraryRepository(context)
        val uri = "content://media/external/audio/media/412"
        val short = track(uri, uri).copy(durationMs = 1000, fileName = "clip.wav")
        val (first, title) = repo.commitLinkAudio(short, false)
        assertEquals(1, first.imported)
        assertEquals(short.title, title)
        assertEquals(1, repo.commitLinkAudio(short, false).first.updated)
        assertEquals(short.id, repo.tracks(sort = TrackSort.DATE_ADDED, ascending = false).single().id)
        assertEquals(uri to "clip.wav", MusicLibraryDatabase.getInstance(context).fileSources().single())
    }

    @Test fun completedLinkAppearsFirstWithoutChangingPlayHistory() {
        val db = MusicLibraryDatabase.getInstance(context)
        val repository = MusicLibraryRepository(context)
        val link = track("content://media/external/audio/media/120").copy(title = "Link sample", durationMs = 6100)
        db.upsert(link)
        db.upsert(track("content://media/external/audio/media/121").copy(addedAt = 500))
        assertEquals(link.title, repository.finishLinkImport(android.net.Uri.parse(link.uri)))
        val first = repository.tracks(sort = TrackSort.DATE_ADDED, ascending = false).first()
        assertEquals(link.id, first.id)
        assertEquals(0, first.playCount)
        assertNull(first.lastPlayedAt)
        assertTrue(runCatching {
            repository.finishLinkImport(android.net.Uri.parse("content://media/external/audio/media/122"))
        }.isFailure)
    }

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

    @Test fun discoverReordersLiveAcrossTitlePagesAndReusesSavedResults() {
        val db = MusicLibraryDatabase.getInstance(context)
        val prefs = context.getSharedPreferences("test_scan_priorities", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        try {
            val alpha = track("content://music/a").copy(title = "alpha")
            val zulu = track("content://music/z").copy(title = "Zulu")
            val saved = track("content://music/cached").copy(title = "Already saved")
            val ties = (0..110).map { track("content://music/$it").copy(title = "Day") }
            (listOf(zulu, saved, alpha) + ties).forEach { db.upsert(it) }
            val repo = MusicLibraryRepository.getInstance(context)
            repo.saveClapMoodProfile(saved, CLAP_PROFILE_VERSION, mapOf("focus" to 0.8f),
                floatArrayOf(1f, 0f), CLAP_MODEL_VERSION)
            val before = db.clapMoodProfiles(listOf(saved), CLAP_PROFILE_VERSION)
            check(before.size == 1)
            val queue = ClapAnalysisQueue()
            var after: MusicTrack? = null
            while (true) {
                val page = db.clapTitlePage(after)
                if (page.isEmpty()) break
                val cached = db.clapMoodProfiles(page, CLAP_PROFILE_VERSION)
                page.filterNot { it.id in cached }.forEach { queue.add(it.id) }
                after = page.last()
            }
            val ui = ClapScanPriorities(prefs)
            val worker = ClapScanPriorities(prefs)
            check(queue.next(worker.read()) == alpha.id)
            val found = db.tracks(query = "Zulu Artist").single()
            ui.assign(found.id, ClapPriority.HIGH)
            ui.assign(saved.id, ClapPriority.HIGH)
            val first = ties.minBy { it.id }
            ui.assign(first.id, ClapPriority.LOW)
            check(queue.next(worker.read()) == zulu.id)
            check(ClapScanPriorities(prefs).read() == ui.read())
            val rest = generateSequence { queue.next(worker.read()) }.toList()
            check(rest == ties.map { it.id }.sorted().drop(1) + first.id)
            check(db.clapMoodProfiles(listOf(saved), CLAP_PROFILE_VERSION) == before)
        } finally {
            prefs.edit().clear().commit()
            db.close()
        }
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
        assertEquals(12, migrated.readableDatabase.version)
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
        assertEquals(12, migrated.readableDatabase.version)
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


    @Test fun scoringRevisionsKeepSampledEvidenceButNeverExposeStaleScores() {
        val initial = ClapCacheVersions()
        val updated = ClapCacheVersions(scoringRevision = 2)
        val full = ClapCacheVersions(audioRevision = 1)
        assertEquals(CLAP_FULL_SONG_PROFILE, full.profile)
        assertNotEquals(full.audio, initial.audio)
        assertNotEquals(full.evidence, initial.evidence)
        assertEquals(CLAP_PROFILE_VERSION, initial.profile)
        assertEquals(initial.audio, updated.audio)
        assertEquals(initial.evidence, updated.evidence)
        assertNotEquals(initial.profile, updated.profile)
        assertNotEquals(initial.profile, ClapCacheVersions(scoringSha = "new").profile)
        assertNotEquals(initial.evidence, ClapCacheVersions(vocalSha = "new").evidence)
        assertNotEquals(initial.audio, ClapCacheVersions(modelSha = "new").audio)
        val db = MusicLibraryDatabase.getInstance(context)
        val repo = MusicLibraryRepository(context)
        val song = track("content://music/reclassify")
        val rows = listOf(song)
        db.upsert(song)
        val evidence = ClapTrackEvidence(-.03f, .04f, .95f, true)
        val vector = floatArrayOf(.6f, .8f)
        for (version in listOf(initial, updated)) {
            repo.saveClapMoodProfile(song, version.profile, mapOf("focus" to .8f), vector, version.audio, evidence)
            val next = ClapCacheVersions(scoringRevision = 3)
            assertTrue(db.clapMoodProfiles(rows, next.profile).isEmpty())
            assertNull(repo.clapMoodProfile(song, next.profile))
            assertEquals(evidence, repo.clapEvidence(rows)[song.id])
            assertArrayEquals(vector, db.clapEmbedding(song, next.audio)!!, .000001f)
            assertEquals(version.profile, db.clapMoodProfiles(rows, version.profile).getValue(song.id).modelVersion)
            assertTrue(db.clapMoodProfiles(rows, ClapCacheVersions(evidenceRevision = 2).evidence,
                evidenceOnly = true).isEmpty())
        }
        assertTrue(db.clapMoodProfiles(rows, initial.profile).isEmpty())
        assertNull(repo.clapMoodProfile(song, initial.profile))
    }

    @Test fun fullSongUpgradeRequeuesCenterClipsEvenWithCorrectionsAndKeepsVocalEvidence() {
        val db = MusicLibraryDatabase.getInstance(context)
        val manager = MusicLibraryManager(context)
        val repo = MusicLibraryRepository.getInstance(context)
        val item = track("content://music/upgrade")
        val legacy = track("content://music/v7")
        val rows = listOf(item, legacy)
        rows.forEach { db.upsert(it) }
        val vector = floatArrayOf(.6f, .8f)
        repo.saveClapMoodProfile(item, "clap2-small-audioxl-s1b-17-curated-moods-moments-32khz-center20-v10",
            mapOf("focus" to .88f), vector, "clap2-small-audioxl-s1b-int8-dynamic30-v3")
        db.saveClapEmbedding(legacy, "clap2-small-audioxl-s1b-17-curated-moods-moments-32khz-center20-v7", vector)
        assertTrue(manager.clapMoodProfiles(rows).isEmpty())
        assertTrue(manager.clapAudioEmbeddings(rows).isEmpty())
        assertTrue(manager.clapAudioEmbeddingTrackIds().isEmpty())
        assertNull(manager.clapAudioEmbedding(legacy))
        assertTrue(manager.cachedClapAudio(rows).isEmpty())

        val prefs = context.getSharedPreferences("soundprint_clap_scan", Context.MODE_PRIVATE)
        val corrections = org.json.JSONObject().put(item.id, "party").toString()
        prefs.edit().clear().putString("mood_corrections", corrections).commit()
        val failures = ClapScanFailures(db)
        failures.record(legacy.id, "center was silent")
        ClapLibraryScanner(context, manager, false).use { scanner ->
            scanner.refreshSummary()
            val state = runBlocking { withTimeout(10_000) { scanner.state.first { it.total == 2 } } }
            assertEquals(2, state.pending)
            assertEquals(0, state.completed)
            assertEquals(0, state.failed)

            val vocals = ClapTrackEvidence(-.03f, .04f, .95f, true)
            manager.saveClapMoodProfile(item, mapOf("focus" to .88f), vector, vocals)
            val profile = manager.clapMoodProfiles(rows).getValue(item.id)
            assertEquals(vocals, profile.evidence)
            assertEquals(profile, manager.clapMoodProfile(item))
            assertEquals(vocals, manager.cachedClapAudio(rows).getValue(item.id).second)
            assertFalse(clapSoundsInstrumental(profile))
            assertEquals(corrections, prefs.getString("mood_corrections", null))
            val correction = scanner.moodCorrections()[item.id]
            assertEquals(1f, clapMoodMatchScore(profile, correction, "party")!!)
            assertNull(clapMoodMatchScore(profile, correction, "focus"))
            assertFalse("instrumental" in manager.clapAudioRuleProfiles(rows).getValue(item.id).moodLabels)

            failures.record(legacy.id, "new failure")
            scanner.refreshSummary()
            val updated = runBlocking { withTimeout(10_000) { scanner.state.first { it.completed == 1 } } }
            assertEquals(1, updated.failed)
            assertEquals(0, updated.pending)
            manager.saveClapMoodProfile(item, mapOf("hype" to .8f), vector, ClapTrackEvidence(-.04f, -.01f, .98f, true))
            assertTrue("instrumental" in manager.clapAudioRuleProfiles(rows).getValue(item.id).moodLabels)
            assertTrue(manager.cachedClapAudio(listOf(item.copy(modifiedAt = 101))).isEmpty())
        }
        prefs.edit().clear().commit()
        db.close()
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

    @Test fun versionTenUpgradesWithoutLosingTracksOrSourceBoundVectors() {
        val existing = track("content://music/v10")
        val old = MusicLibraryDatabase(context)
        old.upsert(existing)
        old.setFavorite(existing.id, true)
        old.saveClapEmbedding(existing, CLAP_MODEL_VERSION, floatArrayOf(1f, 0f))
        val sql = old.writableDatabase
        for (table in listOf("ts_state", "ts_nodes", "ts_matches", "ts_undo", "ts_input", "ts_samples", "ts_keys", "clap_scan_failures")) {
            sql.execSQL("DROP TABLE IF EXISTS $table")
        }
        sql.execSQL("DROP INDEX tracks_active_id_idx")
        sql.version = 10
        old.close()

        val upgraded = MusicLibraryDatabase(context)
        assertEquals(12, upgraded.readableDatabase.version)
        assertTrue(upgraded.trackPage().single().isFavorite)
        assertArrayEquals(floatArrayOf(1f,0f), upgraded.clapEmbedding(existing,CLAP_MODEL_VERSION)!!, 0f)
        for (table in listOf("ts_state","ts_nodes","ts_matches","clap_scan_failures")) {
            assertTrue(upgraded.readableDatabase.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name=?", arrayOf(table)).use { it.moveToFirst() })
        }
        upgraded.close()
    }

    @Test fun activeTrackPaginationContinuesBeyondFiveHundredAndSurvivesDeletes() {
        val db = MusicLibraryDatabase(context)
        val rows = (0 until 1207).map { track("content://music/page/$it") }.sortedBy { it.id }
        db.writableDatabase.beginTransaction()
        try {
            rows.forEach { db.upsert(it) }
            db.moveToTrash(rows.last().id)
            db.updateTrack(rows[1205].copy(isAvailable = false))
            db.writableDatabase.setTransactionSuccessful()
        } finally { db.writableDatabase.endTransaction() }
        assertEquals(100, db.trackPage().size)
        val page = db.trackPage(limit = Int.MAX_VALUE)
        assertEquals(500, page.size)
        db.removeTrackRecord(page.first().id)
        db.removeTrackRecord(page.last().id)
        val second = db.trackPage(page.last().id, 500)
        val last = db.trackPage(second.last().id, 500)
        assertEquals(205, last.size)
        assertEquals(rows.take(1205).map { it.id }, (page + second + last).map { it.id })
        assertTrue(db.trackPage(last.last().id, 500).isEmpty())
        assertEquals(1203, db.findByIds(rows.map { it.id }, activeOnly = true).size)
        db.close()
    }

    @Test fun bulkCachesValidateEverySourceAndDeleteLiteralIdsAcrossBatches() {
        val db = MusicLibraryDatabase.getInstance(context)
        val manager = MusicLibraryManager(context)
        val rows = (0..206).map { track("content://music/cache/$it") } +
            listOf(track("content://music/literal").copy(id="foo_%"), track("content://music/keep").copy(id="fooXkeep"))
        db.writableDatabase.beginTransaction()
        try {
            rows.forEach { item ->
                db.upsert(item)
                manager.saveClapMoodProfile(item,mapOf("focus" to 0.75f),floatArrayOf(0.6f,0.8f))
                db.saveTwinSenseFingerprint(TwinSenseFingerprint(
                    trackId=item.id,sourceSize=item.sizeBytes,sourceModifiedAt=item.modifiedAt,
                    durationMs=item.durationMs,sampleRate=22050,frameCount=8,featureBands=24,
                    compressedFeatures=byteArrayOf(1,2,3,4),generatedAt=500L
                ))
                db.saveAnalysis("twinsense:${item.id}:v1","{}",item.sizeBytes,item.mimeType)
            }
            db.writableDatabase.setTransactionSuccessful()
        } finally { db.writableDatabase.endTransaction() }
        assertEquals(rows.size, manager.clapAudioEmbeddings(rows).size)
        assertEquals(rows.size, manager.clapMoodProfiles(rows).size)
        assertEquals(rows.size, manager.twinSenseFingerprints(rows).size)
        assertEquals(rows.size, manager.cachedTwinSenseAnalyses(rows.map { "twinsense:${it.id}:v1" }).size)
        val changed = rows.first().copy(modifiedAt = rows.first().modifiedAt + 1)
        db.upsert(changed)
        for (batch in listOf(rows, listOf(changed))) {
            assertFalse(manager.clapAudioEmbeddings(batch).containsKey(changed.id))
            assertFalse(manager.clapMoodProfiles(batch).containsKey(changed.id))
            assertFalse(manager.twinSenseFingerprints(batch).containsKey(changed.id))
        }
        val removals = rows.dropLast(1).map { it.id }
        manager.deleteTwinSenseFingerprints(removals)
        manager.clearClapMoodProfiles(removals)
        val expected = setOf(rows.last().id)
        assertEquals(expected, manager.clapAudioEmbeddings(rows).keys)
        assertEquals(expected, manager.clapMoodProfiles(rows).keys)
        assertEquals(expected, manager.twinSenseFingerprints(rows).keys)
        assertEquals(setOf("twinsense:fooXkeep:v1"), manager.cachedTwinSenseAnalyses(rows.map { "twinsense:${it.id}:v1" }).keys)
        db.close()
    }

    @Test fun artworkRepairCannotOverwriteANewerEdit() {
        val db = MusicLibraryDatabase(context)
        val item = track("content://music/user-cover")
        db.upsert(item)
        assertTrue(db.updateArtworkIfUnchanged(item, "content://cover/user"))
        assertFalse(db.updateArtworkIfUnchanged(item, "content://cover/old"))
        assertEquals("content://cover/user",db.findById(item.id)!!.artworkUri)
        db.close()
    }

    @Test fun twinSenseExplanationsFollowThePublishedScanEvenForIdenticalMatches() {
        val db = MusicLibraryDatabase.getInstance(context)
        val manager = MusicLibraryManager(context)
        val store = TwinSenseStore(context, manager)
        try {
            val first = track("content://music/original")
            val second = track("content://music/copy")
            db.upsert(first)
            db.upsert(second)
            val match = TwinSenseMatch(first, second, TwinSenseMatchKind.EXACT_AUDIO, 100,
                listOf("Matching full-file SHA-256 content hash"), false)
            for (advanced in listOf(true, false, null)) {
                val run = store.beginRun(advanced)
                store.append(run, listOf(match))
                store.publish(run, TwinSenseScanResult(emptyList(), 2, 0, 0)) {}
                val restored = checkNotNull(TwinSenseStore(context, manager).load(0L) {})
                val saved = restored.groups.single().matches.single()
                assertEquals(match.reasons, saved.reasons)
                assertEquals(advanced == true, restored.showReasonsFor(saved))
                assertFalse(restored.showReasonsFor(saved.copy(reasons = emptyList())))
            }
        } finally {
            db.close()
        }
    }

    @Test fun undoSnapshotsKeepOnlyTheRequestedDataAndRestorePublishedTwinSenseState() {
        val manager = MusicLibraryManager(context)
        val db = MusicLibraryDatabase.getInstance(context)
        val item = track("content://music/undo-stream")
        val other = track("content://music/do-not-include")
        db.upsert(item)
        db.upsert(other)
        db.moveToTrash(item.id)
        SoundprintListeningPreferences.preferences(context).edit()
            .putBoolean(SoundprintListeningPreferences.KEY_HISTORY_ENABLED, true).commit()
        manager.recordPlay(other.id, 0L, other.durationMs)
        db.writableDatabase.execSQL("INSERT INTO ts_state(slot,run,scanned) VALUES(1,'published',1),(2,'building',2)")
        val history = org.json.JSONObject(captureSoundprintHistoryUndoSnapshot(manager).toString(Charsets.UTF_8))
        assertEquals(1, history.getJSONObject("managementTables").getJSONArray("history_events").length())
        assertFalse(history.getJSONObject("tables").has("clap_audio_embeddings"))
        assertEquals(other.id,history.getJSONObject("tables").getJSONArray("tracks").getJSONObject(0).getString("id"))
        val trash = org.json.JSONObject(captureRecycleBinUndoSnapshot(manager,listOf(RecycleBinEntry(item,0L,"test"))).toString(Charsets.UTF_8))
        assertEquals(1,trash.getJSONObject("tables").getJSONArray("tracks").length())
        assertEquals(item.id,trash.getJSONObject("tables").getJSONArray("tracks").getJSONObject(0).getString("id"))
        assertEquals(0,trash.getJSONObject("managementTables").getJSONArray("history_events").length())
        val snapshot = captureSoundprintUndoSnapshot(manager)
        manager.clearAllLibraryData()
        restoreSoundprintUndoSnapshot(manager,snapshot)
        assertEquals(other.id, manager.trackPage().single().id)
        db.readableDatabase.rawQuery("SELECT run FROM ts_state",null).use {
            assertTrue(it.moveToFirst())
            assertEquals("published",it.getString(0))
            assertFalse(it.moveToNext())
        }
        db.close()
    }

    @Test fun routinePaginationHandlesTiesAcrossTracksAndTenThousandEvents() {
        val manager = MusicLibraryManager(context)
        val events = (0 until 10037).map { index ->
            LibraryHistoryEvent(0L,if (index % 2 == 0) "b" else "a",HistoryEventType.LISTEN,
                5L,1000L,2000L,"event-$index","owner",true)
        }
        events.chunked(100).forEach { manager.mergeRemoteListeningEvents(it) }
        manager.mergeRemoteListeningEvents(events.take(100))
        manager.mergeRemoteListeningEvent(events.first().copy(type=HistoryEventType.SKIP,syncId="excluded"))
        manager.mergeRemoteListeningEvent(events.first().copy(timestamp=6,syncId="future"))
        val seen = mutableSetOf<String>()
        var after: LibraryHistoryEvent? = null
        while (true) {
            val page = manager.routineListeningPage(listOf("a","b"),5L,5L,after,999)
            if (page.isEmpty()) break
            assertTrue(page.size <= 500)
            for (event in page) assertTrue(seen.add(requireNotNull(event.syncId)))
            after = page.last()
        }
        assertEquals(events.map { it.syncId }.toSet(),seen)
        assertEquals(10039,manager.listeningEvents(11000).size)
        assertEquals(100,manager.listeningEventPage().size)
    }

    @Test fun mergeRejectsUriSubstitutionAndRollsBackMalformedHistory() {
        val manager = MusicLibraryManager(context)
        val db = MusicLibraryDatabase.getInstance(context)
        val item = track("content://music/original")
        db.upsert(item)
        SoundprintListeningPreferences.preferences(context).edit()
            .putBoolean(SoundprintListeningPreferences.KEY_HISTORY_ENABLED, true).commit()
        manager.recordPlay(item.id, 0L, item.durationMs)
        val root = org.json.JSONObject(ByteArrayOutputStream().also { manager.writeBackup(it) }.toString("UTF-8"))
        val song = root.getJSONObject("tables").getJSONArray("tracks").getJSONObject(0)
        song.put("uri","file:///unexpected").put("title","Unexpected title")
        val event = root.getJSONObject("managementTables").getJSONArray("history_events").getJSONObject(0)
        fun assertFailedRestore() {
            try {
                manager.restoreBackup(ByteArrayInputStream(root.toString().toByteArray()))
                fail("An invalid merge must roll back")
            } catch (_: IllegalArgumentException) {
                assertEquals(item.uri,db.findById(item.id)!!.uri)
                assertEquals(item.title,db.findById(item.id)!!.title)
                assertEquals(1,manager.listeningEvents().size)
            }
        }
        assertFailedRestore()
        song.put("uri",item.uri)
        event.put("event_type","invalid")
        assertFailedRestore()
        db.close()
    }

    @Test fun duplicateBackupMergesNeverReplaceUnrelatedLocalHistoryOrQueueUploads() {
        val manager = MusicLibraryManager(context)
        val db = MusicLibraryDatabase.getInstance(context)
        val item = track("content://music/history-merge")
        db.upsert(item)
        SoundprintListeningPreferences.preferences(context).edit()
            .putBoolean(SoundprintListeningPreferences.KEY_HISTORY_ENABLED, true).commit()
        manager.recordPlay(item.id, 0L, item.durationMs)
        val root = org.json.JSONObject(ByteArrayOutputStream().also { manager.writeBackup(it) }.toString("UTF-8"))
        val incoming = root.getJSONObject("managementTables").getJSONArray("history_events").getJSONObject(0)
        incoming.put("sync_id","another-event").put("owner_user_id","account-from-file").put("synced",0)
        repeat(2) { manager.restoreBackup(ByteArrayInputStream(root.toString().toByteArray())) }
        assertEquals(2,manager.listeningEvents().size)
        assertEquals(1,manager.listeningEvents().count { it.syncId == "another-event" })
        assertTrue(manager.pendingListeningEvents("account-from-file").isEmpty())
        db.close()
    }

    @Test fun selectedDeviceCleanupPreservesTracksAndUnselectedChoices() {
        val db = MusicLibraryDatabase.getInstance(context)
        val item = track("content://music/selective")
        val manager = MusicLibraryManager(context)
        db.upsert(item)
        db.setFavorite(item.id, true)
        val playlist = manager.createPlaylist("Keep", listOf(item.id))
        manager.saveClapMoodProfile(item, mapOf("focus" to 0.8f), floatArrayOf(1f, 0f))
        assertNotNull(manager.clapAudioEmbedding(item))
        manager.eraseDeviceChoices(setOf(PrivacyCategory.ANALYSIS))
        assertNull(manager.clapAudioEmbedding(item))
        assertTrue(manager.isFavorite(item.id))
        assertTrue(manager.playlists().any { it.id == playlist })
        manager.eraseDeviceChoices(setOf(PrivacyCategory.PLAYLISTS, PrivacyCategory.FAVORITES))
        assertFalse(manager.isFavorite(item.id))
        assertFalse(manager.playlists().any { it.id == playlist })
        assertEquals(item.uri, db.findById(item.id)?.uri)
        db.close()
    }
}
