package digital.anchorstudio.soundprint

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SoundprintTimeAwareIntelligenceTest {
    @Test fun timeBasedIntelligenceUsesDistinctLocalDaypartsWithoutAssumingExercise() {
        assertEquals(listOf("energize", "hype", "feel_good", "peaceful", "focus"), timeBasedVibeIds(7))
        assertTrue(timeBasedVibeIds(13).contains("studying"))
        assertTrue(timeBasedVibeIds(18).contains("after_work"))
        assertTrue(timeBasedVibeIds(23).contains("sleep"))
    }

    @Test fun strongestEligibleMoodWinsFirstThenAllCandidatesGetATurn() {
        val ranked = listOf("feel_good", "focus", "peaceful")
        var recent = emptyList<String>()
        val picks = List(6) {
            val pick = requireNotNull(leastRecentMixChoice(ranked, recent))
            recent = listOf(pick) + recent
            pick
        }
        assertEquals(ranked + ranked, picks)
        assertEquals("focus", leastRecentMixChoice(listOf("focus"), recent))
        assertTrue(leastRecentMixChoice(emptyList(), recent) == null)
    }

    @Test fun wordingRotatesEvenWithJustOneEligibleMoodOrAnEstablishedRoutine() {
        for (hour in listOf(7, 12, 18, 23)) {
            for (id in timeBasedVibeIds(hour)) {
                val reasons = mutableListOf<String>()
                repeat(6) {
                    reasons.add(0, mixNotificationReason(id, hour, null, reasons))
                }
                assertEquals(6, reasons.distinct().size)
                assertEquals(reasons.last(), mixNotificationReason(id, hour, null, reasons))
            }
        }
        val routine = mutableListOf<String>()
        repeat(5) {
            routine.add(0, mixNotificationReason("work_out", 6, "workout music", routine))
        }
        assertEquals(5, routine.distinct().size)
        assertTrue(routine.all { "workout music" in it })
    }

    @Test fun workoutAndMorningRunAreNeverClockOnlySuggestions() {
        val clockOnlyIds = (0..23).flatMap(::timeBasedVibeIds).toSet()
        assertFalse("work_out" in clockOnlyIds)
        assertFalse("morning_run" in clockOnlyIds)
    }

    @Test fun everyTimeBasedCandidateIsARealCuratedMoodOrMoment() {
        val ids = (0..23).flatMap(::timeBasedVibeIds).distinct()
        assertTrue(ids.isNotEmpty())
        assertTrue(ids.all { id -> SoundprintMood.entries.any { it.id == id } })
    }

    @Test fun routineEvidenceRejectsImpossibleOrInvalidShares() {
        assertFalse(hasStrongRoutineEvidence(4, 3, 0.5f))
        assertFalse(hasStrongRoutineEvidence(4, 8, Float.NaN))
        assertFalse(hasStrongRoutineEvidence(4, 8, 1.1f))
    }

    @Test fun noMatchEvaluationsAreThrottledButLibraryScansForceRefresh() {
        assertTrue(shouldRunIntelligenceEvaluation(0L, 100L, false))
        assertTrue(shouldRunIntelligenceEvaluation(1_000L, 1_000L + 2L * 60 * 60 * 1000, false))
        assertFalse(shouldRunIntelligenceEvaluation(1_000L, 1_000L + 9L * 60 * 1000, false))
        assertTrue(shouldRunIntelligenceEvaluation(1_000L, 1_000L + 10L * 60 * 1000, false))
        assertTrue(shouldRunIntelligenceEvaluation(1_000L, 1_001L, true))
    }

    @Test fun learnedRoutineLeadTimeUsesTheConfiguredMinutesAndHandlesMidnight() {
        val calendar = java.util.Calendar.getInstance().apply {
            set(2026, java.util.Calendar.DECEMBER, 18, 6, 50, 0)
            set(java.util.Calendar.MILLISECOND, 0)
        }
        val now = calendar.timeInMillis
        assertTrue(routineLeadTimeWindowMatches(now, routineMinuteOfDay = 7 * 60, leadMinutes = 10))
        assertFalse(routineLeadTimeWindowMatches(now, routineMinuteOfDay = 7 * 60, leadMinutes = 20))
        calendar.set(java.util.Calendar.HOUR_OF_DAY, 23)
        calendar.set(java.util.Calendar.MINUTE, 50)
        assertTrue(routineLeadTimeWindowMatches(calendar.timeInMillis, routineMinuteOfDay = 5, leadMinutes = 15))
    }

    @Test fun intelligenceNudgesAreThrottledAcrossLocalDaysAndClockChanges() {
        assertTrue(shouldThrottleIntelligenceNudge(1_000L, 2_000L, "2026-12-15", "2026-12-15"))
        assertTrue(shouldThrottleIntelligenceNudge(1_000L, 1_000L + 19L * 60 * 60 * 1000, null, "2026-12-16"))
        assertFalse(shouldThrottleIntelligenceNudge(1_000L, 1_000L + 21L * 60 * 60 * 1000, null, "2026-12-16"))
        assertTrue(shouldThrottleIntelligenceNudge(10_000L, 1_000L, null, "2026-12-16"))
        assertTrue(shouldRunIntelligenceEvaluation(10_000L, 1_000L, false))
    }

    @Test fun privateRecommendationsExpireAndRejectFutureTimestamps() {
        val now = 2_000_000_000_000L
        assertTrue(isPrivateRecommendationFresh(now, now))
        assertTrue(isPrivateRecommendationFresh(now - 29L * 24 * 60 * 60 * 1000, now))
        assertFalse(isPrivateRecommendationFresh(now - 31L * 24 * 60 * 60 * 1000, now))
        assertFalse(isPrivateRecommendationFresh(now + 10L * 60 * 1000, now))
        assertFalse(isPrivateRecommendationFresh(0L, now))
    }

    @Test fun personalRoutineRequiresRepeatedEvidenceAcrossDays() {
        assertFalse(hasStrongRoutineEvidence(distinctDays = 1, plays = 8, share = 0.8f))
        assertFalse(hasStrongRoutineEvidence(distinctDays = 3, plays = 3, share = 0.8f))
        assertFalse(hasStrongRoutineEvidence(distinctDays = 4, plays = 8, share = 0.2f))
        assertTrue(hasStrongRoutineEvidence(distinctDays = 4, plays = 8, share = 0.4f))
    }
}


