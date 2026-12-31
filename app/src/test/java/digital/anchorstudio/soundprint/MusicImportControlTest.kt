package digital.anchorstudio.soundprint

import android.content.Context
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MusicImportControlTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()

    @Test fun pauseCommitsCurrentSongThenBlocksNextUntilResume() = runBlocking {
        val id = UUID.randomUUID()
        val waiting = CompletableDeferred<Unit>()
        val events = mutableListOf<String>()
        val gate = MusicImportControl.gate(context, id,
            paused = { waiting.complete(Unit) },
            resuming = { events.add("resume") })
        val worker = launch(gate) {
            awaitImportBoundary()
            MusicImportControl.set(context, id, ImportCommand.PAUSE)
            events.add("song 1 saved")
            awaitImportBoundary()
            events.add("song 2 started")
        }
        withTimeout(5000) { waiting.await() }
        yield()
        assertEquals(listOf("song 1 saved"), events)
        assertFalse(worker.isCompleted)
        MusicImportControl.set(context, id, ImportCommand.RUN)
        withTimeout(5000) { worker.join() }
        assertEquals(listOf("song 1 saved", "resume", "song 2 started"), events)
    }

    @Test fun aRecreatedWorkerRemainsPausedAndCancelOnlyEndsThatRequest() = runBlocking {
        val id = UUID.randomUUID()
        val next = UUID.randomUUID()
        MusicImportControl.set(context, id, ImportCommand.PAUSE)
        val waiting = CompletableDeferred<Unit>()
        val gate = MusicImportControl.gate(context, id, paused = { waiting.complete(Unit) })
        var advanced = false
        val worker = launch(gate) {
            awaitImportBoundary()
            advanced = true
        }
        withTimeout(5000) { waiting.await() }
        MusicImportControl.set(context, id, ImportCommand.CANCEL)
        MusicImportControl.set(context, id, ImportCommand.RUN)
        withTimeout(5000) { worker.join() }
        assertTrue(worker.isCancelled)
        assertFalse(advanced)
        assertEquals(ImportCommand.RUN, MusicImportControl.current(context, next))
        MusicImportControl.clear(context, id)
    }
}
