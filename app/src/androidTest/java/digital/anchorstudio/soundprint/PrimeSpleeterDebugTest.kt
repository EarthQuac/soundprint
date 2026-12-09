package digital.anchorstudio.soundprint

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Device-only proof harness for the real Spleeter 2-stem ONNX models.
 *
 * Supply files in the target app's external files directory (see docs/prime/README.md), or
 * override the paths with instrumentation arguments primeInput, primeVocalsModel and
 * primeAccompanimentModel. This test deliberately does not bundle or download model weights.
 */
@RunWith(AndroidJUnit4::class)
class PrimeSpleeterDebugTest {
    @Test
    fun separatesThirtySecondsIntoRealVocalsAndAccompanimentWavFiles() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val args = InstrumentationRegistry.getArguments()
        val root = context.getExternalFilesDir(null) ?: error("App-specific external storage is unavailable.")
        val input = File(args.getString("primeInput") ?: File(root, "prime-input.wav").absolutePath)
        val vocalsModel = File(
            args.getString("primeVocalsModel")
                ?: File(root, "prime-models/vocals.fp16.onnx").absolutePath
        )
        val accompanimentModel = File(
            args.getString("primeAccompanimentModel")
                ?: File(root, "prime-models/accompaniment.fp16.onnx").absolutePath
        )
        require(input.isFile) { "Missing 30-second test clip: ${input.absolutePath}" }
        require(vocalsModel.isFile) { "Missing vocals ONNX model: ${vocalsModel.absolutePath}" }
        require(accompanimentModel.isFile) {
            "Missing accompaniment ONNX model: ${accompanimentModel.absolutePath}"
        }

        val totalStart = SystemClock.elapsedRealtimeNanos()
        val decodeStart = SystemClock.elapsedRealtimeNanos()
        val pcm = decodeThirtySeconds(input)
        val decodeMs = elapsedMs(decodeStart)

        val stftStart = SystemClock.elapsedRealtimeNanos()
        val spectrum = SpleeterStft.forward(pcm)
        val stftMs = elapsedMs(stftStart)

        val environment = OrtEnvironment.getEnvironment()
        val options = OrtSession.SessionOptions().apply { setIntraOpNumThreads(2) }
        var inferenceMs = 0L
        var vocalsInferenceMs = 0L
        var accompanimentInferenceMs = 0L
        val masks = try {
            environment.createSession(vocalsModel.absolutePath, options).use { vocalsSession ->
                environment.createSession(accompanimentModel.absolutePath, options).use { accompanimentSession ->
                    validateModel(vocalsSession, "vocals")
                    validateModel(accompanimentSession, "accompaniment")
                    val inferenceStart = SystemClock.elapsedRealtimeNanos()
                    runSpleeter(vocalsSession, accompanimentSession, spectrum) { model, elapsed ->
                        if (model == "vocals") vocalsInferenceMs += elapsed else accompanimentInferenceMs += elapsed
                    }.also {
                        inferenceMs = elapsedMs(inferenceStart)
                    }
                }
            }
        } finally {
            options.close()
        }

        val outputDirectory = File(root, "prime-debug-output").apply { mkdirs() }
        val vocalsOutput = File(outputDirectory, "vocals.wav")
        val accompanimentOutput = File(outputDirectory, "accompaniment.wav")

        val vocalsIStftStart = SystemClock.elapsedRealtimeNanos()
        SpleeterStft.writeStem(spectrum, masks, vocalsOutput, keepVocals = true)
        val vocalsIStftMs = elapsedMs(vocalsIStftStart)

        val accompanimentIStftStart = SystemClock.elapsedRealtimeNanos()
        SpleeterStft.writeStem(spectrum, masks, accompanimentOutput, keepVocals = false)
        val accompanimentIStftMs = elapsedMs(accompanimentIStftStart)

        val totalMs = elapsedMs(totalStart)
        assertTrue("vocals.wav was not written", vocalsOutput.isFile && vocalsOutput.length() > WAV_HEADER_BYTES)
        assertTrue(
            "accompaniment.wav was not written",
            accompanimentOutput.isFile && accompanimentOutput.length() > WAV_HEADER_BYTES
        )
        assertEquals("Vocals output must be 44.1 kHz stereo PCM16 for 30 seconds.",
            OUTPUT_SAMPLE_RATE * OUTPUT_SECONDS * 4L + WAV_HEADER_BYTES, vocalsOutput.length())
        assertEquals("Accompaniment output must be 44.1 kHz stereo PCM16 for 30 seconds.",
            OUTPUT_SAMPLE_RATE * OUTPUT_SECONDS * 4L + WAV_HEADER_BYTES, accompanimentOutput.length())

