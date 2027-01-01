package digital.anchorstudio.soundprint

import org.junit.Assert.*
import org.junit.Test

internal fun scanTestSong(id: Int, length: Long = 180_000, mime: String = "audio/mpeg") = MusicTrack(
    id = "song-$id", uri = "file:///song-$id", title = "Song $id", artist = "Artist", album = "Album",
    albumArtist = "Artist", genre = "Genre", durationMs = length, trackNumber = id, year = 2020,
    mimeType = mime, sizeBytes = 1024L * 1024 * (id + 1), modifiedAt = 123, folder = "",
    artworkUri = null, addedAt = id.toLong(), isFavorite = false, playCount = 0, lastPlayedAt = null
)

class ScanPerformanceTest {
    private val idle = ClapLoad(false, 90, 0, false, false, false, false, false, cores = 8)
    private val audio = TrackCost("mp3", 80_000, false)

    private fun trained(ms: Long = 4000) = ScanProfile(ScanMode.MOOD).apply {
        record("model", 2100.0)
        repeat(8) { track(audio, ScanTiming(), ms * 1_000_000, idle) }
    }

    @Test fun coldPlansDoNotInventModelOrTrackRates() {
        val work = ScanWorkload(ScanMode.MOOD)
        val profile = ScanProfile(ScanMode.MOOD)
        assertNull(profile.estimate(work, idle, true))
        work.change(audio)
        repeat(4) { profile.track(audio, ScanTiming(), 8_000_000, idle) }
        assertFalse(profile.calibrated)
        assertNull(profile.estimate(work, idle, false))
        profile.track(audio, ScanTiming(), 8_000_000, idle)
        assertTrue(profile.calibrated)
        assertNull(profile.estimate(work, idle, true))
        assertEquals(8L, profile.estimate(work, idle, false)!!.millis)
        assertNull(profile.estimate(ScanWorkload(ScanMode.ADVANCED), idle, true))
    }

    @Test fun calibrationInterleavesMetadataAndNeverReschedulesAProbeOrOverridesPriority() {
        val songs = List(40) {
            scanTestSong(it, if (it < 20) 45_000 else 600_000, if (it % 2 == 0) "audio/flac" else "audio/mp4")
        }
        val strata = ScanCalibration()
        songs.drop(2).forEach(strata::offer)
        val chosen = strata.selected()
        assertEquals(8, chosen.distinct().size)
        assertTrue(songs.take(2).none { it.id in chosen })
        assertEquals(2, songs.filter { it.id in chosen }.map { it.mimeType }.toSet().size)
        assertEquals(2, songs.filter { it.id in chosen }.map { it.durationMs }.toSet().size)
        val queue = ClapAnalysisQueue().apply {
            calibration = chosen
            songs.drop(2).forEach { add(it.id) }
        }
        val priority = listOf(ClapAssignment("song-39", ClapPriority.HIGH), ClapAssignment(chosen.first(), ClapPriority.LOW))
        val order = generateSequence { queue.next(priority) }.toList()
        assertEquals("song-39", order.first())
        assertEquals(chosen.first(), order.last())
        assertEquals(38, order.distinct().size)
        assertEquals(38, order.size)
    }

    @Test fun largeMixedLibrariesCountSampledDurationsAndReuseWithoutInflatingAudioWork() {
        val fast = trained(1000)
        val slow = trained(10_000)
        val work = ScanWorkload(ScanMode.MOOD)
        val cached = TrackCost("mp3", 0, false)
        for (profile in listOf(fast, slow)) repeat(6) { profile.track(cached, ScanTiming(), 1_000_000, idle) }
        work.change(cached, 50_000)
        assertEquals(50_000L, fast.estimate(work, idle, true)!!.millis)
        work.change(audio, 50_000)
        val quick = fast.estimate(work, idle, true)!!
        assertEquals(50_052_100L, quick.millis)
        assertTrue(quick.lengthy)
        assertTrue(slow.estimate(work, idle, true)!!.millis > quick.millis * 9)
        assertTrue(fast.estimate(work, idle.copy(playing = true), true)!!.millis > quick.millis)
        assertEquals(80_000L, TrackCost.of(scanTestSong(1, 240_000), ScanMode.MOOD, true).audioMs)
        assertEquals(20_000L, TrackCost.of(scanTestSong(1, -1), ScanMode.MOOD, true).audioMs)
        assertEquals(10_000L, TrackCost.of(scanTestSong(1, 0), ScanMode.ADVANCED, true).audioMs)
        assertEquals("other", scanFormat("unknown"))
    }

