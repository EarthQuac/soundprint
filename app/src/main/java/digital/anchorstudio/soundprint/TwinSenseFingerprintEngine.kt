package digital.anchorstudio.soundprint

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.ParcelFileDescriptor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.Locale
import java.util.zip.DeflaterOutputStream
import java.util.zip.InflaterInputStream
import kotlin.coroutines.coroutineContext
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

private const val TWINSENSE_VERSION = TwinSenseFingerprint.CURRENT_VERSION
private const val FEATURE_BANDS = 24
private const val FFT_SIZE = 4096
// Keep each concurrent decode bounded; a shorter representative window avoids RAM spikes on phones.
private const val MAX_PCM_SAMPLES = 4_500_000
// TwinSense works on decoded PCM, never on the compressed file bytes. Keep both
// the decoder buffer and the resampled analysis buffer explicitly bounded.
private const val MAX_SOURCE_FILE_BYTES = 1_073_741_824L
private const val MAX_RESAMPLED_SAMPLES = 5_000_000
private const val MAX_TRACK_DURATION_MS = 12L * 60L * 60L * 1000L
internal const val MAX_TWINSENSE_FRAMES = 2_048
internal const val MAX_TWINSENSE_FEATURE_BYTES = 64 * 1024
internal const val MAX_TWINSENSE_COMPRESSED_BYTES = 128 * 1024

data class TwinSenseFingerprint(
    val trackId: String,
    val sourceSize: Long,
    val sourceModifiedAt: Long,
    val durationMs: Long,
    val sampleRate: Int,
    val frameCount: Int,
    val featureBands: Int,
    val compressedFeatures: ByteArray,
    val generatedAt: Long = System.currentTimeMillis(),
    val version: Int = CURRENT_VERSION
) {
    companion object { const val CURRENT_VERSION = 3 }
}

enum class TwinSenseMatchKind { EXACT_AUDIO, ACOUSTIC, METADATA, ALTERNATIVE }

data class TwinSenseMatch(
    val first: MusicTrack,
    val second: MusicTrack,
    val kind: TwinSenseMatchKind,
    val confidence: Int,
    val reasons: List<String>,
    val versionWarning: Boolean
)

data class TwinSenseDuplicateGroup(
    val id: String,
    val tracks: List<MusicTrack>,
    val matches: List<TwinSenseMatch>,
    val containsExactAudio: Boolean
)

data class TwinSenseScanProgress(
    val scanCompleted: Int = 0,
    /** Includes fractional decoder progress from active tracks; scanCompleted stays whole-track accurate. */
    val scanProgress: Double = 0.0,
    val scanTotal: Int = 0,
    val comparisonCompleted: Long = 0L,
    val comparisonTotal: Long = 0L,
    val scanFinished: Boolean = false,
    val comparisonStarted: Boolean = false,
    val comparisonPreparing: Boolean = false,
    val comparisonFinished: Boolean = false,
    val advanced: Boolean = false,
    val fingerprintsReused: Int = 0,
    val failed: Int = 0
)

internal fun twinSenseScanProgressValue(
    completedTracks: Int,
    totalTracks: Int,
    activeTrackPercentages: Collection<Int>
): Double {
    if (totalTracks <= 0) return 0.0
    val activeFraction = activeTrackPercentages.sumOf { it.coerceIn(0, 100) / 100.0 }
    return (completedTracks.coerceAtLeast(0) + activeFraction).coerceIn(0.0, totalTracks.toDouble())
}

internal fun twinSenseScanPercent(
    completed: Double,
    total: Int,
    startPercent: Int,
    endPercent: Int
): Int {
    if (total <= 0) return endPercent
    val fraction = (completed / total).coerceIn(0.0, 1.0)
    return (startPercent + fraction * (endPercent - startPercent)).toInt()
        .coerceIn(startPercent.coerceAtMost(endPercent), startPercent.coerceAtLeast(endPercent))
}

data class TwinSenseScanResult(
    val groups: List<TwinSenseDuplicateGroup>,
    val tracksScanned: Int,
    val fingerprintsReused: Int,
    val failed: Int,
    val completedAt: Long = System.currentTimeMillis(),
    val runId: String = "",
    val matchCount: Long = groups.sumOf { it.matches.size.toLong() },
    val duplicateCount: Long = groups.sumOf { group ->
        group.matches.count { it.kind != TwinSenseMatchKind.ALTERNATIVE && !it.versionWarning }.toLong()
    },
    val offset: Long = 0L,
    val cleanupCount: Int = 0,
    val advanced: Boolean = false
)

internal fun TwinSenseScanResult.showReasonsFor(match: TwinSenseMatch): Boolean =
    advanced && match.reasons.isNotEmpty()

internal fun TwinSenseScanResult.duplicateLabel(): String =
    if (duplicateCount == 1L) "1 possible duplicate" else "$duplicateCount possible duplicates"

internal fun TwinSenseScanResult.alternativeLabel(): String {
    val alternatives = matchCount - duplicateCount
    return if (alternatives == 1L) "1 possible alternative" else "$alternatives possible alternatives"
}

fun formatTwinSenseDuration(seconds: Double): String {
    if (!seconds.isFinite() || seconds <= 0.0) return "Duration unknown"
    val whole = seconds.toInt()
    return "${whole / 60}:${(whole % 60).toString().padStart(2, '0')}"
}

object TwinSenseText {
    private val versionTerms = Regex("\\b(remix|live|acoustic|instrumental|extended|radio edit|edit|demo|remaster(?:ed)?|version)\\b", RegexOption.IGNORE_CASE)
    fun normalize(value: String?): String = (value ?: "")
        .normalizeCompat()
        .lowercase(Locale.ROOT)
        .replace(Regex("\\.(mp3|m4a|aac|flac|wav|ogg|opus|wma|aiff?)$"), "")
        .replace(Regex("\\b(official audio|official video|lyrics?|audio|video|remaster(?:ed)?|explicit|clean|copy|duplicate|\\d{4} remaster)\\b"), " ")
        .replace(Regex("[^\\p{L}\\p{N}]+"), " ")
        .trim()
        .replace(Regex("\\s+"), " ")

    fun hasVersionLabel(value: String?): Boolean = versionTerms.containsMatchIn(value.orEmpty())
    private fun String.normalizeCompat(): String = try { java.text.Normalizer.normalize(this, java.text.Normalizer.Form.NFKC) } catch (_: Exception) { this }
}

