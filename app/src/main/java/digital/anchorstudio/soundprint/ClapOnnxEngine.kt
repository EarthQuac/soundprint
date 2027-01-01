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
import android.os.Process
import android.os.SystemClock
import java.util.concurrent.Executors
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.coroutines.coroutineContext
import kotlin.math.max

data class ClapAnalysisResult(
    val scores: Map<String, Float>,
    val embedding: FloatArray,
    val evidence: ClapTrackEvidence? = null
)

/** Runs the CLAP2 audio-only encoder and ranks its embedding against bundled mood vectors. */
class ClapOnnxEngine(context: Context) : AutoCloseable {
    private val app = context.applicationContext
    private val environment by lazy { OrtEnvironment.getEnvironment() }
    private var audioSession: OrtSession? = null
    private val vibeCatalog by lazy { ClapVibeCatalog(app) }
    private val moodEmbeddings: Map<SoundprintMood, FloatArray> get() = vibeCatalog.byMood
    private val modelManager = ClapModelManager(app)

    private val dispatcher = Executors.newSingleThreadExecutor { task ->
        Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
            task.run()
        }, "Soundprint-CLAP")
    }.asCoroutineDispatcher()
    private var threads = 2
    private var lastChange = 0L
    internal var resources: ClapScanResources? = null

    suspend fun prepare(onProgress: (ClapModelProgress) -> Unit = {}) = withContext(dispatcher) {
        val jobContext = coroutineContext
        threads = resources?.allowed()?.threads ?: 2
        lastChange = SystemClock.elapsedRealtime()
        fun report(progress: ClapModelProgress) {
            jobContext.ensureActive()
            onProgress(progress)
        }
        fun initializing(completed: Long) = report(ClapModelProgress("Initializing offline model", completed, 3L))
        val session = OrtSession.SessionOptions().use { options ->
            options.setIntraOpNumThreads(threads)
            options.addConfigEntry("session.intra_op.allow_spinning", "0")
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

    // ONNX fixes the thread count at session creation. Downshift between tracks,
    // but avoid cycling the session during short pauses or playback transitions.
    internal suspend fun adapt() {
        val target = resources?.allowed()?.threads ?: return
        if (target == threads || (target > threads && SystemClock.elapsedRealtime() - lastChange < 60_000)) return
        audioSession?.close()
        audioSession = null
        prepare()
    }

    suspend fun analyse(track: MusicTrack, onInferenceStart: () -> Unit = {}): ClapAnalysisResult =
        analyseTimed(track, ScanTiming(), onInferenceStart)

    internal suspend fun analyseTimed(track: MusicTrack, timing: ScanTiming, onInferenceStart: () -> Unit): ClapAnalysisResult =
        withContext(dispatcher) {
            val cache = ClapWindowCache(ClapWindowCache.directory(app.cacheDir), listOf(
                CLAP_MODEL_VERSION, BuildConfig.CLAP_MODEL_SHA256, track.id, track.uri,
                track.sizeBytes.toString(), track.modifiedAt.toString(), track.contentHash.orEmpty(), track.mimeType
            ), moodEmbeddings.values.first().size)
            cache.use {
                val result = analyseWindows(track, cache, timing, onInferenceStart)
                coroutineContext.ensureActive()
                cache.discard()
                result
            }
        }

    private suspend fun analyseWindows(
        track: MusicTrack, cache: ClapWindowCache, timing: ScanTiming, onInferenceStart: () -> Unit
    ): ClapAnalysisResult {
        check(audioSession != null && moodEmbeddings.size == SoundprintMood.entries.size) {
            "The CLAP2 model has not been prepared."
        }
        data class Passage(val vector: FloatArray, val samples: Int, val evidence: ClapSectionWeight)
        val passages = mutableListOf<Passage>()
        var reduced = false
        fun pooled(): ClapAnalysisResult {
            val aggregate = ClapTrackAccumulator()
            val reference = ClapSectionWeight.reference(passages.map { it.evidence }, CLAP_MOOD_CONFIDENCE_THRESHOLD)
            for ((vector, size, evidence) in passages) {
                val weight = evidence.effectiveSamples(size, reference, CLAP_MOOD_CONFIDENCE_THRESHOLD)
                if (weight < size) reduced = true
                aggregate.add(vector, size, vibeCatalog.vocalContrast(vector), weight)
            }
            return classify(aggregate.embedding(), aggregate.evidence())
        }
        var started = false
        return ScanAudioReader.useTrack(app, track, timing) { reader ->
            val plan = ScanSampling.mood(reader.durationMs)
            suspend fun analyze(index: Int, section: ScanSection) {
                coroutineContext.ensureActive()
                resources?.allowed()
                val start = SystemClock.elapsedRealtime()
                var pcm: FloatArray? = null
                val samples = ClapWindowSamples { buffer ->
                    check(pcm == null)
                    pcm = buffer
                }
                reader.decode(section) { buffer, count, rate ->
                    for (i in 0 until count) samples.add(buffer[i], rate)
                    true
                }
                samples.finish()
                val window = checkNotNull(pcm)
                val load = resources?.allowed()
                if (hasClapSignal(window)) {
                    val vector = cache.vector(index, window) {
                        if (!started) {
                            onInferenceStart()
                            started = true
                        }
                        val inference = System.nanoTime()
                        encode(if (window.size < CLAP_SAMPLE_RATE) window.copyOf(CLAP_SAMPLE_RATE) else window)
                            .also { timing.inferenceNs += System.nanoTime() - inference }
                    }
                    coroutineContext.ensureActive()
                    val edge = section.start <= plan.initial.first().start || section.end >= plan.initial.last().end
                    val music = moodEmbeddings.values.maxOf { requireNotNull(ClapVibeMath.cosineSimilarity(vector, it)) }
                    val noise = vibeCatalog.nonMusic.maxOf { requireNotNull(ClapVibeMath.cosineSimilarity(vector, it)) }
                    passages += Passage(vector, window.size, ClapSectionWeight(edge, window, music, noise))
                }
                val rest = load?.restMillis(SystemClock.elapsedRealtime() - start) ?: 0L
                if (rest > 0) {
                    val before = System.nanoTime()
                    delay(rest)
                    timing.restNs += System.nanoTime() - before
                }
            }
            plan.initial.forEachIndexed { i, section -> analyze(i, section) }
            val provisional = if (passages.isEmpty()) null else pooled()
            if (plan.extra.isNotEmpty() && (provisional == null || reduced ||
                    ScanSampling.uncertainMood(provisional, passages.size < plan.initial.size))) {
                plan.extra.forEachIndexed { i, section -> analyze(plan.initial.size + i, section) }
                pooled()
            } else requireNotNull(provisional) { "The sampled sections contain no varying audio." }
        }
    }

    internal fun encode(waveform: FloatArray): FloatArray {
        val session = audioSession ?: error("The CLAP2 audio model is not loaded.")
        require(waveform.size in CLAP_SAMPLE_RATE..CLAP_WINDOW_SIZE)
        OnnxTensor.createTensor(
            environment, FloatBuffer.wrap(waveform), longArrayOf(1L, waveform.size.toLong())
        ).use { tensor ->
            session.run(mapOf("audio" to tensor)).use { result ->
                val output = result.get("audio_embedding").get() as OnnxTensor
                return ClapVibeMath.normalize(flatten(output.value))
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
    fun classify(embedding: FloatArray, evidence: ClapTrackEvidence? = null): ClapAnalysisResult {
        val audioEmbedding = ClapVibeMath.normalize(embedding)
        val similarities = SoundprintMood.entries.mapNotNull { mood ->
            ClapVibeMath.cosineSimilarity(audioEmbedding, moodEmbeddings.getValue(mood))
                ?.let { mood.id to it }
        }
        // Both fresh and cached embeddings must beat the non-music alternatives.
        val nonMusic = vibeCatalog.nonMusic.maxOf { control ->
            requireNotNull(ClapVibeMath.cosineSimilarity(audioEmbedding, control))
        }
        val scores = ClapMoodScoring.classify(
            similarities, nonMusic, vibeCatalog.dimensionsOf(audioEmbedding), evidence?.meanNorm ?: 1f
        )
        // A track can be instrumental even if it matches none of the 17 moods.
        val instrumental = vibeCatalog.instrumentalSimilarity(audioEmbedding)
        val confirmed = instrumental > nonMusic && instrumental >= CLAP_MOOD_CONFIDENCE_THRESHOLD
        return ClapAnalysisResult(scores, audioEmbedding, evidence?.copy(instrumentalMatch = confirmed))
    }

    override fun close() {
        audioSession?.close()
        audioSession = null
        dispatcher.close()
    }

    private fun flatten(value: Any?): FloatArray = when (value) {
        is FloatArray -> value
        is Array<*> -> value.flatMap { flatten(it).asIterable() }.toFloatArray()
        is Number -> floatArrayOf(value.toFloat())
        else -> error("CLAP2 returned an unsupported tensor value.")
    }
}

internal const val CLAP_SAMPLE_RATE = 32_000
internal const val CLAP_WINDOW_SIZE = 20 * CLAP_SAMPLE_RATE

internal fun hasClapSignal(waveform: FloatArray): Boolean {
    require(waveform.all(Float::isFinite)) { "The sampled audio contains invalid PCM." }
    return waveform.any { it != waveform.first() }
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
        dimensions: ClapDimensions,
        meanNorm: Float = 1f
    ): Map<String, Float> {
        // A low vocal score must never promote silence or static into instrumental music.
        val valid = raw.filter { (id, score) -> id.isNotBlank() && score in -1f..1f }
        if (valid.none { it.second > strongestNonMusic }) return emptyMap()
        val adjusted = valid.map { (id, score) -> id to dimensions.adjust(id, score) }
        val pooled = storeAboveThreshold(adjusted, CLAP_MOOD_CONFIDENCE_THRESHOLD, strongestNonMusic)
        if (pooled.size < 2 || meanNorm == 1f) return pooled
        // The dot product of the unnormalized mean and a unit prompt is exactly the
        // duration-weighted mean cosine. Undo normalization for secondary matches
        // so varied sections cannot inflate weak labels above the threshold.
        val primary = pooled.keys.first()
        return pooled.filter { (id, stored) ->
            id == primary || (stored * 2f - 1f) * meanNorm >= CLAP_MOOD_CONFIDENCE_THRESHOLD
        }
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

// Keep one continuous resampling clock across codec buffers and inference boundaries.
// The callback consumes the window synchronously before its storage is reused.
internal class ClapWindowSamples(private val consume: (FloatArray) -> Unit) {
    private val window = FloatArray(CLAP_WINDOW_SIZE)
    private var size = 0
    private var emitted = 0L
    private var previous = 0f
    private var frame = 0L
    private var sampleRate = 0

    fun add(value: Float, rate: Int) {
        require(rate > 0 && (sampleRate == 0 || sampleRate == rate))
        sampleRate = rate
        val end = frame * CLAP_SAMPLE_RATE
        while (emitted * rate <= end) {
            val mix = if (frame == 0L) 1f else 1f - (end - emitted * rate) / CLAP_SAMPLE_RATE.toFloat()
            emit(previous + (value - previous) * mix)
        }
        frame++
        previous = value
    }

    private fun emit(value: Float) {
        window[size++] = value
        emitted++
        if (size == window.size) {
            consume(window)
            size = 0
        }
    }

    fun finish() {
        val count = frame * CLAP_SAMPLE_RATE / sampleRate.coerceAtLeast(1)
        while (emitted < count) emit(previous)
        if (size > 0) consume(window.copyOf(size))
    }
}
