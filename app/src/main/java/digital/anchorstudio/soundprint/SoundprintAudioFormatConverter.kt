package digital.anchorstudio.soundprint

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaCodecList
import android.media.MediaMuxer
import android.media.MediaCodecInfo
import io.github.yuroyami.kiteaudio.codec.AudioKodec
import io.github.yuroyami.kiteaudio.codec.AudioSink
import io.github.yuroyami.kiteaudio.codec.EncodeTarget
import io.github.yuroyami.kiteaudio.core.AudioFormat as KiteAudioFormat
import io.github.yuroyami.kiteaudio.core.PcmSource
import android.net.Uri
import java.io.File
import java.io.RandomAccessFile
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal enum class SoundprintAudioExportFormat(
    val label: String,
    val extension: String,
    val mimeType: String
) {
    WAV("WAV · Lossless", "wav", "audio/wav"),
    FLAC("FLAC · Lossless", "flac", "audio/flac"),
    MP3("MP3 · Lossy", "mp3", "audio/mpeg"),
    M4A("AAC · M4A", "m4a", "audio/mp4")
}

internal fun availableSoundprintAudioExportFormats(context: Context): List<SoundprintAudioExportFormat> {
    val formats = mutableListOf(SoundprintAudioExportFormat.WAV, SoundprintAudioExportFormat.FLAC, SoundprintAudioExportFormat.MP3)
    val codecs = MediaCodecList(MediaCodecList.REGULAR_CODECS)
    val hasAacEncoder = runCatching { codecs.codecInfos.any { info -> info.isEncoder && info.supportedTypes.any { it.equals("audio/mp4a-latm", ignoreCase = true) } } }.getOrDefault(false)
    if (hasAacEncoder) formats += SoundprintAudioExportFormat.M4A
    return formats
}

/**
 * Converts a track to a real encoded format. WAV is PCM; FLAC and MP3 use
 * KiteAudio's pure-Kotlin encoders; AAC-LC is encoded by Android MediaCodec.
 */
internal suspend fun convertAudio(
    context: Context,
    source: Uri,
    destination: Uri,
    format: SoundprintAudioExportFormat
): Long = withContext(Dispatchers.IO) {
    require(!isSameAudioFile(context, source, destination)) {
        "Choose a new destination. The original audio file cannot be overwritten."
    }
    require(source != destination) { "Choose a new destination. The original audio cannot be overwritten." }
    val decoded = File.createTempFile("soundprint-decode-", ".wav", context.cacheDir)
    val encoded = File.createTempFile("soundprint-encode-", ".${format.extension}", context.cacheDir)
    var destinationOpened = false
    try {
        decodeToWav(context, source, decoded)
        when (format) {
            SoundprintAudioExportFormat.WAV -> decoded.copyTo(encoded, overwrite = true)
            SoundprintAudioExportFormat.FLAC,
            SoundprintAudioExportFormat.MP3 -> encodeWavWithKite(decoded, encoded, format)
            SoundprintAudioExportFormat.M4A -> encodeWav(context, decoded, encoded, format)
        }
        val output = context.contentResolver.openOutputStream(destination, "wt")
            ?: error("Android could not create the converted audio file.")
        destinationOpened = true
        output.use { target -> encoded.inputStream().buffered().use { it.copyTo(target, 128 * 1024) }; target.flush() }
        encoded.length()
    } catch (failure: Exception) {
        if (destinationOpened) runCatching { context.contentResolver.delete(destination, null, null) }
        throw failure
    } finally {
        decoded.delete()
        encoded.delete()
    }
}

private fun encodeWavWithKite(wav: File, destination: File, format: SoundprintAudioExportFormat) {
    val pcm = WavPcmSource(wav)
    val target = when (format) {
        SoundprintAudioExportFormat.FLAC -> EncodeTarget.flac(bitDepth = 16, effort = 5)
        SoundprintAudioExportFormat.MP3 -> EncodeTarget.mp3(bitrate = 192_000)
        else -> error("Unsupported pure-Kotlin encoder target: $format")
    }
    pcm.use { source -> FileAudioSink(destination).use { sink -> AudioKodec.encode(source, target, sink) } }
}

