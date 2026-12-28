package digital.anchorstudio.soundprint

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.coroutines.coroutineContext
import kotlin.math.max
import kotlin.math.min

data class ClapAnalysisResult(val scores: Map<String, Float>, val embedding: FloatArray)

/** Runs the CLAP2 audio-only encoder and ranks its embedding against bundled mood vectors. */
class ClapOnnxEngine(context: Context) : AutoCloseable {
    private val app = context.applicationContext
    private val environment by lazy { OrtEnvironment.getEnvironment() }
    private var audioSession: OrtSession? = null
    private val vibeCatalog by lazy { ClapVibeCatalog(app) }
    private val moodEmbeddings: Map<SoundprintMood, FloatArray> get() = vibeCatalog.byMood
    private val modelManager = ClapModelManager(app)

    suspend fun prepare(onProgress: (ClapModelProgress) -> Unit = {}) = withContext(Dispatchers.IO) {
        val jobContext = coroutineContext
        fun report(progress: ClapModelProgress) {
            jobContext.ensureActive()
            onProgress(progress)
        }
        fun initializing(completed: Long) = report(ClapModelProgress("Initializing offline model", completed, 3L))
        val session = OrtSession.SessionOptions().use { options ->
            options.setIntraOpNumThreads(2)
            fun initialize(create: () -> OrtSession): OrtSession {
                initializing(0)
                val embeddings = moodEmbeddings
                initializing(1)
                val candidate = create()
                try {
                    initializing(2)
                    validateModelContract(candidate, embeddings)
                    initializing(3)
                    return candidate
                } catch (error: Exception) {
                    candidate.close()
                    throw error
                }
            }
            modelManager.withVerifiedModel(
                progress = ::report,
                fromBuffer = { buffer -> initialize { environment.createSession(buffer, options) } },
                fromFile = { file -> initialize { environment.createSession(file.absolutePath, options) } }
            )
        }
        audioSession?.close()
        audioSession = session
    }

    suspend fun analyse(track: MusicTrack, onInferenceStart: () -> Unit = {}): ClapAnalysisResult {
        check(audioSession != null && moodEmbeddings.size == SoundprintMood.entries.size) {
            "The CLAP2 model has not been prepared."
        }
        val waveform = ClapPcmDecoder(app).decodeCenterWindow(track)
        requireClapSignal(waveform)
        onInferenceStart()
        return withContext(Dispatchers.Default) {
            val session = audioSession ?: error("The CLAP2 audio model is not loaded.")
            val inputName = session.inputInfo.keys.firstOrNull() ?: error("The CLAP2 model has no input.")
            require(waveform.size <= MAX_WINDOW_SAMPLES) { "The decoded CLAP2 audio window is longer than 20 seconds." }
            val tensor = OnnxTensor.createTensor(
                environment,
                FloatBuffer.wrap(waveform),
                longArrayOf(1L, waveform.size.toLong())
            )
            try {
                session.run(mapOf(inputName to tensor)).use { result ->
                    val outputName = session.outputNames.firstOrNull() ?: error("The CLAP2 model has no output.")
                    val audioEmbedding = ClapVibeMath.normalize(flatten((result.get(outputName).get() as OnnxTensor).value))
                    classify(audioEmbedding)
                }
            } finally {
                tensor.close()
            }
        }
    }

    private fun validateModelContract(
        session: OrtSession,
        embeddings: Map<SoundprintMood, FloatArray>
    ) {
        require(embeddings.keys == SoundprintMood.entries.toSet()) {
            "The CLAP2 text embeddings do not match Soundprint's 17 curated moods and moments."
        }
        val input = session.inputInfo.entries.singleOrNull()
            ?: error("The CLAP2 audio model must expose exactly one waveform input.")
        require(input.key == "audio") { "Unexpected CLAP2 input name: ${input.key}" }
        val inputTensor = input.value.info as? TensorInfo
            ?: error("The CLAP2 waveform input is not a tensor.")
        require(inputTensor.shape.size == 2 && inputTensor.shape[0] == -1L && inputTensor.shape[1] == -1L) {
            "The CLAP2 model must expose dynamic batch and sample axes: ${inputTensor.shape.contentToString()}"
        }
        val outputName = session.outputNames.singleOrNull()
            ?: error("The CLAP2 audio model must expose exactly one audio embedding output.")
        require(outputName == "audio_embedding") {
            "Unexpected CLAP2 output name: $outputName"
        }
        val outputTensor = session.outputInfo[outputName]?.info as? TensorInfo
            ?: error("The CLAP2 audio embedding output is not a tensor.")
        val expectedDimension = embeddings.values.firstOrNull()?.size
            ?: error("The CLAP2 text embedding set is empty.")
        require(outputTensor.shape.size == 2 && outputTensor.shape[0] == -1L &&
            outputTensor.shape[1] == expectedDimension.toLong()) {
            "CLAP2 audio output must expose a dynamic batch axis and the expected embedding dimension: ${outputTensor.shape.contentToString()} vs $expectedDimension."
        }
        require(embeddings.values.all { it.size == expectedDimension && it.all(Float::isFinite) }) {
            "The CLAP2 mood embeddings contain invalid or inconsistent vectors."
        }
    }