        Log.i(
            TAG,
            "PRIME_BENCHMARK " +
                "input=${input.name} duration_s=$OUTPUT_SECONDS sample_rate=$OUTPUT_SAMPLE_RATE " +
                "decode_ms=$decodeMs stft_ms=$stftMs vocals_model_inference_ms=$vocalsInferenceMs " +
                "accompaniment_model_inference_ms=$accompanimentInferenceMs inference_and_mask_ms=$inferenceMs " +
                "vocals_istft_wav_ms=$vocalsIStftMs accompaniment_istft_wav_ms=$accompanimentIStftMs " +
                "total_ms=$totalMs vocals_bytes=${vocalsOutput.length()} " +
                "accompaniment_bytes=${accompanimentOutput.length()} " +
                "device=${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}"
        )
        Log.i(TAG, "PRIME_OUTPUT vocals=${vocalsOutput.absolutePath}")
        Log.i(TAG, "PRIME_OUTPUT accompaniment=${accompanimentOutput.absolutePath}")
    }

    private fun validateModel(session: OrtSession, label: String) {
        val input = session.inputInfo.entries.singleOrNull()
            ?: error("Spleeter $label model must expose exactly one input.")
        require(input.key == MODEL_INPUT_NAME) { "Unexpected $label input name: ${input.key}" }
        val inputTensor = input.value.info as? TensorInfo
            ?: error("Spleeter $label input is not a tensor.")
        val inputShape = inputTensor.shape
        require(inputShape.size == 4 && inputShape[0] == 2L && inputShape[1] == -1L &&
            inputShape[2] == MODEL_FRAMES.toLong() && inputShape[3] == MODEL_BINS.toLong()) {
            "Unexpected Spleeter $label input shape: ${inputShape.contentToString()}"
        }
        val outputName = session.outputNames.singleOrNull()
            ?: error("Spleeter $label model must expose exactly one output.")
        require(outputName == MODEL_OUTPUT_NAME) { "Unexpected $label output name: $outputName" }
        val outputTensor = session.outputInfo[outputName]?.info as? TensorInfo
            ?: error("Spleeter $label output is not a tensor.")
        val outputShape = outputTensor.shape
        require(outputShape.size == 4 && outputShape[0] == 2L && outputShape[1] == -1L &&
            outputShape[2] == MODEL_FRAMES.toLong() && outputShape[3] == MODEL_BINS.toLong()) {
            "Unexpected Spleeter $label output shape: ${outputShape.contentToString()}"
        }
        require(inputTensor.type.toString().contains("FLOAT", ignoreCase = true) &&
            outputTensor.type.toString().contains("FLOAT", ignoreCase = true)) {
            "Spleeter $label input and output must be float32, got ${inputTensor.type} / ${outputTensor.type}"
        }
        Log.i(TAG, "PRIME_MODEL $label input=${input.key}${inputShape.contentToString()} " +
            "output=$outputName${outputShape.contentToString()} type=${inputTensor.type}")
    }

    private fun runSpleeter(
        vocalsSession: OrtSession,
        accompanimentSession: OrtSession,
        spectrum: SpleeterStft.Spectrum,
        onModelInference: (String, Long) -> Unit
    ): FloatArray {
        val frames = spectrum.frameCount
        val masks = FloatArray(2 * frames * MODEL_BINS)
        val chunkSize = 2 * MODEL_FRAMES * MODEL_BINS
        val inputData = FloatArray(chunkSize)
        val inputShape = longArrayOf(2L, 1L, MODEL_FRAMES.toLong(), MODEL_BINS.toLong())
        val vocalsInputName = vocalsSession.inputNames.single()
        val accompanimentInputName = accompanimentSession.inputNames.single()
        val vocalsOutputName = vocalsSession.outputNames.single()
        val accompanimentOutputName = accompanimentSession.outputNames.single()

        var chunkStart = 0
        while (chunkStart < frames) {
            inputData.fill(0f)
            for (channel in 0..1) {
                val channelOffset = channel * MODEL_FRAMES * MODEL_BINS
                for (frameInChunk in 0 until MODEL_FRAMES) {
                    val frame = chunkStart + frameInChunk
                    if (frame >= frames) break
                    val spectrumOffset = (channel * frames + frame) * SpleeterStft.FFT_BINS
                    val inputOffset = channelOffset + frameInChunk * MODEL_BINS
                    for (bin in 0 until MODEL_BINS) {
                        val real = spectrum.real[spectrumOffset + bin]
                        val imaginary = spectrum.imaginary[spectrumOffset + bin]
                        inputData[inputOffset + bin] = sqrt(real * real + imaginary * imaginary)
                    }
                }
            }

            val tensor = OnnxTensor.createTensor(
                OrtEnvironment.getEnvironment(),
                FloatBuffer.wrap(inputData),
                inputShape
            )
            try {
                val vocalsStart = SystemClock.elapsedRealtimeNanos()
                val vocalsBuffer = runModel(vocalsSession, vocalsInputName, vocalsOutputName, tensor)
                onModelInference("vocals", elapsedMs(vocalsStart))
                val accompanimentStart = SystemClock.elapsedRealtimeNanos()
                val accompanimentBuffer = runModel(
                    accompanimentSession, accompanimentInputName, accompanimentOutputName, tensor
                )
                onModelInference("accompaniment", elapsedMs(accompanimentStart))
                val validFrames = min(MODEL_FRAMES, frames - chunkStart)
                for (channel in 0..1) {
                    val modelChannelOffset = channel * MODEL_FRAMES * MODEL_BINS
                    val maskChannelOffset = channel * frames * MODEL_BINS
                    for (frameInChunk in 0 until validFrames) {
                        val sourceOffset = modelChannelOffset + frameInChunk * MODEL_BINS
                        val destinationOffset = maskChannelOffset + (chunkStart + frameInChunk) * MODEL_BINS
                        for (bin in 0 until MODEL_BINS) {
                            val vocalMagnitude = vocalsBuffer.get(sourceOffset + bin).toDouble()
                            val accompanimentMagnitude = accompanimentBuffer.get(sourceOffset + bin).toDouble()
                            val denominator = vocalMagnitude * vocalMagnitude +
                                accompanimentMagnitude * accompanimentMagnitude + MASK_EPSILON
                            val vocalMask = ((vocalMagnitude * vocalMagnitude + MASK_EPSILON / 2.0) /
                                denominator).toFloat().coerceIn(0f, 1f)
                            masks[destinationOffset + bin] = vocalMask
                        }
                    }
                }
            } finally {
                tensor.close()
            }
            chunkStart += MODEL_FRAMES
        }
        return masks
    }

    private fun runModel(
        session: OrtSession,
        inputName: String,
        outputName: String,
        input: OnnxTensor
    ): FloatBuffer {
        session.run(mapOf(inputName to input)).use { result ->
            val output = result.get(outputName).orElseThrow {
                IllegalStateException("Spleeter model omitted output $outputName.")
            } as? OnnxTensor ?: error("Spleeter output $outputName is not a tensor.")
            val buffer = output.floatBuffer
            require(buffer.remaining() == 2 * MODEL_FRAMES * MODEL_BINS) {
                "Unexpected Spleeter output element count: ${buffer.remaining()}"
            }
            return buffer
        }
    }

    private fun decodeThirtySeconds(file: File): PrimeStereoPcm {
        val extractor = MediaExtractor()
        var decoder: MediaCodec? = null
        val left = FloatAccumulator()
        val right = FloatAccumulator()
        var sourceRate = 0
        var sourceChannels = 0
        var pcmEncoding = AudioFormat.ENCODING_PCM_16BIT
        var inputEnded = false
        var outputEnded = false
        val requiredDurationUs = OUTPUT_SECONDS * 1_000_000L
        try {
            extractor.setDataSource(file.absolutePath)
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
            val format = audioFormat ?: error("No audio stream found in ${file.name}.")
            val durationUs = if (format.containsKey(MediaFormat.KEY_DURATION)) {
                format.getLong(MediaFormat.KEY_DURATION)
            } else {
                -1L
            }
            require(durationUs < 0L || durationUs >= requiredDurationUs) {
                "Test clip must be at least 30 seconds; actual duration is ${durationUs / 1_000_000.0}s."
            }
            sourceRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            sourceChannels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            extractor.selectTrack(audioTrackIndex)
            decoder = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
            decoder.configure(format, null, null, 0)
            decoder.start()

            val info = MediaCodec.BufferInfo()
            while (!outputEnded && (sourceRate <= 0 || left.size < sourceRate * OUTPUT_SECONDS)) {
                if (!inputEnded) {
                    val inputIndex = decoder.dequeueInputBuffer(CODEC_TIMEOUT_US)
                    if (inputIndex >= 0) {
                        val inputBuffer = decoder.getInputBuffer(inputIndex)
                            ?: error("Decoder input buffer is unavailable.")
                        inputBuffer.clear()
                        val sampleTime = extractor.sampleTime
                        val sampleSize = if (sampleTime >= requiredDurationUs) -1
                            else extractor.readSampleData(inputBuffer, 0)
                        if (sampleSize < 0) {
                            decoder.queueInputBuffer(
                                inputIndex, 0, 0, max(0L, sampleTime),
                                MediaCodec.BUFFER_FLAG_END_OF_STREAM
                            )
                            inputEnded = true
                        } else {
                            decoder.queueInputBuffer(inputIndex, 0, sampleSize, max(0L, sampleTime), 0)
                            extractor.advance()
                        }
                    }
                }

                when (val outputIndex = decoder.dequeueOutputBuffer(info, CODEC_TIMEOUT_US)) {
                    MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val outputFormat = decoder.outputFormat
                        sourceRate = outputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        sourceChannels = outputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        if (outputFormat.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                            pcmEncoding = outputFormat.getInteger(MediaFormat.KEY_PCM_ENCODING)
                        }
                    }
                    MediaCodec.INFO_TRY_AGAIN_LATER -> Unit
                    else -> if (outputIndex >= 0) {
                        try {
                            val outputBuffer = decoder.getOutputBuffer(outputIndex)
                            if (outputBuffer != null && info.size > 0 &&
                                info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                                appendDecodedPcm(
                                    outputBuffer, info, sourceChannels, pcmEncoding, sourceRate,
                                    left, right, sourceRate * OUTPUT_SECONDS
                                )
                            }
                            outputEnded = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                        } finally {
                            decoder.releaseOutputBuffer(outputIndex, false)
                        }
                    }
                }
            }
            require(sourceRate > 0 && sourceChannels > 0) { "Decoder did not report a valid PCM format." }
            require(left.size >= sourceRate * OUTPUT_SECONDS) {
                "Could not decode 30 seconds; decoded ${left.size / sourceRate.toFloat()} seconds."
            }
            return PrimeStereoPcm(
                resample(left.toArray(), sourceRate, OUTPUT_SAMPLE_RATE),
                resample(right.toArray(), sourceRate, OUTPUT_SAMPLE_RATE)
            )
        } finally {
            runCatching { decoder?.stop() }
            runCatching { decoder?.release() }
            runCatching { extractor.release() }
        }
    }

    private fun appendDecodedPcm(
        source: ByteBuffer,
        info: MediaCodec.BufferInfo,
        channels: Int,
        encoding: Int,
        sampleRate: Int,
        left: FloatAccumulator,
        right: FloatAccumulator,
        maxFrames: Int
    ) {
        val channelCount = channels.coerceAtLeast(1)
        val bytesPerSample = when (encoding) {
            AudioFormat.ENCODING_PCM_FLOAT -> 4
            AudioFormat.ENCODING_PCM_8BIT -> 1
            else -> 2
        }
        val frameBytes = bytesPerSample * channelCount
        val framesToRead = min(info.size / frameBytes, maxFrames - left.size)
        val data = source.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        data.position(info.offset)
        data.limit(info.offset + framesToRead * frameBytes)
        repeat(framesToRead) {
            var first = 0f
            var second = 0f
            repeat(channelCount) { channel ->
                val sample = when (encoding) {
                    AudioFormat.ENCODING_PCM_FLOAT -> data.float
                    AudioFormat.ENCODING_PCM_8BIT -> ((data.get().toInt() and 0xff) - 128) / 128f
                    else -> data.short / 32768f
                }.coerceIn(-1f, 1f)
                if (channel == 0) first = sample
                if (channel == 1) second = sample
            }
            left.add(first)
            right.add(if (channelCount == 1) first else second)
        }
    }

    private fun resample(input: FloatArray, fromRate: Int, toRate: Int): FloatArray {
        val outputCount = OUTPUT_SECONDS * toRate
        return FloatArray(outputCount) { index ->
            val position = index.toDouble() * fromRate / toRate
            val lower = position.toInt().coerceIn(0, input.lastIndex)
            val upper = min(input.lastIndex, lower + 1)
            val fraction = (position - lower).toFloat()
            input[lower] * (1f - fraction) + input[upper] * fraction
        }
    }

    private class FloatAccumulator {
        private var values = FloatArray(65_536)
        var size: Int = 0
            private set

        fun add(value: Float) {
            if (size == values.size) values = values.copyOf(values.size * 2)
            values[size++] = value
        }

        fun toArray(): FloatArray = values.copyOf(size)
    }

    private fun elapsedMs(startNanos: Long): Long =
        (SystemClock.elapsedRealtimeNanos() - startNanos) / 1_000_000L

    private companion object {
        const val TAG = "PrimeSpleeterDebug"
        const val OUTPUT_SAMPLE_RATE = 44_100
        const val OUTPUT_SECONDS = 30
        const val MODEL_INPUT_NAME = "x"
        const val MODEL_OUTPUT_NAME = "y"
        const val MODEL_FRAMES = 512
        const val MODEL_BINS = 1024
        const val MASK_EPSILON = 1e-10
        const val CODEC_TIMEOUT_US = 10_000L
        const val WAV_HEADER_BYTES = 44L
    }
}