private class WavPcmSource(private val file: File) : PcmSource, AutoCloseable {
    private val input = RandomAccessFile(file, "r")
    override val format: KiteAudioFormat
    override val frameCount: Long
    private val channels: Int
    private val dataBytes: Long
    private var bytesRead = 0L

    init {
        input.seek(22L)
        channels = java.lang.Short.reverseBytes(input.readShort()).toInt() and 0xffff
        val sampleRate = Integer.reverseBytes(input.readInt())
        input.seek(34L)
        val bitDepth = java.lang.Short.reverseBytes(input.readShort()).toInt() and 0xffff
        require(bitDepth == 16) { "The intermediate PCM must be 16-bit." }
        input.seek(40L)
        dataBytes = Integer.toUnsignedLong(Integer.reverseBytes(input.readInt()))
        require(channels in 1..2 && dataBytes % (channels * 2L) == 0L) {
            "The WAV stream has an unsupported channel layout or sample count."
        }
        format = KiteAudioFormat(sampleRate, channels)
        frameCount = dataBytes / (channels * 2L)
        input.seek(44L)
    }

    override fun read(into: FloatArray, offset: Int, frames: Int): Int {
        require(offset >= 0 && frames >= 0 && offset <= into.size - frames * channels)
        val remainingFrames = (dataBytes - bytesRead) / (channels * 2L)
        val count = minOf(frames.toLong(), remainingFrames).toInt()
        val samples = count * channels
        for (i in 0 until samples) {
            val low = input.read()
            val high = input.read()
            if (low < 0 || high < 0) error("The intermediate WAV ended unexpectedly.")
            val value = ((high shl 8) or low).toShort().toInt()
            into[offset + i] = value / 32768f
        }
        bytesRead += samples * 2L
        return count
    }
    override fun close() { input.close() }
}