/** Decodes local content URIs and fingerprints actual PCM audio, not filenames or sampled file bytes. */
class TwinSenseFingerprintEngine(private val context: Context) {
    suspend fun create(track: MusicTrack, onProgress: (Int) -> Unit = {}): TwinSenseFingerprint =
        withContext(Dispatchers.IO) {
            SoundprintLimits.withDecoder {
                validateTrack(track)
                val decoded = decodePcm(track, onProgress)
                val analysisRate = decoded.sampleRate.coerceAtMost(22_050)
                val mono = resampleMono(decoded.samples, decoded.sampleRate, analysisRate)
                val features = extractFeatures(mono, analysisRate)
                require(features.isNotEmpty()) { "Not enough decodable audio to create a TwinSense fingerprint." }
                val compressed = ByteArrayOutputStream().use { output ->
                    DeflaterOutputStream(output).use { it.write(features) }
                    output.toByteArray()
                }
                TwinSenseFingerprint(
                    trackId = track.id,
                    sourceSize = track.sizeBytes,
                    sourceModifiedAt = track.modifiedAt,
                    durationMs = track.durationMs.takeIf { it > 0L }
                        ?: if (decoded.sampleRate > 0) decoded.samples.size.toLong() * 1000L / decoded.sampleRate else 0L,
                    sampleRate = analysisRate,
                    frameCount = features.size / FEATURE_BANDS,
                    featureBands = FEATURE_BANDS,
                    compressedFeatures = compressed
                )
            }
        }

    internal suspend fun analyze(
        track: MusicTrack,
        onProgress: (Int) -> Unit = {}
    ): TwinSenseAudioAnalysisProfile = withContext(Dispatchers.IO) {
        SoundprintLimits.withDecoder {
            validateTrack(track)
            val decoded = decodePcm(track, onProgress)
            TwinSenseAudioAnalysis.analyze(track, decoded.samples, decoded.sampleRate)
        }
    }

    private fun validateTrack(track: MusicTrack) {
        require(track.sizeBytes in 0..MAX_SOURCE_FILE_BYTES) {
            "TwinSense skipped this file because it is larger than 1 GB. The rest of your scan can continue safely."
        }
        require(track.durationMs in 0..MAX_TRACK_DURATION_MS) {
            "TwinSense skipped this file because its reported duration is unusually large."
        }
    }

    private data class DecodedAudio(val samples: FloatArray, val sampleRate: Int)

    private suspend fun decodePcm(track: MusicTrack, onProgress: (Int) -> Unit): DecodedAudio {
        require(track.sizeBytes <= MAX_SOURCE_FILE_BYTES) {
            "This file is larger than TwinSense's 1 GB safety limit and was skipped to protect memory."
        }
        val extractor = MediaExtractor()
        var decoder: MediaCodec? = null
        val samples = FloatSamples()
        var sourceRate = track.sampleRate.takeIf { it > 0 } ?: 44_100
        var channels = track.channelCount.takeIf { it > 0 } ?: 2
        var durationUs = track.durationMs.coerceIn(0L, MAX_TRACK_DURATION_MS) * 1000L
        try {
            extractor.setDataSource(context, Uri.parse(track.uri), null)
            var audioFormat: MediaFormat? = null
            var audioTrackIndex = -1
            for (index in 0 until extractor.trackCount) {
                val candidate = extractor.getTrackFormat(index)
                if (candidate.getString(MediaFormat.KEY_MIME).orEmpty().startsWith("audio/")) {
                    audioFormat = candidate
                    audioTrackIndex = index
                    break
                }
            }
            val format = audioFormat ?: error("Android could not find a decodable audio stream.")
            val mime = format.getString(MediaFormat.KEY_MIME) ?: error("Audio format is missing its decoder type.")
            if (format.containsKey(MediaFormat.KEY_SAMPLE_RATE)) sourceRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            if (format.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            if (format.containsKey(MediaFormat.KEY_DURATION)) durationUs = format.getLong(MediaFormat.KEY_DURATION)
            require(sourceRate > 0 && channels > 0) { "Audio stream has invalid sample properties." }

            extractor.selectTrack(audioTrackIndex)
            decoder = MediaCodec.createDecoderByType(mime)
            decoder.configure(format, null, null, 0)
            decoder.start()
            val info = MediaCodec.BufferInfo()
            var inputEnded = false
            var outputEnded = false
            var outputEncoding = AudioFormat.ENCODING_PCM_16BIT
            var outputChannels = channels
            var outputRate = sourceRate
            var lastProgress = -1

            while (!outputEnded) {
                coroutineContext.ensureActive()
                if (!inputEnded) {
                    val inputIndex = decoder.dequeueInputBuffer(10_000)
                    if (inputIndex >= 0) {
                        val input = decoder.getInputBuffer(inputIndex) ?: error("Audio decoder input buffer is unavailable.")
                        input.clear()
                        val size = extractor.readSampleData(input, 0)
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
                                val output = decoder.getOutputBuffer(outputIndex)
                                if (output != null) appendPcm(output, info.offset, info.size, outputChannels, outputEncoding, samples)
                                if (durationUs > 0L && info.presentationTimeUs >= 0L) {
                                    val progress = ((info.presentationTimeUs.toDouble() / durationUs.toDouble()) * 100.0).toInt().coerceIn(0, 99)
                                    if (progress != lastProgress) { lastProgress = progress; onProgress(progress) }
                                }
                            }
                            if (samples.size >= MAX_PCM_SAMPLES || info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputEnded = true
                        } finally {
                            decoder.releaseOutputBuffer(outputIndex, false)
                        }
                    }
                }
            }
            onProgress(100)
            val decodedRate = outputRate.takeIf { it > 0 } ?: sourceRate
            require(samples.size >= decodedRate / 2) {
                "The audio decoder returned too little PCM audio to analyse."
            }
            return DecodedAudio(samples.toArray(), decodedRate)
        } finally {
            runCatching { decoder?.stop() }
            runCatching { decoder?.release() }
            runCatching { extractor.release() }
        }
    }

    private fun appendPcm(buffer: java.nio.ByteBuffer, offset: Int, size: Int, channels: Int, encoding: Int, target: FloatSamples) {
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
        while (data.remaining() >= frameBytes && target.size < MAX_PCM_SAMPLES) {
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
            target.add((sum / channelCount).toFloat())
        }
    }

