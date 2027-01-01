package digital.anchorstudio.soundprint

/** Times are relative to the start of the audio stream, in milliseconds. */
internal data class ScanSection(val start: Long, val length: Long) {
    val end get() = start + length
}

internal data class ScanPlan(val initial: List<ScanSection>, val extra: List<ScanSection>)

internal object ScanSampling {
    private val limits = longArrayOf(60, 120, 180, 240, 300, 600, 1200, 3600)
    private val moodCounts = intArrayOf(2, 3, 4, 4, 5, 7, 10, 15)
    private val twinCounts = intArrayOf(2, 3, 4, 5, 5, 7, 9, 12)

    fun mood(duration: Long) = plan(duration, 20_000L, moodCounts)
    fun twin(duration: Long) = plan(duration, 10_000L, twinCounts)

    private fun plan(duration: Long, width: Long, counts: IntArray): ScanPlan {
        // Unknown lengths get a bounded prefix. Never extrapolate seeks from a guessed length.
        if (duration <= width) return ScanPlan(listOf(ScanSection(0, if (duration > 0) duration else width)), emptyList())
        val tier = limits.indices.minBy { kotlin.math.abs(duration - limits[it] * 1000L) }
        val count = minOf(counts[tier], ((duration - 1) / width).toInt().coerceAtLeast(1))
        val slack = duration - count * width
        val starts = when {
            count == 1 -> listOf(slack / 2)
            width == 20_000L && duration in 210_000L..270_000L ->
                listOf(20L, 60L, 120L, 190L).map { it * duration / 240 }
            else -> {
                val margin = minOf(20_000L, slack / (count + 1))
                val tail = minOf(30_000L, slack / (count + 1) * 3 / 2)
                (0 until count).map { margin + it * (duration - width - margin - tail) / (count - 1) }
            }
        }
        val initial = starts.map { ScanSection(it, width) }
        val extra = mutableListOf<ScanSection>()
        // Repeatedly bisect the largest remaining gap. Never count overlapping PCM twice.
        val budget = if (width == 10_000L) 2 else (count + 1) / 2
        repeat(budget) {
            val ordered = (initial + extra).sortedBy { it.start }
            val gaps = (listOf(0L) + ordered.map { it.end }).zip(ordered.map { it.start } + duration)
            val gap = gaps.maxBy { it.second - it.first }
            val available = gap.second - gap.first
            val length = minOf(width, available)
            if (length < (if (width == 10_000L) width else 5_000L)) return@repeat
            extra += ScanSection(gap.first + (available - length) / 2, length)
        }
        return ScanPlan(initial, extra.sortedBy { it.start })
    }

    fun uncertainMood(result: ClapAnalysisResult, missingSignal: Boolean): Boolean {
        val evidence = result.evidence ?: return true
        val scores = result.scores.values.sortedDescending()
        // Scores are stored as (cosine + 1)/2. Probe uncertain labels, dissimilar
        // sections and possible instrumentals before accepting a vocal absence.
        return missingSignal || scores.isEmpty() ||
            scores.first() * 2f - 1f < CLAP_MOOD_CONFIDENCE_THRESHOLD + .025f ||
            (scores.size > 1 && scores[0] - scores[1] < .005f) ||
            evidence.meanNorm < .85f || evidence.peakVocals < .005f
    }
}
