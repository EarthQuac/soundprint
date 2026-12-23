package digital.anchorstudio.soundprint

import android.app.PendingIntent
import android.content.Intent
import android.net.Uri
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ResultNotificationTest {
    private val app: android.app.Application get() = RuntimeEnvironment.getApplication()

    private fun tap(pending: PendingIntent): Intent {
        assertTrue(pending.isImmutable)
        pending.send()
        val intent = shadowOf(app).nextStartedActivity
        assertEquals(MainActivity::class.java.name, intent.component?.className)
        assertTrue(intent.flags and Intent.FLAG_ACTIVITY_SINGLE_TOP != 0)
        assertTrue(intent.flags and Intent.FLAG_ACTIVITY_CLEAR_TOP != 0)
        return intent
    }

    @Test fun importAndScanOpenDifferentTabsOnceEvenWhenBothArePosted() {
        val workId = UUID.randomUUID()
        val music = SoundprintNotificationCenter.resultIntent(app, ResultDestination.IMPORT, 4108, workId)
        val scan = SoundprintNotificationCenter.resultIntent(app, ResultDestination.MOOD_SCAN, 4111)
        assertNotEquals(music, scan)
        val coldStart = tap(music)
        val imported = requireNotNull(SoundprintNotificationCenter.consumeResultIntent(coldStart))
        assertEquals(1, imported.destination.tab)
        assertEquals(workId, imported.importWorkId)
        assertNull(SoundprintNotificationCenter.consumeResultIntent(coldStart))

        val warmStart = tap(scan)
        val analysed = requireNotNull(SoundprintNotificationCenter.consumeResultIntent(warmStart))
        assertEquals(4, analysed.destination.tab)
        assertNull(analysed.importWorkId)
        assertNull(SoundprintNotificationCenter.consumeResultIntent(warmStart))
    }

    @Test fun replacementImportUsesLatestJob() {
        val first = SoundprintNotificationCenter.resultIntent(app, ResultDestination.IMPORT, 4108, UUID.randomUUID())
        val latestId = UUID.randomUUID()
        val latest = SoundprintNotificationCenter.resultIntent(app, ResultDestination.IMPORT, 4108, latestId)
        assertEquals(first, latest)
        assertEquals(latestId, SoundprintNotificationCenter.consumeResultIntent(tap(latest))?.importWorkId)
    }

    @Test fun historyLauncherAndAuthDoNotReplayOrChangeResultRoutes() {
        val history = Intent(ResultDestination.MOOD_SCAN.action).addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY)
        val callback = Intent(Intent.ACTION_VIEW, Uri.parse("soundprint://auth"))
        assertNull(SoundprintNotificationCenter.consumeResultIntent(history))
        assertNull(SoundprintNotificationCenter.consumeResultIntent(Intent(Intent.ACTION_MAIN)))
        assertNull(SoundprintNotificationCenter.consumeResultIntent(callback))
        assertEquals("soundprint://auth", callback.dataString)
        assertEquals(Intent.ACTION_VIEW, callback.action)
    }

    @Test fun twinSenseHasItsOwnOneShotResultRouteAndProgressIdentity() {
        val results = SoundprintNotificationCenter.resultIntent(
            app, ResultDestination.TWIN_SENSE, TwinSenseScanNotifications.RESULT_ID
        )
        val progress = TwinSenseScanNotifications(app).foreground(TwinSenseScanProgress(scanTotal = 2))
        assertNotEquals(results, progress.notification.contentIntent)
        assertNotEquals(results, SoundprintNotificationCenter.resultIntent(app, ResultDestination.MOOD_SCAN, 4111))
        val intent = tap(results)
        val request = requireNotNull(SoundprintNotificationCenter.consumeResultIntent(intent))
        assertEquals(ResultDestination.TWIN_SENSE, request.destination)
        assertEquals(1, request.destination.tab)
        assertNull(request.importWorkId)
        assertNull(SoundprintNotificationCenter.consumeResultIntent(intent))
    }

    @Test fun twinSenseRestoresBothStagesIncludingLongCountsAfterReconnection() {
        val scanning = TwinSenseScanProgress(scanCompleted = 8, scanProgress = 8.75, scanTotal = 20,
            advanced = true, fingerprintsReused = 5, failed = 1)
        val preparing = scanning.copy(scanFinished = true, comparisonStarted = true, comparisonPreparing = true)
        val finished = preparing.copy(comparisonPreparing = false, comparisonFinished = true,
            comparisonTotal = 3_000_000_000L, comparisonCompleted = 3_000_000_000L)
        listOf(scanning, preparing, finished).forEach {
            assertEquals(it, TwinSenseScanWork.decode(TwinSenseScanWork.encode(it)))
        }
    }
}