    private suspend fun resampleMono(input: FloatArray, inputRate: Int, outputRate: Int): FloatArray {
        if (inputRate == outputRate) return input
        val outputSize = (input.size.toLong() * outputRate / inputRate)
            .coerceIn(0L, MAX_RESAMPLED_SAMPLES.toLong()).toInt()
        val output = FloatArray(outputSize)
        val ratio = inputRate.toDouble() / outputRate
        for (index in output.indices) {
            if (index % 16_384 == 0) coroutineContext.ensureActive()
            val position = index * ratio
            val left = position.toInt().coerceIn(0, input.lastIndex)
            val right = (left + 1).coerceAtMost(input.lastIndex)
            val fraction = (position - left).toFloat()
            output[index] = input[left] * (1f - fraction) + input[right] * fraction
        }
        return output
    }

    private suspend fun extractFeatures(samples: FloatArray, sampleRate: Int): ByteArray {
        if (samples.size < FFT_SIZE) return ByteArray(0)
        val hop = sampleRate / 2
        val window = DoubleArray(FFT_SIZE) { index -> 0.5 - 0.5 * cos(2.0 * PI * index / (FFT_SIZE - 1)) }
        val real = DoubleArray(FFT_SIZE)
        val imaginary = DoubleArray(FFT_SIZE)
        require(hop > 0) { "Invalid PCM sample rate." }
        val frames = (samples.size - FFT_SIZE) / hop + 1
        require(frames <= MAX_TWINSENSE_FRAMES) { "TwinSense audio feature data exceeds the supported frame count." }
        val result = ByteArray(frames * FEATURE_BANDS)
        val bandEdges = IntArray(FEATURE_BANDS + 1) { band ->
            val frequency = 70.0 * (9_500.0 / 70.0).pow(band.toDouble() / FEATURE_BANDS)
            (frequency * FFT_SIZE / sampleRate).toInt().coerceIn(1, FFT_SIZE / 2 - 1)
        }
        var cursor = 0
        var start = 0
        while (start + FFT_SIZE <= samples.size) {
            if (cursor % (FEATURE_BANDS * 32) == 0) coroutineContext.ensureActive()
            for (index in 0 until FFT_SIZE) {
                real[index] = samples[start + index] * window[index]
                imaginary[index] = 0.0
            }
            fft(real, imaginary)
            val energies = DoubleArray(FEATURE_BANDS)
            for (band in 0 until FEATURE_BANDS) {
                val low = bandEdges[band]
                val high = max(low + 1, bandEdges[band + 1])
                var energy = 0.0
                for (bin in low until high) energy += real[bin] * real[bin] + imaginary[bin] * imaginary[bin]
                energies[band] = ln(energy / max(1, high - low) + 1e-12)
            }
            val mean = energies.average()
            val deviation = sqrt(energies.sumOf { (it - mean) * (it - mean) } / FEATURE_BANDS).coerceAtLeast(1e-6)
            for (band in 0 until FEATURE_BANDS) {
                val normalized = ((energies[band] - mean) / deviation * 32.0 + 128.0).toInt().coerceIn(0, 255)
                result[cursor++] = normalized.toByte()
            }
            start += hop
        }
        return if (cursor == result.size) result else result.copyOf(cursor)
    }

    private fun fft(real: DoubleArray, imaginary: DoubleArray) {
        val n = real.size
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) { j = j xor bit; bit = bit shr 1 }
            j = j xor bit
            if (i < j) {
                val tr = real[i]; real[i] = real[j]; real[j] = tr
                val ti = imaginary[i]; imaginary[i] = imaginary[j]; imaginary[j] = ti
            }
        }
        var length = 2
        while (length <= n) {
            val angle = -2.0 * PI / length
            val wLengthReal = cos(angle)
            val wLengthImaginary = kotlin.math.sin(angle)
            var start = 0
            while (start < n) {
                var wReal = 1.0
                var wImaginary = 0.0
                for (offset in 0 until length / 2) {
                    val even = start + offset
                    val odd = even + length / 2
                    val oddReal = real[odd] * wReal - imaginary[odd] * wImaginary
                    val oddImaginary = real[odd] * wImaginary + imaginary[odd] * wReal
                    real[odd] = real[even] - oddReal
                    imaginary[odd] = imaginary[even] - oddImaginary
                    real[even] += oddReal
                    imaginary[even] += oddImaginary
                    val nextReal = wReal * wLengthReal - wImaginary * wLengthImaginary
                    wImaginary = wReal * wLengthImaginary + wImaginary * wLengthReal
                    wReal = nextReal
                }
                start += length
            }
            length = length shl 1
        }
    }

    private class FloatSamples {
        private var values = FloatArray(65_536)
        var size = 0
            private set
        fun add(value: Float) {
            if (size >= MAX_PCM_SAMPLES) return
            if (size == values.size) values = values.copyOf((values.size * 2).coerceAtMost(MAX_PCM_SAMPLES))
            values[size++] = value
        }
        fun toArray() = if (size == values.size) values else values.copyOf(size)
    }
}

/**
 * Prepared fingerprints keep decompression and coarse spectral summaries out of the
 * pair-comparison loop.
 */
internal data class TwinSensePreparedFingerprint(
    val source: TwinSenseFingerprint,
    internal val features: ByteArray,
    internal val meanBands: DoubleArray
)

object TwinSenseFingerprintComparator {
    internal fun prepare(fingerprint: TwinSenseFingerprint): TwinSensePreparedFingerprint? {
        if (fingerprint.version != TWINSENSE_VERSION ||
            fingerprint.featureBands != FEATURE_BANDS ||
            fingerprint.frameCount !in 8..MAX_TWINSENSE_FRAMES ||
            fingerprint.compressedFeatures.isEmpty() ||
            fingerprint.compressedFeatures.size > MAX_TWINSENSE_COMPRESSED_BYTES
        ) return null
        val features = runCatching { decompress(fingerprint) }.getOrNull() ?: return null
        if (features.size != fingerprint.frameCount * fingerprint.featureBands) return null
        val means = DoubleArray(fingerprint.featureBands)
        for (frame in 0 until fingerprint.frameCount) {
            val offset = frame * fingerprint.featureBands
            for (band in means.indices) means[band] += (features[offset + band].toInt() and 0xff) - 128
        }
        for (band in means.indices) means[band] /= fingerprint.frameCount.toDouble()
        return TwinSensePreparedFingerprint(fingerprint, features, means)
    }

    internal fun coarseSimilarity(first: TwinSensePreparedFingerprint, second: TwinSensePreparedFingerprint): Double {
        return TwinSenseCandidates.coarseSimilarity(first.meanBands, second.meanBands)
    }

