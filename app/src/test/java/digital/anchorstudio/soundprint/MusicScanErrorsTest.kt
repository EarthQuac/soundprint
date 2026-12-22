package digital.anchorstudio.soundprint

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class MusicScanErrorsTest {
    @Test fun concurrentWritersRetainOnlyFiveHundredDetailsAndCountAllFailures() = runBlocking {
        val errors = MusicScanErrors()
        coroutineScope {
            repeat(4) { worker ->
                launch(Dispatchers.Default) {
                    repeat(12_500) { n ->
                        errors += LibraryScanError("item-$worker-$n", "unreadable")
                    }
                }
            }
        }
        val retained = errors.snapshot()
        assertEquals(50_000, errors.total)
        assertEquals(500, retained.size)
        assertEquals(500, retained.map { it.uri }.distinct().size)
    }

    @Test fun mergingPagesKeepsTheUntruncatedCount() {
        val page = MusicScanErrors()
        repeat(800) { page += LibraryScanError(null, "x".repeat(1001)) }
        val result = LibraryScanResult(800, 0, 0, 800, 0, page.snapshot(), errorCount = page.total)
        val combined = MusicScanErrors()
        combined.merge(result)
        combined.merge(result)
        assertEquals(1600, combined.total)
        assertEquals(500, combined.snapshot().size)
        assertEquals(1000, combined.snapshot().first().message.length)
    }
}
