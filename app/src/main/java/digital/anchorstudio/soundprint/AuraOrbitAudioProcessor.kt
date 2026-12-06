package digital.anchorstudio.soundprint

import android.content.Context
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor.AudioFormat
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
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import java.util.concurrent.atomic.AtomicInteger

/**
 * Frame-based binaural orbit for Aura Mode.
 *
 * The processor accepts signed 16-bit PCM mono/stereo and always emits stereo. Stereo input is
 * reduced to a coherent mid signal so the source travels as one object around the listener.
 * Mutable DSP state is confined to the audio thread; UI/service updates are volatile parameters.
 */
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

@UnstableApi
internal class AuraOrbitAudioProcessor : BaseAudioProcessor() {
    @Volatile private var enabled = false
    @Volatile private var headphoneOutput = false
    @Volatile private var forceOrbitOnSpeakers = false
    @Volatile private var targetOrbitMix = 0f
    @Volatile private var orbitDurationSeconds = 15
    private val resetGeneration = AtomicInteger(0)
    private var handledResetGeneration = 0
    private var resetAfterFade = false
    private var orbitMix = 0f

    private var sampleRate = 0
    private var orbitAngle = 0.0
    private var lowPassState = 0f
    private var delayLine = FloatArray(2)
    private var delayWriteIndex = 0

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

    fun setOrbitDurationSeconds(value: Int) {
        orbitDurationSeconds = value.coerceIn(10, 20)
    }

    /** Requests a phase/filter/delay reset from the audio thread after a seek or track change. */
    fun resetForDiscontinuity() {
        requestDspReset()
    }

    override fun onConfigure(inputAudioFormat: AudioFormat): AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT ||
            inputAudioFormat.channelCount !in 1..2 ||
            inputAudioFormat.sampleRate <= 0
        ) {
            sampleRate = 0
            return AudioFormat.NOT_SET
        }
        sampleRate = inputAudioFormat.sampleRate
        return AudioFormat(inputAudioFormat.sampleRate, 2, C.ENCODING_PCM_16BIT)
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val requestedResetGeneration = resetGeneration.get()
        if (requestedResetGeneration != handledResetGeneration) resetAfterFade = true
        val channels = inputAudioFormat.channelCount
        if (channels !in 1..2 || inputAudioFormat.encoding != C.ENCODING_PCM_16BIT) {
            inputBuffer.position(inputBuffer.limit())
            return
        }

        inputBuffer.order(ByteOrder.LITTLE_ENDIAN)
        val frameBytes = channels * 2
        val frameCount = inputBuffer.remaining() / frameBytes
        if (frameCount <= 0) return

        val output = replaceOutputBuffer(frameCount * 4).order(ByteOrder.LITTLE_ENDIAN)
        val duration = orbitDurationSeconds.coerceIn(10, 20).toDouble()
        val rampStep = 1f / max(1, (sampleRate * MODE_CROSSFADE_SECONDS).roundToInt())

        val angleStep = (2.0 * PI) / (duration * sampleRate.toDouble())
        val maxDelayFrames = sampleRate * MAX_ITD_SECONDS
        val frontCutoff = min(18_000f, sampleRate * 0.45f)
        val rearCutoff = min(8_500f, sampleRate * 0.40f)

        repeat(frameCount) {
            val leftSample = inputBuffer.short
            val rightSample = if (channels == 2) inputBuffer.short else leftSample
            val leftInput = leftSample.toFloat() / 32768f
            val rightInput = rightSample.toFloat() / 32768f
            val targetMix = targetOrbitMix
            orbitMix = nextAuraOrbitMix(orbitMix, targetMix, resetAfterFade, rampStep)
            val mix = orbitMix.coerceIn(0f, 1f)

            if (mix <= 0f) {
                // Exact source bypass while the orbit fades out or speaker mode is active.
                output.putShort(leftSample)
                output.putShort(rightSample)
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

            val mono = (leftInput + rightInput) * 0.5f
            val backness = ((1.0 - cos(orbitAngle)) * 0.5).toFloat()
            val pan = sin(orbitAngle).toFloat().coerceIn(-1f, 1f)

            // A gentle one-pole low-pass darkens the source as it passes behind the listener.
            val cutoff = frontCutoff + (rearCutoff - frontCutoff) * backness
            val alpha = (1.0 - kotlin.math.exp((-2.0 * PI * cutoff / sampleRate).toDouble())).toFloat()
            lowPassState += alpha * (mono - lowPassState)

            // Equal-power panning: left/right gains follow a quarter-circle constant-power law.
            val panAngle = (pan + 1f) * (PI.toFloat() / 4f)
            val leftGain = cos(panAngle.toDouble()).toFloat()
            val rightGain = sin(panAngle.toDouble()).toFloat()
            val rearGain = 1f - 0.14f * backness

            // Delay only the far ear, with a maximum interaural time difference of 0.6 ms.
            delayLine[delayWriteIndex] = lowPassState
            val delayFrames = abs(pan) * maxDelayFrames
            val leftSignal: Float
            val rightSignal: Float
            if (pan > 0f) {
                leftSignal = readDelayed(delayFrames)
                rightSignal = lowPassState
            } else if (pan < 0f) {
                leftSignal = lowPassState
                rightSignal = readDelayed(delayFrames)
            } else {
                leftSignal = lowPassState
                rightSignal = lowPassState
            }
            delayWriteIndex = (delayWriteIndex + 1) % delayLine.size

            val orbitLeft = leftSignal * leftGain * rearGain
            val orbitRight = rightSignal * rightGain * rearGain
            // A short equal-power-style linear crossfade avoids abrupt route/toggle changes.
            output.putShort(toPcm16(leftInput + (orbitLeft - leftInput) * mix))
            output.putShort(toPcm16(rightInput + (orbitRight - rightInput) * mix))

            orbitAngle += angleStep
            if (orbitAngle >= 2.0 * PI) orbitAngle -= 2.0 * PI
        }
        output.flip()
    }

    private fun readDelayed(delayFrames: Float): Float {
        if (delayFrames <= 0.0001f) return delayLine[delayWriteIndex]
        var readPosition = delayWriteIndex - delayFrames
        while (readPosition < 0f) readPosition += delayLine.size
        val lowerPosition = floor(readPosition)
        val lowerIndex = lowerPosition.toInt() % delayLine.size
        val upperIndex = (lowerIndex + 1) % delayLine.size
        val fraction = readPosition - lowerPosition
        return delayLine[lowerIndex] * (1f - fraction) + delayLine[upperIndex] * fraction
    }

    private fun toPcm16(value: Float): Short =
        (value.coerceIn(-1f, 1f) * 32767f).roundToInt()
            .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()

    private fun resetDspState() {
        orbitAngle = 0.0
        lowPassState = 0f
        delayLine.fill(0f)
        delayWriteIndex = 0
    }

    override fun onFlush() {
        val delayCapacity = max(2, (sampleRate * MAX_ITD_SECONDS).roundToInt() + 2)
        delayLine = FloatArray(delayCapacity)
        resetDspState()
        handledResetGeneration = resetGeneration.get()
        resetAfterFade = false
        orbitMix = 0f
    }

    override fun onReset() {
        sampleRate = 0
        delayLine = FloatArray(2)
        resetDspState()
        handledResetGeneration = resetGeneration.get()
        resetAfterFade = false
        orbitMix = 0f
    }

    private companion object {
        const val MAX_ITD_SECONDS = 0.0006f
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
