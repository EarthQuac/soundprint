package digital.anchorstudio.soundprint

import android.content.Context
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.AudioProcessor.StreamMetadata
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.exp
import java.util.concurrent.atomic.AtomicInteger

/** Pure frame-ramp policy, kept separate so route-switch behavior is unit-testable. */
internal fun nextAuraOrbitMix(currentMix: Float, requestedMix: Float, resetPending: Boolean, step: Float): Float {
    val target = if (resetPending) 0f else requestedMix.coerceIn(0f, 1f)
    return when {
        currentMix < target -> min(target, currentMix + step.coerceAtLeast(0f))
        currentMix > target -> max(target, currentMix - step.coerceAtLeast(0f))
        else -> currentMix.coerceIn(0f, 1f)
    }
}

internal fun shouldCompleteAuraDspReset(resetPending: Boolean, currentMix: Float): Boolean =
    resetPending && currentMix <= 0f


internal fun hasUnprocessedAuraDspReset(currentGeneration: Int, handledGeneration: Int): Boolean =
    currentGeneration != handledGeneration

internal fun shouldApplySoundprintEq(enabled: Boolean, compareReference: Boolean): Boolean =
    enabled && !compareReference

/** Auto-EQ preference keys are scoped to one track, independently of EQ memory scope. */
internal fun soundprintAutoEqPreferenceKey(trackId: String): String =
    "audio_lab_auto_song:$trackId"

/**
 * Per-mood ten-band EQ offsets. Values use the EQ fader range (-1..1), where 1 is +12 dB.
 * Each CLAP2 main mood and moment has its own tonal contour; no artist or genre state is stored.
 */
private val SOUNDPRINT_AUTO_EQ_CURVES = mapOf(
    "work_out" to listOf(0.12f, 0.20f, 0.16f, 0.05f, -0.04f, 0.04f, 0.14f, 0.16f, 0.08f, 0.02f),
    "feel_good" to listOf(0.08f, 0.11f, 0.08f, 0.04f, 0.02f, 0.05f, 0.10f, 0.11f, 0.07f, 0.04f),
    "energize" to listOf(0.12f, 0.18f, 0.14f, 0.04f, -0.05f, 0.02f, 0.12f, 0.18f, 0.14f, 0.08f),
    "romantic" to listOf(0.09f, 0.12f, 0.09f, 0.08f, 0.04f, 0.07f, 0.10f, 0.08f, 0.03f, -0.02f),
    "focus" to listOf(-0.08f, -0.06f, -0.03f, 0.02f, 0.05f, 0.09f, 0.11f, 0.08f, 0.02f, -0.03f),
    "sleep" to listOf(-0.08f, -0.06f, -0.03f, 0.02f, 0.03f, 0.01f, -0.04f, -0.09f, -0.13f, -0.16f),
    "peaceful" to listOf(0.04f, 0.06f, 0.06f, 0.05f, 0.03f, 0.02f, -0.01f, -0.04f, -0.07f, -0.09f),
    "sad_melancholy" to listOf(0.06f, 0.08f, 0.07f, 0.04f, 0.02f, 0f, -0.03f, -0.07f, -0.10f, -0.12f),
    "party" to listOf(0.17f, 0.20f, 0.14f, 0.02f, -0.06f, 0.02f, 0.11f, 0.17f, 0.15f, 0.10f),
    "hype" to listOf(0.19f, 0.22f, 0.16f, 0.04f, -0.07f, 0.03f, 0.15f, 0.19f, 0.14f, 0.07f),
    "morning_run" to listOf(0.13f, 0.19f, 0.15f, 0.05f, -0.02f, 0.06f, 0.14f, 0.14f, 0.09f, 0.04f),
    "after_work" to listOf(0.08f, 0.10f, 0.08f, 0.06f, 0.04f, 0.04f, 0.02f, -0.02f, -0.06f, -0.08f),
    "rainy_night_drive" to listOf(0.09f, 0.11f, 0.08f, 0.03f, 0.02f, 0.02f, 0f, -0.04f, -0.08f, -0.11f),
    "night_walking" to listOf(0.08f, 0.12f, 0.10f, 0.06f, 0.03f, 0.04f, 0.06f, 0.02f, -0.03f, -0.06f),
    "road_trip" to listOf(0.10f, 0.14f, 0.10f, 0.02f, -0.02f, 0.05f, 0.11f, 0.12f, 0.08f, 0.04f),
    "studying" to listOf(-0.07f, -0.05f, -0.02f, 0.03f, 0.06f, 0.08f, 0.06f, 0.01f, -0.05f, -0.08f),
    "winding_down" to listOf(0.06f, 0.08f, 0.07f, 0.06f, 0.04f, 0.02f, -0.02f, -0.06f, -0.10f, -0.13f)
)

