package digital.anchorstudio.soundprint

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DiscoverMoodGroupsTest {
    private val choices = discoverMainMoods + discoverMoments
    private val realVibeIds = SoundprintMood.entries.map { it.id }.toSet()

    @Test fun exactlyNineMoodsAndFiveMomentsMapOneToOneToTheFourteenClapDefinitions() {
        assertEquals(9, discoverMainMoods.size)
        assertEquals(5, discoverMoments.size)
        assertEquals(14, choices.size)
        choices.forEach { choice ->
            assertEquals(1, choice.vibeIds.size)
            assertEquals(choice.id, choice.vibeIds.single())
            assertTrue(realVibeIds.contains(choice.vibeIds.single()))
        }
        assertEquals(realVibeIds, choices.map { it.id }.toSet())
        assertTrue(discoverMainMoods.map { it.id }.containsAll(listOf("peaceful", "sad_melancholy", "party")))
        assertEquals("Sad / Melancholy", discoverMainMoods.first { it.id == "sad_melancholy" }.title)
    }

    @Test fun choiceIdsAreUnique() {
        assertEquals(choices.size, choices.map { it.id }.toSet().size)
    }

    @Test fun instrumentalPreferenceUsesOnlyCuratedLowVocalChoices() {
        assertTrue(realVibeIds.containsAll(discoverInstrumentalVibeIds))
    }
}
