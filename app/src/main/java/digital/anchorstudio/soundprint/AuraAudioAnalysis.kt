package digital.anchorstudio.soundprint
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt
internal data class AuraAnalysisSnapshot(val level: Float = 0f, val impact: Float = 0f, val bass: Float = 0f, val bpm: Float = 0f, val confidence: Float = 0f, val orbitAngle: Float = 0f,
    val mids: Float = 0f, val treble: Float = 0f)
internal object AuraAnalysisStore {
    @Volatile var snapshot: AuraAnalysisSnapshot = AuraAnalysisSnapshot()
        private set
    // Main-thread lifecycle signal. A previous surface cannot hide its replacement.
    private var viewer: Any? = null
    val visible get() = viewer != null
    var onVisibilityChanged: (() -> Unit)? = null
    fun show(owner: Any) {
        viewer = owner
        onVisibilityChanged?.invoke()
    }
    fun hide(owner: Any) {
        if (viewer !== owner) return
        viewer = null
        onVisibilityChanged?.invoke()
    }
    fun publish(value: AuraAnalysisSnapshot) { snapshot = value }
    fun reset() { snapshot = AuraAnalysisSnapshot() }
}

internal class AuraAudioAnalyzer(private val sampleRate: Int) {
    private val rmsWindowSamples = max(1, sampleRate / 50)
    private val bassAlpha = (1.0 - exp(-2.0 * Math.PI * 150.0 / sampleRate)).toFloat()
    // Two cascaded high passes isolate cymbals. Reuse the first bass pole to
    // reject sub-bass from the mid band. Accumulate power, not sample peaks.
    private val highAlpha = (1.0 - exp(-2.0 * Math.PI * min(3800.0, sampleRate * .36) / sampleRate)).toFloat()
    private var highPole = 0f
    private var highPole2 = 0f
    private var midPole = 0f
    private var midPole2 = 0f
    private var midSquares = 0.0
    private var highSquares = 0.0
    var mids = 0f
        private set
    var treble = 0f
        private set
    private var bassStage = 0f
    private var bassSquares = 0.0
    private var previousBass = 0f
    private val intervals = FloatArray(9)
    private val sortedIntervals = FloatArray(9)
    private var bassLowPass = 0f
    private var bassAverage = 0f
    private var bassBeat = 0f
    private var samplesSinceBeat = sampleRate / 4
    private var intervalCount = 0
    private var intervalWrite = 0
    private var previousBeatSample = -1L
    private var totalSamples = 0L
    private var squareSum = 0.0
    private var rmsSamples = 0
    var impact = 0f
        private set
    var bass = 0f
        private set
    private var bpmValue = 0f
    private var confidenceValue = 0f
    var level: Float = 0f
        private set
    val beat: Float get() = bassBeat
    val bpm: Float get() = bpmValue
    val confidence: Float get() = confidenceValue
    fun processFrame(mono: Float) {
        totalSamples++
        if (samplesSinceBeat < sampleRate / 4) samplesSinceBeat++
        val sample = mono.coerceIn(-1f, 1f)
        squareSum += sample * sample; rmsSamples++
        // Cascaded low passes reject treble. Do the remaining work once per 20 ms of PCM.
        bassStage += bassAlpha * (sample - bassStage)
        bassLowPass += bassAlpha * (bassStage - bassLowPass)
        bassSquares += bassLowPass * bassLowPass
        val aboveBass = sample - bassStage
        midPole += bassAlpha * (aboveBass - midPole)
        highPole += highAlpha * (aboveBass - midPole - highPole)
        midPole2 += highAlpha * (highPole - midPole2)
        val high = aboveBass - midPole - highPole
        highPole2 += highAlpha * (high - highPole2)
        midSquares += midPole2 * midPole2
        highSquares += (high - highPole2) * (high - highPole2)
        if (rmsSamples < rmsWindowSamples) return

        val rms = sqrt(squareSum / rmsSamples).toFloat()
        val low = sqrt(bassSquares / rmsSamples).toFloat()
        mids = max(mids * .83f, (sqrt(midSquares / rmsSamples) * 3.4).toFloat().coerceAtMost(1f))
        treble = max(treble * .76f, (sqrt(highSquares / rmsSamples) * 7.5).toFloat().coerceAtMost(1f))
        midSquares = 0.0
        highSquares = 0.0
        squareSum = 0.0
        bassSquares = 0.0
        rmsSamples = 0
        // Compress without normalizing away the difference between a whisper and a drop.
        level = max(level * 0.88f, (rms * 3.2f).coerceAtMost(1f))
        bass = max(bass * 0.85f, (low * 4f).coerceAtMost(1f))
        bassBeat *= 0.88f
        impact *= 0.87f
        val rise = low - previousBass
        previousBass = low
        val onset = rise > max(0.004f, low * 0.32f) && low > bassAverage * 1.4f && low > rms * 0.1f
        bassAverage += 0.055f * (low - bassAverage)
        if (onset) impact = max(impact, (rise * 3.8f).coerceAtMost(1f))
        if (onset && samplesSinceBeat >= sampleRate / 4) {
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
        bassLowPass = 0f; bassStage = 0f; bassSquares = 0.0; previousBass = 0f; bassAverage = 0f; bassBeat = 0f
        samplesSinceBeat = sampleRate / 4; intervalCount = 0; intervalWrite = 0
        previousBeatSample = -1L; totalSamples = 0L; squareSum = 0.0; rmsSamples = 0
        impact = 0f; bass = 0f; level = 0f; bpmValue = 0f; confidenceValue = 0f
        highPole = 0f; highPole2 = 0f; midPole = 0f; midPole2 = 0f
        mids = 0f; treble = 0f; midSquares = 0.0; highSquares = 0.0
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
