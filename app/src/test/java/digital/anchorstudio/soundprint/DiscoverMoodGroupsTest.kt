package digital.anchorstudio.soundprint

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DiscoverMoodGroupsTest {
    private val choices = discoverMainMoods + discoverMoments
    private val realVibeIds = SoundprintMood.entries.map { it.id }.toSet()

    @Test fun exactlyNineMoodsAndEightMomentsMapOneToOneToSeventeenClapDefinitions() {
        assertEquals(9, discoverMainMoods.size)
        assertEquals(8, discoverMoments.size)
        assertEquals(17, choices.size)
        choices.forEach { choice ->
            assertEquals(1, choice.vibeIds.size)
            assertEquals(choice.id, choice.vibeIds.single())
            assertTrue(realVibeIds.contains(choice.vibeIds.single()))
        }
        assertEquals(realVibeIds, choices.map { it.id }.toSet())
        assertEquals(
            setOf("feel_good", "energize", "romantic", "focus", "sleep", "peaceful", "sad_melancholy", "party", "hype"),
            discoverMainMoods.map { it.id }.toSet()
        )
        assertEquals(
            setOf("morning_run", "after_work", "rainy_night_drive", "night_walking", "road_trip", "work_out", "studying", "winding_down"),
            discoverMoments.map { it.id }.toSet()
        )
        assertEquals("Sad", discoverMainMoods.first { it.id == "sad_melancholy" }.title)
        assertEquals("Hype", discoverMainMoods.first { it.id == "hype" }.title)
        assertEquals("Romantic", SoundprintMood.ROMANTIC.title)
        assertTrue(discoverMoments.all { it.description.isNotBlank() })
        assertEquals("Working out", discoverMoments.first { it.id == "work_out" }.title)
        assertEquals("Moment", SoundprintMood.WORK_OUT.category)
    }

    @Test fun choiceIdsAreUnique() {
        assertEquals(choices.size, choices.map { it.id }.toSet().size)
    }

    @Test fun focusAndSleepNeverSubstituteForVocalAnalysis() {
        val profile = ClapMoodProfile("track", 1, 2, CLAP_PROFILE_VERSION, 3,
            mapOf("focus" to .9f, "sleep" to .8f))
        assertTrue(!clapSoundsInstrumental(profile))
        assertTrue(!clapSoundsInstrumental(null))
    }
}