@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [35])
class SoundprintIntelligenceStoreTest {
    private lateinit var context: android.content.Context

    @org.junit.Before fun resetStore() {
        context = org.robolectric.RuntimeEnvironment.getApplication()
        SoundprintIntelligenceStore.clearAll(context)
        SoundprintListeningPreferences.preferences(context).edit()
            .putBoolean(SoundprintListeningPreferences.KEY_MUSIC_RECOMMENDATIONS_ENABLED, true)
            .putBoolean(SoundprintListeningPreferences.KEY_HISTORY_ENABLED, true)
            .commit()
    }

    @Test fun freeLearningPersistsWithoutNudgesAndRejectsStaleScans() {
        val prefs = SoundprintListeningPreferences.preferences(context)
        prefs.edit().putBoolean(SoundprintListeningPreferences.KEY_ROUTINE_LEARNING_ENABLED, true)
            .putBoolean(SoundprintListeningPreferences.KEY_MUSIC_RECOMMENDATIONS_ENABLED, false)
            .putBoolean(SoundprintListeningPreferences.KEY_RECOMMENDATION_NOTIFICATIONS_ENABLED, false).commit()
        val now = System.currentTimeMillis()
        val local = RoutineObservationAccumulator(now)
        local.accept(LibraryHistoryEvent(1L, "track", HistoryEventType.LISTEN, now, 45_000L, 180_000L), "focus")
        val store = SoundprintRoutineStore
        store.clearAll(context)
        val generation = store.generation
        assertTrue(store.publishLearning(context, generation, null, local, null) != null)
        assertTrue(store.local(context).single().moodId == "focus")
        assertTrue(store.owned(context).isEmpty())
        SoundprintTimeAwareIntelligence.clearPrivateRecommendations(context)
        assertTrue(store.local(context).size == 1)
        assertTrue(store.publishLearning(context, generation, "other-account", local, null) == null)
        prefs.edit().putBoolean(SoundprintListeningPreferences.KEY_HISTORY_ENABLED, false).commit()
        assertTrue(store.publishLearning(context, generation, null, local, null) == null)
        prefs.edit().putBoolean(SoundprintListeningPreferences.KEY_HISTORY_ENABLED, true)
            .putBoolean(SoundprintListeningPreferences.KEY_ROUTINE_LEARNING_ENABLED, false).commit()
        assertTrue(store.publishLearning(context, generation, null, local, null) == null)
        store.clearAll(context)
        prefs.edit().putBoolean(SoundprintListeningPreferences.KEY_ROUTINE_LEARNING_ENABLED, true).commit()
        assertTrue(store.publishLearning(context, generation, null, local, null) == null)
        assertTrue(store.local(context).isEmpty())
    }

