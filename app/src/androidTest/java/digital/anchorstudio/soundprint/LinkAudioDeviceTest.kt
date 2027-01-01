package digital.anchorstudio.soundprint

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import java.net.HttpURLConnection
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LinkAudioDeviceTest {
    @get:org.junit.Rule val age = ScanDeviceTestAge()

    @Test fun shortDownloadSurvivesReplayAndAppearsAtTopOfHome() {
        val app = ApplicationProvider.getApplicationContext<Context>()
        val repo = MusicLibraryRepository.getInstance(app)
        val directory = File(app.cacheDir, "link-test-" + UUID.randomUUID())
        val checkpoint = ImportMediaCheckpoint(directory, 0)
        // One second of silent 16-bit PCM. Only the server response is simulated.
        val wav = ByteBuffer.allocate(16044).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray()).putInt(16036).put("WAVEfmt ".toByteArray()).putInt(16)
            putShort(1).putShort(1).putInt(8000).putInt(16000).putShort(2).putShort(16)
            put("data".toByteArray()).putInt(16000)
        }.array()
        var requests = 0
        val importer = LinkAudioImport(app, checkpoint) { url ->
            requests++
            object : HttpURLConnection(url) {
                override fun connect() {}
                override fun usingProxy() = false
                override fun disconnect() {}
                override fun getResponseCode() = 200
                override fun getContentLengthLong() = -1L
                override fun getInputStream() = wav.inputStream()
                override fun getHeaderField(name: String?) = "audio/wav"
            }
        }
        try {
            runBlocking(Dispatchers.IO) {
                var bytes = 0L
                suspend fun importClip() = importer.run("https://example.test/clip.wav", repo, false,
                    { false }, { count, _ -> bytes = count }, {})
                val (result, title) = importClip()
                assertEquals(1, result.imported)
                assertEquals(wav.size.toLong(), bytes)
                val first = repo.tracks(sort = TrackSort.DATE_ADDED, ascending = false).first()
                assertEquals(first.title, title)
                assertTrue(first.durationMs in 900L..1100L)
                assertEquals(0, first.playCount)
                assertNull(first.lastPlayedAt)
                assertArrayEquals(wav, app.contentResolver.openInputStream(Uri.parse(first.uri))!!.use { it.readBytes() })
                val replay = importClip()
                assertEquals(1, replay.first.updated)
                assertEquals(1, requests)
                assertEquals(first.id, repo.tracks(sort = TrackSort.DATE_ADDED, ascending = false).first().id)
            }
        } finally {
            checkpoint.read()?.uris?.singleOrNull()?.let { app.contentResolver.delete(it, null, null) }
            directory.deleteRecursively()
        }
    }
}
