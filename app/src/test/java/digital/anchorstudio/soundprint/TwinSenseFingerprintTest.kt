package digital.anchorstudio.soundprint

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.DeflaterOutputStream
import kotlin.math.PI
import kotlin.math.sin

class TwinSenseFingerprintTest {
    private fun fingerprint(id: String, features: ByteArray, durationMs: Long = 30_000L): TwinSenseFingerprint {
        val compressed = ByteArrayOutputStream().use { output ->
            DeflaterOutputStream(output).use { it.write(features) }
            output.toByteArray()
        }
        return TwinSenseFingerprint(id, 1000L, 1L, durationMs, 22_050, features.size / 24, 24, compressed)
    }

    private fun musicFeatures(seed: Int, frames: Int = 40): ByteArray =
        ByteArray(frames * 24) { index ->
            val frame = index / 24
            val band = index % 24
            val value = 128.0 + 52.0 * sin((frame * (band + 2) + band * seed) * PI / 17.0)
            value.toInt().coerceIn(0, 255).toByte()
        }

    @Test fun sampledTimingRetainsRealDurationAndAlignsAnAddedIntro() {
        val original = musicFeatures(7, 1000)
        fun clips(duration: Long, intro: Int, source: ByteArray): TwinSensePreparedFingerprint {
            val bytes = ByteArrayOutputStream()
            for (section in ScanSampling.twin(duration).initial) {
                val offset = (section.start.toInt() / 250 - intro) * 24
                bytes.write(source, offset, 40 * 24)
            }
            val fp = twinFingerprint(track("sampled"), duration, bytes.toByteArray())
            assertEquals(duration, fp.durationMs)
            assertEquals(200, fp.frameCount)
            assertEquals(null, TwinSenseFingerprintComparator.prepare(fp.copy(version = 4)))
            return checkNotNull(TwinSenseFingerprintComparator.prepare(fp))
        }
        val base = clips(240_000, 0, original)
        val edited = clips(248_000, 32, original)
        val match = checkNotNull(TwinSenseFingerprintComparator.align(base, edited))
        assertTrue(match.similarity >= .90 && match.changedIntro)
        assertTrue((TwinSenseFingerprintComparator.compare(base, clips(240_000, 0, musicFeatures(14, 1000))) ?: 0.0) < .90)
    }

    @Test fun preparedFingerprintCoarseFilterSeparatesDifferentAudioBeforeDetailedComparison() {
        val sameA = requireNotNull(TwinSenseFingerprintComparator.prepare(fingerprint("same-a", musicFeatures(3))))
        val sameB = requireNotNull(TwinSenseFingerprintComparator.prepare(fingerprint("same-b", musicFeatures(3))))
        val different = requireNotNull(TwinSenseFingerprintComparator.prepare(fingerprint("different", musicFeatures(11))))

        assertTrue(TwinSenseFingerprintComparator.coarseSimilarity(sameA, sameB) > 0.99)
        assertTrue(TwinSenseFingerprintComparator.coarseSimilarity(sameA, different) < 0.72)
        assertTrue((TwinSenseFingerprintComparator.compare(sameA, sameB) ?: 0.0) >= 0.94)
    }

    @Test fun rejectsFingerprintMetadataThatCouldTriggerUnboundedDecompression() {
        val malformed = TwinSenseFingerprint(
            trackId = "corrupt", sourceSize = 1L, sourceModifiedAt = 1L, durationMs = 30_000L,
            sampleRate = 22_050, frameCount = Int.MAX_VALUE, featureBands = 24,
            compressedFeatures = byteArrayOf(1, 2, 3)
        )
        assertEquals(null, TwinSenseFingerprintComparator.prepare(malformed))
    }

    @Test fun rejectsOversizedCompressedFingerprintPayloads() {
        val malformed = TwinSenseFingerprint(
            trackId = "oversized", sourceSize = 1L, sourceModifiedAt = 1L, durationMs = 30_000L,
            sampleRate = 22_050, frameCount = 40, featureBands = 24,
            compressedFeatures = ByteArray(128 * 1024 + 1)
        )
        assertEquals(null, TwinSenseFingerprintComparator.prepare(malformed))
    }

