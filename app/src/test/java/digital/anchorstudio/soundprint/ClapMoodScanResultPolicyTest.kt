package digital.anchorstudio.soundprint

import androidx.work.WorkInfo
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ClapMoodScanResultPolicyTest {
    @Test
    fun noOpMoodSelectionDoesNotProduceScanResultNotification() {
        assertFalse(shouldNotifyClapScanResult(WorkInfo.State.SUCCEEDED, 0L))
    }

    @Test
    fun completedRealScanProducesResultNotification() {
        assertTrue(shouldNotifyClapScanResult(WorkInfo.State.SUCCEEDED, 1L))
    }

    @Test
    fun failedRealScanProducesFailureNotification() {
        assertTrue(shouldNotifyClapScanResult(WorkInfo.State.FAILED, 1L))
    }

    @Test
    fun pausedOrRunningScanDoesNotProduceCompletionNotification() {
        assertFalse(shouldNotifyClapScanResult(WorkInfo.State.CANCELLED, 1L))
        assertFalse(shouldNotifyClapScanResult(WorkInfo.State.RUNNING, 1L))
        assertFalse(shouldNotifyClapScanResult(WorkInfo.State.ENQUEUED, 1L))
    }
}
