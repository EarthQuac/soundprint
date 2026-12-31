package digital.anchorstudio.soundprint

import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.ServerSocket
import java.net.URL
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LinkAudioTransferTest {
    @Test fun downloadsRedirectWithNoSuffixOverLoopback() {
        val bytes = ByteArray(78000) { (it % 128).toByte() }
        val sink = ByteArrayOutputStream()
        val reports = mutableListOf<Long>()
        val server = ServerSocket(0, 2, InetAddress.getByName("127.0.0.1"))
        server.use {
            val serve = FutureTask<Unit> {
                repeat(2) { index ->
                    server.accept().use { client ->
                        client.soTimeout = 5000
                        val request = client.getInputStream().bufferedReader()
                        val path = if (index == 0) "/start" else "/blob"
                        check(request.readLine().startsWith("GET $path "))
                        while (!request.readLine().isNullOrEmpty()) Unit
                        val out = client.getOutputStream()
                        if (index == 0) {
                            out.write("HTTP/1.1 302 Found\r\nLocation: /blob\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                        } else {
                            out.write("HTTP/1.1 200 OK\r\nContent-Type: audio/mpeg; charset=binary\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray())
                            out.write(bytes)
                        }
                    }
                }
            }
            Thread(serve).apply { isDaemon = true }.start()
            runBlocking {
                downloadLink("https://example.test/start", { url ->
                    assertEquals("https", url.protocol)
                    URL("http", "127.0.0.1", server.localPort, url.path).openConnection() as HttpURLConnection
                }, { file ->
                    assertEquals(LinkFile("SoundPrint-audio.mp3", "audio/mpeg"), file)
                    sink
                }, { false }) { total, _ -> reports += total }
            }
            serve.get(5, TimeUnit.SECONDS)
        }
        assertArrayEquals(bytes, sink.toByteArray())
        assertEquals(bytes.size.toLong(), reports.last())
    }

    @Test fun resolvesMdnAndOggNamesAndRejectsWebPages() {
        val mp3 = URL("https://developer.mozilla.org/shared-assets/audio/t-rex-roar.mp3?token=private")
        val ogg = URL("https://upload.wikimedia.org/wikipedia/commons/c/c8/Example.ogg")
        assertEquals(LinkFile("t-rex-roar.mp3", "audio/mpeg"), linkFile(mp3, mp3, "application/octet-stream"))
        assertEquals(LinkFile("Example.ogg", "audio/ogg"), linkFile(ogg, ogg, "application/ogg"))
        assertThrows(LinkImportError::class.java) { linkFile(mp3, mp3, "text/html; charset=utf-8") }
    }

    @Test fun rejectsTruncationOversizeEmptyAndInsecureRedirectWithoutExposingUrl() {
        fun fail(code: Int, size: Long, data: ByteArray = byteArrayOf(1)): Exception {
            val error = runCatching {
                runBlocking {
                    downloadLink("https://example.test/one.mp3?secret=abc", { url ->
                        object : HttpURLConnection(url) {
                            override fun connect() {}
                            override fun usingProxy() = false
                            override fun disconnect() {}
                            override fun getResponseCode() = code
                            override fun getContentLengthLong() = size
                            override fun getInputStream() = data.inputStream()
                            override fun getHeaderField(name: String?) = if (name == "Location") "http://example.test/plain" else "audio/mpeg"
                        }
                    }, { ByteArrayOutputStream() }, { false }) { _, _ -> }
                }
            }.exceptionOrNull() as Exception
            assertFalse(linkFailure(error, "failed").contains("secret"))
            return error
        }
        assertTrue(fail(200, 2) is RetryableDownload)
        assertTrue(fail(200, 0, byteArrayOf()) is LinkImportError)
        assertTrue(fail(200, BoundedZipReader.MAX_ENTRY_BYTES + 1) is LinkImportError)
        assertTrue(fail(302, 0) is LinkImportError)
        assertTrue(linkFailure(fail(403, 0), "failed").contains("403"))
        assertTrue(fail(503, 0) is RetryableDownload)
        assertEquals("failed", linkFailure(java.io.IOException("secret"), "failed"))
    }
}