    @Test fun normalizesMetadataWithoutDiscardingArtistOrTrackWords() {
        assertEquals("artist song", TwinSenseText.normalize("Artist - Song (Official Audio).mp3"))
        assertTrue(TwinSenseText.hasVersionLabel("Song (Live Version)"))
        assertFalse(TwinSenseText.hasVersionLabel("Song (Copy)"))
    }

    @Test fun detectsSameAudioFingerprintWithSmallFrameOffset() {
        val original = musicFeatures(3)
        val shifted = ByteArray(original.size)
        System.arraycopy(original, 24, shifted, 0, original.size - 24)
        System.arraycopy(original, original.size - 24, shifted, original.size - 24, 24)

        val score = TwinSenseFingerprintComparator.compare(
            fingerprint("first", original), fingerprint("second", shifted)
        )

        assertTrue("The shifted copy should retain a high spectral similarity.", (score ?: 0.0) >= 0.94)
    }

    @Test fun advancedCandidatesCanHaveALongerIntroAndNoSharedMetadata() {
        val features = musicFeatures(3, 240)
        val original = fingerprint("first", features, 60_000)
        val edited = fingerprint("second", musicFeatures(7, 40) + features, 70_000)
        assertTrue((TwinSenseFingerprintComparator.compare(original, edited) ?: 0.0) >= 0.90)
        assertTrue((TwinSenseFingerprintComparator.compare(edited, original) ?: 0.0) >= 0.90)
    }

    @Test fun extendedRecordingNeedsSharedTimingAndMultipleDistinctSections() {
        val starts = longArrayOf(20_000, 65_000, 110_000, 155_000)
        val shifted = starts.map { it + 35_750 }.toLongArray()
        fun row(id: String, name: String, duration: Long) =
            TwinSenseCandidates.Row(id, null, null, null, name, name, duration, null)
        fun pairs(a: TwinSenseCandidates.Row, b: TwinSenseCandidates.Row): Long {
            val entries = listOf(a, b).flatMap { r -> r.keys.map { TwinSenseCandidates.Entry(it, r) } }
                .sortedBy { it.key }
            return TwinSenseCandidates.walk({ audio, cursor ->
                if (audio || cursor != null) emptyList() else entries
            }, true, {}, null)
        }
        assertEquals(1L, pairs(row("a", "quiet streets", 195_000), row("b", "artist quiet streets", 292_000)))
        assertEquals(0L, pairs(row("a", "quiet streets", 0), row("b", "artist quiet streets", 0)))
        assertEquals(0L, pairs(row("a", "one quiet streets", 195_000), row("b", "two quiet streets", 292_000)))
        val signal = FloatArray(4 * 40 * 24) { i -> if (i % 24 == (i / 24) % 23) 1f else 0f }
        fun score(other: FloatArray) =
            TwinSenseCandidates.extensionScore(starts, signal, shifted, other, 97_000)
        assertTrue(score(signal.copyOf()) >= .99)
        assertEquals(0.0, score(FloatArray(signal.size)), 0.0)
        assertEquals(0.0, score(signal.copyOf().apply { fill(0f, 40 * 24) }), 0.0)
        assertFalse(TwinSenseCleanupPlanner.eligible(TwinSenseMatch(track("a"), track("b"),
            TwinSenseMatchKind.ALTERNATIVE, 97, listOf("Matching artist"), true)))
    }

    @Test fun audioIndexIncludesIntroEditsOnlyInAdvancedMode() {
        val bands = doubleArrayOf(1.0, 2.0)
        fun entry(id: String, duration: Long) = TwinSenseCandidates.Entry(duration.toString(),
            TwinSenseCandidates.Row(id, null, null, null, "", "", duration, bands))
        val audio = listOf(entry("original", 60_000), entry("edit", 70_000), entry("excerpt", 110_000))
        val pages = TwinSenseCandidates.Pages { acoustic, after ->
            if (acoustic && after == null) audio else emptyList()
        }
        assertEquals(0L, TwinSenseCandidates.walk(pages, false, {}, null))
        assertEquals(1L, TwinSenseCandidates.walk(pages, true, {}, null))
    }

    private fun signal(rate: Int, seconds: Int, seed: Int, gain: Double = 0.5): FloatArray =
        FloatArray(rate * seconds) { i ->
            val block = i / (rate / 2)
            val frequency = 120 + ((block * 157 + seed * 37) % 23) * 97
            (gain * sin(2 * PI * frequency * i / rate)).toFloat()
        }

