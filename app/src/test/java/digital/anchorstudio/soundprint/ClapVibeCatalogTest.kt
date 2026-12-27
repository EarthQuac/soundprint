package digital.anchorstudio.soundprint

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.math.sqrt

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ClapVibeCatalogTest {
    @Test fun catalogContainsExactlySeventeenCuratedMoodAndMomentVectors() {
        val catalog = ClapVibeCatalog(RuntimeEnvironment.getApplication())
        assertEquals(17, catalog.vibes.size)
        assertEquals(5, catalog.nonMusic.size)
        catalog.vibes.forEach { vibe ->
            val axes = catalog.dimensionsOf(vibe.vector)
            assertTrue(axes.energy.isFinite() && axes.valence.isFinite() && axes.vocals.isFinite())
            val bestControl = catalog.nonMusic.maxOf { ClapVibeMath.cosineSimilarity(it, vibe.vector)!! }
            assertTrue(bestControl < catalog.similarity(vibe.vector, vibe.mood)!!)
        }
        assertEquals(SoundprintMood.entries.toSet(), catalog.byMood.keys)
        catalog.vibes.forEach { vibe ->
            assertTrue(vibe.prompt.isNotBlank())
            assertTrue(vibe.vector.isNotEmpty())
            assertTrue(vibe.vector.all(Float::isFinite))
            val norm = sqrt(vibe.vector.sumOf { it.toDouble() * it.toDouble() }).toFloat()
            assertEquals(1f, norm, 0.0001f)
        }
    }

    @Test fun everyCuratedChoiceHasItsOwnDistinctDescription() {
        val catalog = ClapVibeCatalog(RuntimeEnvironment.getApplication())
        assertEquals(17, catalog.vibes.map { it.prompt }.toSet().size)
        assertNotEquals(catalog.vibe("morning_run").prompt, catalog.vibe("road_trip").prompt)
        assertNotEquals(catalog.vibe("night_walking").prompt, catalog.vibe("rainy_night_drive").prompt)
        assertNotEquals(catalog.vibe("work_out").prompt, catalog.vibe("energize").prompt)
        assertNotEquals(catalog.vibe("romantic").prompt, catalog.vibe("sleep").prompt)
        assertNotEquals(catalog.vibe("peaceful").prompt, catalog.vibe("sad_melancholy").prompt)
        assertNotEquals(catalog.vibe("party").prompt, catalog.vibe("energize").prompt)
        assertNotEquals(catalog.vibe("hype").prompt, catalog.vibe("energize").prompt)
        assertNotEquals(catalog.vibe("hype").prompt, catalog.vibe("work_out").prompt)
        assertNotEquals(catalog.vibe("hype").prompt, catalog.vibe("party").prompt)
        assertEquals("Main Mood", catalog.vibe("hype").mood.category)
        assertEquals("Hype", catalog.vibe("hype").mood.title)
        assertEquals("Main Mood", catalog.vibe("sad_melancholy").mood.category)
        assertEquals("Sad", catalog.vibe("sad_melancholy").mood.title)
        assertEquals("Moment", catalog.vibe("work_out").mood.category)
        assertEquals("Working out", catalog.vibe("work_out").mood.title)
        assertEquals("On the road", catalog.vibe("road_trip").mood.title)
        assertEquals("Moment", catalog.vibe("studying").mood.category)
        assertEquals("Moment", catalog.vibe("winding_down").mood.category)
        assertEquals("Main Mood", catalog.vibe("romantic").mood.category)
        assertEquals("Romantic", catalog.vibe("romantic").mood.title)
    }
}
