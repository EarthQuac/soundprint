package digital.anchorstudio.soundprint

import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin
import kotlinx.coroutines.runBlocking
import org.junit.Test

/** Paired cold audio passes on the same deterministic four-minute test signal.
 * Report wall time without a hardware-specific pass/fail performance threshold. */
class ScanSamplingDeviceTest {
    @Test fun compareSampledAndSequentialAudio() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val app = instrumentation.targetContext
        val file = File.createTempFile("sample-comparison", ".wav", app.cacheDir)
        try {
            val bytes = 240 * 32_000 * 2
            val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
            header.put("RIFF".toByteArray()).putInt(bytes + 36).put("WAVEfmt ".toByteArray())
            header.putInt(16).putShort(1).putShort(1).putInt(32_000).putInt(64_000)
            header.putShort(2).putShort(16).put("data".toByteArray()).putInt(bytes)
            val block = ByteBuffer.allocate(64_000).order(ByteOrder.LITTLE_ENDIAN)
            file.outputStream().buffered().use { out ->
                out.write(header.array())
                repeat(240) { second ->
                    block.clear()
                    repeat(32_000) { i ->
                        val frequency = 150 + ((second * 13 + i / 8000) % 29) * 30
                        block.putShort((12000 * sin(2 * PI * i * frequency / 32_000)).toInt().toShort())
                    }
                    out.write(block.array())
                }
            }
            val track = MusicTrack(
                id = "scan-benchmark", uri = Uri.fromFile(file).toString(), title = "Signal",
                artist = "", album = "", albumArtist = "", genre = "", durationMs = 2_000,
                trackNumber = 0, year = 0, mimeType = "audio/wav", sizeBytes = file.length(),
                modifiedAt = file.lastModified(), folder = "", artworkUri = null, addedAt = 0L,
                isFavorite = false, playCount = 0, lastPlayedAt = null
            )
            fun report(message: String) = instrumentation.sendStatus(2, Bundle().apply {
                putString("stream", "\nSCAN_BENCH $message\n")
            })
            val twin = TwinSenseFingerprintEngine(app)
            var start = SystemClock.elapsedRealtime()
            val sequential = ScanAudioReader.useTrack(app, track) { reader ->
                val stream = TwinSenseStream(32_000)
                reader.decode(null) { pcm, count, rate ->
                    check(rate == 32_000)
                    stream.add(pcm, count)
                    true
                }
                stream.finish(track)
            }
            val fullMs = SystemClock.elapsedRealtime() - start
            start = SystemClock.elapsedRealtime()
            val sampled = twin.create(track)
            val sampleMs = SystemClock.elapsedRealtime() - start
            report("TwinSense fullMs=$fullMs sampleMs=$sampleMs frames=${sequential.frameCount}/${sampled.frameCount}")
            check(sampled.durationMs == sequential.durationMs && sampled.durationMs == 240_000L)
            check(sampled.frameCount in setOf(200, 280) && sequential.frameCount == 960)
            val frames = TwinSenseFingerprintComparator.decompress(sequential)
            val clips = TwinSenseFingerprintComparator.decompress(sampled)
            ScanSampling.twin(240_000).initial.forEachIndexed { i, section ->
                val from = (section.start / 250).toInt() * 24
                check(frames.copyOfRange(from, from + 40 * 24).contentEquals(
                    clips.copyOfRange(i * 40 * 24, (i + 1) * 40 * 24))) { "Wrong sample at ${section.start}" }
            }
            ClapOnnxEngine(app).use { engine ->
                engine.prepare()
                val catalog = ClapVibeCatalog(app)
                val full = ClapTrackAccumulator()
                var passes = 0
                start = SystemClock.elapsedRealtime()
                ClapPcmDecoder(app).decode(track, {}) { samples ->
                    val vector = engine.encode(samples)
                    full.add(vector, samples.size, catalog.vocalContrast(vector))
                    passes++
                }
                val baseline = engine.classify(full.embedding(), full.evidence())
                val fullMoodMs = SystemClock.elapsedRealtime() - start
                start = SystemClock.elapsedRealtime()
                val actual = engine.analyse(track)
                val sampledMoodMs = SystemClock.elapsedRealtime() - start
                val similarity = checkNotNull(ClapVibeMath.cosineSimilarity(baseline.embedding, actual.embedding))
                report("Mood fullMs=$fullMoodMs sampleMs=$sampledMoodMs cosine=$similarity " +
                    "labels=${baseline.scores.keys}/${actual.scores.keys}")
                check(passes == 12 && similarity.isFinite())
            }
        } finally {
            file.delete()
        }
        Unit
    }
}
