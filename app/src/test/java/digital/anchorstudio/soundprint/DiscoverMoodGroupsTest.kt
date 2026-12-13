package digital.anchorstudio.soundprint

import org.junit.Assert.assertEquals
import org.junit.Test

class DiscoverMoodGroupsTest {
    @Test fun everyVibeIsReachable() {
        assertEquals(SoundprintMood.entries.toSet(), discoverMoodGroups.flatMap { it.vibes }.toSet())
    }
}