private data class PrimeStereoPcm(val left: FloatArray, val right: FloatArray)

private object SpleeterStft {
    const val FFT_SIZE = 4096
    const val HOP_SIZE = 1024
    const val FFT_BINS = FFT_SIZE / 2 + 1
    private val window = FloatArray(FFT_SIZE) { index ->
        (0.5 - 0.5 * cos(2.0 * PI * index / (FFT_SIZE - 1))).toFloat()
    }

    data class Spectrum(
        val frameCount: Int,
        val real: FloatArray,
        val imaginary: FloatArray,
        val sampleCount: Int
    )

    fun forward(pcm: PrimeStereoPcm): Spectrum {
        require(pcm.left.size == pcm.right.size && pcm.left.size >= FFT_SIZE)
        val frameCount = 1 + (pcm.left.size - FFT_SIZE) / HOP_SIZE
        val real = FloatArray(2 * frameCount * FFT_BINS)
        val imaginary = FloatArray(real.size)
        val frameReal = FloatArray(FFT_SIZE)
        val frameImaginary = FloatArray(FFT_SIZE)
        for (channel in 0..1) {
            val samples = if (channel == 0) pcm.left else pcm.right
            for (frame in 0 until frameCount) {
                val start = frame * HOP_SIZE
                for (index in 0 until FFT_SIZE) {
                    frameReal[index] = samples[start + index] * window[index]
                    frameImaginary[index] = 0f
                }
                fft(frameReal, frameImaginary, inverse = false)
                val offset = (channel * frameCount + frame) * FFT_BINS
                for (bin in 0 until FFT_BINS) {
                    real[offset + bin] = frameReal[bin]
                    imaginary[offset + bin] = frameImaginary[bin]
                }
            }
        }
        return Spectrum(frameCount, real, imaginary, pcm.left.size)
    }