    @Test fun streamRetainsTheEndingAndIgnoresCodecBufferBoundaries() {
        val rate = 44_100
        val stream = TwinSenseStream(rate)
        val copy = TwinSenseStream(rate)
        val other = TwinSenseStream(rate)
        val chunk = FloatArray(1397)
        for (second in 0 until 150) {
            val audio = signal(rate, 1, second)
            stream.add(audio)
            other.add(if (second < 110) audio else signal(rate, 1, second + 9))
            var offset = 0
            while (offset < audio.size) {
                val count = minOf(chunk.size, audio.size - offset)
                audio.copyInto(chunk, 0, offset, offset + count)
                copy.add(chunk, count)
                offset += count
            }
        }
        val a = stream.finish(track("original"))
        val b = copy.finish(track("chunks"))
        val c = other.finish(track("different-ending"))
        assertEquals(150_000L, a.durationMs)
        assertEquals(600, a.frameCount)
        assertTrue(a.compressedFeatures.contentEquals(b.compressedFeatures))
        assertTrue((TwinSenseFingerprintComparator.compare(a, c) ?: 0.0) < 0.90)
        assertEquals(null, TwinSenseFingerprintComparator.prepare(a.copy(version = 3)))
    }

    @Test fun changedRateGainBitDepthAndIntroRemainRecognizable() {
        val original = TwinSenseStream(44_100)
        original.add(signal(44_100, 60, 5))
        val edited = TwinSenseStream(48_000)
        edited.add(signal(48_000, 8, 1))
        val quiet = signal(48_000, 60, 5, 0.09)
        for (i in quiet.indices) quiet[i] = (quiet[i] * 2048).toInt() / 2048f
        edited.add(quiet)
        val a = checkNotNull(TwinSenseFingerprintComparator.prepare(original.finish(track("mp3"))))
        val b = checkNotNull(TwinSenseFingerprintComparator.prepare(edited.finish(track("m4a"))))
        assertTrue(TwinSenseFingerprintComparator.coarseSimilarity(a, b) >= 0.72)
        val alignment = checkNotNull(TwinSenseFingerprintComparator.align(a, b))
        assertTrue(alignment.similarity >= 0.90)
        assertTrue(alignment.changedIntro)
    }

    @Test fun aReplacedOpeningIsRecognizedButSilenceIsNotEvidence() {
        val full = musicFeatures(2, 240)
        val edited = musicFeatures(9, 36) + full.copyOfRange(36 * 24, full.size)
        val a = fingerprint("first", full, 60_000)
        val b = fingerprint("changed", edited, 60_000)
        assertTrue((TwinSenseFingerprintComparator.compare(a, b) ?: 0.0) >= 0.90)
        val silent = fingerprint("silent", ByteArray(240 * 24) { 128.toByte() }, 60_000)
        assertEquals(null, TwinSenseFingerprintComparator.compare(silent, silent))
    }

    @Test fun longAudioCompactsWithoutDiscardingTheLastPartialFrame() {
        val stream = TwinSenseStream(8192)
        val part = signal(8192, 1, 5)
        repeat(520) { stream.add(part) }
        stream.add(part, 1024)
        val result = stream.finish(track("long"))
        assertEquals(520_125L, result.durationMs)
        assertEquals(1041, result.frameCount)
        assertTrue(result.compressedFeatures.size <= MAX_TWINSENSE_COMPRESSED_BYTES)
        assertTrue(TwinSenseFingerprintComparator.prepare(result) != null)
    }

    @Test fun rejectsDifferentAudioFingerprintSequences() {
        val first = musicFeatures(2)
        val second = musicFeatures(11)

        val score = TwinSenseFingerprintComparator.compare(
            fingerprint("first", first), fingerprint("second", second)
        )

        assertTrue("Different sequences should not cross the duplicate threshold.", (score ?: 0.0) < 0.86)
    }

    @Test fun conflictingFullTrackAudioBlocksCleanupEvenWhenFileSamplesMatch() {
        val sampled = TwinSenseMatch(track("original"), track("copy"), TwinSenseMatchKind.EXACT_AUDIO, 99,
            listOf("Matching SHA-256 signature of sampled beginning, middle and ending bytes"), false)
        assertTrue(TwinSenseCleanupPlanner.eligible(sampled))
        val review = TwinSenseFingerprintComparator.reviewOnly(sampled)
        assertEquals(TwinSenseMatchKind.ALTERNATIVE, review.kind)
        assertFalse(TwinSenseCleanupPlanner.eligible(review))
    }