    fun compare(first: TwinSenseFingerprint, second: TwinSenseFingerprint): Double? {
        val a = prepare(first) ?: return null
        val b = prepare(second) ?: return null
        return compare(a, b)
    }

    internal fun compare(first: TwinSensePreparedFingerprint, second: TwinSensePreparedFingerprint): Double? {
        val fa = first.source
        val fb = second.source
        if (fa.version != TWINSENSE_VERSION || fb.version != TWINSENSE_VERSION) return null
        if (fa.featureBands != fb.featureBands || fa.frameCount < 8 || fb.frameCount < 8) return null
        val durationRatio = min(fa.durationMs, fb.durationMs).toDouble() / max(fa.durationMs, fb.durationMs).coerceAtLeast(1L)
        if (durationRatio < 0.94) return null
        val a = first.features
        val b = second.features
        val bands = fa.featureBands
        if (a.size != fa.frameCount * bands || b.size != fb.frameCount * bands) return null
        val maxOffset = min(4, min(fa.frameCount, fb.frameCount) / 12)
        var best = 0.0
        for (offset in -maxOffset..maxOffset) {
            val startA = max(0, -offset)
            val startB = max(0, offset)
            val count = min(fa.frameCount - startA, fb.frameCount - startB)
            if (count < 8) continue
            var total = 0.0
            var compared = 0
            val stride = max(1, count / 180)
            var frame = 0
            while (frame < count) {
                total += cosineFrame(a, (startA + frame) * bands, b, (startB + frame) * bands, bands)
                compared++
                frame += stride
            }
            if (compared > 0) best = max(best, total / compared)
        }
        return best.takeIf { it > 0.0 }
    }

    private fun cosineFrame(a: ByteArray, offsetA: Int, b: ByteArray, offsetB: Int, bands: Int): Double {
        var dot = 0.0
        var normA = 0.0
        var normB = 0.0
        for (index in 0 until bands) {
            val av = (a[offsetA + index].toInt() and 0xff) - 128
            val bv = (b[offsetB + index].toInt() and 0xff) - 128
            dot += av.toDouble() * bv
            normA += av.toDouble() * av
            normB += bv.toDouble() * bv
        }
        if (normA <= 1e-9 || normB <= 1e-9) return 0.0
        return (dot / sqrt(normA * normB)).coerceIn(-1.0, 1.0)
    }

    private fun decompress(fingerprint: TwinSenseFingerprint): ByteArray {
        require(fingerprint.featureBands == FEATURE_BANDS)
        require(fingerprint.frameCount in 8..MAX_TWINSENSE_FRAMES)
        require(fingerprint.compressedFeatures.size in 1..MAX_TWINSENSE_COMPRESSED_BYTES)
        val expectedSize = fingerprint.frameCount * fingerprint.featureBands
        require(expectedSize in 1..MAX_TWINSENSE_FEATURE_BYTES)
        val output = ByteArrayOutputStream(expectedSize)
        InflaterInputStream(ByteArrayInputStream(fingerprint.compressedFeatures)).use { input ->
            val buffer = ByteArray(8 * 1024)
            var total = 0
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                total += count
                require(total <= expectedSize) { "TwinSense fingerprint expands beyond its declared feature size." }
                output.write(buffer, 0, count)
            }
        }
        require(output.size() == expectedSize) { "TwinSense fingerprint feature data is incomplete." }
        return output.toByteArray()
    }
}

/** Generates/reuses fingerprints, builds candidate pairs, and groups duplicate matches locally. */
class TwinSenseScanner(context: Context, private val library: MusicLibraryManager) {
    private val appContext = context.applicationContext
    private val engine = TwinSenseFingerprintEngine(appContext)
    private val store = TwinSenseStore(appContext, library)
    private companion object { val exclusive = Mutex() }

    suspend fun loadSavedResults(offset: Long = 0L): TwinSenseScanResult? = withContext(Dispatchers.IO) {
        exclusive.withLock {
            val scanContext = coroutineContext
            store.migrate { scanContext.ensureActive() }
            store.load(offset) { scanContext.ensureActive() }
        }
    }

    /**
     * Basic Scan hashes sampled file bytes serially with its intentional 150 ms pacing.
     * Advanced Scan runs bounded parallel file checks and creates/reuses decoded-PCM
     * spectral fingerprints for the whole library before cross-track acoustic matching.
     */
    private suspend fun sampledSignature(track: MusicTrack): String = withContext(Dispatchers.IO) {
        val scanContext = coroutineContext
        require(track.sizeBytes > 0L) { "The file size is unavailable." }
        val chunkSize = 48 * 1024
        val offsets = listOf(
            0L,
            max(0L, track.sizeBytes / 2L - chunkSize / 2L),
            max(0L, track.sizeBytes - chunkSize)
        ).distinct()
        val header = "${track.sizeBytes}\u0000${track.mimeType.lowercase(Locale.ROOT)}".toByteArray(Charsets.UTF_8)

        fun newDigest() = MessageDigest.getInstance("SHA-256").apply { update(header) }
        val randomAccessDigest = runCatchingSuspend {
            val digest = newDigest()
            val descriptor = appContext.contentResolver.openFileDescriptor(Uri.parse(track.uri), "r")
                ?: error("Android could not open this audio file.")
            ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { input ->
                val channel = input.channel
                offsets.forEach { offset ->
                    scanContext.ensureActive()
                    channel.position(offset)
                    val byteCount = min(chunkSize.toLong(), (track.sizeBytes - offset).coerceAtLeast(0L)).toInt()
                    if (byteCount > 0) {
                        val buffer = ByteBuffer.allocate(byteCount)
                        while (buffer.hasRemaining()) {
                            scanContext.ensureActive()
                            val read = channel.read(buffer)
                            if (read <= 0) break
                        }
                        check(buffer.position() == byteCount) { "The audio provider returned an incomplete sample." }
                        digest.update(buffer.array(), 0, buffer.position())
                    }
                }
            }
            digest.digest()
        }.getOrNull()

        val signatureBytes = randomAccessDigest ?: run {
            // A non-seekable SAF pipe can otherwise force a full-file read just to reach
            // the middle/end samples. Keep that fallback bounded so one provider cannot
            // hold up an 800-track scan for minutes.
            require(track.sizeBytes <= 64L * 1024L * 1024L) {
                "This storage provider does not support fast seeking for this large file."
            }
            val digest = newDigest()
            val input = appContext.contentResolver.openInputStream(Uri.parse(track.uri))
                ?: error("Android could not open this audio file.")
            input.use { stream ->
                var position = 0L
                val discard = ByteArray(64 * 1024)
                offsets.sorted().forEach { offset ->
                    scanContext.ensureActive()
                    var remaining = (offset - position).coerceAtLeast(0L)
                    while (remaining > 0L) {
                        scanContext.ensureActive()
                        val skipped = stream.skip(remaining)
                        if (skipped > 0L) {
                            remaining -= skipped
                        } else {
                            val read = stream.read(discard, 0, min(discard.size.toLong(), remaining).toInt())
                            if (read < 0) break
                            remaining -= read
                        }
                    }
                    position = offset
                    val byteCount = min(chunkSize.toLong(), (track.sizeBytes - offset).coerceAtLeast(0L)).toInt()
                    val buffer = ByteArray(byteCount)
                    var count = 0
                    while (count < byteCount) {
                        scanContext.ensureActive()
                        val read = stream.read(buffer, count, byteCount - count)
                        if (read <= 0) break
                        count += read
                    }
                    check(count == byteCount) { "The audio provider returned an incomplete sample." }
                    digest.update(buffer, 0, count)
                    position += count
                }
            }
            digest.digest()
        }

        signatureBytes.joinToString("") { "%02x".format(it) }
    }