    /**
     * Re-scores a previously cached audio vector against the current vibe catalog.
     * Catalog improvements can therefore refresh classifications without decoding audio again.
     */
    fun classify(embedding: FloatArray): ClapAnalysisResult {
        val audioEmbedding = ClapVibeMath.normalize(embedding)
        val similarities = SoundprintMood.entries.mapNotNull { mood ->
            ClapVibeMath.cosineSimilarity(audioEmbedding, moodEmbeddings.getValue(mood))
                ?.let { mood.id to it }
        }
        // Both fresh and cached embeddings must beat the non-music alternatives.
        val nonMusic = vibeCatalog.nonMusic.maxOf { control ->
            requireNotNull(ClapVibeMath.cosineSimilarity(audioEmbedding, control))
        }
        val scores = ClapMoodScoring.classify(similarities, nonMusic, vibeCatalog.dimensionsOf(audioEmbedding))
        return ClapAnalysisResult(scores, audioEmbedding)
    }

    override fun close() {
        audioSession?.close()
        audioSession = null
    }

    private fun flatten(value: Any?): FloatArray = when (value) {
        is FloatArray -> value
        is Array<*> -> value.flatMap { flatten(it).asIterable() }.toFloatArray()
        is Number -> floatArrayOf(value.toFloat())
        else -> error("CLAP2 returned an unsupported tensor value.")
    }

    private companion object {
        const val MAX_WINDOW_SAMPLES = 640_000
    }
}

// Do not persist a model-generated mood or embedding for digital silence.
internal fun requireClapSignal(waveform: FloatArray) {
    require(waveform.all(Float::isFinite)) { "The sampled audio contains invalid PCM." }
    require(waveform.any { it != waveform.first() }) { "The sampled audio has no variation." }
}

/** Signed high-minus-low cosine contrasts. A neutral axis leaves its labels unchanged. */
internal data class ClapDimensions(val energy: Float, val valence: Float, val vocals: Float) {
    init { require(energy.isFinite() && valence.isFinite() && vocals.isFinite()) }

    fun adjust(id: String, similarity: Float): Float {
        // Bound the influence of auxiliary evidence. Energy alone is a weak cue for Hype.
        val delta = when (id) {
            "feel_good" -> valence
            "sad_melancholy" -> -valence
            "focus" -> -vocals.coerceIn(-.06f, .06f) * .5f
            "hype" -> energy.coerceIn(-.06f, .06f) * .25f
            else -> 0f
        }
        return (similarity + delta.coerceIn(-.06f, .06f)).coerceIn(-1f, 1f)
    }
}

internal object ClapMoodScoring {
    fun classify(
        raw: List<Pair<String, Float>>,
        strongestNonMusic: Float,
        dimensions: ClapDimensions
    ): Map<String, Float> {
        // A low vocal score must never promote silence or static into instrumental music.
        val valid = raw.filter { (id, score) -> id.isNotBlank() && score in -1f..1f }
        if (valid.none { it.second > strongestNonMusic }) return emptyMap()
        val adjusted = valid.map { (id, score) -> id to dimensions.adjust(id, score) }
        return storeAboveThreshold(adjusted, CLAP_MOOD_CONFIDENCE_THRESHOLD, strongestNonMusic)
    }

