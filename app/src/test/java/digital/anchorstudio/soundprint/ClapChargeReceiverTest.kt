package digital.anchorstudio.soundprint

import android.content.Context
import android.content.Intent
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ClapChargeReceiverTest {
    @Test fun chargingChoiceSurvivesWorkerRecreationButDoesNotBindFutureScans() {
        val app: Context = RuntimeEnvironment.getApplication()
        val work = java.util.UUID.randomUUID().toString()
        val active = ClapScanResources(app, work)
        assertFalse(active.chargingOnly)
        ClapChargeReceiver().onReceive(app, Intent().putExtra(ClapChargeReceiver.KEY, work))
        assertTrue(active.chargingOnly)
        assertTrue(ClapScanResources(app, work).chargingOnly)
        assertFalse(ClapScanResources(app, "next").chargingOnly)
    }
}
