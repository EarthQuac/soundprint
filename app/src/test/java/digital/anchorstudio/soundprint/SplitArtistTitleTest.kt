package digital.anchorstudio.soundprint

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SplitArtistTitleTest {
    @Test fun splitsArtistFromTitleOnlyWhenItLooksSafe() {
        assertEquals("NF" to "The Search", splitArtistTitle("NF - The Search"))
        assertNull(splitArtistTitle("Daylight"))
        assertNull(splitArtistTitle("Daylight - Remix"))
        assertNull(splitArtistTitle("01 - Daylight"))
    }
}
