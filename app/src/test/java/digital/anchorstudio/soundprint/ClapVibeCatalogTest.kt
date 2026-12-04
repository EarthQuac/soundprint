package digital.anchorstudio.soundprint

import org.junit.Assert.assertEquals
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
    @Test fun catalogContainsAllThirtySixCategorizedVibesWithNormalizedVectors() {
        val catalog = ClapVibeCatalog(RuntimeEnvironment.getApplication())
        assertEquals(36, catalog.vibes.size)
        assertEquals(SoundprintMood.entries.toSet(), catalog.byMood.keys)
        catalog.vibes.forEach { vibe ->
            assertTrue(vibe.prompt.isNotBlank())
            assertTrue(vibe.vector.isNotEmpty())
            assertTrue(vibe.vector.all(Float::isFinite))
            val norm = sqrt(vibe.vector.sumOf { it.toDouble() * it.toDouble() }).toFloat()
            assertEquals(1f, norm, 0.0001f)
        }
    }

    @Test fun gymIntensityAndHeavyInstrumentationRemainDistinctVibeDefinitions() {
        val catalog = ClapVibeCatalog(RuntimeEnvironment.getApplication())
        val gym = catalog.vibe("gym_beast_mode").prompt.lowercase()
        val heavy = catalog.vibe("heavy_and_aggressive").prompt.lowercase()
        assertTrue(gym.contains("workout"))
        assertTrue(gym.contains("exercise energy"))
        assertTrue(heavy.contains("distorted electric-guitar riffs"))
        assertTrue(heavy.contains("intense rap verse alone is not enough"))
    }
}
