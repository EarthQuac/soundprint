package digital.anchorstudio.soundprint

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DiscoverMoodGroupsTest {
    private val choices = discoverMainMoods + discoverMoments
    private val realVibeIds = SoundprintMood.entries.map { it.id }.toSet()

    @Test fun everyChoiceUsesRealVibes() {
        choices.forEach { choice ->
            assertTrue("${choice.title} has no vibes", choice.vibeIds.isNotEmpty())
            assertTrue("${choice.title} uses an unknown vibe", realVibeIds.containsAll(choice.vibeIds))
        }
        assertTrue(realVibeIds.containsAll(discoverInstrumentalVibeIds))
    }

    @Test fun choiceIdsAreUnique() {
        assertEquals(choices.size, choices.map { it.id }.toSet().size)
    }

    @Test fun sixBigMoodsAndFiveMoments() {
        assertEquals(6, discoverMainMoods.size)
        assertEquals(5, discoverMoments.size)
    }
}
