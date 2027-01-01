package digital.anchorstudio.soundprint

import java.nio.file.Files
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

class ClapPerformanceTest {
    private val idle = ClapLoad(false, 85, 0, false, false, false, false, false)

    @Test fun batteryThermalAndChargingPolicy() {
        assertNotNull(idle.copy(battery = 19).hold)
        assertNull(idle.copy(battery = 20).hold)
        assertNull(idle.copy(battery = -1).hold)
        assertNotNull(idle.copy(chargingOnly = true).hold)
        val plugged = idle.copy(charging = true, chargingOnly = true, battery = 9)
        assertNull(plugged.hold)
        assertNotNull(plugged.copy(thermal = 3).hold)
        assertNull(plugged.copy(thermal = 2).hold)
    }

    @Test fun playbackAndAuraReduceDutyCycle() {
        val music = idle.copy(playing = true)
        assertEquals(2, idle.threads)
        assertEquals(0L, idle.restMillis(800))
        assertEquals(1, music.threads)
        assertEquals(400L, music.restMillis(800))
        assertEquals(800L, music.copy(aura = true).restMillis(800))
        assertEquals(1, idle.copy(smallDevice = true).threads)
        assertEquals(1, idle.copy(saver = true).threads)
        assertEquals(1, idle.copy(thermal = 2).threads)
        assertEquals(1, idle.copy(battery = 30).threads)
    }

    @Test fun estimatesNeedObservationsAndExcludeAlreadyCompletedSongs() {
        val profile = ScanProfile(ScanMode.MOOD)
        val work = ScanWorkload(ScanMode.MOOD)
        val cost = TrackCost("mp3", 80_000, false)
        repeat(720) { work.change(cost) }
        repeat(5) {
            assertNull(profile.estimate(work, idle, false))
            profile.track(cost, ScanTiming(), 12_000_000_000L, idle)
            work.change(cost, -1)
        }
        assertEquals(715 * 12_000L, profile.estimate(work, idle, false)!!.millis)
        repeat(714) { work.change(cost, -1) }
        assertEquals(12_000L, profile.estimate(work, idle, false)!!.millis)
        work.change(cost, -1)
        assertNull(profile.estimate(work, idle, false))
    }

    @Test fun advancedAndClapSerializeAndCancelledWaitersReleasePermits() = runBlocking {
        withTimeout(5000) {
            val release = CompletableDeferred<Unit>()
            val owner = launch(start = CoroutineStart.UNDISPATCHED) {
                SoundprintLimits.withHeavyAudio { release.await() }
            }
            try {
                SoundprintLimits.withHeavyScanWorker { fail("entered while Advanced was busy") }
                fail("CLAP should release its session and retry")
            } catch (_: ClapDeferred) { }
            release.complete(Unit)
            owner.join()
            val clap = launch(start = CoroutineStart.UNDISPATCHED) {
                SoundprintLimits.withHeavyScanWorker {
                    SoundprintLimits.withDecoder { kotlinx.coroutines.awaitCancellation() }
                }
            }
            var entered = false
            val advanced = launch(start = CoroutineStart.UNDISPATCHED) {
                SoundprintLimits.withHeavyAudio { entered = true }
            }
            assertFalse(entered)
            clap.cancelAndJoin()
            advanced.join()
            assertTrue(entered)
        }
    }

    @Test fun resumedFourMinuteTrackMatchesUninterruptedIncludingVocalVeto() {
        val root = Files.createTempDirectory("clap-resume").toFile()
        try {
            val pcm = FloatArray(CLAP_WINDOW_SIZE) { (it % 32) / 32f }
            var passes = 0
            fun scan(end: Int): ClapTrackAccumulator {
                val pooled = ClapTrackAccumulator()
                ClapWindowCache(root, listOf("model", "song"), 2).use { cache ->
                    repeat(end) { i ->
                        pcm[0] = i / 12f
                        val v = cache.vector(i, pcm) {
                            passes++
                            if (i == 3) floatArrayOf(0f, 1f) else floatArrayOf(1f, 0f)
                        }
                        pooled.add(v, pcm.size, if (v[1] > 0) .1f else -.05f)
                    }
                }
                return pooled
            }
            scan(7)
            val resumed = scan(12)
            assertEquals(12, passes)
            assertNull(resumed.evidence().copy(instrumentalMatch = true).instrumentalScore())
            root.deleteRecursively()
            val fresh = scan(12)
            assertEquals(24, passes)
            assertArrayEquals(fresh.embedding(), resumed.embedding(), 0f)
            assertEquals(fresh.evidence(), resumed.evidence())
        } finally { root.deleteRecursively() }
    }

    @Test fun changedPcmIdentityAndPartialWritesCannotReuseStaleVectors() {
        val root = Files.createTempDirectory("clap-invalid").toFile()
        try {
            var calls = 0
            fun read(source: String, sample: Float) = ClapWindowCache(root, listOf(source), 1).use {
                it.vector(0, floatArrayOf(0f, sample)) { floatArrayOf((++calls).toFloat()) }.single()
            }
            assertEquals(1f, read("a", 1f))
            assertEquals(1f, read("a", 1f))
            assertEquals(2f, read("a", .5f))
            val file = root.listFiles()!!.single()
            file.writeBytes(ByteArray(36))
            assertEquals(3f, read("a", .5f))
            file.writeBytes(ByteArray(4))
            assertEquals(4f, read("a", .5f))
            assertEquals(5f, read("b", .5f))
        } finally { root.deleteRecursively() }
    }
}
