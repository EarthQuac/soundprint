package digital.anchorstudio.soundprint

import java.io.IOException
import java.net.SocketTimeoutException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SyncWorkTest {
    @Test fun shortServerPagesContinueBeyondFiveHundredAndAReplayIsIdempotent() = runBlocking {
        val saved = linkedSetOf<Int>()
        var attempts = 0
        suspend fun download() = consumeSyncPages<Int, Int>(
            allowed = { true },
            fetch = { after ->
                attempts++
                val start = (after ?: 0) + 1
                (start..minOf(1_037, start + 28)).toList()
            },
            cursor = { it }
        ) { page ->
            assertTrue(page.size <= SoundprintLimits.BATCH_SIZE)
            saved.addAll(page)
        }
        download()
        download()
        assertEquals((1..1_037).toList(), saved.toList())
        assertEquals(74, attempts) // 36 pages and one empty terminal response, twice
    }

    @Test fun staleAndCancelledResponsesCannotMerge() = runBlocking {
        var active = true
        var writes = 0
        consumeSyncPages<Int, Int>(
            allowed = { active },
            fetch = { active = false; listOf(1) },
            cursor = { it }
        ) { writes++ }
        val cancelled = launch {
            consumeSyncPages<Int, Int>(
                allowed = { true },
                fetch = {
                    currentCoroutineContext().cancel(CancellationException("Stopped"))
                    listOf(2)
                },
                cursor = { it }
            ) { writes++ }
        }
        cancelled.join()
        assertTrue(cancelled.isCancelled)
        assertEquals(0, writes)
    }

    @Test(expected = IllegalStateException::class)
    fun aServerIgnoringTheCursorCannotSpinForever() = runBlocking {
        consumeSyncPages<Int, Int>({ true }, { listOf(1) }, { it }) { }
    }

    @Test fun retryBudgetIsFiniteAndNonTransientFailuresAreTerminal() {
        assertTrue(SyncWork.shouldRetry(0, IOException("offline")))
        assertTrue(SyncWork.shouldRetry(1, SocketTimeoutException()))
        assertFalse(SyncWork.shouldRetry(2, IOException()))
        assertFalse(SyncWork.shouldRetry(0, IllegalArgumentException()))
        assertFalse(SyncWork.shouldRetry(0, CancellationException("Stopped")))
        repeat(100) { assertTrue(SyncWork.initialBackoffSeconds() in 30L..60L) }
    }
}
