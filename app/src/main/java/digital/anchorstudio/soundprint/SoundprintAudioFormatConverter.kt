package digital.anchorstudio.soundprint

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Decodes a supported source audio stream and writes standard 16-bit PCM WAV.
 * This is a real decode/export operation; it never changes the source file.
 */
internal suspend fun convertAudioToWav(
    context: Context,
    source: Uri,
    destination: Uri
): Long = withContext(Dispatchers.IO) {
    require(source != destination) { "Choose a new destination. The original audio cannot be overwritten by conversion." }
    require(!isSameAudioFile(context, source, destination)) {
        "The destination points to the original audio file. Choose a different file."
    }

    val staged = File.createTempFile("soundprint-convert-", ".wav", context.cacheDir)
    var destinationOpened = false
    try {
        decodeToWav(context, source, staged)
        val output = context.contentResolver.openOutputStream(destination, "wt")
            ?: error("Android could not create the converted audio file.")
        destinationOpened = true
        output.use { target ->
            staged.inputStream().buffered().use { input -> input.copyTo(target, 128 * 1024) }
            target.flush()
        }
        staged.length()
    } catch (failure: Exception) {
        if (destinationOpened) runCatching { context.contentResolver.delete(destination, null, null) }
        throw failure
    } finally {
        staged.delete()
    }
}

private fun decodeToWav(context: Context, source: Uri, destination: File) {
    val extractor = MediaExtractor()
    var decoder: MediaCodec? = null
    try {
        extractor.setDataSource(context, source, null)
        val trackIndex = (0 until extractor.trackCount).firstOrNull { index ->
            extractor.getTrackFormat(index).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
        } ?: error("No supported audio stream was found in this file.")
        extractor.selectTrack(trackIndex)
        val inputFormat = extractor.getTrackFormat(trackIndex)
        val mime = inputFormat.getString(MediaFormat.KEY_MIME)
            ?: error("The audio format could not be identified.")
        decoder = MediaCodec.createDecoderByType(mime)
        decoder.configure(inputFormat, null, null, 0)
        decoder.start()

        var sampleRate = inputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        var channels = inputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        require(sampleRate in 8_000..192_000) { "This audio sample rate is not supported for WAV export." }
        require(channels in 1..2) { "WAV export currently supports mono and stereo audio." }

        RandomAccessFile(destination, "rw").use { wav ->
            wav.setLength(0L)
            wav.write(ByteArray(44))
            var pcmBytes = 0L
            var inputEnded = false
            var outputEnded = false
            var pcmEncoding = AudioFormat.ENCODING_PCM_16BIT

            while (!outputEnded) {
                if (!inputEnded) {
                    val inputIndex = decoder.dequeueInputBuffer(10_000)
                    if (inputIndex >= 0) {
                        val inputBuffer = decoder.getInputBuffer(inputIndex)
                            ?: error("The audio decoder did not provide an input buffer.")
                        inputBuffer.clear()
                        val sampleSize = extractor.readSampleData(inputBuffer, 0)
                        if (sampleSize < 0) {
                            decoder.queueInputBuffer(inputIndex, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputEnded = true
                        } else {
                            decoder.queueInputBuffer(inputIndex, 0, sampleSize, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }

                val info = MediaCodec.BufferInfo()
                when (val outputIndex = decoder.dequeueOutputBuffer(info, 10_000)) {
                    MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val outputFormat = decoder.outputFormat
                        sampleRate = outputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        channels = outputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        pcmEncoding = if (outputFormat.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                            outputFormat.getInteger(MediaFormat.KEY_PCM_ENCODING)
                        } else {
                            AudioFormat.ENCODING_PCM_16BIT
                        }
                        require(sampleRate in 8_000..192_000) { "The decoded sample rate is not supported for WAV export." }
                        require(channels in 1..2) { "WAV export currently supports mono and stereo audio." }
                        require(
                            pcmEncoding == AudioFormat.ENCODING_PCM_16BIT ||
                                pcmEncoding == AudioFormat.ENCODING_PCM_FLOAT ||
                                pcmEncoding == AudioFormat.ENCODING_PCM_8BIT
                        ) { "This device returned an unsupported decoded audio format." }
                    }
                    MediaCodec.INFO_TRY_AGAIN_LATER -> Unit
                    else -> if (outputIndex >= 0) {
                        val outputBuffer = decoder.getOutputBuffer(outputIndex)
                        if (outputBuffer != null && info.size > 0 &&
                            info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0
                        ) {
                            outputBuffer.position(info.offset)
                            outputBuffer.limit(info.offset + info.size)
                            val bytes = pcm16Bytes(outputBuffer.slice().order(ByteOrder.LITTLE_ENDIAN), pcmEncoding)
                            require(pcmBytes + bytes.size <= 0xFFFF_FFFFL - 36L) {
                                "The converted WAV would exceed the standard WAV file size limit."
                            }
                            wav.seek(44L + pcmBytes)
                            wav.write(bytes)
                            pcmBytes += bytes.size
                        }
                        outputEnded = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                        decoder.releaseOutputBuffer(outputIndex, false)
                    }
                }
            }
            require(pcmBytes > 0L) { "No audio samples could be decoded from this file." }
            writeWavHeader(wav, sampleRate, channels, pcmBytes)
        }
    } finally {
        runCatching { decoder?.stop() }
        runCatching { decoder?.release() }
        extractor.release()
    }
}

private fun pcm16Bytes(source: ByteBuffer, encoding: Int): ByteArray {
    return when (encoding) {
        AudioFormat.ENCODING_PCM_16BIT -> ByteArray(source.remaining()).also { source.get(it) }
        AudioFormat.ENCODING_PCM_FLOAT -> {
            val output = ByteBuffer.allocate(source.remaining() / 4 * 2).order(ByteOrder.LITTLE_ENDIAN)
            while (source.remaining() >= 4) {
                val sample = source.float.coerceIn(-1f, 1f)
                val value = (sample * if (sample < 0f) 32768f else 32767f).toInt()
                output.putShort(value.toShort())
            }
            output.array()
        }
        AudioFormat.ENCODING_PCM_8BIT -> {
            val output = ByteBuffer.allocate(source.remaining() * 2).order(ByteOrder.LITTLE_ENDIAN)
            while (source.hasRemaining()) {
                val unsigned = source.get().toInt() and 0xff
                output.putShort(((unsigned - 128) shl 8).toShort())
            }
            output.array()
        }
        else -> error("This device returned an unsupported decoded audio format.")
    }
}

private fun writeWavHeader(file: RandomAccessFile, sampleRate: Int, channels: Int, dataSize: Long) {
    val byteRate = sampleRate * channels * 2
    val blockAlign = channels * 2
    val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
    header.put("RIFF".toByteArray(Charsets.US_ASCII))
    header.putInt((36L + dataSize).toInt())
    header.put("WAVE".toByteArray(Charsets.US_ASCII))
    header.put("fmt ".toByteArray(Charsets.US_ASCII))
    header.putInt(16)
    header.putShort(1)
    header.putShort(channels.toShort())
    header.putInt(sampleRate)
    header.putInt(byteRate)
    header.putShort(blockAlign.toShort())
    header.putShort(16)
    header.put("data".toByteArray(Charsets.US_ASCII))
    header.putInt(dataSize.toInt())
    file.seek(0L)
    file.write(header.array())
}
