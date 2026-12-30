package digital.anchorstudio.soundprint

import android.content.Context
import org.junit.After
import android.net.Uri
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PlaybackEngineTest {
    @Test fun activeItemNeverDisplaysIdleTitleWhileArtworkOrTagsLoad() {
        assertEquals("Song", playbackTitle(true, null, "Song", null))
        assertEquals("Edited", playbackTitle(true, "Edited", "Song", "Session"))
        assertEquals("Session", playbackTitle(true, " ", null, "Session"))
        assertEquals("Unknown title", playbackTitle(true, null, "", null))
        assertEquals("Nothing playing", playbackTitle(false, "Old", "Old", "Old"))
    }

    private lateinit var context: Context

    @Before fun setUp() {
        context = org.robolectric.RuntimeEnvironment.getApplication()
        MusicLibraryDatabase.getInstance(context).clearLibrary()
        context.deleteDatabase("soundprint_library_management.db")
        context.getSharedPreferences("soundprint_playback_queue", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @After fun tearDown() {
        MusicLibraryDatabase.getInstance(context).clearLibrary()
        context.deleteDatabase("soundprint_library_management.db")
        context.getSharedPreferences("soundprint_playback_queue", Context.MODE_PRIVATE).edit().clear().commit()
    }

    private fun track(uri: String) = MusicTrack(
        id = UUID.nameUUIDFromBytes(uri.toByteArray()).toString(),
        uri = uri, title = "Track title", artist = "Track artist", album = "Album",
        albumArtist = "Track artist", genre = "Electronic", durationMs = 180_000L,
        trackNumber = 1, year = 2025, mimeType = "audio/mpeg", sizeBytes = 1024L,
        modifiedAt = 100L, folder = "Music", artworkUri = null, addedAt = 100L,
        isFavorite = false, playCount = 0, lastPlayedAt = null, contentHash = "hash"
    )

    @Test fun shuffleRestoresOnlyAfterAnExplicitUserChoiceAndDefaultsOff() {
        assertFalse(PlaybackQueueSnapshot().shuffleEnabled)
        assertFalse(shouldRestoreSavedShuffle(savedShuffleEnabled = true, explicitlyEnabled = false))
        assertTrue(shouldRestoreSavedShuffle(savedShuffleEnabled = true, explicitlyEnabled = true))
        assertFalse(shouldRestoreSavedShuffle(savedShuffleEnabled = false, explicitlyEnabled = true))
        assertTrue(shouldRestoreSavedShuffle(savedShuffleEnabled = true, explicitlyEnabled = false, savedMoodShuffle = true))
        assertFalse(shouldRestoreSavedShuffle(savedShuffleEnabled = false, explicitlyEnabled = false, savedMoodShuffle = true))
    }

    @Test fun playlistPresetsCannotEnableShuffleWithoutAnExplicitShuffleAction() {
        assertFalse(shouldEnablePlaybackShuffle(explicitShuffle = false, savedMoodShuffle = false))
        assertTrue(shouldEnablePlaybackShuffle(explicitShuffle = true, savedMoodShuffle = false))
        assertTrue(shouldEnablePlaybackShuffle(explicitShuffle = false, savedMoodShuffle = true))
    }

    @Test fun explicitQueueReplacementOverridesTheGlobalAppendPreference() {
        assertFalse(shouldAppendToExistingQueue(true, preferenceAppend = true, currentQueueCount = 12))
        assertFalse(shouldAppendToExistingQueue(true, preferenceAppend = false, currentQueueCount = 12))
        assertTrue(shouldAppendToExistingQueue(false, preferenceAppend = true, currentQueueCount = 12))
        assertFalse(shouldAppendToExistingQueue(null, preferenceAppend = false, currentQueueCount = 12))
        assertTrue(shouldAppendToExistingQueue(null, preferenceAppend = true, currentQueueCount = 12))
        assertFalse(shouldAppendToExistingQueue(false, preferenceAppend = true, currentQueueCount = 0))
    }

    @Test fun explicitShuffleStartAvoidsRepeatingThePreviousShuffleStart() {
        val ids = listOf("track-a", "track-b", "track-c", "track-d")
        repeat(100) {
            val next = chooseShuffleStartIndex(ids, previousStartTrackId = "track-a", random = java.util.Random(it.toLong()))
            assertTrue(next in ids.indices)
            assertTrue(ids[next] != "track-a")
        }
    }

    @Test fun explicitShuffleStartAvoidsBothPreviousStartAndCurrentlyPlayingTrackWhenPossible() {
        val ids = listOf("track-a", "track-b", "track-c")
        repeat(100) {
            val next = chooseShuffleStartIndex(
                ids,
                previousStartTrackId = "track-a",
                currentlyPlayingTrackId = "track-b",
                random = java.util.Random(it.toLong())
            )
            assertTrue(next in ids.indices)
            assertTrue(ids[next] == "track-c")
        }
    }

    @Test fun explicitShuffleStartWorksWithOneTrackAndEmptyLists() {
        assertEquals(-1, chooseShuffleStartIndex(emptyList(), null))
        assertEquals(0, chooseShuffleStartIndex(listOf("only"), "only", random = java.util.Random(1L)))
    }

    @androidx.media3.common.util.UnstableApi
    @Test fun gaplessPreloadsOnlyForEntitledContinuousPlayback() {
        for (pro in listOf(false, true)) for (enabled in listOf(false, true)) {
            for (stop in listOf(false, true)) for (fade in listOf(0, 4)) {
                val config = gaplessPreloadConfiguration(pro, enabled, stop, fade)
                val expected = if (pro && enabled && !stop && fade == 0) 5_000_000L else androidx.media3.common.C.TIME_UNSET
                assertEquals(expected, config.targetPreloadDurationUs)
            }
        }
    }

    @Test fun continuousPlaybackNeverPausesAtEndWhenStopAfterCurrentIsOff() {
        assertFalse(shouldPauseAtEndOfMediaItems(proEntitled = true, stopAfterCurrent = false))
        assertFalse(shouldPauseAtEndOfMediaItems(proEntitled = false, stopAfterCurrent = false))
    }

    @Test fun stopAfterCurrentPausesOnlyForEntitledUsersWhenEnabled() {
        assertTrue(shouldPauseAtEndOfMediaItems(proEntitled = true, stopAfterCurrent = true))
        assertFalse(shouldPauseAtEndOfMediaItems(proEntitled = false, stopAfterCurrent = true))
    }

    @Test fun queueSnapshotRoundTripsOrderDuplicatesResumePositionAndModes() {
        val store = PlaybackQueueStore(context)
        val expected = PlaybackQueueSnapshot(
            queueIds = listOf("track-a", "track-b", "track-a", "track-c"),
            currentIndex = 2,
            positionMs = 48_321L,
            shuffleEnabled = true,
            repeatMode = SoundprintRepeatMode.ONE,
            shuffleIndices = listOf(2, 0, 3, 1),
            wasPlaying = true
        )

        store.write(expected)

        val restored = store.read()
        assertEquals(expected.queueIds, restored.queueIds)
        assertEquals(expected.currentIndex, restored.currentIndex)
        assertEquals(expected.positionMs, restored.positionMs)
        assertEquals(expected.shuffleEnabled, restored.shuffleEnabled)
        assertEquals(expected.repeatMode, restored.repeatMode)
        assertEquals(expected.shuffleIndices, restored.shuffleIndices)
        assertEquals(expected.wasPlaying, restored.wasPlaying)
        assertEquals(expected.shuffleContextKey, restored.shuffleContextKey)
        assertTrue(restored.savedAtMs > 0L)
    }

    @Test fun discoverShuffleContextPersistsAndClearsWithQueue() {
        val store = PlaybackQueueStore(context)
        store.setShuffleContextKey("discover_shuffle_focus")
        store.write(PlaybackQueueSnapshot(queueIds = listOf("a", "b"), currentIndex = 0, shuffleEnabled = true, shuffleContextKey = store.shuffleContextKey()))
        assertEquals("discover_shuffle_focus", store.read().shuffleContextKey)
        assertEquals("discover_shuffle_focus", store.shuffleContextKey())
        store.clear()
        assertNull(store.shuffleContextKey())
        assertEquals(PlaybackQueueSnapshot(), store.read())
    }

    @Test fun resumePromptMatchesCadenceThirtyMinuteThreshold() {
        val now = 2_000_000L
        assertFalse(shouldOfferResumePrompt(now - 30L * 60L * 1000L, now, 30_000L, true))
        assertTrue(shouldOfferResumePrompt(now - 30L * 60L * 1000L - 1L, now, 30_000L, true))
        assertFalse(shouldOfferResumePrompt(now - 60L * 60L * 1000L, now, 30_000L, false))
        assertFalse(shouldOfferResumePrompt(now - 60L * 60L * 1000L, now, 0L, true))
    }

    @Test fun resumePromptSnapshotCanBeReadAndDismissedSeparately() {
        val store = PlaybackQueueStore(context)
        val prompt = PlaybackResumePrompt("track-1", "Title", "Artist", 42_000L)

        store.writePendingResumePrompt(prompt)

        assertEquals(prompt, store.pendingResumePrompt())
        store.clearPendingResumePrompt()
        assertNull(store.pendingResumePrompt())
    }

    @Test fun newPlaybackBeforeTheLibraryOpensRetiresTheOldPromptEvenAfterPause() {
        val service = PlaybackQueueStore(context)
        val ui = PlaybackQueueStore(context)
        val prompt = PlaybackResumePrompt("old", "Old song", "Artist", 42_000L)
        service.writePendingResumePrompt(prompt)
        val next = PlaybackQueueSnapshot(listOf("new"), 0, 0L, wasPlaying = true)

        service.write(next)
        service.write(next.copy(wasPlaying = false, positionMs = 5_000L))

        assertNull(ui.pendingResumePrompt())
        assertEquals(listOf("new"), ui.read().queueIds)
    }

    @Test fun onlyTheUntouchedPausedRestoreKeepsItsPrompt() {
        val store = PlaybackQueueStore(context)
        val prompt = PlaybackResumePrompt("old", "Old song", "Artist", 42_000L)
        val paused = PlaybackQueueSnapshot(listOf("old", "new"), 0, prompt.positionMs)
        store.writePendingResumePrompt(prompt)
        store.write(paused)
        assertEquals(prompt, store.pendingResumePrompt())

        for (changed in listOf(
            paused.copy(wasPlaying = true),
            paused.copy(currentIndex = 1),
            paused.copy(positionMs = 0L),
            paused.copy(positionMs = 51_000L)
        )) {
            store.writePendingResumePrompt(prompt)
            store.write(changed)
            assertNull(store.pendingResumePrompt())
        }
    }

    @Test fun resumeActionsRequireTheSamePausedSongAtItsSavedPosition() {
        val prompt = PlaybackResumePrompt("old", "Old song", "Artist", 42_000L)
        assertTrue(prompt.matches("old", 42_000L, playRequested = false))
        assertFalse(prompt.matches("old", 42_000L, playRequested = true))
        assertFalse(prompt.matches("new", 42_000L, playRequested = false))
        assertFalse(prompt.matches("old", 0L, playRequested = false))
        assertFalse(prompt.matches(null, 42_000L, playRequested = false))
    }

    @Test fun clearingQueueAlsoClearsPendingResumePrompt() {
        val store = PlaybackQueueStore(context)
        store.write(PlaybackQueueSnapshot(listOf("track-a"), 0, 12_000L))
        store.writePendingResumePrompt(PlaybackResumePrompt("track-a", "Title", "Artist", 12_000L))

        store.clear()

        assertNull(store.pendingResumePrompt())
    }

    @Test fun clearingQueueSnapshotRemovesOldResumeState() {
        val store = PlaybackQueueStore(context)
        store.write(PlaybackQueueSnapshot(listOf("track-a"), 0, 12_000L, true, SoundprintRepeatMode.ALL))

        store.clear()

        assertEquals(PlaybackQueueSnapshot(), store.read())
    }

    @Test fun repeatModeAndShuffleStateArePersistedIndependently() {
        val store = PlaybackQueueStore(context)
        store.write(PlaybackQueueSnapshot(listOf("a", "b"), 1, 0L, false, SoundprintRepeatMode.OFF, shuffleIndices = listOf(1, 0)))
        assertFalse(store.read().shuffleEnabled)
        assertEquals(SoundprintRepeatMode.OFF, store.read().repeatMode)
        assertEquals(listOf(1, 0), store.read().shuffleIndices)

        store.write(store.read().copy(shuffleEnabled = true, repeatMode = SoundprintRepeatMode.ALL))

        assertTrue(store.read().shuffleEnabled)
        assertEquals(SoundprintRepeatMode.ALL, store.read().repeatMode)
        assertEquals(listOf(1, 0), store.read().shuffleIndices)
    }

    @Test fun mediaItemKeepsTheLocalContentUriAndSoundprintMetadata() {
        val song = track("content://music/provider/song-1")

        val item = song.toSoundprintMediaItem()

        assertEquals(song.id, item.mediaId)
        assertEquals(song.uri, item.localConfiguration?.uri.toString())
        assertEquals(song.title, item.mediaMetadata.title.toString())
        assertEquals(song.artist, item.mediaMetadata.artist.toString())
        assertEquals(song.album, item.mediaMetadata.albumTitle.toString())
    }

    @Test fun catalogueArtworkStaysHiddenFromFreeMediaSession() {
        val catalogueUri = "android.resource://com.anchorstudios.soundprint/drawable/art_01"
        assertFalse(canPublishCatalogueArtwork(catalogueUri, false))
        assertTrue(canPublishCatalogueArtwork(catalogueUri, true))
        assertTrue(canPublishCatalogueArtwork("/data/embedded-cover.jpg", false))
        assertTrue(canPublishCatalogueArtwork(null, false))
    }

    @Test fun mediaItemPublishesCompressedFrontCoverBytesForSystemMediaControls() {
        val artworkUri = "content://soundprint/artwork/cover"
        val artworkBytes = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0x01, 0x02, 0x03)
        val song = track("content://music/provider/with-artwork").copy(artworkUri = artworkUri)

        val item = song.toSoundprintMediaItem(artworkBytes)

        assertEquals(Uri.parse(artworkUri), item.mediaMetadata.artworkUri)
        assertArrayEquals(artworkBytes, item.mediaMetadata.artworkData)
    }

    @Test fun playbackEventsFeedPlaySkipAndListeningStatistics() {
        val song = track("content://music/provider/stats")
        // The production manager and repository share the process-wide database instance.
        MusicLibraryDatabase.getInstance(context).upsert(song)
        val manager = MusicLibraryManager(context)

        SoundprintListeningPreferences.preferences(context).edit()
            .putBoolean(SoundprintListeningPreferences.KEY_HISTORY_ENABLED, true).commit()
        manager.recordPlay(song.id, 0L, song.durationMs)
        manager.recordSkip(song.id, 22_000L, song.durationMs)
        manager.recordListeningTime(song.id, 12_500L, song.durationMs)

        val stats = manager.listeningStats()[song.id]
        assertNotNull(stats)
        assertEquals(1, stats!!.plays)
        assertEquals(1, stats.skips)
        assertEquals(12_500L, stats.totalListenedMs)
    }
}
