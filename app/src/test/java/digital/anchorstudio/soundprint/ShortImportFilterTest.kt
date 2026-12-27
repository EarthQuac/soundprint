package digital.anchorstudio.soundprint

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ShortImportFilterTest {
    @Test fun onlyKnownNewDurationsStrictlyUnderFiveSecondsAreExcluded() {
        assertTrue(shouldSkipShortImport(true, false, 1))
        assertTrue(shouldSkipShortImport(true, false, 4_999))
        assertFalse(shouldSkipShortImport(true, false, 5_000))
        assertFalse(shouldSkipShortImport(true, false, 0))
        assertFalse(shouldSkipShortImport(true, false, 5_001))
        assertFalse(shouldSkipShortImport(true, true, 1_000))
        assertFalse(shouldSkipShortImport(false, false, 1_000))
    }
}
