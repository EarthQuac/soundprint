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
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[35])
class SoundprintRediscoveryEngineTest {
    private lateinit var context:Context
    private lateinit var manager:MusicLibraryManager

    @Before fun setUp() {
        context = RuntimeEnvironment.getApplication()
        context.deleteDatabase("soundprint_library_management.db")
        context.deleteDatabase("soundprint_music_library.db")
        context.getSharedPreferences("soundprint_listening_preferences",Context.MODE_PRIVATE)
            .edit().clear().commit()
        manager = MusicLibraryManager(context)
    }

    @After fun tearDown() {
        context.deleteDatabase("soundprint_library_management.db")
        context.deleteDatabase("soundprint_music_library.db")
    }

    private fun track(
        title:String,
        addedAt:Long = 1L,
        lastPlayedAt:Long? = null,
        available:Boolean = true
    ) = MusicTrack(
        id=UUID.randomUUID().toString(),
        uri="content://rediscovery/${UUID.randomUUID()}",
        title=title,
        artist="Test artist",
        album="Test album",
        albumArtist="Test artist",
        genre="Test",
        durationMs=100_000L,
        trackNumber=1,
        year=2026,
        mimeType="audio/mpeg",
        sizeBytes=100L,
        modifiedAt=addedAt,
        folder="Music",
        artworkUri=null,
        addedAt=addedAt,
        isFavorite=false,
        playCount=if(lastPlayedAt == null) 0 else 1,
        lastPlayedAt=lastPlayedAt,
        isAvailable=available
    )

    private fun saveTracks(tracks:List<MusicTrack>) {
        MusicLibraryDatabase(context).apply {
            tracks.forEach { upsert(it) }
            close()
        }
    }

    @Test fun rediscoveryPreferenceDefaultsOnAndCanBeDisabledPersistently() {
        assertTrue(SoundprintListeningPreferences.rediscoveryEnabled(context))
        SoundprintListeningPreferences.preferences(context).edit()
            .putBoolean(SoundprintListeningPreferences.KEY_REDISCOVERY_ENABLED, false)
            .commit()
        assertFalse(SoundprintListeningPreferences.rediscoveryEnabled(context))
    }

    @Test fun debugPreviewIncludesRecentlyPlayedTracksWithoutWaitingNinetyDays() {
        val now = 200L * 24L * 60L * 60L * 1000L
        val tracks = (1..12).map { track("Song $it", lastPlayedAt = now - 1_000L) }
        val candidates = SoundprintRediscoveryEngine.candidates(tracks, emptyMap(), now, previewMode=true)
        assertEquals(12,candidates.size)
    }

    @Test fun productionCandidatesIncludeNeverPlayedAndTracksOlderThanNinetyDays() {
        val now = 200L * 24L * 60L * 60L * 1000L
        val tracks = listOf(
            track("Never played"),
            track("Old",lastPlayedAt=now - 100L * 24L * 60L * 60L * 1000L),
            track("Recent",lastPlayedAt=now - 2L * 24L * 60L * 60L * 1000L),
            track("Unavailable",available=false)
        )
        val candidates = SoundprintRediscoveryEngine.candidates(tracks,emptyMap(),now,previewMode=false)
        assertEquals(listOf("Never played","Old"),candidates.map { it.title })
    }

    @Test fun rediscoveryRequiresNinetyDaysInLibraryAndUsesTheNewestPlay() {
        val day = 86_400_000L
        val now = 200 * day
        val cutoff = now - 90 * day
        val boundary = track("Boundary", addedAt = cutoff)
        val recentImport = track("New", addedAt = cutoff + 1)
        val recentPlay = track("Played", lastPlayedAt = cutoff + 1)
        val recentStats = track("Stats", lastPlayedAt = cutoff)
        val stats = mapOf(
            recentPlay.id to LibraryListeningStats(recentPlay.id, 1, 0, cutoff, 0L),
            recentStats.id to LibraryListeningStats(recentStats.id, 1, 0, cutoff + 1, 0L)
        )
        val tracks = listOf(boundary, recentImport, recentPlay, recentStats, boundary)
        assertEquals(listOf(boundary), SoundprintRediscoveryEngine.candidates(tracks, stats, now, false))
        assertEquals(4, SoundprintRediscoveryEngine.candidates(tracks, stats, now, true).size)
    }

