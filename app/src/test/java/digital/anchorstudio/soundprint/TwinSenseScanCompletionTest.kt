package digital.anchorstudio.soundprint

import androidx.work.WorkInfo
import java.util.UUID
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TwinSenseScanCompletionTest {
    private fun reopen() = TwinSenseScanCompletion(RuntimeEnvironment.getApplication())

    @Test fun onlyThePublishedSuccessfulRunCanShowACheck() {
        val completion = reopen()
        val id = UUID.randomUUID()
        assertFalse(completion.pending(id, WorkInfo.State.SUCCEEDED))
        completion.publish(id)
        assertFalse(completion.pending(UUID.randomUUID(), WorkInfo.State.SUCCEEDED))
        assertFalse(completion.pending(id, WorkInfo.State.RUNNING))
        assertFalse(completion.pending(id, WorkInfo.State.CANCELLED))
        assertFalse(completion.pending(id, WorkInfo.State.FAILED))
        assertTrue(reopen().pending(id, WorkInfo.State.SUCCEEDED))
    }

    @Test fun openingResultsBeforeTheTerminalEmissionConsumesTheCheck() {
        val id = UUID.randomUUID()
        reopen().publish(id)
        reopen().acknowledge()
        assertFalse(reopen().pending(id, WorkInfo.State.SUCCEEDED))
    }

    @Test fun oldTimerCannotDismissANewerScanAndAcknowledgementSurvivesRecreation() {
        val first = UUID.randomUUID()
        val second = UUID.randomUUID()
        val completion = reopen()
        completion.publish(first)
        completion.acknowledge(first)
        assertFalse(reopen().pending(first, WorkInfo.State.SUCCEEDED))
        completion.publish(second)
        completion.acknowledge(first)
        assertTrue(reopen().pending(second, WorkInfo.State.SUCCEEDED))
        completion.acknowledge(second)
        assertFalse(reopen().pending(second, WorkInfo.State.SUCCEEDED))
    }
}
