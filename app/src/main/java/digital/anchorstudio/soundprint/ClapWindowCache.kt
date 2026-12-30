package digital.anchorstudio.soundprint

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.security.MessageDigest

/**
 * Private, disposable cache for unfinished work. Replay the decoder from the start
 * to preserve codec priming and resampling phase. Only skip ONNX when the actual
 * PCM, source, model and vector checksum match. Never persist waveform samples.
 */
internal class ClapWindowCache(
    root: File, identity: List<String>, private val dimension: Int
) : AutoCloseable {
    private val hash = MessageDigest.getInstance("SHA-256")
    private val scratch = ByteBuffer.allocate(32 * 1024)
    private val source = run {
        for (field in identity) {
            val bytes = field.toByteArray()
            hash.update(ByteBuffer.allocate(4).putInt(bytes.size).array())
            hash.update(bytes)
        }
        hash.digest()
    }
    private val file = File(root, source.joinToString("") { "%02x".format(it) })
    private val size = 32 + dimension * 4
    private var handle: RandomAccessFile? = try {
        root.mkdirs()
        RandomAccessFile(file, "rw")
    } catch (_: IOException) { null }

    fun vector(index: Int, samples: FloatArray, infer: () -> FloatArray): FloatArray {
        val data = handle ?: return infer()
        if (index !in 0..4095) return infer()
        val offset = index.toLong() * size
        hash.update(source)
        hash.update(ByteBuffer.allocate(8).putInt(index).putInt(samples.size).array())
        val floats = scratch.asFloatBuffer()
        var pos = 0
        while (pos < samples.size) {
            val count = minOf(floats.capacity(), samples.size - pos)
            floats.clear()
            floats.put(samples, pos, count)
            hash.update(scratch.array(), 0, count * 4)
            pos += count
        }
        val key = hash.digest()
        val bytes = ByteArray(size)
        val vector = ByteBuffer.wrap(bytes, 32, size - 32).asFloatBuffer()
        fun checksum(): ByteArray {
            hash.update(key)
            hash.update(bytes, 32, size - 32)
            return hash.digest()
        }
        try {
            if (data.length() >= offset + size) {
                data.seek(offset)
                data.readFully(bytes)
                if (checksum().contentEquals(bytes.copyOf(32))) {
                    val result = FloatArray(dimension)
                    vector.get(result)
                    if (result.all(Float::isFinite)) return result
                }
            }
        } catch (_: IOException) { close() }
        val result = infer()
        require(result.size == dimension)
        if (handle != null) try {
            vector.rewind()
            vector.put(result)
            checksum().copyInto(bytes)
            data.seek(offset)
            data.write(bytes)
        } catch (_: IOException) { close() }
        return result
    }

    fun discard() {
        close()
        file.delete()
    }

    override fun close() {
        try { handle?.close() } catch (_: IOException) { /* best effort */ }
        handle = null
    }

    companion object {
        fun directory(cacheDir: File) = File(cacheDir, "clap-partial")
    }
}