    fun storeAboveThreshold(
        similarities: Iterable<Pair<String, Float>>,
        threshold: Float,
        strongestNonMusic: Float = -1f
    ): Map<String, Float> {
        require(threshold.isFinite() && threshold in -1f..1f) {
            "Mood similarity threshold must be between -1 and 1."
        }
        require(strongestNonMusic.isFinite() && strongestNonMusic in -1f..1f)
        val matches = similarities.asSequence()
            .filter { (id, similarity) -> id.isNotBlank() && similarity in threshold..1f }
            .sortedByDescending { it.second }
            .toList()
        // A secondary label must be at least as close in score to the best music
        // description as to the strongest noise control. No fixed number of labels.
        if (matches.isEmpty() || matches.first().second <= strongestNonMusic) return emptyMap()
        val midpoint = (matches.first().second + strongestNonMusic) / 2f
        return matches.takeWhile { it.second >= midpoint }
            .associate { (id, similarity) -> id to ((similarity + 1f) / 2f) }
    }
}

/** Decodes a centered, at-most-20-second 32 kHz mono waveform for CLAP2. */
private class ClapPcmDecoder(private val context: Context) {
    suspend fun decodeCenterWindow(track: MusicTrack): FloatArray = withContext(Dispatchers.IO) {
        val extractor = MediaExtractor()
        var decoder: MediaCodec? = null
        val samples = ClapWindowSamples()
        var sampleRate = track.sampleRate.takeIf { it > 0 } ?: 44_100
        var channels = track.channelCount.takeIf { it > 0 } ?: 2
        val durationUs = track.durationMs.coerceAtLeast(0L) * 1000L
        val targetDurationUs = 20_000_000L
        val startUs = if (durationUs > targetDurationUs) durationUs / 2L - targetDurationUs / 2L else 0L
        val endUs = if (durationUs > 0L) min(durationUs, startUs + targetDurationUs) else Long.MAX_VALUE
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
            if (startUs > 0L) extractor.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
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
                        if (size < 0 || time >= endUs) {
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
                            val buffer = decoder.getOutputBuffer(outputIndex)
                            if (buffer != null && info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                                appendWindow(buffer, info, outputChannels, encoding, outputRate, startUs, endUs, samples)
                            }
                            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0 || samples.full) outputEnded = true
                        } finally {
                            decoder.releaseOutputBuffer(outputIndex, false)
                        }
                    }
                }
            }
            samples.toArray().also { require(it.size >= 32_000) { "Android could not decode at least one second of audio from this track." } }
        } finally {
            runCatching { decoder?.stop() }
            runCatching { decoder?.release() }
            runCatching { extractor.release() }
        }
    }

    private fun appendWindow(
        source: ByteBuffer, info: MediaCodec.BufferInfo, channels: Int, encoding: Int, rate: Int,
        startUs: Long, endUs: Long, output: ClapWindowSamples
    ) {
        require(channels in 1..256 && rate > 0) { "Invalid decoded PCM format." }
        val channelCount = channels
        val bytes = when (encoding) { AudioFormat.ENCODING_PCM_FLOAT -> 4; AudioFormat.ENCODING_PCM_8BIT -> 1; else -> 2 }
        val frameBytes = bytes * channelCount
        val frames = info.size / frameBytes
        val firstFrame = max(0, (((startUs - info.presentationTimeUs).coerceAtLeast(0L) * rate) / 1_000_000L).toInt())
        val lastFrame = if (endUs == Long.MAX_VALUE) frames else min(
            frames,
            (((endUs - info.presentationTimeUs).coerceAtLeast(0L) * rate) / 1_000_000L).toInt()
        )
        if (lastFrame <= firstFrame) return
        val data = source.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        data.position(info.offset + firstFrame * frameBytes)
        data.limit(info.offset + lastFrame * frameBytes)
        while (!output.full && data.remaining() >= frameBytes) {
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

// Linear interpolation into the model's fixed 20-second, 32 kHz mono window.
// Source sample rate affects time between samples, never the allocation size.
internal class ClapWindowSamples {
    private val window = FloatArray(640_000)
    var size = 0
        private set
    val full get() = size == window.size
    private var previous = 0f
    private var frame = 0L
    private var sampleRate = 0

    fun add(value: Float, rate: Int) {
        require(rate > 0 && (sampleRate == 0 || sampleRate == rate))
        sampleRate = rate
        val end = frame * 32_000L
        while (!full && size.toLong() * rate <= end) {
            val mix = if (frame == 0L) 1f else 1f - (end - size.toLong() * rate) / 32_000f
            window[size++] = previous + (value - previous) * mix
        }
        frame++
        previous = value
    }

    fun toArray(): FloatArray {
        val count = minOf(window.size.toLong(), frame * 32_000L / sampleRate.coerceAtLeast(1)).toInt()
        while (size < count) window[size++] = previous
        return if (count == window.size) window else window.copyOf(count)
    }
}
