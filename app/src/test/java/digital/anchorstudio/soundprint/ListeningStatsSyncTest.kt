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
class ListeningStatsSyncTest {
    private lateinit var context:Context
    private lateinit var manager:MusicLibraryManager
    private lateinit var track:MusicTrack
    @Before fun setUp() {
        context=RuntimeEnvironment.getApplication()
        context.deleteDatabase("soundprint_library_management.db")
        context.deleteDatabase("soundprint_music_library.db")
        context.getSharedPreferences("soundprint_account_security",Context.MODE_PRIVATE).edit().clear().commit()
        SoundprintListeningPreferences.preferences(context).edit().clear().commit()
        manager=MusicLibraryManager(context)
        track=MusicTrack(
            id=UUID.randomUUID().toString(),uri="content://music/sync-test",title="Sync test",artist="Anchor",
            album="Tests",albumArtist="Anchor",genre="Test",durationMs=120_000L,trackNumber=1,year=2026,
            mimeType="audio/mpeg",sizeBytes=100L,modifiedAt=1L,folder="Music",artworkUri=null,addedAt=1L,
            isFavorite=false,playCount=0,lastPlayedAt=null,contentHash="sync-test"
        )
        MusicLibraryDatabase(context).apply { upsert(track); close() }
    }
    @After fun tearDown() {
        context.getSharedPreferences("soundprint_account_security",Context.MODE_PRIVATE).edit().clear().commit()
        SoundprintListeningPreferences.preferences(context).edit().clear().commit()
        context.deleteDatabase("soundprint_library_management.db")
        context.deleteDatabase("soundprint_music_library.db")
    }
    @Test fun signingInAndDismissingThePromptCannotStartRecordingOrSync() {
        ListeningStatsSync.persistActiveAccount(context, "account-a")
        val options = SoundprintListeningPreferences
        assertTrue(options.shouldOfferListeningOptions(context))
        options.dismissListeningOptions(context)
        assertFalse(options.shouldOfferListeningOptions(context))
        assertFalse(options.historyEnabled(context))
        assertFalse(options.cloudSyncEnabled(context))
        assertFalse(options.routineLearningEnabled(context))
        manager.recordPlay(track.id, 0L, track.durationMs)
        manager.recordSkip(track.id, 100L, track.durationMs)
        manager.recordListeningTime(track.id, 15_000L, track.durationMs)
        assertTrue(manager.listeningEvents().isEmpty())
        assertTrue(manager.pendingListeningEvents("account-a").isEmpty())
    }

    @Test fun optInsAreIndependentAndSavedChoicesSurviveDismissal() {
        val options = SoundprintListeningPreferences
        val prefs = options.preferences(context)
        assertTrue(prefs.edit().putBoolean(options.KEY_HISTORY_ENABLED, true).commit())
        assertFalse(options.cloudSyncEnabled(context))
        assertFalse(options.canLearnRoutines(context))
        assertTrue(prefs.edit().putBoolean(options.KEY_ROUTINE_LEARNING_ENABLED, true).commit())
        assertTrue(options.canLearnRoutines(context))
        assertFalse(options.cloudSyncEnabled(context))
        assertTrue(prefs.edit().putBoolean(options.KEY_CLOUD_SYNC_ENABLED, true).commit())
        assertFalse(options.shouldOfferListeningOptions(context))
        options.dismissListeningOptions(context)
        assertTrue(options.historyEnabled(context))
        assertTrue(options.cloudSyncEnabled(context))
        assertTrue(options.routineLearningEnabled(context))
        assertTrue(prefs.edit().putBoolean(options.KEY_CLOUD_SYNC_ENABLED, false).commit())
        assertFalse(options.cloudSyncEnabled(context))
    }

    private fun enableHistory() {
        SoundprintListeningPreferences.preferences(context).edit()
            .putBoolean(SoundprintListeningPreferences.KEY_HISTORY_ENABLED, true).commit()
    }

    @Test fun offlineEventsStayLocalWithoutAnAccountOwner() {
        enableHistory()
        manager.recordPlay(track.id,0L,track.durationMs)
        manager.recordListeningTime(track.id,15_000L,track.durationMs)
        val events=manager.listeningEvents()
        assertEquals(2,events.size)
        assertTrue(events.all { it.ownerUserId==null && it.synced })
        assertTrue(manager.pendingListeningEvents("account-a").isEmpty())
    }
    @Test fun signedInEventsAreDurablyQueuedForUpload() {
        enableHistory()
        ListeningStatsSync.persistActiveAccount(context, "account-a")
        manager.recordPlay(track.id,0L,track.durationMs)
        manager.recordListeningTime(track.id,15_000L,track.durationMs)
        val pending=manager.pendingListeningEvents("account-a")
        assertEquals(2,pending.size)
        assertTrue(pending.all { !it.synced && it.syncId!=null })
        assertEquals(2,pending.map { it.syncId }.distinct().size)
    }
    @Test fun accountSwitchNeverReassignsQueuedEventsToTheNextUser() {
        enableHistory()
        ListeningStatsSync.persistActiveAccount(context, "account-a")
        manager.recordPlay(track.id, 0L, track.durationMs)
        ListeningStatsSync.persistActiveAccount(context, "account-b")
        manager.recordListeningTime(track.id, 15_000L, track.durationMs)

        val accountA = manager.pendingListeningEvents("account-a")
        val accountB = manager.pendingListeningEvents("account-b")
        assertEquals(1, accountA.size)
        assertEquals("account-a", accountA.single().ownerUserId)
        assertEquals(1, accountB.size)
        assertEquals("account-b", accountB.single().ownerUserId)
    }