    @Test fun smartCleanupOnlySelectsVerifiedExactAudioCopies() {
        val preferred = track("preferred", title = "Song", artist = "Artist", bitrate = 320_000)
        val copy = track("copy", title = "Song copy", artist = "Artist", bitrate = 128_000)
        val exact = TwinSenseMatch(preferred, copy, TwinSenseMatchKind.EXACT_AUDIO, 100, listOf("Matching SHA-256 signature of sampled beginning, middle and ending bytes"), false)
        val result = TwinSenseScanResult(
            listOf(TwinSenseDuplicateGroup("group", listOf(preferred, copy), listOf(exact), true)),
            2, 0, 0
        )

        val removals = TwinSenseCleanupPlanner.tracksToRemove(result)

        assertEquals(listOf("copy"), removals.map { it.id })
    }

    @Test fun smartCleanupUsesCopyMarkersOnlyWithCorroboratingMetadata() {
        val original = track("original", title = "Track")
        val numberedCopy = track("numbered-copy", title = "Track").copy(fileName = "Track (1).mp3")
        val corroborated = TwinSenseMatch(
            original,
            numberedCopy,
            TwinSenseMatchKind.METADATA,
            82,
            listOf("Matching normalized title", "Matching artist", "Similar duration", "Copy-style filename marker detected; treated only as supporting evidence"),
            false
        )
        val result = TwinSenseScanResult(
            listOf(TwinSenseDuplicateGroup("copy-group", listOf(original, numberedCopy), listOf(corroborated), false)),
            2, 0, 0
        )

        assertEquals(listOf("numbered-copy"), TwinSenseCleanupPlanner.tracksToRemove(result).map { it.id })
    }

    @Test fun advancedAcousticMatchCanUseCopyMarkerWithMatchingArtistAndDuration() {
        val original = track("advanced-original", title = "Track")
        val numberedCopy = track("advanced-copy", title = "Track").copy(fileName = "Track (1).mp3")
        val corroborated = TwinSenseMatch(
            original,
            numberedCopy,
            TwinSenseMatchKind.ACOUSTIC,
            93,
            listOf("Similar harmonic profile", "Matching artist", "Similar duration"),
            false
        )
        val result = TwinSenseScanResult(
            listOf(TwinSenseDuplicateGroup("advanced-copy-group", listOf(original, numberedCopy), listOf(corroborated), false)),
            2, 0, 0
        )

        assertEquals(listOf("advanced-copy"), TwinSenseCleanupPlanner.tracksToRemove(result).map { it.id })
    }

    @Test fun smartCleanupNeverAutoRemovesAcousticOrVersionWarnings() {
        val first = track("first")
        val second = track("second")
        val acoustic = TwinSenseMatch(first, second, TwinSenseMatchKind.ACOUSTIC, 96, emptyList(), false)
        val alternate = TwinSenseMatch(first, second, TwinSenseMatchKind.EXACT_AUDIO, 99, emptyList(), true)
        val acousticResult = TwinSenseScanResult(listOf(TwinSenseDuplicateGroup("a", listOf(first, second), listOf(acoustic), true)), 2, 0, 0)
        val alternateResult = TwinSenseScanResult(listOf(TwinSenseDuplicateGroup("b", listOf(first, second), listOf(alternate), true)), 2, 0, 0)

        assertTrue(TwinSenseCleanupPlanner.tracksToRemove(acousticResult).isEmpty())
        assertTrue(TwinSenseCleanupPlanner.tracksToRemove(alternateResult).isEmpty())
    }

    private fun track(id: String, title: String = "Track", artist: String = "Artist", bitrate: Int = 0) = MusicTrack(
        id = id, uri = "content://music/$id", title = title, artist = artist, album = "Album",
        albumArtist = artist, genre = "Electronic", durationMs = 30_000L, trackNumber = 1,
        year = 2025, mimeType = "audio/mpeg", sizeBytes = 1024L, modifiedAt = 1L,
        folder = "Music", artworkUri = if (bitrate > 0) "/artwork/$id.jpg" else null,
        addedAt = 1L, isFavorite = false, playCount = 0, lastPlayedAt = null,
        bitrate = bitrate, sampleRate = 44_100, channelCount = 2
    )
}