    fun writeStem(
        spectrum: Spectrum,
        vocalMasks: FloatArray,
        destination: File,
        keepVocals: Boolean
    ) {
        val channels = arrayOfNulls<FloatArray>(2)
        for (channel in 0..1) {
            val output = FloatArray(spectrum.sampleCount)
            val normalization = FloatArray(spectrum.sampleCount)
            val frameReal = FloatArray(FFT_SIZE)
            val frameImaginary = FloatArray(FFT_SIZE)
            for (frame in 0 until spectrum.frameCount) {
                frameReal.fill(0f)
                frameImaginary.fill(0f)
                val sourceOffset = (channel * spectrum.frameCount + frame) * FFT_BINS
                val maskOffset = (channel * spectrum.frameCount + frame) * 1024
                for (bin in 0 until 1024) {
                    val vocalMask = vocalMasks[maskOffset + bin]
                    val mask = if (keepVocals) vocalMask else 1f - vocalMask
                    frameReal[bin] = spectrum.real[sourceOffset + bin] * mask
                    frameImaginary[bin] = spectrum.imaginary[sourceOffset + bin] * mask
                }
                for (bin in 1 until FFT_SIZE / 2) {
                    val mirror = FFT_SIZE - bin
                    frameReal[mirror] = frameReal[bin]
                    frameImaginary[mirror] = -frameImaginary[bin]
                }
                fft(frameReal, frameImaginary, inverse = true)
                val start = frame * HOP_SIZE
                for (index in 0 until FFT_SIZE) {
                    val sampleIndex = start + index
                    if (sampleIndex >= spectrum.sampleCount) break
                    val weight = window[index]
                    output[sampleIndex] += frameReal[index] * weight
                    normalization[sampleIndex] += weight * weight
                }
            }
            for (index in output.indices) {
                val norm = normalization[index]
                output[index] = if (norm > 1e-8f) output[index] / norm else 0f
            }
            channels[channel] = output
        }
        writePcm16StereoWav(destination, channels[0]!!, channels[1]!!)
    }