    @Test fun formatRatesIncludeExtraWindowsAndLearnFromRealReadAndInferenceSamples() {
        val profile = trained()
        val cost = TrackCost("flac", 80_000, false)
        val t = ScanTiming().apply {
            sampledMs = 120_000
            decodeNs = 1_000_000_000
            inferenceNs = 5_000_000_000
            readNs = 1_000_000_000
            bytes = 2_000_000
            restNs = 5_000_000_000
        }
        repeat(8) { profile.track(cost, t, 13_000_000_000, idle) }
        val work = ScanWorkload(ScanMode.MOOD)
        work.change(cost)
        assertEquals(8000L, profile.estimate(work, idle, false)!!.millis)
        assertEquals(1.5, profile.mean("coverage")!!, .001)
        assertEquals(500.0, profile.mean("readNsPerByte")!!, .01)
        assertEquals(.0625, profile.mean("inference")!!, .0001)
        assertEquals(.0125, profile.mean("decode.flac")!!, .0001)
        work.change(audio)
        assertEquals(12000L, profile.estimate(work, idle, false)!!.millis)
    }

    @Test fun invalidAndExtremeObservationsCannotPoisonRollingSpeed() {
        val rate = ScanRate()
        for (x in listOf(Double.NaN, Double.NEGATIVE_INFINITY, Double.POSITIVE_INFINITY, 0.0, -1.0, Double.MAX_VALUE)) rate.add(x)
        assertEquals(0, rate.count)
        repeat(25) { rate.add(1000.0) }
        rate.add(300_000.0)
        assertTrue(rate.mean in 1000.0..1200.0)
        repeat(100) { rate.add(500.0) }
        assertEquals(500.0, rate.mean, 1.0)
        assertNull(scanEstimate(Double.NaN, .5))
        assertNull(scanEstimate(Double.MAX_VALUE, .3))
        assertNull(scanEstimate(-1.0, .2))
        val p = trained()
        p.track(audio, ScanTiming(), Long.MAX_VALUE, idle)
        assertEquals(4000.0, p.mean("track")!!, .1)
    }

    @Test fun thermalMemoryPlaybackAndChargingAffectSchedulingOnly() {
        assertEquals(4, idle.copy(charging = true).workers)
        assertEquals(3, idle.workers)
        assertEquals(1, idle.copy(memoryPressure = true).workers)
        assertEquals(1, idle.copy(smallDevice = true).workers)
        assertEquals(1, idle.copy(busy = true).workers)
        assertEquals(1, idle.copy(saver = true).workers)
        assertEquals(1, idle.copy(playing = true).workers)
        assertNull(idle.copy(battery = -1).hold)
        assertEquals(ScanCondition.CHARGE, idle.copy(chargingOnly = true).status)
        assertEquals(ScanCondition.BATTERY, idle.copy(battery = 12).status)
        assertEquals(ScanCondition.LOW, idle.copy(battery = 23).status)
        assertEquals(ScanCondition.COOLING, idle.copy(charging = true, thermal = 3).status)
        assertTrue(idle.copy(thermal = 2).restMillis(800) > idle.copy(thermal = 1).restMillis(800))
        val cooldown = ScanCooldown(20_000)
        assertEquals(3, cooldown.update(3, 100))
        assertEquals(3, cooldown.update(1, 10_000))
        assertEquals(4, cooldown.update(4, 10_001))
        assertEquals(4, cooldown.update(0, 30_000))
        assertEquals(0, cooldown.update(0, 30_001))
    }

    @Test fun deadlinesAreSmoothedAndDiscardedAcrossEveryWait() {
        val clock = ScanClock()
        val eta = ScanEstimate(60_000, .2)
        assertEquals(61_000, clock.update(eta, ScanCondition.NORMAL, 1000).deadline)
        assertEquals(65_000, clock.update(eta.copy(millis = 71_000), ScanCondition.NORMAL, 2000).deadline)
        for (condition in ScanCondition.entries.filter { it.waiting }) {
            assertEquals(0, clock.update(eta, condition, 3000).deadline)
            assertEquals(560_000, clock.update(eta, ScanCondition.NORMAL, 500_000).deadline)
        }
        assertEquals(0, clock.update(null, ScanCondition.NORMAL, 501_000).deadline)
        assertEquals(48_000, eta.lower)
        assertEquals(72_000, eta.upper)
    }