    private fun recommendation(source: String) = SoundprintPrivateRecommendation(
        id = java.util.UUID.randomUUID().toString(),
        title = "Focus Mix",
        moodId = "focus",
        trackIds = listOf("track-a", "track-b", "track-c", "track-d"),
        createdAt = System.currentTimeMillis(),
        source = source,
        reason = "A useful mix."
    )

    @Test fun rotationUsesSuccessfulDeliveriesForThisAccountAndRespectsPrivacyAndExpiry() {
        val store = SoundprintIntelligenceStore
        val prefs = store.preferences(context)
        val previous = recommendation("TIME_BASED")
        val routine = recommendation("PERSONAL_ROUTINE").copy(moodId = "work_out")
        val failed = recommendation("TIME_BASED").copy(moodId = "energize")
        for (item in listOf(previous, routine, failed)) assertTrue(store.save(context, item))
        val owner = SoundprintProGate.cachedAccountId
        val now = failed.createdAt + 1000L
        prefs.edit().putString("last_nudge_id", previous.id).commit()
        assertEquals(listOf(previous), store.recentDeliveries(context, owner, now, true))
        prefs.edit().putStringSet(store.DELIVERED_IDS, setOf(previous.id, routine.id))
            .putString("last_nudge_id", routine.id).commit()
        assertEquals(listOf(routine, previous), store.recentDeliveries(context, owner, now, true))
        assertEquals(listOf(previous), store.recentDeliveries(context, owner, now, false))
        assertTrue(store.recentDeliveries(context, "other-account", now, true).isEmpty())
        assertTrue(store.recentDeliveries(context, owner, now + 31L * 86400000, true).isEmpty())
        assertTrue(store.clearPersonalRoutineRecommendations(context))
        assertEquals(setOf(previous.id), prefs.getStringSet(store.DELIVERED_IDS, null))
        store.clearAll(context)
        assertFalse(prefs.contains(store.DELIVERED_IDS))
    }

    @Test fun pendingMixSurvivesReopeningAndStaleDismissalsCannotRemoveItsReplacement() {
        val store = SoundprintIntelligenceStore
        val key = store.PENDING_MIX
        val old = recommendation("TIME_BASED")
        val current = recommendation("TIME_BASED")
        assertTrue(store.save(context, old))
        assertTrue(store.save(context, current))
        store.preferences(context).edit().putString(key, current.id).commit()
        store.dismissPendingMix(context, old.id)
        assertEquals(current.id, store.preferences(context).getString(key, null))
        store.dismissPendingMix(context, current.id)
        assertFalse(store.preferences(context).contains(key))
        store.preferences(context).edit().putString(key, old.id).commit()
        store.clearAll(context)
        assertFalse(store.preferences(context).contains(key))
    }

    @Test fun savingARecommendationIsIdempotentAndCanBeResetAfterPlaylistDeletion() {
        val item = recommendation("TIME_BASED")
        assertTrue(SoundprintIntelligenceStore.save(context, item))
        assertTrue(SoundprintIntelligenceStore.markSaved(context, item.id, "playlist-a"))
        assertEquals("playlist-a", SoundprintIntelligenceStore.savedPlaylistId(context, item.id))
        assertTrue(SoundprintIntelligenceStore.save(context, item))
        assertEquals("playlist-a", SoundprintIntelligenceStore.savedPlaylistId(context, item.id))
        assertFalse(SoundprintIntelligenceStore.markSaved(context, item.id, "playlist-b"))
        assertTrue(SoundprintIntelligenceStore.clearSaved(context, item.id))
        assertTrue(SoundprintIntelligenceStore.savedPlaylistId(context, item.id) == null)
    }