internal fun soundprintAutoEqCurve(moodId: String?): List<Float> =
    moodId?.let(SOUNDPRINT_AUTO_EQ_CURVES::get) ?: List(10) { 0f }

/** Only one source owns the DSP at a time. Never save an automatic curve over a manual profile. */
internal data class SoundprintEqSettings(
    val levels: List<Float>,
    val preamp: Float = 0f,
    val bass: Float = 0f,
    val treble: Float = 0f
) {
    fun effective(autoEq: Boolean, moodId: String?): SoundprintEqSettings =
        if (autoEq) SoundprintEqSettings(soundprintAutoEqCurve(moodId)) else this
}

internal fun soundprintEqBandGainDb(
    enabled: Boolean,
    level: Float,
    preamp: Float,
    bass: Float,
    treble: Float,
    bandIndex: Int
): Float {
    if (!enabled || bandIndex !in 0..9) return 0f
    val safeLevel = level.takeIf { it.isFinite() }?.coerceIn(-1f, 1f) ?: 0f
    val safePreamp = preamp.takeIf { it.isFinite() }?.coerceIn(-1f, 1f) ?: 0f
    val safeBass = bass.takeIf { it.isFinite() }?.coerceIn(-1f, 1f) ?: 0f
    val safeTreble = treble.takeIf { it.isFinite() }?.coerceIn(-1f, 1f) ?: 0f
    val toneAdjustment = when {
        bandIndex <= 2 -> safeBass
        bandIndex >= 8 -> safeTreble
        else -> 0f
    }
    return ((safeLevel + safePreamp + toneAdjustment).coerceIn(-1f, 1f) * 12f)
}


/**
 * Shared PCM16 output for Audio Lab and Aura. The EQ feeds both the dry path and the
 * stereo orbit. The analyzer always reads the original samples. Only the audio thread
 * touches the ear histories, including while fading to a new output route.
 */
@UnstableApi
internal class AuraOrbitAudioProcessor(private val analyzeAudio: Boolean = true) : BaseAudioProcessor() {
    @Volatile private var enabled = false
    @Volatile private var headphoneOutput = false
    @Volatile private var forceOrbitOnSpeakers = false
    @Volatile private var targetOrbitMix = 0f
    @Volatile private var orbitDurationSeconds = 15f
    @Volatile private var beatSyncEnabled = false
    @Volatile private var analysisEnabled = true
    @Volatile private var lowPassSoftening = 1f
    @Volatile private var publishedLevel = 0f
    @Volatile private var publishedImpact = 0f
    @Volatile private var publishedBass = 0f
    @Volatile private var publishedMids = 0f
    @Volatile private var publishedTreble = 0f
    @Volatile private var publishedBpm = 0f
    @Volatile private var publishedConfidence = 0f
    @Volatile private var publishedAngle = 0f
    @Volatile private var estimatedOutputLatencySeconds = 0.060f
    private var analyzer: AuraAudioAnalyzer? = null
    private var lastAnalysisEnabled = true
    private var currentOrbitDurationSeconds = 15f
    private val analysisResetGeneration = AtomicInteger(0)
    private var handledAnalysisResetGeneration = 0
    private val resetGeneration = AtomicInteger(0)
    private var handledResetGeneration = 0
    private var resetAfterFade = false
    private var orbitMix = 0f

