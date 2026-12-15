package digital.anchorstudio.soundprint

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SoundprintTimeAwareIntelligenceTest {
    @Test fun timeBasedIntelligenceUsesDistinctLocalDayparts() {
        assertEquals(listOf("morning_run", "work_out", "energize", "hype", "feel_good"), timeBasedVibeIds(7))
        assertTrue(timeBasedVibeIds(13).contains("studying"))
        assertTrue(timeBasedVibeIds(18).contains("after_work"))
        assertTrue(timeBasedVibeIds(23).contains("sleep"))
    }

    @Test fun everyTimeBasedCandidateIsARealCuratedMoodOrMoment() {
        val ids = (0..23).flatMap(::timeBasedVibeIds).distinct()
        assertTrue(ids.isNotEmpty())
        assertTrue(ids.all { id -> SoundprintMood.entries.any { it.id == id } })
    }

    @Test fun personalRoutineRequiresRepeatedEvidenceAcrossDays() {
        assertFalse(hasStrongRoutineEvidence(distinctDays = 1, plays = 8, share = 0.8f))
        assertFalse(hasStrongRoutineEvidence(distinctDays = 3, plays = 3, share = 0.8f))
        assertFalse(hasStrongRoutineEvidence(distinctDays = 4, plays = 8, share = 0.2f))
        assertTrue(hasStrongRoutineEvidence(distinctDays = 4, plays = 8, share = 0.4f))
    }
}
