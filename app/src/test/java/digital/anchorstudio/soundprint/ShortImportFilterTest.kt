package digital.anchorstudio.soundprint

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ShortImportFilterTest {
    @Test fun eachCutoffExcludesOnlyKnownDurationsStrictlyBelowIt() {
        for (seconds in listOf(5, 10, 15, 20, 25, 30)) {
            val boundary = seconds * 1_000L
            assertTrue(isShortTrack(1, seconds))
            assertTrue(isShortTrack(boundary - 1, seconds))
            assertFalse(isShortTrack(boundary, seconds))
            assertFalse(isShortTrack(boundary + 1, seconds))
            assertFalse(isShortTrack(0, seconds))
            assertFalse(isShortTrack(-1, seconds))
            assertFalse(isShortTrack(boundary - 1, 0))
        }
    }
}