    private var sampleRate = 0
    private var orbitAngle = 0.0
    private var filters = emptyArray<FloatArray>()
    private var leftEar = Ear(1, 4)
    private var rightEar = Ear(1, 4)
    @Volatile private var equalizerActive = false
    @Volatile private var equalizerGainsDb = FloatArray(10)
    private val equalizerGeneration = AtomicInteger(0)
    private var handledEqualizerGeneration = 0
    private var equalizerCoefficients = Array(10) { PeakingCoefficients.IDENTITY }
    private val equalizerZ1 = Array(2) { FloatArray(10) }
    private val equalizerZ2 = Array(2) { FloatArray(10) }

    fun setEnabled(value: Boolean) {
        if (enabled != value) {
            enabled = value
            updateTargetOrbitMix()
            requestDspReset()
        }
    }

    /** Route changes ramp between the orbit and a clean stereo signal on the audio thread. */
    fun setOutputMode(headphonesConnected: Boolean, forceOrbitOnSpeakers: Boolean) {
        if (headphoneOutput != headphonesConnected || this.forceOrbitOnSpeakers != forceOrbitOnSpeakers) {
            headphoneOutput = headphonesConnected
            this.forceOrbitOnSpeakers = forceOrbitOnSpeakers
            updateTargetOrbitMix()
            requestDspReset()
        }
    }

    private fun requestDspReset() {
        resetGeneration.incrementAndGet()
    }

    private fun updateTargetOrbitMix() {
        val mode = if (headphoneOutput) AuraOutputMode.HEADPHONES else AuraOutputMode.SPEAKER
        targetOrbitMix = if (enabled && AuraOutputRouting.shouldUseFullOrbit(mode, forceOrbitOnSpeakers)) 1f else 0f
    }

    fun setOrbitDurationSeconds(value: Int) { orbitDurationSeconds = value.coerceIn(10, 20).toFloat() }
    fun setOrbitDurationSeconds(value: Float) {
        if (value.isFinite()) orbitDurationSeconds = value.coerceIn(10f, 20f)
    }

    fun setBeatSyncEnabled(value: Boolean) { beatSyncEnabled = value }

    fun setAnalysisEnabled(value: Boolean) {
        if (analysisEnabled != value) {
            analysisEnabled = value
            analysisResetGeneration.incrementAndGet()
        }
    }

    fun setLowPassSoftening(value: Float) {
        if (value.isFinite()) lowPassSoftening = value.coerceIn(0.65f, 1f)
    }
    /** Publishes a ten-band EQ curve; coefficient/state work stays on the audio thread. */
    fun setAudioLabEqualizer(enabled: Boolean, levels: List<Float>, preamp: Float, bass: Float, treble: Float) {
        val safePreamp = preamp.takeIf { it.isFinite() }?.coerceIn(-1f, 1f) ?: 0f
        val safeBass = bass.takeIf { it.isFinite() }?.coerceIn(-1f, 1f) ?: 0f
        val safeTreble = treble.takeIf { it.isFinite() }?.coerceIn(-1f, 1f) ?: 0f
        val gains = FloatArray(10) { index ->
            soundprintEqBandGainDb(enabled, levels.getOrNull(index) ?: 0f, safePreamp, safeBass, safeTreble, index)
        }
        val active = enabled && gains.any { abs(it) >= 0.01f }
        if (equalizerActive != active || !equalizerGainsDb.contentEquals(gains)) {
            equalizerGainsDb = gains
            equalizerActive = active
            equalizerGeneration.incrementAndGet()
        }
    }

    fun setEstimatedOutputLatencySeconds(value: Float) { estimatedOutputLatencySeconds = value.coerceIn(0.025f, 0.120f) }

