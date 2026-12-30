package digital.anchorstudio.soundprint

import android.net.Uri
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.runBlocking
import org.junit.Test

/** Exercise the Android asset reader, decoder and native session without a Play Store or network. */
class ClapOfflineModelTest {
    @Test fun newAudioAndCachedEmbeddingWorkOffline() = runBlocking {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File.createTempFile("clap-test-", ".wav", app.cacheDir)
        try {
            // A silent first window, one full signal window and a half-second tail.
            val size = (40 * 32_000 + 16_000) * 2
            val wav = ByteBuffer.allocate(44 + size).order(ByteOrder.LITTLE_ENDIAN)
            wav.put("RIFF".toByteArray()).putInt(size + 36).put("WAVEfmt ".toByteArray())
            wav.putInt(16).putShort(1).putShort(1).putInt(32_000).putInt(64_000)
            wav.putShort(2).putShort(16).put("data".toByteArray()).putInt(size)
            repeat(size / 2) { wav.putShort((if (it < 640_000) 0 else (it % 128 - 64) * 96).toShort()) }
            file.writeBytes(wav.array())
            val track = MusicTrack(
                id = "local-test", uri = Uri.fromFile(file).toString(), title = "Test",
                artist = "", album = "", albumArtist = "", genre = "", durationMs = 2_000 /* deliberately stale */,
                trackNumber = 0, year = 0, mimeType = "audio/wav", sizeBytes = file.length(),
                modifiedAt = file.lastModified(), folder = "", artworkUri = null, addedAt = 0L,
                isFavorite = false, playCount = 0, lastPlayedAt = null
            )
            val reports = mutableListOf<ClapModelProgress>()
            val result = ClapOnnxEngine(app).use { engine ->
                engine.prepare { reports.add(it) }
                engine.analyse(track)
            }
            check(reports.any { it.phase == "Verifying offline model" && it.percent == 100 })
            check(reports.last().phase == "Initializing offline model" && reports.last().percent == 100)
            check(result.embedding.isNotEmpty() && result.embedding.all { it.isFinite() })
            val vocals = checkNotNull(result.evidence)
            val refreshed = ClapOnnxEngine(app).use { it.classify(result.embedding, vocals) }
            check(refreshed.evidence == vocals)
            check(refreshed.scores.keys == result.scores.keys)
        } finally {
            file.delete()
        }
    }
}