    @Test fun candidateEstimationIsNonlinearThenUsesExactRemainingPairsAndGrouping() {
        val twin = ScanProfile(ScanMode.ADVANCED)
        val volume = CandidateVolume()
        repeat(1000) { volume.add(240_000, "same", true) }
        val small = volume.potential()
        repeat(1000) { volume.add(240_000, "same", true) }
        assertTrue(volume.potential() > 3.9 * small)
        assertNull(twin.comparison(2000, volume.potential(), 1234, true))
        twin.record("candidate", .01)
        twin.record("density", .2)
        twin.record("pair", 2.0)
        twin.record("group", .5)
        twin.record("matchFraction", .1)
        assertTrue(twin.projectedPairs(2000, volume.potential()) > twin.projectedPairs(1000, small) * 3)
        assertEquals(1255L, twin.comparison(2000, 5000.0, 100, false, 100)!!.millis)
        assertEquals(1325L, twin.comparison(2000, 5000.0, 100, true, 100)!!.millis)
        assertEquals(1050L, twin.comparison(2000, 5000.0, 0, false, 100)!!.millis)
        val large = CandidateVolume()
        repeat(100_000) { large.add(180_000, "song-$it", true) }
        assertTrue(large.potential() > Int.MAX_VALUE)
    }

    @Test fun cachedBasicStillIncludesDeliberatePacingAndReportsStageUntilTailIsKnown() {
        val basic = ScanProfile(ScanMode.BASIC)
        val work = ScanWorkload(ScanMode.BASIC)
        val cached = TrackCost("ogg", 0, false)
        repeat(10) {
            work.change(cached)
            work.candidates.add(100_000, "Song $it", false)
            basic.track(cached, ScanTiming(), 2_000_000, idle)
        }
        val stage = basic.estimate(work, idle, true)!!
        assertTrue(stage.stageOnly)
        assertEquals(1520L, stage.millis)
        basic.finished(stage, 3000.0)
        assertNull(basic.mean("bias"))
        basic.finished(stage.copy(stageOnly = false), 1800.0)
        assertTrue(basic.mean("bias")!! > 1.0)
    }

    @Test fun stagedWorkIsRemovedBeforeEstimatingAndFingerprintsStayIndependent() {
        val mode = ScanMode.ADVANCED
        val full = ScanWorkload(mode)
        val staged = ScanWorkload(mode)
        val fresh = audio.copy(sample = true)
        val reuse = TrackCost("flac", 0, false)
        full.change(fresh, 10)
        full.change(reuse, 30)
        staged.change(fresh, 8)
        staged.change(reuse, 30)
        full.subtract(staged)
        assertEquals(2, full.tracks)
        assertEquals(2, full.samples)
        assertEquals(2, full.audio)
        assertEquals(160_000L, full.units.getValue("mp3"))
        val profile = ScanProfile(mode)
        val meter = ScanTiming().apply {
            sampleNs = 4_000_000
            fingerprintNs = 400_000_000
        }
        repeat(8) { profile.track(fresh, meter, 1_004_000_000, idle) }
        assertEquals(.005, profile.mean("fingerprint")!!, .000001)
        assertEquals(2008, profile.estimate(full, idle, false)!!.millis)
        profile.record("overlap.2", 2.0)
        assertEquals(1004, profile.estimate(full, idle, false)!!.millis)
        assertEquals(3012, profile.estimate(full, idle.copy(memoryPressure = true), false)!!.millis)
    }

    @Test fun cachedOnlyBasicHistoryDoesNotStandInForFileReads() {
        val basic = ScanProfile(ScanMode.BASIC)
        val work = ScanWorkload(ScanMode.BASIC)
        val fresh = TrackCost("ogg", 0, true)
        work.change(fresh, 10)
        repeat(12) { basic.track(fresh.copy(sample = false), ScanTiming(), 1_000_000, idle) }
        val meter = ScanTiming().apply { sampleNs = 9_000_000 }
        repeat(4) { basic.track(fresh, meter, 10_000_000, idle) }
        assertNull(basic.estimate(work, idle, false))
        basic.track(fresh, meter, 10_000_000, idle)
        assertEquals(1600, basic.estimate(work, idle, false)!!.millis)
    }

    @Test fun longWarningRequiresMeasuredDurationAndCannotTriggerAutomaticStart() {
        val state = ClapLibraryScanState(total = 12, pending = 12)
        val short = ScanPreview(12, ScanEstimate(1_799_999, .2), ScanCondition.NORMAL)
        assertTrue(state.copy(preview = short).canAutoStart)
        assertFalse(state.copy(preview = short.copy(estimate = ScanEstimate(1_800_000, .2))).canAutoStart)
        assertFalse(state.copy(stage = "Paused", preview = short).canAutoStart)
        assertFalse(short.copy(estimate = null).lengthy)
    }
}
