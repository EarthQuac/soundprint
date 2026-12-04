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
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.coroutines.coroutineContext
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

data class ClapAnalysisResult(val scores: Map<String, Float>, val embedding: FloatArray)

/** Runs the CLAP2 audio-only encoder and ranks its embedding against bundled mood vectors. */
class ClapOnnxEngine(context: Context) : AutoCloseable {
    private val app = context.applicationContext
    private val environment = OrtEnvironment.getEnvironment()
    private var audioSession: OrtSession? = null
    private var moodEmbeddings: Map<SoundprintMood, FloatArray> = emptyMap()
    private val modelManager = ClapModelManager(app)

    suspend fun prepare(onProgress: (ClapModelInstallProgress) -> Unit = {}) = withContext(Dispatchers.IO) {
        val file = modelManager.install(onProgress).audioModel
        val embeddings = loadMoodEmbeddings()
        val options = OrtSession.SessionOptions().apply { setIntraOpNumThreads(2) }
        val session = environment.createSession(file.absolutePath, options)
        try {
            validateModelContract(session, embeddings)
        } catch (error: Exception) {
            session.close()
            throw error
        }
        audioSession?.close()
        moodEmbeddings = embeddings
        audioSession = session
    }

    suspend fun analyse(track: MusicTrack, onInferenceStart: () -> Unit = {}): ClapAnalysisResult {
        check(audioSession != null && moodEmbeddings.size == SoundprintMood.entries.size) {
            "The CLAP2 model has not been prepared."
        }
        val waveform = ClapPcmDecoder(app).decodeCenterWindow(track)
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
                    val audioEmbedding = normalize(flatten((result.get(outputName).get() as OnnxTensor).value))
                    val scores = moodEmbeddings.mapNotNull { (mood, vector) ->
                        val cosine = dot(audioEmbedding, vector)
                        if (cosine < CLAP_MOOD_CONFIDENCE_THRESHOLD) null
                        else mood.id to ((cosine + 1f) / 2f).coerceIn(0f, 1f)
                    }.sortedByDescending { it.second }.take(3).toMap()
                    ClapAnalysisResult(scores, audioEmbedding)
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
            "The CLAP2 text embeddings do not match Soundprint's 36 categorized vibes."
        }
        val input = session.inputInfo.entries.singleOrNull()
            ?: error("The CLAP2 audio model must expose exactly one waveform input.")
        require(input.key == "audio") { "Unexpected CLAP2 input name: ${input.key}" }
        val inputTensor = input.value.info as? TensorInfo
            ?: error("The CLAP2 waveform input is not a tensor.")
        require(inputTensor.shape.size == 2 && inputTensor.shape[1] == -1L) {
            "The CLAP2 model does not expose a dynamic [batch, samples] waveform input: ${inputTensor.shape.contentToString()}"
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
        require(outputTensor.shape.size == 2 && outputTensor.shape[1] == expectedDimension.toLong()) {
            "CLAP2 audio output dimension does not match the mood embeddings: ${outputTensor.shape.contentToString()} vs $expectedDimension."
        }
        require(embeddings.values.all { it.size == expectedDimension && it.all(Float::isFinite) }) {
            "The CLAP2 mood embeddings contain invalid or inconsistent vectors."
        }
    }

    private fun loadMoodEmbeddings(): Map<SoundprintMood, FloatArray> {
        val entries = org.json.JSONArray(app.assets.open("mood_embeddings.json").bufferedReader().use { it.readText() })
        val byId = SoundprintMood.entries.associateBy { it.id }
        val parsed = linkedMapOf<SoundprintMood, FloatArray>()
        for (index in 0 until entries.length()) {
            val entry = entries.getJSONObject(index)
            val mood = byId[entry.getString("id")] ?: continue
            require(entry.getString("label") == mood.title && entry.getString("category") == mood.category) {
                "CLAP2 vibe metadata does not match the app catalogue for ${mood.id}."
            }
            val vector = entry.getJSONArray("vector")
            parsed[mood] = normalize(FloatArray(vector.length()) { vector.getDouble(it).toFloat() })
        }
        require(parsed.keys == byId.values.toSet()) { "The bundled CLAP2 vectors must contain all 36 categorized vibes." }
        return parsed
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

    private fun normalize(values: FloatArray): FloatArray {
        val norm = sqrt(values.sumOf { it.toDouble() * it }.toFloat()).coerceAtLeast(1e-12f)
        return FloatArray(values.size) { values[it] / norm }
    }

    private fun dot(a: FloatArray, b: FloatArray): Float {
        require(a.size == b.size) { "CLAP2 audio and text embeddings have different dimensions." }
        var total = 0f
        for (index in a.indices) total += a[index] * b[index]
        return total.coerceIn(-1f, 1f)
    }

    private companion object {
        const val MAX_WINDOW_SAMPLES = 640_000
    }
}

/** Decodes a centered, at-most-20-second 32 kHz mono waveform for CLAP2. */
private class ClapPcmDecoder(private val context: Context) {
    suspend fun decodeCenterWindow(track: MusicTrack): FloatArray = withContext(Dispatchers.IO) {
        val extractor = MediaExtractor()
        var decoder: MediaCodec? = null
        val samples = FloatAccumulator()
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
                            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0 || samples.size >= outputRate * 20) outputEnded = true
                        } finally {
                            decoder.releaseOutputBuffer(outputIndex, false)
                        }
                    }
                }
            }
            require(samples.size >= outputRate) { "Android could not decode at least one second of audio from this track." }
            resample(samples.toArray(), outputRate, 32_000)
        } finally {
            runCatching { decoder?.stop() }
            runCatching { decoder?.release() }
            runCatching { extractor.release() }
        }
    }

    private fun appendWindow(
        source: ByteBuffer, info: MediaCodec.BufferInfo, channels: Int, encoding: Int, rate: Int,
        startUs: Long, endUs: Long, output: FloatAccumulator
    ) {
        val channelCount = channels.coerceAtLeast(1)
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
            output.add((sum / channelCount).toFloat().coerceIn(-1f, 1f))
        }
    }

    private fun resample(input: FloatArray, from: Int, to: Int): FloatArray {
        if (from == to) return input
        val count = (input.size.toLong() * to / from).toInt().coerceAtLeast(1)
        return FloatArray(count) { index ->
            val position = index.toDouble() * from / to
            val left = position.toInt().coerceIn(0, input.lastIndex)
            val right = min(input.lastIndex, left + 1)
            val mix = (position - left).toFloat()
            input[left] * (1f - mix) + input[right] * mix
        }
    }

    private class FloatAccumulator {
        private var data = FloatArray(65_536)
        var size = 0
            private set
        fun add(value: Float) {
            if (size == data.size) data = data.copyOf(data.size * 2)
            data[size++] = value
        }
        fun toArray() = data.copyOf(size)
    }
}
