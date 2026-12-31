package digital.anchorstudio.soundprint

import android.content.Context
import android.content.Intent
import android.os.Looper
import java.time.Duration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.robolectric.Shadows.shadowOf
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

    @Test fun powerChangesResetTheFiveMinuteWaitAndRestoreTheNotificationAction() {
        val app: Context = RuntimeEnvironment.getApplication()
        val main = shadowOf(Looper.getMainLooper())
        val work = java.util.UUID.randomUUID().toString()
        val events = mutableListOf<ClapPower>()
        val monitor = CoroutineScope(Dispatchers.Main.immediate).launch {
            scanPowerFlow(app).collect { events.add(it) }
        }
        fun signal(action: String) {
            app.sendBroadcast(Intent(action))
            main.idle()
        }
        try {
            main.idle()
            signal(Intent.ACTION_POWER_DISCONNECTED)
            assertEquals("Continue while charging", events.last().action(work))
            signal(Intent.ACTION_POWER_CONNECTED)
            assertEquals("Cancel", events.last().action(work))
            signal(Intent.ACTION_POWER_DISCONNECTED)
            assertEquals("Continue while charging", events.last().action(work))
            ClapChargeReceiver().onReceive(app, Intent().putExtra(ClapChargeReceiver.KEY, work))
            main.idle()
            assertTrue(events.last().waiting(work))
            assertFalse(events.last().waiting("different-job"))
            signal(Intent.ACTION_POWER_CONNECTED)
            assertEquals(5, events.last().minutesLeft)
            main.idleFor(Duration.ofMinutes(4))
            assertEquals(1, events.last().minutesLeft)
            signal(Intent.ACTION_POWER_DISCONNECTED)
            signal(Intent.ACTION_POWER_CONNECTED)
            assertEquals(5, events.last().minutesLeft)
            main.idleFor(Duration.ofMillis(299_999))
            assertTrue(events.last().waiting(work))
            main.idleFor(Duration.ofMillis(1))
            assertFalse(events.last().waiting(work))
            signal(Intent.ACTION_POWER_DISCONNECTED)
            assertTrue(events.last().waiting(work))
        } finally {
            monitor.cancel()
            main.idle()
        }
    }

    @Test fun staleNotificationCannotPauseADifferentScan() {
        val app: Context = RuntimeEnvironment.getApplication()
        val prefs = app.getSharedPreferences("soundprint_clap_scan", Context.MODE_PRIVATE)
        prefs.edit().putString(ClapChargeReceiver.ACTIVE, "next").apply()
        val receiver = ClapChargeReceiver()
        receiver.onReceive(app, Intent().putExtra(ClapChargeReceiver.KEY, "previous"))
        receiver.onReceive(app, Intent(ClapChargeReceiver.CANCEL).putExtra(ClapChargeReceiver.KEY, "previous"))
        assertFalse(ClapScanResources(app, "previous").chargingOnly)
        assertFalse(ClapMoodScanLifecycle.isPaused(app))
    }
}
