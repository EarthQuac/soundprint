package digital.anchorstudio.soundprint

import kotlin.math.sqrt

internal enum class PlayerStyle(val label: String, val description: String, val premium: Boolean) {
    SIGNATURE("Signature", "Your original player and artwork settings", false),
    MINIMAL("Minimal", "Compact cover and larger type", false),
    VINYL("Vinyl", "An illuminated turntable with a draggable arm", true),
    CINEMA("Cinema", "Album art across the whole screen", true),
    WAVE("Wave", "Drag through the song’s waveform", true),
    CASSETTE("Cassette", "Watch the tape travel from reel to reel", true);

    companion object {
        fun resolve(value: String?, entitled: Boolean): PlayerStyle =
            entries.firstOrNull { it.name == value && (entitled || !it.premium) } ?: SIGNATURE
    }
}

// Wound tape area, not radius, grows linearly with elapsed time.
internal fun reelRadius(fraction: Float): Float =
    sqrt(.065f * .065f + (.144f * .144f - .065f * .065f) * fraction.coerceIn(0f, 1f))

/** Fixed memory, synchronous consumption. The PCM decoder reuses its window. */
internal class PlayerEnvelope(private val samples: Long, bars: Int = 72) {
    private val energy = DoubleArray(bars)
    private val counts = IntArray(bars)
    private var cursor = 0L

    fun append(window: FloatArray) {
        var offset = 0
        while (offset < window.size && cursor < samples) {
            val index = (cursor * energy.size / samples).toInt()
            val boundary = ((index + 1) * samples + energy.size - 1) / energy.size
            val count = minOf(window.size - offset, (boundary - cursor).coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
            val until = offset + count
            var sum = 0.0
            while (offset < until) {
                val value = window[offset++]
                if (value.isFinite()) sum += value * value
            }
            counts[index] += count
            energy[index] += sum
            cursor += count
        }
    }

    fun levels(): List<Float> {
        val rms = energy.mapIndexed { i, sum -> sqrt(sum / counts[i].coerceAtLeast(1)).toFloat() }
        val peak = (rms.maxOrNull() ?: 0f).coerceAtLeast(.0001f)
        return rms.map { .08f + .82f * (it / peak) }
    }
}