private class FileAudioSink(file: File) : AudioSink {
    private val output = RandomAccessFile(file, "rw")
    override val canPatch: Boolean = true
    override val position: Long get() = output.filePointer
    init { output.setLength(0L) }
    override fun write(bytes: ByteArray, offset: Int, count: Int) { output.write(bytes, offset, count) }
    override fun patchAt(position: Long, bytes: ByteArray, offset: Int, count: Int) {
        val previous = output.filePointer
        output.seek(position)
        output.write(bytes, offset, count)
        output.seek(previous)
    }
    override fun close() { output.close() }
}
private fun encodeWav(context: Context, wav: File, destination: File, format: SoundprintAudioExportFormat) {
    val input = RandomAccessFile(wav, "r")
    val sampleRate: Int
    val channels: Int
    val dataBytes: Long
    input.use {
        require(String(ByteArray(4).also { b -> it.readFully(b) }, Charsets.US_ASCII) == "RIFF") { "Invalid intermediate WAV." }
        it.seek(22L)
        channels = java.lang.Short.reverseBytes(it.readShort()).toInt() and 0xffff
        sampleRate = Integer.reverseBytes(it.readInt())
        it.seek(40L)
        dataBytes = Integer.toUnsignedLong(Integer.reverseBytes(it.readInt()))
        it.seek(44L)
    }
    require(channels in 1..2) { "Audio export supports mono and stereo tracks." }
    require(sampleRate in 8_000..48_000 || format == SoundprintAudioExportFormat.WAV) {
        "FLAC and AAC export currently support sample rates up to 48 kHz."
    }
    val mime = if (format == SoundprintAudioExportFormat.FLAC) "audio/flac" else "audio/mp4a-latm"
    val codecFormat = MediaFormat.createAudioFormat(mime, sampleRate, channels).apply {
        if (format == SoundprintAudioExportFormat.M4A) setInteger(MediaFormat.KEY_BIT_RATE, 192_000)
        setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 64 * 1024)
        setInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
        if (format == SoundprintAudioExportFormat.M4A) setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
    }
    val codecName = MediaCodecList(MediaCodecList.REGULAR_CODECS).findEncoderForFormat(codecFormat)
        ?: error("This device does not provide a compatible ${format.label} encoder.")
    val encoder = MediaCodec.createByCodecName(codecName)
    var muxer: MediaMuxer? = null
    var muxerStarted = false
    var trackIndex = -1
    var flacHeaderWritten = false
    var inputEnded = false
    var outputEnded = false
    var queuedBytes = 0L
    val frameBytes = channels * 2
    try {
        if (format == SoundprintAudioExportFormat.M4A) {
            muxer = MediaMuxer(destination.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        }
        encoder.configure(codecFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        encoder.start()
        FileInputStream(wav).channel.use { channel ->
            channel.position(44L)
            while (!outputEnded) {
                if (!inputEnded) {
                    val index = encoder.dequeueInputBuffer(10_000)
                    if (index >= 0) {
                        val buffer = encoder.getInputBuffer(index) ?: error("Encoder input buffer unavailable.")
                        buffer.clear()
                        val remaining = dataBytes - queuedBytes
                        if (remaining <= 0L) {
                            encoder.queueInputBuffer(index, 0, 0, queuedBytes * 1_000_000L / (sampleRate * frameBytes), MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputEnded = true
                        } else {
                            val count = minOf(buffer.remaining().toLong(), remaining).toInt()
                            val aligned = count - count % frameBytes
                            require(aligned > 0) { "The encoder returned an input buffer that is too small." }
                            buffer.limit(aligned)
                            var read = 0
                            while (read < aligned) {
                                val n = channel.read(buffer)
                                if (n < 0) break
                                read += n
                            }
                            require(read == aligned) { "The decoded audio ended unexpectedly." }
                            val pts = queuedBytes * 1_000_000L / (sampleRate * frameBytes)
                            encoder.queueInputBuffer(index, 0, aligned, pts, 0)
                            queuedBytes += aligned
                        }
                    }
                }
                val info = MediaCodec.BufferInfo()
                when (val index = encoder.dequeueOutputBuffer(info, 10_000)) {
                    MediaCodec.INFO_TRY_AGAIN_LATER -> Unit
                    MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val outputFormat = encoder.outputFormat
                        if (format == SoundprintAudioExportFormat.M4A) {
                            trackIndex = muxer!!.addTrack(outputFormat)
                            muxer.start()
                            muxerStarted = true
                        } else {
                            val csd = outputFormat.getByteBuffer("csd-0")
                                ?: error("The FLAC encoder did not provide its required STREAMINFO header.")
                            val header = ByteArray(csd.remaining())
                            csd.get(header)
                            require(header.size >= 42 && header.copyOfRange(0, 4).contentEquals("fLaC".toByteArray(Charsets.US_ASCII))) {
                                "The device FLAC encoder returned an invalid stream header."
                            }
                            destination.outputStream().use { it.write(header) }
                            flacHeaderWritten = true
                        }
                    }
                    else -> if (index >= 0) {
                        val buffer = encoder.getOutputBuffer(index)
                        if (buffer != null && info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                            buffer.position(info.offset)
                            buffer.limit(info.offset + info.size)
                            if (format == SoundprintAudioExportFormat.M4A) {
                                require(muxerStarted && trackIndex >= 0) { "AAC encoder did not initialize its MP4 track." }
                                muxer!!.writeSampleData(trackIndex, buffer, info)
                            } else {
                                require(flacHeaderWritten) { "FLAC stream header was not produced." }
                                destination.appendBytes(ByteArray(info.size).also { buffer.get(it) })
                            }
                        }
                        outputEnded = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                        encoder.releaseOutputBuffer(index, false)
                    }
                }
            }
        }
        if (format == SoundprintAudioExportFormat.FLAC) require(flacHeaderWritten && destination.length() > 42L) {
            "The FLAC encoder did not produce a complete audio stream."
        }
        if (format == SoundprintAudioExportFormat.M4A) require(muxerStarted && destination.length() > 0L) {
            "The AAC encoder did not produce an M4A file."
        }
    } finally {
        runCatching { encoder.stop() }
        runCatching { encoder.release() }
        if (muxerStarted) runCatching { muxer?.stop() }
        runCatching { muxer?.release() }
    }
}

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