    @Test fun completionRequiresFortyPercentAndAtLeastFourDistinctSongs() {
        assertEquals(4,SoundprintRediscoveryEngine.completionTarget(10))
        assertEquals(10,SoundprintRediscoveryEngine.completionTarget(23))
        assertEquals(40_000L,SoundprintRediscoveryEngine.meaningfulListenThreshold(100_000L))
        assertEquals(90_000L,SoundprintRediscoveryEngine.meaningfulListenThreshold(300_000L))
    }

    @Test fun dismissIsStoredLocallyAndCanBeShownAgainOnTheFollowingDay() {
        val tracks = (1..10).map { track("Song $it",addedAt=it.toLong()) }
        saveTracks(tracks)
        val session = manager.getOrCreateRediscoverySession(tracks.map { it.id },listOf("Hype","Sad"),true,1_000L)!!
        assertTrue(manager.markRediscoveryShown(session.id,1_000L,previewMode=true))
        manager.dismissRediscovery(session.id,1_000L)
        assertFalse(manager.markRediscoveryShown(session.id,2_000L,previewMode=true))
        val nextDay = 24L * 60L * 60L * 1000L + 1_000L
        assertTrue(manager.markRediscoveryShown(session.id,nextDay,previewMode=true))
        assertEquals(listOf("Hype","Sad"),manager.rediscoverySession(session.id)?.moodLabels)
    }


    @Test fun productionMixExpiresAfterItsFirstShownDayEvenIfItWasCreatedInPreviewMode() {
        val tracks = (1..10).map { track("Song $it",addedAt=it.toLong()) }
        saveTracks(tracks)
        val firstDay = 200L * 24L * 60L * 60L * 1000L
        // Simulate a session left in the database by the temporary forced-preview build.
        val previewSession = manager.getOrCreateRediscoverySession(
            tracks.map { it.id },emptyList(),previewMode=true,now=firstDay
        )!!
        assertTrue(manager.markRediscoveryShown(previewSession.id,firstDay,previewMode=true))
        manager.startRediscovery(previewSession.id,firstDay + 1_000L)

        val nextDay = firstDay + 24L * 60L * 60L * 1000L
        assertFalse(manager.markRediscoveryShown(previewSession.id,nextDay,previewMode=false))
        val nextSession = manager.getOrCreateRediscoverySession(
            tracks.map { it.id },emptyList(),previewMode=false,now=nextDay
        )!!
        assertNotEquals(previewSession.id,nextSession.id)
        assertNull(nextSession.shownAt)
    }

    @Test fun meaningfulListeningCompletesSessionButSkipsDoNotCount() {
        val tracks = (1..10).map { track("Song $it",addedAt=it.toLong()) }
        saveTracks(tracks)
        val session = manager.getOrCreateRediscoverySession(tracks.map { it.id },emptyList(),true,10_000L)!!
        manager.startRediscovery(session.id,11_000L)
        SoundprintListeningPreferences.preferences(context).edit()
            .putBoolean(SoundprintListeningPreferences.KEY_HISTORY_ENABLED, true).commit()
        manager.recordSkip(tracks.first().id,0L,tracks.first().durationMs)
        assertNull(manager.rediscoverySession(session.id)?.completedAt)
        tracks.take(3).forEach { manager.recordListeningTime(it.id,40_000L,it.durationMs) }
        assertNull(manager.rediscoverySession(session.id)?.completedAt)
        manager.recordListeningTime(tracks[3].id,40_000L,tracks[3].durationMs)
        assertNotNull(manager.rediscoverySession(session.id)?.completedAt)
    }
}
