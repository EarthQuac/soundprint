package digital.anchorstudio.soundprint

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import java.nio.ByteBuffer
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.ensureActive

/** One extractor and synchronous codec per track. Seek before decoding, drop
 * codec preroll by timestamp, then cap PCM by actual frame count. */
internal class ScanAudioReader private constructor(
    private val extractor: MediaExtractor,
    private val decoder: MediaCodec,
    private val originUs: Long,
    val durationMs: Long,
    private var outputRate: Int,
    private var outputChannels: Int,
    private val timing: ScanTiming?
) {
    companion object {
        suspend fun <T> useTrack(context: Context, track: MusicTrack, timing: ScanTiming? = null, read: suspend (ScanAudioReader) -> T): T {
            val extractor = MediaExtractor()
            try {
                extractor.setDataSource(context, Uri.parse(track.uri), null)
                val index = (0 until extractor.trackCount).first { i ->
                    extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME).orEmpty().startsWith("audio/")
                }
                val format = extractor.getTrackFormat(index)
                extractor.selectTrack(index)
                val duration = if (format.containsKey(MediaFormat.KEY_DURATION))
                    format.getLong(MediaFormat.KEY_DURATION) / 1000 else 0L
                val length = duration.takeIf { it > 0L } ?: track.durationMs.coerceAtLeast(0)
                require(length <= 12L * 60 * 60 * 1000)
                val decoder = MediaCodec.createDecoderByType(requireNotNull(format.getString(MediaFormat.KEY_MIME)))
                try {
                    decoder.configure(format, null, null, 0)
                    decoder.start()
                    return read(ScanAudioReader(extractor, decoder, extractor.sampleTime.coerceAtLeast(0), length,
                        format.getInteger(MediaFormat.KEY_SAMPLE_RATE), format.getInteger(MediaFormat.KEY_CHANNEL_COUNT), timing))
                } finally {
                    runCatching { decoder.stop() }
                    decoder.release()
                }
            } finally {
                extractor.release()
            }
        }
    }

    private val samples = FloatArray(8192)
    private var outputEncoding = AudioFormat.ENCODING_PCM_16BIT
    private var used = false

    suspend fun decode(
        section: ScanSection?,
        onProgress: (Int) -> Unit = {},
        consume: (FloatArray, Int, Int) -> Boolean
    ) {
        coroutineContext.ensureActive()
        val start = System.nanoTime()
        val meter = timing
        val previous = if (meter == null) 0L else meter.readNs + meter.signalNs
        fun accept(count: Int) = if (meter == null) consume(samples, count, outputRate)
            else meter.signal { consume(samples, count, outputRate) }
        val startUs = originUs + (section?.start ?: 0L) * 1000L
        if (used) decoder.flush()
        if (used || startUs > originUs) {
            val seek = (startUs - 250_000L).coerceAtLeast(originUs)
            extractor.seekTo(seek, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            // A provider that ignored a seek must not turn each section into a full decode.
            check(extractor.sampleTime in (startUs - 5_000_000L)..(startUs + 250_000L) && extractor.sampleTime >= 0)
        }
        used = true
        val info = MediaCodec.BufferInfo()
        var inputEnded = false
        var outputEnded = false
        var lastProgress = -1
        var taken = 0L
        var started = false

        var lastOutput = System.nanoTime()
        while (!outputEnded) {
            // Limit stalled decoders, not the total runtime of a long, progressing song.
            check(System.nanoTime() - lastOutput < 120_000_000_000L) { "Audio decoder stalled." }
            coroutineContext.ensureActive()
            if (!inputEnded) {
                val inputIndex = decoder.dequeueInputBuffer(10_000)
                if (inputIndex >= 0) {
                    val input = decoder.getInputBuffer(inputIndex) ?: error("Audio decoder input buffer is unavailable.")
                    input.clear()
                    val size = meter?.read { extractor.readSampleData(input, 0) } ?: extractor.readSampleData(input, 0)
                    if (size < 0) {
                        decoder.queueInputBuffer(inputIndex, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        inputEnded = true
                    } else {
                        val presentationTime = extractor.sampleTime.coerceAtLeast(0L)
                        decoder.queueInputBuffer(inputIndex, 0, size, presentationTime, 0)
                        extractor.advance()
                    }
                }
            }

            when (val outputIndex = decoder.dequeueOutputBuffer(info, 10_000)) {
                MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    val outputFormat = decoder.outputFormat
                    if (outputFormat.containsKey(MediaFormat.KEY_SAMPLE_RATE)) outputRate = outputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    if (outputFormat.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) outputChannels = outputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    if (outputFormat.containsKey(MediaFormat.KEY_PCM_ENCODING)) outputEncoding = outputFormat.getInteger(MediaFormat.KEY_PCM_ENCODING)
                }
                MediaCodec.INFO_TRY_AGAIN_LATER -> Unit
                else -> if (outputIndex >= 0) {
                    try {
                        if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                            val output = checkNotNull(decoder.getOutputBuffer(outputIndex))
                            require(outputRate > 0)
                            val target = section?.let { it.length * outputRate / 1000L } ?: Long.MAX_VALUE
                            val presentation = info.presentationTimeUs
                            if (!started) check(section == null || presentation <= startUs + 250_000L) {
                                "Audio seek landed after requested section."
                            }
                            var skip = if (started || section == null) 0L else
                                ((startUs - presentation).coerceAtLeast(0) * outputRate + 500_000L) / 1_000_000L
                            var count = 0
                            readPcm(output, info.offset, info.size, outputChannels, outputEncoding) { value ->
                                if (skip > 0L) {
                                    skip--
                                    return@readPcm true
                                }
                                started = true
                                taken++
                                samples[count++] = value
                                if (count == samples.size || taken == target) {
                                    coroutineContext.ensureActive()
                                    if (!accept(count) || taken == target) {
                                        outputEnded = true
                                        false
                                    } else {
                                        count = 0
                                        true
                                    }
                                } else true
                            }
                            if (count > 0 && !outputEnded) {
                                outputEnded = !accept(count)
                            }
                            lastOutput = System.nanoTime()
                            if (durationMs > 0L && info.presentationTimeUs >= 0L) {
                                val progress = ((if (section == null) info.presentationTimeUs / (durationMs * 1000.0) else taken * 1000.0 / outputRate / section.length) * 100.0).toInt().coerceIn(0, 99)
                                if (progress != lastProgress) { lastProgress = progress; onProgress(progress) }
                            }
                        }
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputEnded = true
                    } finally {
                        decoder.releaseOutputBuffer(outputIndex, false)
                    }
                }
            }
        }
        val expected = section?.let { it.length * outputRate / 1000 }
        if (expected != null && durationMs > 0) {
            check(taken >= expected * 95 / 100) { "Incomplete audio section." }
        }
        require(taken > 0)
        if (meter != null) {
            meter.sampledMs += taken * 1000 / outputRate
            meter.decodeNs += System.nanoTime() - start - (meter.readNs + meter.signalNs - previous)
        }
        onProgress(100)
    }

    private inline fun readPcm(
        buffer: ByteBuffer, offset: Int, size: Int, channels: Int, encoding: Int, emit: (Float) -> Boolean
    ) {
        val data = buffer.duplicate().order(java.nio.ByteOrder.LITTLE_ENDIAN)
        data.position(offset)
        data.limit(offset + size)
        val bytesPerSample = when (encoding) {
            AudioFormat.ENCODING_PCM_FLOAT, AudioFormat.ENCODING_PCM_32BIT -> 4
            AudioFormat.ENCODING_PCM_24BIT_PACKED -> 3
            AudioFormat.ENCODING_PCM_8BIT -> 1
            AudioFormat.ENCODING_PCM_16BIT -> 2
            else -> error("TwinSense received an unsupported decoded PCM sample format: $encoding")
        }
        require(channels in 1..256) { "Invalid PCM channel count." }
        val channelCount = channels
        val frameBytes = bytesPerSample * channelCount
        while (data.remaining() >= frameBytes) {
            var sum = 0.0
            repeat(channelCount) {
                val value = when (encoding) {
                    AudioFormat.ENCODING_PCM_FLOAT -> data.float.toDouble()
                    AudioFormat.ENCODING_PCM_8BIT -> ((data.get().toInt() and 0xff) - 128) / 128.0
                    AudioFormat.ENCODING_PCM_16BIT -> data.short.toDouble() / 32768.0
                    AudioFormat.ENCODING_PCM_24BIT_PACKED -> {
                        val b0 = data.get().toInt() and 0xff
                        val b1 = data.get().toInt() and 0xff
                        val b2 = data.get().toInt()
                        val signed = (b2 shl 16) or (b1 shl 8) or b0
                        (if (signed and 0x800000 != 0) signed or -0x1000000 else signed) / 8_388_608.0
                    }
                    AudioFormat.ENCODING_PCM_32BIT -> data.int.toDouble() / 2_147_483_648.0
                    else -> error("TwinSense received an unsupported decoded PCM sample format: $encoding")
                }
                sum += value.coerceIn(-1.0, 1.0)
            }
            if (!emit((sum / channelCount).toFloat())) break
        }
    }

}
