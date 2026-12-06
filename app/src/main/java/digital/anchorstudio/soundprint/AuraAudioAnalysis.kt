package digital.anchorstudio.soundprint
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt
internal data class AuraAnalysisSnapshot(val level: Float = 0f, val bassBeat: Float = 0f, val energy: Float = 0f, val bpm: Float = 0f, val confidence: Float = 0f, val orbitAngle: Float = 0f)
internal object AuraAnalysisStore {
    @Volatile var snapshot: AuraAnalysisSnapshot = AuraAnalysisSnapshot()
        private set
    fun publish(value: AuraAnalysisSnapshot) { snapshot = value }
    fun reset() { snapshot = AuraAnalysisSnapshot() }
}

internal class AuraAudioAnalyzer(private val sampleRate: Int) {
    private val rmsWindowSamples = max(1, sampleRate / 50)
    private val bassAlpha = (1.0 - exp(-2.0 * Math.PI * 150.0 / sampleRate)).toFloat()
    private val bassEnvelopeAlpha = (1.0 - exp(-1.0 / (0.020 * sampleRate))).toFloat()
    private val bassAverageAlpha = (1.0 - exp(-1.0 / sampleRate.toDouble())).toFloat()
    private val beatDecay = exp(-1.0 / (0.200 * sampleRate)).toFloat()
    private val intervals = FloatArray(9)
    private val sortedIntervals = FloatArray(9)
    private var bassLowPass = 0f
    private var bassEnvelope = 0f
    private var bassAverage = 0f
    private var bassBeat = 0f
    private var samplesSinceBeat = sampleRate / 4
    private var intervalCount = 0
    private var intervalWrite = 0
    private var previousBeatSample = -1L
    private var totalSamples = 0L
    private var squareSum = 0.0
    private var rmsSamples = 0
    private var autoGain = 1f
    private var loudness = 0f
    private var energyValue = 0f
    private var bpmValue = 0f
    private var confidenceValue = 0f
    var level: Float = 0f
        private set
    val beat: Float get() = bassBeat
    val energy: Float get() = energyValue
    val bpm: Float get() = bpmValue
    val confidence: Float get() = confidenceValue
    fun processFrame(mono: Float) {
        totalSamples++
        if (samplesSinceBeat < sampleRate / 4) samplesSinceBeat++
        val sample = mono.coerceIn(-1f, 1f)
        squareSum += sample * sample; rmsSamples++
        bassLowPass += bassAlpha * (sample - bassLowPass)
        val magnitude = abs(bassLowPass)
        bassEnvelope += bassEnvelopeAlpha * (magnitude - bassEnvelope)
        val normalizedBass = bassEnvelope * autoGain
        bassAverage += bassAverageAlpha * (normalizedBass - bassAverage)
        bassBeat *= beatDecay
        if (samplesSinceBeat >= sampleRate / 4 &&
            normalizedBass > max(0.005f, bassAverage * 1.4f) &&
            normalizedBass > bassAverage + 0.0025f
        ) {
            bassBeat = 1f
            if (previousBeatSample >= 0L) {
                val interval = (totalSamples - previousBeatSample).toFloat() / sampleRate
                if (interval in 0.25f..1.5f) {
                    intervals[intervalWrite] = interval
                    intervalWrite = (intervalWrite + 1) % intervals.size
                    intervalCount = min(intervalCount + 1, intervals.size)
                    updateTempo()
                }
            }
            previousBeatSample = totalSamples; samplesSinceBeat = 0
        }
        if (rmsSamples >= rmsWindowSamples) {
            val rms = sqrt(squareSum / rmsSamples).toFloat()
            squareSum = 0.0; rmsSamples = 0
            val desiredGain = (0.22f / max(rms, 0.005f)).coerceIn(0.5f, 32f)
            autoGain += 0.005f * (desiredGain - autoGain)
            val target = (rms * autoGain).coerceIn(0f, 1f)
            loudness += 0.22f * (target - loudness)
            level = loudness.coerceIn(0f, 1f)
            val alpha = (1.0 - exp(-0.020 / 5.0)).toFloat()
            energyValue = (energyValue + alpha * (level - energyValue)).coerceIn(0f, 1f)
        }
    }
    private fun updateTempo() {
        for (i in 0 until intervalCount) sortedIntervals[i] = intervals[i]
        for (i in 1 until intervalCount) {
            val value = sortedIntervals[i]; var j = i - 1
            while (j >= 0 && sortedIntervals[j] > value) { sortedIntervals[j + 1] = sortedIntervals[j]; j-- }
            sortedIntervals[j + 1] = value
        }
        val median = if (intervalCount % 2 == 1) sortedIntervals[intervalCount / 2]
        else (sortedIntervals[intervalCount / 2 - 1] + sortedIntervals[intervalCount / 2]) * 0.5f
        if (median <= 0f) return
        bpmValue = (60f / median).coerceIn(40f, 240f)
        var deviation = 0f
        for (i in 0 until intervalCount) deviation += abs(sortedIntervals[i] - median)
        confidenceValue = ((1f - (deviation / intervalCount) / max(0.025f, median * 0.22f)) * min(1f, (intervalCount - 1) / 4f)).coerceIn(0f, 1f)
    }
    fun recommendedOrbitSeconds(): Float = recommendedAuraOrbitSeconds(bpmValue, confidenceValue)
    fun reset() {
        bassLowPass = 0f; bassEnvelope = 0f; bassAverage = 0f; bassBeat = 0f
        samplesSinceBeat = sampleRate / 4; intervalCount = 0; intervalWrite = 0
        previousBeatSample = -1L; totalSamples = 0L; squareSum = 0.0; rmsSamples = 0
        autoGain = 1f; loudness = 0f; level = 0f; energyValue = 0f; bpmValue = 0f; confidenceValue = 0f
        intervals.fill(0f); sortedIntervals.fill(0f)
    }
}

internal fun recommendedAuraOrbitSeconds(bpm: Float, confidence: Float): Float {
    if (confidence <= 0.6f || bpm <= 0f) return 15f
    val beatSeconds = 60f / bpm.coerceIn(40f, 240f)
    val minBeats = ceil(10f / beatSeconds).toInt()
    val maxBeats = floor(20f / beatSeconds).toInt()
    if (minBeats > maxBeats || maxBeats < 1) return 15f
    val beats = (15f / beatSeconds).roundToInt().coerceIn(minBeats, maxBeats)
    return (beats * beatSeconds).coerceIn(10f, 20f)
}
