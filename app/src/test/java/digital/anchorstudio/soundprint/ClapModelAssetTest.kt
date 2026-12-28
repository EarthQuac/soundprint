package digital.anchorstudio.soundprint

import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.security.MessageDigest
import java.util.concurrent.CancellationException
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ClapModelAssetTest {
    @get:Rule val cache = TemporaryFolder()
    private val bytes = ByteArray(530_009) { (it * 13).toByte() }
    private val expected = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it) }

    @Test fun mappedSplitVerifiesOnlyTheEntryAndPassesItsFullBufferToOnnx() {
        val apk = cache.newFile("split.apk")
        apk.writeBytes(ByteArray(137) + bytes + ByteArray(37))
        val reports = mutableListOf<ClapModelProgress>()
        val model = withVerifiedClapAsset(
            expected, cache.root,
            mapAsset = {
                apk.inputStream().use { it.channel.map(FileChannel.MapMode.READ_ONLY, 137L, bytes.size.toLong()) }
            },
            openAsset = { error("Unexpected extraction") },
            progress = { reports.add(it) },
            fromBuffer = { it },
            fromFile = { error("Unexpected copy") }
        )
        check(model.isDirect && model.position() == 0 && model.remaining() == bytes.size)
        check(ByteArray(bytes.size).also { model.get(it) }.contentEquals(bytes))
        check(reports.size > 1 && reports.last().percent == 100)
        check(cache.root.listFiles()!!.single() == apk)
    }

    @Test fun corruptMappingCannotBypassVerificationThroughFallback() {
        var extracted = false
        val failure = assertThrows(IllegalStateException::class.java) {
            withVerifiedClapAsset<Unit>(
                expected, cache.root, { ByteBuffer.wrap(bytes.copyOf(24)) },
                { extracted = true; bytes.inputStream() }, {},
                { throw AssertionError("Unverified buffer") }, { throw AssertionError("Unverified file") }
            )
        }
        check(!extracted && failure.message.orEmpty().contains("verification"))
    }

    private fun fallback(
        input: ByteArray,
        progress: (ClapModelProgress) -> Unit = {},
        consume: (File) -> Unit
    ) = withVerifiedClapAsset(
        expected, cache.root, { throw IOException("Compressed asset") },
        { input.inputStream() }, progress, { error("Unexpected mapping") }, consume
    )

    @Test fun fallbackIsVerifiedAndRemovedEvenOnFailureOrCancellation() {
        var opened = false
        fallback(bytes) {
            check(it.readBytes().contentEquals(bytes))
            opened = true
        }
        check(opened && cache.root.listFiles()!!.isEmpty())
        assertThrows(IllegalStateException::class.java) {
            fallback(bytes.copyOf(3)) { throw AssertionError("Corrupt file") }
        }
        assertThrows(CancellationException::class.java) {
            fallback(bytes, { throw CancellationException() }) { throw AssertionError("Cancelled") }
        }
        assertThrows(IOException::class.java) {
            fallback(bytes) { throw IOException("Session creation failed") }
        }
        check(cache.root.listFiles()!!.isEmpty())
    }
}
