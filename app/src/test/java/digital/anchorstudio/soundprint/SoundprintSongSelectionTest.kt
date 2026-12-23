package digital.anchorstudio.soundprint

import org.junit.Assert.*
import org.junit.Test

class SoundprintSongSelectionTest {
    @Test fun enteringClearingAndDeselectingLastNeverSelectOrPlayAnything() {
        val idle = SoundprintSongSelection()
        assertFalse(idle.active)
        val entered = idle.clear()
        assertTrue(entered.active && entered.ids.isEmpty())
        assertEquals(entered, idle.toggle("a").toggle("a"))
        assertEquals(entered, entered.toggle("b").clear())
    }

    @Test fun allMeansShownAndMatchingCountsDoNotImplyMatchingIds() {
        val first = SoundprintSongSelection().toggle("a").toggle("b")
        val shown = linkedSetOf("b", "c")
        assertFalse(first.allShown(shown))
        val union = first.toggleShown(shown)
        assertEquals(listOf("a", "b", "c"), union.ids.toList())
        assertTrue(union.allShown(shown))
        assertEquals(setOf("a"), union.toggleShown(shown).ids)
        assertEquals(union, union.toggleShown(emptySet()))
        assertTrue(union.clear().ids.isEmpty())
    }

    @Test fun partialSuccessAndRefreshKeepRemainingIdsInOrder() {
        val all = SoundprintSongSelection().toggleShown((1..12000).mapTo(linkedSetOf()) { it.toString() })
        val valid = all.retain(setOf("400", "2", "8000"))
        val remaining = valid.completed(setOf("400"))
        assertEquals(listOf("2", "8000"), remaining.ids.toList())
        assertTrue(remaining.active)
        assertFalse(remaining.completed(remaining.ids).active)
        assertEquals(12000, all.ids.size)
    }
}