    private fun fft(real: FloatArray, imaginary: FloatArray, inverse: Boolean) {
        val size = real.size
        var j = 0
        for (i in 1 until size) {
            var bit = size shr 1
            while (j and bit != 0) {
                j = j xor bit
                bit = bit shr 1
            }
            j = j xor bit
            if (i < j) {
                val realValue = real[i]
                real[i] = real[j]
                real[j] = realValue
                val imaginaryValue = imaginary[i]
                imaginary[i] = imaginary[j]
                imaginary[j] = imaginaryValue
            }
        }
        var length = 2
        while (length <= size) {
            val angle = (if (inverse) 2.0 else -2.0) * PI / length
            val rootReal = cos(angle).toFloat()
            val rootImaginary = kotlin.math.sin(angle).toFloat()
            var block = 0
            while (block < size) {
                var twiddleReal = 1f
                var twiddleImaginary = 0f
                for (offset in 0 until length / 2) {
                    val even = block + offset
                    val odd = even + length / 2
                    val oddReal = real[odd] * twiddleReal - imaginary[odd] * twiddleImaginary
                    val oddImaginary = real[odd] * twiddleImaginary + imaginary[odd] * twiddleReal
                    real[odd] = real[even] - oddReal
                    imaginary[odd] = imaginary[even] - oddImaginary
                    real[even] += oddReal
                    imaginary[even] += oddImaginary
                    val nextTwiddleReal = twiddleReal * rootReal - twiddleImaginary * rootImaginary
                    twiddleImaginary = twiddleReal * rootImaginary + twiddleImaginary * rootReal
                    twiddleReal = nextTwiddleReal
                }
                block += length
            }
            length = length shl 1
        }
        if (inverse) {
            val scale = 1f / size
            for (index in 0 until size) {
                real[index] *= scale
                imaginary[index] *= scale
            }
        }
    }

