package digital.anchorstudio.soundprint

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import kotlinx.coroutines.ensureActive
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.coroutines.coroutineContext
import kotlin.math.max

// Frozen full-scan baseline for the device benchmark only.
/** Decode sequentially through codec EOS, even if the library duration is stale or unknown. */
internal class ClapPcmDecoder(private val context: Context) {
    suspend fun decode(track: MusicTrack, afterBuffer: suspend () -> Unit, consume: (FloatArray) -> Unit) {
        val extractor = MediaExtractor()
        var decoder: MediaCodec? = null
        val samples = ClapWindowSamples(consume)
        var sampleRate = track.sampleRate.takeIf { it > 0 } ?: 44_100
        var channels = track.channelCount.takeIf { it > 0 } ?: 2
        try {
            extractor.setDataSource(context, Uri.parse(track.uri), null)
            var format: MediaFormat? = null
            var audioTrack = -1
            for (index in 0 until extractor.trackCount) {
                val candidate = extractor.getTrackFormat(index)
                if (candidate.getString(MediaFormat.KEY_MIME).orEmpty().startsWith("audio/")) {
                    format = candidate
                    audioTrack = index
                    break
                }
            }
            val audioFormat = format ?: error("Android could not find an audio stream in this file.")
            val mime = audioFormat.getString(MediaFormat.KEY_MIME) ?: error("Audio decoder format is unavailable.")
            if (audioFormat.containsKey(MediaFormat.KEY_SAMPLE_RATE)) sampleRate = audioFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            if (audioFormat.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) channels = audioFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            extractor.selectTrack(audioTrack)
            decoder = MediaCodec.createDecoderByType(mime)
            decoder.configure(audioFormat, null, null, 0)
            decoder.start()
            val info = MediaCodec.BufferInfo()
            var inputEnded = false
            var outputEnded = false
            var encoding = AudioFormat.ENCODING_PCM_16BIT
            var outputRate = sampleRate
            var outputChannels = channels
            while (!outputEnded) {
                coroutineContext.ensureActive()
                if (!inputEnded) {
                    val inputIndex = decoder.dequeueInputBuffer(10_000)
                    if (inputIndex >= 0) {
                        val buffer = decoder.getInputBuffer(inputIndex) ?: error("Audio decoder input is unavailable.")
                        buffer.clear()
                        val size = extractor.readSampleData(buffer, 0)
                        val time = extractor.sampleTime
                        if (size < 0) {
                            decoder.queueInputBuffer(inputIndex, 0, 0, max(0L, time), MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputEnded = true
                        } else {
                            decoder.queueInputBuffer(inputIndex, 0, size, max(0L, time), 0)
                            extractor.advance()
                        }
                    }
                }
                when (val outputIndex = decoder.dequeueOutputBuffer(info, 10_000)) {
                    MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val out = decoder.outputFormat
                        if (out.containsKey(MediaFormat.KEY_SAMPLE_RATE)) outputRate = out.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        if (out.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) outputChannels = out.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        if (out.containsKey(MediaFormat.KEY_PCM_ENCODING)) encoding = out.getInteger(MediaFormat.KEY_PCM_ENCODING)
                    }
                    MediaCodec.INFO_TRY_AGAIN_LATER -> Unit
                    else -> if (outputIndex >= 0) {
                        try {
                            if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                                val buffer = checkNotNull(decoder.getOutputBuffer(outputIndex))
                                appendPcm(buffer, info, outputChannels, encoding, outputRate, samples)
                            }
                            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputEnded = true
                        } finally {
                            decoder.releaseOutputBuffer(outputIndex, false)
                        }
                        afterBuffer()
                    }
                }
            }
            samples.finish()
            afterBuffer()
        } finally {
            runCatching { decoder?.stop() }
            runCatching { decoder?.release() }
            runCatching { extractor.release() }
        }
    }

    private fun appendPcm(
        source: ByteBuffer, info: MediaCodec.BufferInfo, channels: Int, encoding: Int, rate: Int,
        output: ClapWindowSamples
    ) {
        require(channels in 1..256 && rate > 0) { "Invalid decoded PCM format." }
        val channelCount = channels
        val bytes = when (encoding) { AudioFormat.ENCODING_PCM_FLOAT -> 4; AudioFormat.ENCODING_PCM_8BIT -> 1; else -> 2 }
        val frameBytes = bytes * channelCount
        require(info.size % frameBytes == 0)
        val data = source.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        data.position(info.offset)
        data.limit(info.offset + info.size)
        while (data.remaining() >= frameBytes) {
            var sum = 0.0
            repeat(channelCount) {
                val value = when (encoding) {
                    AudioFormat.ENCODING_PCM_FLOAT -> data.float.toDouble()
                    AudioFormat.ENCODING_PCM_8BIT -> ((data.get().toInt() and 0xff) - 128) / 128.0
                    else -> data.short.toDouble() / 32768.0
                }
                sum += value.coerceIn(-1.0, 1.0)
            }
            output.add((sum / channelCount).toFloat().coerceIn(-1f, 1f), rate)
        }
    }

}