    /** A fresh immutable copy is made by the service thread, never by queueInput(). */
    fun readAnalysisSnapshot(): AuraAnalysisSnapshot = AuraAnalysisSnapshot(
        publishedLevel, publishedImpact, publishedBass, publishedBpm,
        publishedConfidence, publishedAngle, publishedMids, publishedTreble
    )

    /** Requests phase and analysis reset on the audio thread after seek/track change. */
    fun resetForDiscontinuity() {
        requestDspReset()
        analysisResetGeneration.incrementAndGet()
    }

    override fun onConfigure(inputAudioFormat: AudioFormat): AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT ||
            inputAudioFormat.channelCount !in 1..2 ||
            inputAudioFormat.sampleRate <= 0
        ) {
            return AudioFormat.NOT_SET
        }
        return AudioFormat(inputAudioFormat.sampleRate, 2, C.ENCODING_PCM_16BIT)
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val requestedResetGeneration = resetGeneration.get()
        if (requestedResetGeneration != handledResetGeneration) resetAfterFade = true
        val requestedEqualizerGeneration = equalizerGeneration.get()
        if (requestedEqualizerGeneration != handledEqualizerGeneration) {
            rebuildEqualizerCoefficients()
            handledEqualizerGeneration = requestedEqualizerGeneration
        }
        val eqActiveForBuffer = equalizerActive
        val requestedAnalysisReset = analysisResetGeneration.get()
        if (requestedAnalysisReset != handledAnalysisResetGeneration || analysisEnabled != lastAnalysisEnabled) {
            analyzer?.reset()
            handledAnalysisResetGeneration = requestedAnalysisReset
            lastAnalysisEnabled = analysisEnabled
            publishedLevel = 0f
            publishedImpact = 0f
            publishedBass = 0f
            publishedMids = 0f
            publishedTreble = 0f
            publishedBpm = 0f
            publishedConfidence = 0f
            publishedAngle = 0f
        }
        val channels = inputAudioFormat.channelCount
        if (sampleRate <= 0 || channels !in 1..2 || inputAudioFormat.encoding != C.ENCODING_PCM_16BIT) {
            inputBuffer.position(inputBuffer.limit())
            return
        }

        inputBuffer.order(ByteOrder.LITTLE_ENDIAN)
        val frameBytes = channels * 2
        val frameCount = inputBuffer.remaining() / frameBytes
        if (frameCount <= 0) return

        val output = replaceOutputBuffer(frameCount * 4).order(ByteOrder.LITTLE_ENDIAN)
        val targetDuration = if (beatSyncEnabled && analyzer != null && analyzer!!.confidence > 0.6f) {
            analyzer!!.recommendedOrbitSeconds()
        } else orbitDurationSeconds
        val durationRamp = (1.0 - exp(-frameCount.toDouble() / max(1, sampleRate).toDouble())).toFloat()
        currentOrbitDurationSeconds += (targetDuration - currentOrbitDurationSeconds) * durationRamp
        val duration = currentOrbitDurationSeconds.coerceIn(10f, 20f).toDouble()
        val rampStep = 1f / max(1, (sampleRate * MODE_CROSSFADE_SECONDS).roundToInt())

        val angleStep = (2.0 * PI) / (duration * sampleRate.toDouble())
        val maxDelayFrames = sampleRate * MAX_ITD_SECONDS
        val softening = lowPassSoftening
        val alpha = if (softening >= 1f) 1f else {
            val cutoff = min(18_000f, sampleRate * .45f) * softening
            (1.0 - exp(-2 * PI * cutoff / sampleRate)).toFloat()
        }

        repeat(frameCount) {
            val leftSample = inputBuffer.short
            val rightSample = if (channels == 2) inputBuffer.short else leftSample
            val leftInput = leftSample.toFloat() / 32768f
            val rightInput = rightSample.toFloat() / 32768f
            if (analyzeAudio && analysisEnabled) analyzer?.processFrame((leftInput + rightInput) * 0.5f)
            val dryLeft = if (eqActiveForBuffer) processEqualizerSample(leftInput, 0) else leftInput
            val dryRight = if (eqActiveForBuffer) processEqualizerSample(rightInput, 1) else rightInput
            val targetMix = targetOrbitMix
            orbitMix = nextAuraOrbitMix(orbitMix, targetMix, resetAfterFade, rampStep)
            val mix = orbitMix.coerceIn(0f, 1f)

            if (mix <= 0f) {
                // Preserve bit-exact source bypass when EQ is flat/off; otherwise emit the
                // processed stereo samples even while Aura orbit itself is bypassed.
                if (eqActiveForBuffer) {
                    output.putShort(toPcm16(dryLeft))
                    output.putShort(toPcm16(dryRight))
                } else {
                    output.putShort(leftSample)
                    output.putShort(rightSample)
                }
                if (shouldCompleteAuraDspReset(resetAfterFade, mix)) {
                    resetDspState()
                    // Consume every reset request that arrived before this reset. A newer
                    // request racing after this read is observed at the next buffer boundary.
                    // Only acknowledge requests observed at this buffer's start. A reset
                    // arriving while this buffer is being processed must remain pending.
                    handledResetGeneration = requestedResetGeneration
                    resetAfterFade = hasUnprocessedAuraDspReset(
                        resetGeneration.get(),
                        handledResetGeneration
                    )
                }
                return@repeat
            }

            val pan = sin(orbitAngle).toFloat()
            val mid = (dryLeft + dryRight) * .5f
            // Narrow the stereo image at the sides to keep hard-panned instruments with
            // the moving centre. Never null out ambience that is absent from the mid.
            val side = (dryLeft - dryRight) * .5f * (.68f - .34f * pan * pan)
            val direction = orbitAngle * (filters.size / (2 * PI))
            val index = direction.toInt().coerceAtMost(filters.lastIndex)
            val next = if (index == filters.lastIndex) 0 else index + 1
            val fraction = (direction - index).toFloat()
            val delay = maxDelayFrames * pan * (.79f + .21f * pan * pan)
            val left = leftEar.render(
                mid + side, filters[mirror(index)], filters[mirror(next)], fraction, max(0f, delay), alpha
            )
            val right = rightEar.render(
                mid - side, filters[index], filters[next], fraction, max(0f, -delay), alpha
            )

            // A linked soft knee catches boosted transients without shifting their direction.
            val peak = max(abs(left), abs(right))
            val gain = if (peak <= .94f) 1f else {
                val excess = peak - .94f
                (.94f + .06f * excess / (.06f + excess)) / peak
            }
            output.putShort(toPcm16(dryLeft + (left * gain - dryLeft) * mix))
            output.putShort(toPcm16(dryRight + (right * gain - dryRight) * mix))

            orbitAngle += angleStep
            if (orbitAngle >= 2.0 * PI) orbitAngle -= 2.0 * PI
        }
        if (analyzeAudio && analysisEnabled) {
            val a = analyzer
            if (a != null) {
                publishedLevel = a.level
                publishedImpact = a.impact
                publishedBass = a.bass
                publishedMids = a.mids
                publishedTreble = a.treble
                publishedBpm = a.bpm
                publishedConfidence = a.confidence
                var visualAngle = orbitAngle - (2.0 * PI * estimatedOutputLatencySeconds / duration)
                visualAngle %= 2.0 * PI
                if (visualAngle < 0.0) visualAngle += 2.0 * PI
                publishedAngle = visualAngle.toFloat()
            }
        } else if (analyzeAudio) {
            publishedLevel = 0f
            publishedImpact = 0f
            publishedBass = 0f
            publishedMids = 0f
            publishedTreble = 0f
            publishedBpm = 0f
            publishedConfidence = 0f
            publishedAngle = 0f
        }
        output.flip()
    }

    private fun mirror(index: Int): Int = if (index == 0) 0 else filters.size - index

    private class Ear(private val taps: Int, private val capacity: Int) {
        // Duplicate each ring so both the FIR and the four delay taps have contiguous reads.
        private val history = FloatArray(taps * 2)
        private val delay = FloatArray(capacity * 2)
        private var head = 0
        private var write = 0
        private var softened = 0f

        fun render(
            input: Float, from: FloatArray, to: FloatArray, blend: Float, frames: Float, alpha: Float
        ): Float {
            softened += alpha * (input - softened)
            history[head] = softened
            history[head + taps] = softened
            var a = 0f
            var b = 0f
            for (i in 0 until taps) {
                val sample = history[head + i]
                a += from[i] * sample
                b += to[i] * sample
            }
            head = if (head == 0) taps - 1 else head - 1
            delay[write] = a + (b - a) * blend
            delay[write + capacity] = delay[write]

            // One common frame allows cubic interpolation even as the far ear changes
            // sides. Fractional timing avoids clicks from stepping between integer taps.
            val whole = frames.toInt()
            val t = frames - whole
            val i = write + whole
            write = if (write == 0) capacity - 1 else write - 1
            val y1 = delay[i + 1]
            if (t == 0f) return y1
            val y0 = delay[i]
            val y2 = delay[i + 2]
            val y3 = delay[i + 3]
            return y1 + .5f * t * (y2 - y0 + t * (
                2 * y0 - 5 * y1 + 4 * y2 - y3 + t * (3 * (y1 - y2) + y3 - y0)
            ))
        }

        fun clear() {
            history.fill(0f)
            delay.fill(0f)
            head = 0
            write = 0
            softened = 0f
        }
    }

    private fun toPcm16(value: Float): Short =
        (value.coerceIn(-1f, 1f) * 32767f).roundToInt()
            .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()

    private data class PeakingCoefficients(
        val b0: Float,
        val b1: Float,
        val b2: Float,
        val a1: Float,
        val a2: Float
    ) {
        companion object {
            val IDENTITY = PeakingCoefficients(1f, 0f, 0f, 0f, 0f)
        }
    }

    /** Runs ten lightweight peaking filters independently for left and right PCM channels. */
    private fun processEqualizerSample(input: Float, channel: Int): Float {
        var sample = input
        for (band in 0 until 10) {
            val coefficients = equalizerCoefficients[band]
            val output = coefficients.b0 * sample + equalizerZ1[channel][band]
            equalizerZ1[channel][band] = coefficients.b1 * sample -
                coefficients.a1 * output + equalizerZ2[channel][band]
            equalizerZ2[channel][band] = coefficients.b2 * sample - coefficients.a2 * output
            sample = output
        }
        return sample
    }

    /** Rebuilds biquad coefficients and clears filter history only at buffer boundaries. */
    private fun rebuildEqualizerCoefficients() {
        val gains = equalizerGainsDb
        val rate = sampleRate
        equalizerCoefficients = Array(10) { index ->
            val gainDb = gains.getOrNull(index) ?: 0f
            if (rate <= 0 || !gainDb.isFinite() || abs(gainDb) < 0.01f) {
                PeakingCoefficients.IDENTITY
            } else {
                peakingCoefficients(EQ_FREQUENCIES_HZ[index].coerceAtMost(rate * 0.45f), rate, gainDb)
            }
        }
        equalizerZ1.forEach { it.fill(0f) }
        equalizerZ2.forEach { it.fill(0f) }
    }

    private fun peakingCoefficients(frequencyHz: Float, rate: Int, gainDb: Float): PeakingCoefficients {
        val a = Math.pow(10.0, gainDb.toDouble() / 40.0)
        val omega = 2.0 * PI * frequencyHz.toDouble() / rate.toDouble()
        val cosine = cos(omega)
        val alpha = sin(omega) / (2.0 * EQ_Q)
        val a0 = 1.0 + alpha / a
        return PeakingCoefficients(
            b0 = ((1.0 + alpha * a) / a0).toFloat(),
            b1 = ((-2.0 * cosine) / a0).toFloat(),
            b2 = ((1.0 - alpha * a) / a0).toFloat(),
            a1 = ((-2.0 * cosine) / a0).toFloat(),
            a2 = ((1.0 - alpha / a) / a0).toFloat()
        )
    }

    private fun resetDspState() {
        orbitAngle = 0.0
        leftEar.clear()
        rightEar.clear()
        equalizerZ1.forEach { it.fill(0f) }
        equalizerZ2.forEach { it.fill(0f) }
    }

    override fun onFlush(streamMetadata: StreamMetadata) {
        // Media3 can configure the next stream while the current format is still draining.
        // Only switch rate, kernels and delay capacity together when the new format is live.
        val rate = if (outputAudioFormat == AudioFormat.NOT_SET) 0 else inputAudioFormat.sampleRate
        if (rate != sampleRate) {
            sampleRate = rate
            analyzer = if (analyzeAudio && rate > 0) AuraAudioAnalyzer(rate) else null
            filters = if (rate > 0) AuraHrtf.filters(rate) else emptyArray()
            val taps = filters.firstOrNull()?.size ?: 1
            val capacity = (rate * MAX_ITD_SECONDS).toInt() + 4
            leftEar = Ear(taps, capacity)
            rightEar = Ear(taps, capacity)
        }
        currentOrbitDurationSeconds = orbitDurationSeconds
        resetDspState()
        handledEqualizerGeneration = equalizerGeneration.get()
        rebuildEqualizerCoefficients()
        handledResetGeneration = resetGeneration.get()
        analyzer?.reset()
        handledAnalysisResetGeneration = analysisResetGeneration.get()
        lastAnalysisEnabled = analysisEnabled
        publishedLevel = 0f; publishedImpact = 0f; publishedBass = 0f
        publishedMids = 0f; publishedTreble = 0f
        publishedBpm = 0f; publishedConfidence = 0f; publishedAngle = 0f
        resetAfterFade = false
        orbitMix = 0f
    }

    override fun onReset() {
        sampleRate = 0
        filters = emptyArray()
        resetDspState()
        equalizerCoefficients = Array(10) { PeakingCoefficients.IDENTITY }
        handledEqualizerGeneration = equalizerGeneration.get()
        analyzer?.reset()
        analyzer = null
        publishedLevel = 0f; publishedImpact = 0f; publishedBass = 0f
        publishedMids = 0f; publishedTreble = 0f
        publishedBpm = 0f; publishedConfidence = 0f; publishedAngle = 0f
        handledResetGeneration = resetGeneration.get()
        resetAfterFade = false
        orbitMix = 0f
    }

    private companion object {
        val EQ_FREQUENCIES_HZ = floatArrayOf(31f, 62f, 125f, 250f, 500f, 1_000f, 2_000f, 4_000f, 8_000f, 16_000f)
        const val EQ_Q = 1.0
        const val MAX_ITD_SECONDS = 0.00065f
        const val MODE_CROSSFADE_SECONDS = 0.035f
    }
}

/**
 * Uses DefaultRenderersFactory's audio-sink hook to install the processor in Media3's real PCM
 * output chain. Encoded passthrough/offload paths do not run AudioProcessor chains.
 */
@UnstableApi
internal class AuraRenderersFactory(
    context: Context,
    private val processor: AuraOrbitAudioProcessor
) : DefaultRenderersFactory(context) {
    override fun buildAudioSink(
        context: Context,
        enableFloatOutput: Boolean,
        enableAudioOutputPlaybackParams: Boolean
    ): AudioSink {
        return DefaultAudioSink.Builder(context)
            // Keep the sink on the processor's supported PCM16 path; float output can bypass
            // this processor on devices that negotiate PCM_FLOAT.
            .setEnableFloatOutput(false)
            .setEnableAudioOutputPlaybackParameters(enableAudioOutputPlaybackParams)
            .setAudioProcessors(arrayOf(processor))
            .build()
    }
}