    @Test fun recommendationRetrievalRequiresResolvedProAndHonorsPersonalizationOptOuts() {
        val routine = recommendation("PERSONAL_ROUTINE")
        assertTrue(SoundprintIntelligenceStore.save(context, routine))
        SoundprintListeningPreferences.preferences(context).edit()
            .putBoolean(SoundprintListeningPreferences.KEY_HISTORY_ENABLED, false)
            .commit()
        assertTrue(SoundprintIntelligenceStore.get(context, routine.id) == null)

        val timeBased = recommendation("TIME_BASED")
        assertTrue(SoundprintIntelligenceStore.save(context, timeBased))
        // No authenticated Pro session exists in this test, so retrieval must remain locked.
        assertTrue(SoundprintIntelligenceStore.get(context, timeBased.id) == null)

        SoundprintListeningPreferences.preferences(context).edit()
            .putBoolean(SoundprintListeningPreferences.KEY_MUSIC_RECOMMENDATIONS_ENABLED, false)
            .commit()
        assertTrue(SoundprintIntelligenceStore.get(context, timeBased.id) == null)
    }

    @Test fun notificationIdentityAndOrderedSnapshotSurviveReplacementAndRecreation() {
        val first = recommendation("TIME_BASED").copy(id = "Aa")
        val second = recommendation("TIME_BASED").copy(id = "BB")
        assertEquals(first.id.hashCode(), second.id.hashCode())
        val intent = recommendationIntent(context, first.id)
        assertFalse(intent.filterEquals(recommendationIntent(context, second.id)))
        val id = android.content.Intent(intent).getStringExtra(SoundprintIntelligenceRecommendationActivity.EXTRA_RECOMMENDATION_ID)!!
        assertEquals(id, intent.data?.lastPathSegment)
        assertTrue(SoundprintIntelligenceStore.save(context, first))
        assertTrue(SoundprintIntelligenceStore.save(context, second))
        assertFalse(SoundprintIntelligenceStore.save(context, first.copy(trackIds = first.trackIds.reversed())))
        repeat(20) { assertTrue(SoundprintIntelligenceStore.save(context, recommendation("TIME_BASED"))) }
        // A direct launch can see an unresolved grant. A denied read must not consume the snapshot.
        assertTrue(SoundprintIntelligenceStore.get(context, id) == null)
        val prefs = context.getSharedPreferences("soundprint_intelligence_private", android.content.Context.MODE_PRIVATE)
        val persisted = prefs.getString("recommendations_v1", null)!!
        val now = first.createdAt + 5000
        assertEquals(first, SoundprintIntelligenceStore.decode(persisted, id, null, now, false))
        assertEquals(second, SoundprintIntelligenceStore.decode(persisted, second.id, null, now, false))
        assertTrue(SoundprintIntelligenceStore.decode(persisted, id, null, now + 31L * 86400000, false) == null)
        assertTrue(SoundprintIntelligenceStore.decode(persisted, "missing", null, now, false) == null)
    }

    @Test fun hydrationPreservesRankingAndSkipsOnlyRemovedOrUnavailableSongs() {
        val mix = recommendation("TIME_BASED")
        fun track(id: String) = MusicTrack(id, "content://music/$id", id, "", "", "", "", 60000,
            0, 0, "audio/mpeg", 0, 0, "", null, 0, false, 0, null)
        val byId = listOf(track("track-d"), track("track-c").copy(isAvailable = false), track("track-a"), track("extra")).associateBy { it.id }
        assertEquals(listOf("track-a", "track-d"), mix.availableSongs(byId).map { it.id })
        assertTrue(mix.availableSongs(emptyMap()).isEmpty())
    }
}
