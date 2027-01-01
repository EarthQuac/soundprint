package digital.anchorstudio.soundprint

import kotlin.math.sqrt

/** Vocal values are signed cosine differences, not probabilities. */
data class ClapTrackEvidence(
    val meanVocals: Float,
    val peakVocals: Float,
    val meanNorm: Float,
    val instrumentalMatch: Boolean = false
) {
    init {
        require(meanVocals in -2f..2f && peakVocals in meanVocals..2f)
        require(meanNorm > 0f && meanNorm <= 1f)
    }

    // Require a clear instrumental advantage overall. A vocal window anywhere vetoes it.
    fun instrumentalScore(): Float? =
        if (instrumentalMatch && meanVocals <= -.01f && peakVocals < 0f) -meanVocals else null
}

/**
 * All 17 prompt comparisons share the same duration-weighted audio vector. Summing
 * unit vectors before the dot products retains the contribution of each section
 * without retaining a list of windows. Vocal peaks must survive this pooling.
 */
internal class ClapTrackAccumulator {
    private var sum: DoubleArray? = null
    private var weight = 0L
    private var vocalWeight = 0L
    private var weightedVocals = 0.0
    private var peak = Float.NEGATIVE_INFINITY

    fun add(unitVector: FloatArray, samples: Int, vocalContrast: Float, moodSamples: Int = samples) {
        require(samples in 1..CLAP_WINDOW_SIZE && vocalContrast in -2f..2f)
        require(moodSamples in 1..samples)
        val values = sum ?: DoubleArray(unitVector.size).also { sum = it }
        require(unitVector.size == values.size)
        for (i in values.indices) values[i] += unitVector[i].toDouble() * moodSamples
        weight += moodSamples
        // A quiet spoken intro must still veto an instrumental result.
        vocalWeight += samples
        weightedVocals += vocalContrast.toDouble() * samples
        peak = maxOf(peak, vocalContrast)
    }

    fun embedding(): FloatArray {
        val values = requireNotNull(sum) { "The track contains no varying audio." }
        return ClapVibeMath.normalize(FloatArray(values.size) { (values[it] / weight).toFloat() })
    }

    fun evidence(): ClapTrackEvidence {
        val values = requireNotNull(sum)
        val meanNorm = (sqrt(values.sumOf { it * it }) / weight).toFloat().coerceAtMost(1f)
        return ClapTrackEvidence((weightedVocals / vocalWeight).toFloat(), peak, meanNorm)
    }
}