    private fun normalizeCandidateName(value: String): String {
        val baseTitle = value
            .replace(Regex("""(?i)^\s*(?:copy|duplicate|duplicated|dup|backup|clone)(?:\s+of)?\s+"""), "")
            .replace(
                Regex("""(?i)\s*(?:\(\s*(?:(?:copy|duplicate|duplicated|dup|backup|clone)(?:[-_ ]*\d+)?|\d+)\s*\)|\[\s*(?:(?:copy|duplicate|duplicated|dup|backup|clone)(?:[-_ ]*\d+)?|\d+)\s*\]|[-_ ]+(?:copy|duplicate|duplicated|dup|backup|clone)(?:[-_ ]*\d+)?|[-_ ]+\(\d+\)|[-_ ]+\d+)\s*$"""),
                ""
            )
        val baseRecording = baseTitle.replace(
            Regex("""(?i)\s*[-(\[]?\s*(?:live|remix|acoustic|instrumental|extended|radio\s+edit|edit|demo|remaster(?:ed)?|version)(?:\s+\w+)?\s*[)\]]?\s*$"""),
            ""
        )
        return TwinSenseText.normalize(baseRecording)
    }

    private fun normalizedTitle(track: MusicTrack): String {
        val title = track.title.takeIf { it.isNotBlank() && !it.equals("Unknown title", true) }
            ?: track.fileName.takeIf { it.isNotBlank() }
            ?: Uri.parse(track.uri).lastPathSegment?.let { Uri.decode(it) }.orEmpty()
        return normalizeCandidateName(title)
    }

    private fun normalizedFileName(track: MusicTrack): String {
        val raw = track.fileName.takeIf { it.isNotBlank() }
            ?: Uri.parse(track.uri).lastPathSegment?.let { Uri.decode(it) }.orEmpty()
        return normalizeCandidateName(raw.substringAfterLast('/').replace(Regex("""\.[^.]+$"""), ""))
    }

    private fun compareMetadata(first: MusicTrack, second: MusicTrack): TwinSenseMatch? {
        val titleA = normalizedTitle(first)
        val titleB = normalizedTitle(second)
        val titleMatches = titleA.isNotBlank() && titleA == titleB
        val fileA = normalizedFileName(first)
        val fileB = normalizedFileName(second)
        val fileNameMatches = fileA.isNotBlank() && fileA == fileB
        if (!titleMatches && !fileNameMatches) return null
        val reasons = mutableListOf(if (titleMatches) "Matching normalized title" else "Matching normalized file name")
        if (titleMatches && fileNameMatches) reasons += "Matching normalized file name"
        var score = 40
        val artistA = TwinSenseText.normalize(first.artist)
        val artistB = TwinSenseText.normalize(second.artist)
        val albumA = TwinSenseText.normalize(first.album)
        val albumB = TwinSenseText.normalize(second.album)
        if (artistA.isNotBlank() && artistA != "unknown artist" && artistA == artistB) {
            score += 25
            reasons += "Matching artist"
        }
        if (albumA.isNotBlank() && albumA != "unknown album" && albumA == albumB) {
            score += 8
            reasons += "Matching album"
        }
        val albumArtistA = TwinSenseText.normalize(first.albumArtist)
        val albumArtistB = TwinSenseText.normalize(second.albumArtist)
        if (albumArtistA.isNotBlank() && albumArtistA == albumArtistB) reasons += "Matching album artist"
        val genreA = TwinSenseText.normalize(first.genre)
        val genreB = TwinSenseText.normalize(second.genre)
        if (genreA.isNotBlank() && genreB.isNotBlank()) {
            if (genreA == genreB) reasons += "Matching genre (${first.genre})"
            else reasons += "Different genres (${first.genre} vs ${second.genre})"
        }
        val validDurations = first.durationMs > 0L && second.durationMs > 0L
        val durationDifference = if (validDurations) kotlin.math.abs(first.durationMs - second.durationMs) else 0L
        val durationRatio = if (validDurations) durationDifference.toDouble() / max(first.durationMs, second.durationMs) else 0.0
        val durationWarning = validDurations && durationDifference > 3_000L && durationRatio > 0.02
        val versionLabel = TwinSenseText.hasVersionLabel(
            "${first.title} ${second.title} ${first.fileName} ${second.fileName}"
        )
        val versionWarning = durationWarning || versionLabel
        if (validDurations && !durationWarning) {
            score += 12
            reasons += "Similar duration"
        } else if (durationWarning) {
            reasons += "Different duration — could be an intro, edit or alternate version"
        }
        if (versionLabel) reasons += "A version label (such as live, remix, acoustic or remaster) was detected"
        if (first.sizeBytes > 0L && second.sizeBytes > 0L) {
            if (first.sizeBytes == second.sizeBytes) {
                score += 4
                reasons += "Same file size (${first.sizeBytes} bytes)"
            } else reasons += "Different file sizes (${TwinSenseCleanupPlanner.formatBytes(first.sizeBytes)} vs ${TwinSenseCleanupPlanner.formatBytes(second.sizeBytes)})"
        }
        if (first.sampleRate > 0 && second.sampleRate > 0) {
            if (first.sampleRate == second.sampleRate) {
                score += 2
                reasons += "Same sample rate (${first.sampleRate} Hz)"
            } else reasons += "Different sample rates (${first.sampleRate} Hz vs ${second.sampleRate} Hz)"
        }
        if (first.channelCount > 0 && second.channelCount > 0) {
            if (first.channelCount == second.channelCount) {
                score += 2
                reasons += "Same channel count (${first.channelCount})"
            } else reasons += "Different channel counts (${first.channelCount} vs ${second.channelCount})"
        }
        val bitrateA = first.bitrate / 1000
        val bitrateB = second.bitrate / 1000
        if (bitrateA > 0 && bitrateB > 0) {
            if (bitrateA == bitrateB) {
                score += 2
                reasons += "Same bitrate (${bitrateA} kbps)"
            } else reasons += "Different bitrates (${bitrateA} vs ${bitrateB} kbps)"
        }
        val codecA = first.encoding.ifBlank { first.mimeType }
        val codecB = second.encoding.ifBlank { second.mimeType }
        if (codecA.isNotBlank() && codecB.isNotBlank()) {
            if (TwinSenseText.normalize(codecA) == TwinSenseText.normalize(codecB)) {
                score += 2
                reasons += "Matching audio encoding ($codecA)"
            } else reasons += "Different audio encodings ($codecA vs $codecB)"
        }
        if (first.year > 0 && second.year > 0) {
            if (first.year == second.year) reasons += "Same release year (${first.year})"
            else reasons += "Different release years (${first.year} vs ${second.year})"
        }
        if (first.trackNumber > 0 && second.trackNumber > 0 && first.trackNumber != second.trackNumber) reasons += "Different track numbers (${first.trackNumber} vs ${second.trackNumber})"
        if (first.discNumber > 0 && second.discNumber > 0 && first.discNumber != second.discNumber) reasons += "Different disc numbers (${first.discNumber} vs ${second.discNumber})"
        if (first.mimeType.isNotBlank() && second.mimeType.isNotBlank()) {
            if (first.mimeType.equals(second.mimeType, true)) reasons += "Same container format (${first.mimeType})"
            else reasons += "Different container formats (${first.mimeType} vs ${second.mimeType})"
        }
        if (TwinSenseCleanupPlanner.hasCopyMarker(first) || TwinSenseCleanupPlanner.hasCopyMarker(second)) {
            reasons += "Copy-style filename marker detected; treated only as supporting evidence"
            score += 5
        }
        if (versionWarning) {
            return if (score >= 65) TwinSenseMatch(first, second, TwinSenseMatchKind.ALTERNATIVE, min(score, 94), reasons, true) else null
        }
        if (score < 65) return null
        return TwinSenseMatch(first, second, TwinSenseMatchKind.METADATA, min(score, 98), reasons, false)
    }