    @Test fun signingOutStopsNewEventsFromBeingAssignedToThePreviousAccount() {
        enableHistory()
        ListeningStatsSync.persistActiveAccount(context, "account-a")
        manager.recordPlay(track.id, 0L, track.durationMs)
        ListeningStatsSync.persistActiveAccount(context, null)
        manager.recordListeningTime(track.id, 15_000L, track.durationMs)

        assertEquals(1, manager.pendingListeningEvents("account-a").size)
        val offlineEvent = manager.listeningEvents().first { it.type == HistoryEventType.LISTEN }
        assertNull(offlineEvent.ownerUserId)
        assertTrue(offlineEvent.synced)
    }

    @Test fun cloudMergeIsIdempotent() {
        val event=LibraryHistoryEvent(0L,track.id,HistoryEventType.LISTEN,100L,12_000L,track.durationMs,"stable-id","account-a",true)
        manager.mergeRemoteListeningEvent(event)
        manager.mergeRemoteListeningEvent(event)
        assertEquals(1,manager.listeningEvents().size)
        assertEquals("stable-id",manager.listeningEvents().single().syncId)
        assertTrue(manager.pendingListeningEvents("account-a").isEmpty())
    }
    @Test fun resetQueuesRemoteDeletionForTheCurrentAccount() {
        enableHistory()
        ListeningStatsSync.persistActiveAccount(context, "account-a")
        manager.recordPlay(track.id,0L,track.durationMs)
        manager.clearListeningHistory()
        assertTrue(context.getSharedPreferences("soundprint_account_security",Context.MODE_PRIVATE)
            .getBoolean("listening_stats_clear_cloud_account-a",false))
        assertTrue(manager.listeningEvents().isEmpty())
    }

    @Test fun resetAndUndoInvalidateInFlightResultsWithoutClearingAnotherOwner() {
        val prefs = context.getSharedPreferences("soundprint_account_security", Context.MODE_PRIVATE)
        ListeningStatsSync.requestReset(context, "account-b")
        val before = ListeningStatsSync.generation
        ListeningStatsSync.requestReset(context, "account-a")
        val during = ListeningStatsSync.generation
        assertNotEquals(before, during)
        assertTrue(prefs.getBoolean("listening_stats_clear_cloud_account-a", false))
        ListeningStatsSync.undoReset(context, "account-a")
        assertNotEquals(during, ListeningStatsSync.generation)
        assertFalse(prefs.contains("listening_stats_clear_cloud_account-a"))
        assertTrue(prefs.getBoolean("listening_stats_clear_cloud_account-b", false))
    }

    @Test fun routineLearningUsesAllEligibleSamplesAcrossPagesAndTimeTies() {
        val day = 86_400_000L
        val now = 20_100L * day
        val learner = RoutineObservationAccumulator(now, "account-a", zone = java.util.TimeZone.getTimeZone("UTC"))
        fun event(index: Int, time: Long, listened: Long = 3L) = LibraryHistoryEvent(
            0L, track.id, HistoryEventType.LISTEN, time, listened, track.durationMs, "event-$index", "account-a", true
        )
        manager.mergeRemoteListeningEvents(listOf(
            event(-1, learner.since - 1L, 40_000L),
            event(-2, learner.since, 30_000L),
            event(-3, now + 1L, 40_000L),
            event(-4, now - 2L * day, 40_000L).copy(type = HistoryEventType.SKIP)
        ))
        // The first qualifying session falls outside the former 10,000-event cutoff.
        // No individual 100-row page is sufficient to qualify the second session.
        for (batch in 0..100) {
            manager.mergeRemoteListeningEvents(List(100) { event(batch * 100 + it, now - day) })
        }
        var cursor: LibraryHistoryEvent? = null
        var count = 0
        while (true) {
            val page = manager.routineListeningPage(listOf(track.id), learner.since, now, cursor)
            if (page.isEmpty()) break
            assertTrue(page.size <= 100)
            page.forEach { row ->
                assertTrue(row.id > (cursor?.id ?: 0L))
                learner.accept(row, "focus")
                cursor = row
            }
            count += page.size
            assertTrue(count <= 10_101)
        }
        assertEquals(10_101, count)
        assertEquals(listOf(20_072, 20_099), learner.result().map { it.day })
        assertEquals(listOf(1, 1), learner.result().map { it.sessions })
    }

    @Test fun rankingIncludesLatePagesAndUsesExistingFortySongLimit() {
        val ranking = RecommendationRanking()
        for (i in 1..1_500) {
            ranking.offer(track.copy(id = "track-$i"), i.toFloat() / 1500f)
        }
        ranking.offer(track, Float.NaN)
        assertEquals((1500 downTo 1461).map { "track-$it" }, ranking.ranked().map { it.first.id })
    }
}