    private fun writePcm16StereoWav(file: File, left: FloatArray, right: FloatArray) {
        require(left.size == right.size)
        val dataBytes = left.size.toLong() * 4L
        file.parentFile?.mkdirs()
        BufferedOutputStream(FileOutputStream(file)).use { output ->
            output.writeAscii("RIFF")
            output.writeIntLe((36L + dataBytes).toInt())
            output.writeAscii("WAVE")
            output.writeAscii("fmt ")
            output.writeIntLe(16)
            output.writeShortLe(1)
            output.writeShortLe(2)
            output.writeIntLe(44_100)
            output.writeIntLe(44_100 * 4)
            output.writeShortLe(4)
            output.writeShortLe(16)
            output.writeAscii("data")
            output.writeIntLe(dataBytes.toInt())
            for (index in left.indices) {
                output.writeShortLe(toPcm16(left[index]))
                output.writeShortLe(toPcm16(right[index]))
            }
        }
    }

    private fun toPcm16(sample: Float): Int =
        (sample.coerceIn(-1f, 1f) * 32767f).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())

    private fun BufferedOutputStream.writeAscii(value: String) {
        write(value.toByteArray(Charsets.US_ASCII))
    }

    private fun BufferedOutputStream.writeIntLe(value: Int) {
        write(value and 0xff)
        write((value ushr 8) and 0xff)
        write((value ushr 16) and 0xff)
        write((value ushr 24) and 0xff)
    }

    private fun BufferedOutputStream.writeShortLe(value: Int) {
        write(value and 0xff)
        write((value ushr 8) and 0xff)
    }
}