    internal suspend fun change(
        result: TwinSenseScanResult?, single: String?, undo: String?
    ): TwinSenseStore.Mutation = withContext(Dispatchers.IO) {
        exclusive.withLock {
            val scanContext = coroutineContext
            store.change(result, single, undo) { scanContext.ensureActive() }
        }
    }

    private data class Candidate(val first: String, val second: String, val sameSample: Boolean)

    suspend fun scan(
        advanced: Boolean = false,
        onProgress: (TwinSenseScanProgress) -> Unit = {}
    ): TwinSenseScanResult = withContext(Dispatchers.IO) {
        exclusive.withLock {
            val scanContext = coroutineContext
            val checkpoint = { scanContext.ensureActive() }
            if (advanced) check(SoundprintProGate.hasVerifiedProAccess()) { "Advanced Scan requires Pro access." }
            val benchmark = advanced && BuildConfig.DEBUG
            val start = if (benchmark) System.nanoTime() else 0L
            store.migrate(checkpoint)
            val run = store.beginRun(advanced)
            val total = library.trackCount()
            val completed = AtomicInteger()
            val failed = AtomicInteger()
            val reused = AtomicInteger()
            val active = ConcurrentHashMap<String, Int>()
            val progressLock = Any()
            fun publishTrack(track: MusicTrack, percent: Int) = synchronized(progressLock) {
                if (percent < 0) {
                    active.remove(track.id)
                    completed.incrementAndGet()
                } else active[track.id] = percent
                val done = completed.get()
                onProgress(TwinSenseScanProgress(
                    scanCompleted = done, scanProgress = twinSenseScanProgressValue(done, total, active.values),
                    scanTotal = total, advanced = advanced, fingerprintsReused = reused.get(), failed = failed.get()
                ))
            }

            suspend fun scanTrack(track: MusicTrack, signature: String?, cached: TwinSenseFingerprint?): TwinSenseCandidates.Row {
                var hasError = false
                publishTrack(track, 0)
                val sample = signature ?: runCatchingSuspend {
                    withTimeoutOrNull(45_000L) { sampledSignature(track) }
                }.getOrNull()
                if (sample == null) hasError = true
                publishTrack(track, if (advanced) 10 else 100)
                val fingerprint = if (!advanced) null else {
                    val prepared = cached?.let(TwinSenseFingerprintComparator::prepare)
                    if (prepared != null) {
                        reused.incrementAndGet()
                        prepared
                    } else {
                        val created = runCatchingSuspend {
                            withTimeoutOrNull(120_000L) {
                                engine.create(track) { percent -> publishTrack(track, 10 + percent * 9 / 10) }
                            }
                        }.getOrNull()
                        val valid = created?.let(TwinSenseFingerprintComparator::prepare)
                        // Storage failures must not turn into a partial "successful" result.
                        if (valid == null) hasError = true else library.saveTwinSenseFingerprint(valid.source)
                        valid
                    }
                }
                if (hasError) failed.incrementAndGet()
                // Basic Scan remains sequential with its original intentional pacing.
                if (!advanced) delay(150L)
                publishTrack(track, -1)
                return TwinSenseCandidates.Row(track.id, track.duplicateOf, sample,
                    track.contentHash?.takeIf { it.isNotBlank() }?.lowercase(Locale.ROOT),
                    normalizedTitle(track), normalizedFileName(track),
                    fingerprint?.source?.durationMs ?: 0L, fingerprint?.meanBands)
            }

            var afterId: String? = null
            while (true) {
                checkpoint()
                if (advanced && !SoundprintProGate.hasVerifiedProAccess()) throw CancellationException("Pro access changed")
                // 16 compressed blobs × 128 KiB = 2 MiB per fingerprint lookup.
                val tracks = library.trackPage(afterId, if (advanced) 16 else SoundprintLimits.BATCH_SIZE)
                if (tracks.isEmpty()) break
                val samples = store.samples(tracks)
                val cached = if (advanced) library.twinSenseFingerprints(tracks) else emptyMap()
                val indexed = arrayOfNulls<TwinSenseCandidates.Row>(tracks.size)
                val next = AtomicInteger()
                coroutineScope {
                    repeat(min(if (advanced) 4 else 1, tracks.size)) {
                        launch {
                            while (true) {
                                ensureActive()
                                val i = next.getAndIncrement()
                                if (i >= tracks.size) break
                                val track = tracks[i]
                                indexed[i] = SoundprintLimits.withScanWorker {
                                    scanTrack(track, samples[track.id], cached[track.id])
                                }
                            }
                        }
                    }
                }
                store.index(run, tracks.mapIndexed { i, track -> track to requireNotNull(indexed[i]) })
                afterId = tracks.last().id
            }

            val done = completed.get()
            val progress = TwinSenseScanProgress(
                scanCompleted = done, scanProgress = done.toDouble(), scanTotal = done, scanFinished = true,
                comparisonStarted = true, advanced = advanced, fingerprintsReused = reused.get(), failed = failed.get()
            )
            val indexedAt = if (benchmark) System.nanoTime() else 0L
            onProgress(progress.copy(comparisonPreparing = true))
            SoundprintLimits.withScanWorker {
                // Count and compare the same immutable index. No candidate spool, pair map,
                // collection-sized track snapshot or full-library decompression.
                val count = TwinSenseCandidates.walk(store, advanced, checkpoint, null)
                val countedAt = if (benchmark) System.nanoTime() else 0L
                var compared = 0L
                val stride = max(1L, count / 60)
                onProgress(progress.copy(comparisonTotal = count))
                val batch = mutableListOf<Candidate>()
                val matches = mutableListOf<TwinSenseMatch>()
                val cache = android.util.LruCache<String, TwinSensePreparedFingerprint>(16)
                fun flush() {
                    if (batch.isEmpty()) return
                    checkpoint()
                    val ids = batch.flatMap { listOf(it.first, it.second) }.distinct()
                    val tracks = library.tracksByIds(ids)
                    check(tracks.size == ids.size) { "The library changed. Scan again to refresh TwinSense." }
                    val prepared = mutableMapOf<String, TwinSensePreparedFingerprint>()
                    if (advanced) {
                        val missing = tracks.values.filter { track ->
                            val value = cache.get(track.id)
                            if (value != null) prepared[track.id] = value
                            value == null
                        }
                        if (missing.isNotEmpty()) {
                            library.twinSenseFingerprints(missing).forEach { (id, fp) ->
                                TwinSenseFingerprintComparator.prepare(fp)?.let {
                                    cache.put(id, it)
                                    prepared[id] = it
                                }
                            }
                        }
                    }
                    for (pair in batch) {
                        checkpoint()
                        val first = tracks.getValue(pair.first)
                        val second = tracks.getValue(pair.second)
                        compareCandidate(first, second, pair.sameSample, prepared)?.let { matches.add(it) }
                        if (matches.size == SoundprintLimits.BATCH_SIZE) {
                            store.append(run, matches)
                            matches.clear()
                        }
                        compared++
                        if (compared % stride == 0L || compared == count) {
                            if (advanced && !SoundprintProGate.hasVerifiedProAccess()) throw CancellationException("Pro access changed")
                            onProgress(progress.copy(comparisonTotal = count, comparisonCompleted = compared))
                        }
                    }
                    batch.clear()
                }
                TwinSenseCandidates.walk(store, advanced, checkpoint) { a, b, sameSample ->
                    batch.add(Candidate(a, b, sameSample))
                    if (batch.size == (if (advanced) 8 else SoundprintLimits.BATCH_SIZE)) flush()
                }
                flush()
                store.append(run, matches)
                check(compared == count) { "The TwinSense comparison was interrupted." }
                checkpoint()
                if (advanced && !SoundprintProGate.hasVerifiedProAccess()) throw CancellationException("Pro access changed")
                store.publish(run, TwinSenseScanResult(emptyList(), done - failed.get(), reused.get(), failed.get()), checkpoint)
                val result = checkNotNull(store.load(0L, checkpoint))
                if (benchmark) {
                    val end = System.nanoTime()
                    android.util.Log.d("TwinSense", "Advanced tracks=$done reused=${reused.get()} failed=${failed.get()} " +
                        "pairs=$compared indexMs=${(indexedAt - start) / 1_000_000} " +
                        "countMs=${(countedAt - indexedAt) / 1_000_000} comparePublishMs=${(end - countedAt) / 1_000_000}")
                }
                onProgress(progress.copy(comparisonTotal = count, comparisonCompleted = count, comparisonFinished = true))
                result
            }
        }
    }

