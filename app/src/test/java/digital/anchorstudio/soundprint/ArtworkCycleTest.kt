package digital.anchorstudio.soundprint

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import kotlin.random.Random

class ArtworkCycleTest {
    @Test fun offerWaitsForImportedSongsAndRespectsTheUsersChoice() {
        assertEquals(false, shouldOfferCustomArtwork(0, false, false, false))
        assertEquals(false, shouldOfferCustomArtwork(3, true, false, false))
        assertEquals(true, shouldOfferCustomArtwork(3, false, false, false))
        assertEquals(false, shouldOfferCustomArtwork(3, false, true, false))
        assertEquals(false, shouldOfferCustomArtwork(3, false, false, true))
    }

    @Test fun cyclesThroughAll300BeforeReusingAndNeverRepeatsAtBoundary() {
        val catalogue = (1..300).map { "art_$it" }
        var remaining = emptyList<String>()
        var last: String? = null
        val random = Random(48)
        val picks = List(720) {
            val pick = pickNextArtwork(catalogue, remaining, last, random)
            if (last != null) assertNotEquals(last, pick.name)
            last = pick.name
            remaining = pick.remaining
            pick.name
        }
        assertEquals(catalogue.toSet(), picks.take(300).toSet())
        assertEquals(catalogue.toSet(), picks.drop(300).take(300).toSet())
        assertEquals(120, picks.drop(600).toSet().size)
        assertEquals(180, remaining.size)
    }
}
