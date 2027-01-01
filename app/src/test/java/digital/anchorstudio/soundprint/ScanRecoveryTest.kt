package digital.anchorstudio.soundprint

import android.content.Context
import android.os.BatteryManager
import androidx.work.Data
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ScanRecoveryTest {
    private val app: Context get() = RuntimeEnvironment.getApplication()

    @Test fun partialLearningSurvivesRecreationButExpiresByMetricAndRevision() {
        val prefs = app.getSharedPreferences("isolated", Context.MODE_PRIVATE)
        var now = 1_700_000_000_000L
        fun open(version: String = "v1") = ScanProfile(ScanMode.MOOD, prefs, version) { now }
        val model = open()
        repeat(6) { model.record("audio", 3.0) }
        model.record("decode.flac", .1)
        model.save(true)
        assertTrue(open().calibrated)
        assertEquals(.1, open().mean("decode.flac")!!, 0.0)
        assertFalse(open("changed-model").calibrated)
        now += 40L * 86_400_000
        open().apply { record("decode.flac", .2); save(true) }
        now += 6L * 86_400_000
        assertFalse(open().calibrated)
        assertNotNull(open().mean("decode.flac"))
        prefs.edit().putString("audio", "$now,999,NaN,20").apply()
        assertNull(open().mean("audio"))
    }

    @Test fun learnedTimingsStayPrivateAndSeparateAcrossEngines() {
        val device = DevicePerformanceManager.get(app)
        assertSame(device, DevicePerformanceManager.get(app))
        device.profile(ScanMode.ADVANCED).apply {
            record("pair", 4.5)
            save(true)
        }
        assertNull(device.profile(ScanMode.MOOD).mean("pair"))
        assertNull(device.profile(ScanMode.BASIC).mean("pair"))
        assertEquals(4.5, device.profile(ScanMode.ADVANCED).mean("pair")!!, 0.0)
        ScanProfile.clear(app)
        assertNull(device.profile(ScanMode.ADVANCED).mean("pair"))
    }

    @Test fun twinSenseChargingRestartsOnReconnectAndPreservesProgress() = runBlocking {
        val plugged = ClapPower(true, "twin")
        val events = flowOf(plugged, plugged, plugged.copy(plugged = false), plugged)
            .withChargeCountdown().take(3).toList()
        assertEquals(listOf(5, 0, 5), events.map { it.minutesLeft })
        assertTrue(events.all { it.waiting("twin") })
        assertEquals(1, chargeMinutesLeft(299_999L))
        assertEquals(0, chargeMinutesLeft(300_000L))
        for (advanced in listOf(false, true)) {
            val timing = ScanProgressTime(ScanCondition.CHARGE, chargeMinutes = 3)
            val progress = TwinSenseScanProgress(advanced = advanced, scanTotal = 50,
                scanCompleted = 27, timing = timing)
            val restored = TwinSenseScanWork.decode(TwinSenseScanWork.encode(progress))
            assertEquals(advanced, restored.advanced)
            assertEquals(27, restored.scanCompleted)
            assertEquals(timing, restored.timing)
            assertTrue(app.scanTimingLabel(restored.timing).contains("3"))
        }
    }

    @Test fun chargingChoiceSurvivesPauseButCannotEscapeACancelledSession() {
        val prefs = app.getSharedPreferences("soundprint_clap_scan", Context.MODE_PRIVATE)
        prefs.edit().putString(ClapChargeReceiver.KEY, "job").apply()
        ClapMoodScanLifecycle.pause(app)
        assertTrue(ClapMoodScanLifecycle.isPaused(app))
        assertTrue(prefs.getBoolean(ClapMoodScanLifecycle.RESUME_CHARGING, false))
        assertFalse(ClapScanResources(app, "other").chargingOnly)
        ClapMoodScanLifecycle.pause(app, cancel = true)
        assertFalse(prefs.getBoolean(ClapMoodScanLifecycle.RESUME_CHARGING, false))
        assertTrue(ClapMoodScanLifecycle.isPaused(app))
        ClapMoodScanLifecycle.resume(app)
        assertFalse(ClapMoodScanLifecycle.isPaused(app))
    }

    @Test fun checkpointIsBoundToTheJobAndNeverRestoresAWaitingDeadline() {
        val checkpoint = ScanCheckpoint(app, "test")
        val data = TwinSenseScanProgress(scanTotal = 300, scanCompleted = 300, scanFinished = true,
            comparisonStarted = true, comparisonCompleted = 15, comparisonTotal = 100, advanced = true,
            timing = ScanProgressTime(ScanCondition.COOLING, Long.MAX_VALUE))
        checkpoint.save("a", TwinSenseScanWork.encode(data))
        assertEquals(Data.EMPTY, checkpoint.restore("b"))
        val saved = TwinSenseScanWork.decode(ScanCheckpoint(app, "test").restore("a"))
        assertEquals(300, saved.scanCompleted)
        assertEquals(15, saved.pairPercent)
        assertEquals(0L, saved.timing.deadline)
        assertTrue(app.scanTimingLabel(saved.timing).contains("cool"))
        val active = ClapLibraryScanState(completed = 200, total = 300, currentTitle = "private",
            timing = ScanProgressTime(ScanCondition.PLAYBACK, 99_000))
        val restored = ClapLibraryScanState().restoreCounts(ClapMoodScanWork.counters(active))
        assertEquals(200, restored.completed)
        assertTrue(restored.currentTitle.isBlank())
        assertEquals(0L, restored.timing.deadline)
        assertEquals(active.timing, ScanProgressTime.decode(ClapMoodScanWork.progressData(active)))
        assertEquals(0L, active.waitForCharge(ClapPower(false, "a")).timing.deadline)
        checkpoint.save("a", TwinSenseScanWork.encode(data.copy(timing = active.timing)))
        val restarted = TwinSenseScanWork.decode(checkpoint.restore("a"))
        assertEquals(0L, restarted.timing.deadline)
        assertEquals(ScanCondition.PLAYBACK, restarted.timing.condition)
        checkpoint.clear()
        assertEquals(Data.EMPTY, checkpoint.restore("a"))
    }

    @Test fun etaUsesRemainingTimeWithoutPowerCommentary() {
        val deadline = android.os.SystemClock.elapsedRealtime() + 3_900_000
        val expected = "ETA: " + app.scanDuration(3_900_000)
        for (condition in ScanCondition.entries) {
            val label = app.scanTimingLabel(ScanProgressTime(condition, deadline))
            if (condition.waiting) {
                assertTrue(label.isNotBlank())
                assertFalse(label.contains("ETA"))
            } else assertEquals(expected, label)
        }
        assertEquals("ETA: Calculating…", app.scanTimingLabel(ScanProgressTime()))
        assertTrue(app.scanTimingLabel(ScanProgressTime(deadline = deadline, stageOnly = true)).contains("this stage"))
        assertNotEquals(app.scanDuration(61_000), app.scanDuration(120_000))
    }

    @Test fun interruptedBasicScanRestoresIndexAndComparisonWithoutPublishingPartialMatches() = runBlocking {
        shadowOf(app.getSystemService(BatteryManager::class.java)).setIntProperty(
            BatteryManager.BATTERY_PROPERTY_CAPACITY, 80)
        val db = MusicLibraryDatabase.getInstance(app)
        val library = MusicLibraryManager.getInstance(app)
        val directory = File(app.cacheDir, "scan-test").apply { mkdirs() }
        try {
            val songs = List(10) { i ->
                val file = File(directory, "music$i").apply { writeBytes(ByteArray(512) { it.toByte() }) }
                scanTestSong(i).copy(uri = file.toURI().toString(), sizeBytes = file.length(), title = "Sample",
                    contentHash = "same")
            }
            songs.forEach { db.upsert(it) }
            val store = TwinSenseStore(app, library)
            val identity = TwinSensePlan(ScanMode.BASIC).prepare(library, store, false)
            val session = "test:$identity"
            val scanner = TwinSenseScanner(app, library)
            try {
                scanner.scan(false, "test") { if (it.scanCompleted == 9) throw CancellationException() }
                fail("Should stop in the second batch")
            } catch (_: CancellationException) { }
            val run = store.beginRun(false, session)
            assertEquals(8, store.resume(run).done)
            assertNull(store.load(0) {})
            try {
                TwinSenseScanner(app, library).scan(false, "test") {
                    if (it.comparisonCompleted == 5L) throw CancellationException()
                }
                fail("Should stop after a committed comparison batch")
            } catch (_: CancellationException) { }
            assertEquals(5L, store.resume(run).compared)
            assertEquals(45L, store.resume(run).pairs)
            assertNull(store.load(0) {})
            val result = TwinSenseScanner(app, library).scan(false, "test") {}
            assertEquals(45L, result.matchCount)
            assertEquals(45L, result.duplicateCount)
            assertTrue(store.resume(run).published)
            db.upsert(songs.first().copy(modifiedAt = 456))
            assertNotEquals(identity, TwinSensePlan(ScanMode.BASIC).prepare(library, store, false))
            assertEquals(36L, store.load(0) {}!!.matchCount)
        } finally {
            db.close()
            directory.deleteRecursively()
        }
        Unit
    }

    @Config(sdk = [28])
    @Test fun missingModernHardwareInformationDoesNotBlockScanning() {
        val device = DevicePerformanceManager.get(app)
        assertNull(device.processor)
        assertTrue(device.read().workers in 1..4)
    }
}