    private fun compareCandidate(
        first: MusicTrack,
        second: MusicTrack,
        sameSample: Boolean,
        preparedFingerprints: Map<String, TwinSensePreparedFingerprint>
    ): TwinSenseMatch? {
        val firstHash = first.contentHash?.takeIf { it.isNotBlank() }
        val secondHash = second.contentHash?.takeIf { it.isNotBlank() }
        val exactHashMatch = firstHash != null && firstHash.equals(secondHash, ignoreCase = true)
        val importedDuplicate = first.duplicateOf == second.id || second.duplicateOf == first.id
        val sampledFileMatch = first.sizeBytes > 0L && first.sizeBytes == second.sizeBytes &&
            sameSample

        return when {
            exactHashMatch -> TwinSenseMatch(
                first, second, TwinSenseMatchKind.EXACT_AUDIO, 100,
                listOf("Matching full-file SHA-256 content hash", "The complete audio files are byte-identical"), false
            )
            importedDuplicate -> TwinSenseMatch(
                first, second, TwinSenseMatchKind.EXACT_AUDIO, 100,
                listOf("Library import already verified matching full-file SHA-256 content hash", "The complete audio files are byte-identical"), false
            )
            sampledFileMatch -> TwinSenseMatch(
                first, second, TwinSenseMatchKind.EXACT_AUDIO, 99,
                listOf("Matching file size", "Matching SHA-256 signature of sampled beginning, middle and ending bytes"), false
            )
            else -> {
                val firstFingerprint = preparedFingerprints[first.id]
                val secondFingerprint = preparedFingerprints[second.id]
                val audioSimilarity = if (firstFingerprint != null && secondFingerprint != null) {
                    TwinSenseFingerprintComparator.compare(firstFingerprint, secondFingerprint)
                } else null
                if (audioSimilarity != null && audioSimilarity >= 0.90) {
                    val metadataMatch = compareMetadata(first, second)
                    TwinSenseMatch(
                        first, second, TwinSenseMatchKind.ACOUSTIC,
                        (audioSimilarity * 100.0).toInt().coerceIn(90, 99),
                        (listOf("Matching decoded audio fingerprint", "Similar spectral fingerprint across the track") +
                            metadataMatch?.reasons.orEmpty()).distinct(),
                        metadataMatch?.versionWarning ?: false
                    )
                } else {
                    compareMetadata(first, second)
                }
            }
        }
    }
}

