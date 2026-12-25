package digital.anchorstudio.soundprint

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Test

class LyricsSearchTest {
    private val exact = LyricsLookupCandidate("Signal", "Artist", "Album", 100.0, "[00:01]Line", null)

    @Test fun ranksBeforeLimitingAndChecksEveryCardIndependently() {
        val others = (1..5).map {
            exact.copy(title = "Other $it", durationSeconds = 115.0, syncedLyrics = null, plainLyrics = "Line")
        }
        fun rank(rows: List<LyricsLookupCandidate>) =
            LyricsLookupRepository().rankCandidates(rows, "Signal", "Artist", "Album", 100_000L)
        val results = rank(others + exact)
        assertEquals(listOf("Signal", "Other 1", "Other 2", "Other 3"), results.map { it.title })
        results.forEachIndexed { index, row ->
            assertEquals(List(3) { index == 0 }, row.matchEvidence.lyricCardFacts().map { it.second })
        }
        assertEquals(2, rank(others.take(2)).size)
        assertTrue(rank(emptyList()).isEmpty())
    }

    @Test fun newSubmissionOrClearDiscardsOutstandingWork() = runBlocking {
        val state = LyricsSearchState("Signal", this)
        val pending = CompletableDeferred<List<LyricsLookupCandidate>>()
        state.submit(state.query) { pending.await() }
        yield()
        assertTrue(state.searching)
        state.query = "Replacement"
        state.submit(state.query) { listOf(exact.copy(title = it)) }
        yield()
        pending.complete(listOf(exact))
        yield()
        assertFalse(state.searching)
        assertEquals("Replacement", state.matches.single().title)
        state.submit("Next") { listOf(exact) }
        assertTrue(state.matches.isEmpty())
        state.clear()
        yield()
        assertFalse(state.searching)
        assertTrue(state.matches.isEmpty())
    }
}