object TwinSenseCleanupPlanner {
    /**
     * Only byte-identical files or copy-marked tracks with corroborating matching artist/title/duration
     * evidence are eligible. Acoustic-only matches and all alternate versions are never auto-removed.
     */
    internal fun eligible(match: TwinSenseMatch): Boolean {
        val byteIdentical = match.kind == TwinSenseMatchKind.EXACT_AUDIO &&
            !match.versionWarning &&
            match.reasons.any { reason -> reason.contains("SHA-256 signature of sampled beginning, middle and ending bytes") }
        val corroboratedCopy = match.kind in setOf(TwinSenseMatchKind.METADATA, TwinSenseMatchKind.ACOUSTIC) &&
            !match.versionWarning &&
            match.confidence >= 75 &&
            (hasCopyMarker(match.first) || hasCopyMarker(match.second)) &&
            match.reasons.any { it == "Matching artist" || it == "Matching artist metadata" } &&
            match.first.durationMs > 0L && match.second.durationMs > 0L &&
            kotlin.math.abs(match.first.durationMs - match.second.durationMs) <= 3_000L
        return byteIdentical || corroboratedCopy
    }

    /** Small, fully materialized callers only. The production scanner uses the
     * same criteria over the complete disk-backed graph across all pages. */
    fun tracksToRemove(result: TwinSenseScanResult): List<MusicTrack> {
        require(result.runId.isEmpty()) { "Smart Cleanup requires the complete scan, not just this page." }
        val exactMatches = result.groups.flatMap { it.matches }.filter(::eligible)
        val adjacency = linkedMapOf<String, MutableSet<String>>()
        val byId = linkedMapOf<String, MusicTrack>()
        exactMatches.forEach { match ->
            byId[match.first.id] = match.first
            byId[match.second.id] = match.second
            adjacency.getOrPut(match.first.id) { linkedSetOf() }.add(match.second.id)
            adjacency.getOrPut(match.second.id) { linkedSetOf() }.add(match.first.id)
        }

        val visited = mutableSetOf<String>()
        val removals = mutableListOf<MusicTrack>()
        adjacency.keys.forEach { start ->
            if (!visited.add(start)) return@forEach
            val stack = ArrayDeque<String>()
            val component = mutableListOf<String>()
            stack.add(start)
            while (stack.isNotEmpty()) {
                val current = stack.removeLast()
                component += current
                adjacency[current].orEmpty().forEach { neighbor ->
                    if (visited.add(neighbor)) stack.add(neighbor)
                }
            }
            if (component.size < 2) return@forEach
            val ranked = component.mapNotNull(byId::get).sortedWith(
                compareByDescending<MusicTrack> { quality(it) }
                    .thenByDescending { it.addedAt }
            )
            removals += ranked.drop(1)
        }
        return removals.distinctBy { it.id }
    }

    private fun fileName(track: MusicTrack): String =
        track.fileName.takeIf { it.isNotBlank() }?.substringAfterLast('/')?.let { name ->
            name.replace(Regex("""\.[^.]+$"""), "")
        } ?: runCatching {
            Uri.parse(track.uri).lastPathSegment?.let { Uri.decode(it) }
                ?.replace(Regex("""\.[^.]+$"""), "").orEmpty()
        }.getOrDefault("")

    /** Name markers help select a likely copy, but never establish duplication by themselves. */
    fun hasCopyMarker(track: MusicTrack): Boolean {
        val value = "${track.title} ${fileName(track)}".lowercase(Locale.ROOT)
        val copySuffix = Regex(
            """(?:^|\s)(?:copy|duplicate|duplicated|dup|backup|clone)(?:\s+of)?\s+|(?:\s*\(\s*(?:(?:copy|duplicate|duplicated|dup|backup|clone)(?:[-_ ]*\d+)?|\d+)\s*\)\s*$|\s*\[\s*(?:(?:copy|duplicate|duplicated|dup|backup|clone)(?:[-_ ]*\d+)?|\d+)\s*\]\s*$|\s*[-_]\s*(?:copy|duplicate|duplicated|dup|backup|clone)(?:[-_ ]*\d+)?\s*$|\s+(?:copy|duplicate|duplicated|dup|backup|clone)\s*\d*\s*$|\s+\(\d+\)\s*$|\s+\d+\s*$)""",
            RegexOption.IGNORE_CASE
        )
        return copySuffix.containsMatchIn(value)
    }

    private fun copyTitlePenalty(track: MusicTrack): Int = if (hasCopyMarker(track)) 100 else 0

    fun formatBytes(bytes: Long): String = when {
        bytes >= 1024L * 1024L -> "${"%.1f".format(bytes / (1024.0 * 1024.0))} MB"
        bytes >= 1024L -> "${"%.1f".format(bytes / 1024.0)} KB"
        else -> "$bytes B"
    }

    internal fun quality(track: MusicTrack): Double =
        -copyTitlePenalty(track).toDouble() +
            (if (track.title.isNotBlank() && track.title != fileName(track)) 4.0 else 0.0) +
            (if (track.artist.isNotBlank() && !track.artist.equals("Unknown Artist", true)) 3.0 else 0.0) +
            (if (track.album.isNotBlank() && !track.album.equals("Unknown Album", true)) 2.0 else 0.0) +
            (if (track.durationMs > 0L) 2.0 else 0.0) +
            (if (track.bitrate > 0) 1.0 else 0.0) +
            (if (track.sampleRate > 0) 1.0 else 0.0) +
            (if (!track.artworkUri.isNullOrBlank()) 1.0 else 0.0) +
            (min(track.sizeBytes.toDouble() / (1024.0 * 1024.0), 100.0) / 100.0)
}
