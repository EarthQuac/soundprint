package digital.anchorstudio.soundprint

import android.content.Context
import kotlin.math.sqrt

/** One track ranked against a weighted blend of its saved CLAP2 Main Mood profile scores. */
data class ScoredTrack(
    val track: MusicTrack,
    val score: Float
)

data class VibeBlendEvaluation(
    val matches: List<ScoredTrack>,
    val matchingTrackCount: Int
)

/**
 * Weighted mean of the selected Main Mood cosine similarities stored in a song's
 * current CLAP profile, normalized by the magnitude of the combined mood vector.
 * Missing scores contribute neutral (zero) similarity so a track can still match
 * the other selected moods.
 */
internal fun weightedMainMoodProfileScore(
    profile: ClapMoodProfile?,
    moodWeights: Map<String, Float>,
    blendedMoodVectorMagnitude: Float = 1f
): Float? {
    if (profile == null || moodWeights.isEmpty()) return null
    if (!blendedMoodVectorMagnitude.isFinite() || blendedMoodVectorMagnitude <= 1e-12f) return null
    val totalWeight = moodWeights.values.sumOf { it.toDouble() }
    if (!totalWeight.isFinite() || totalWeight <= 0.0) return null

    var weightedScore = 0.0
    for ((id, weight) in moodWeights) {
        if (!weight.isFinite() || weight < 0f) return null
        val mood = SoundprintMood.entries.firstOrNull { it.id == id && it.category == "Main Mood" } ?: return null
        val similarity = profile.similarity(mood)?.takeIf { it.isFinite() && it in -1f..1f } ?: 0f
        weightedScore += similarity.toDouble() * weight.toDouble()
    }
    return (weightedScore / totalWeight / blendedMoodVectorMagnitude.toDouble())
        .toFloat().takeIf(Float::isFinite)?.coerceIn(-1f, 1f)
}

/**
 * Builds on-device playlists from saved, source-validated CLAP2 mood profiles.
 * Vibe Blender accepts only the nine current Main Moods; Moments stay in Discover.
 */
class VibeBlender(
    context: Context,
    private val library: MusicLibraryManager
) {
    private val catalog = ClapVibeCatalog(context.applicationContext)

    fun blendVectors(vibeA: FloatArray, vibeB: FloatArray, weightB: Float): FloatArray =
        ClapVibeMath.blendVectors(vibeA, vibeB, weightB)

    fun blendVectors(moodWeights: Map<String, Float>): FloatArray {
        require(moodWeights.keys.all { id ->
            SoundprintMood.entries.any { it.id == id && it.category == "Main Mood" }
        }) { "Vibe Blender only supports the nine current Main Moods. Moments are not blend inputs." }
        return ClapVibeMath.blendWeightedVectors(
            moodWeights.map { (id, weight) -> catalog.vibe(id).vector to weight }
        )
    }

    private fun blendedMoodVectorMagnitude(moodWeights: Map<String, Float>): Float {
        val weightedVectors = moodWeights.map { (id, weight) -> catalog.vibe(id).vector to weight }
        val totalWeight = weightedVectors.sumOf { it.second.toDouble() }
        val dimension = weightedVectors.first().first.size
        val mixed = FloatArray(dimension) { index ->
            weightedVectors.sumOf { (vector, weight) ->
                vector[index].toDouble() * weight.toDouble() / totalWeight
            }.toFloat()
        }
        return sqrt(mixed.sumOf { it.toDouble() * it.toDouble() }).toFloat()
    }

    fun generateBlendedPlaylist(
        vibeAId: String, vibeBId: String, weightB: Float,
        limit: Int = 30, minScore: Float = DEFAULT_MIN_SCORE
    ): List<ScoredTrack> = evaluateBlend(vibeAId, vibeBId, weightB, limit, minScore).matches

    fun generateBlendedPlaylist(
        moodWeights: Map<String, Float>, limit: Int = 30, minScore: Float = DEFAULT_MIN_SCORE
    ): List<ScoredTrack> = evaluateBlend(moodWeights, limit, minScore).matches

    /** Existing two-mood entry point remains source-compatible. */
    fun evaluateBlend(
        vibeAId: String, vibeBId: String, weightB: Float,
        limit: Int = 30, minScore: Float = DEFAULT_MIN_SCORE
    ): VibeBlendEvaluation = evaluateBlend(linkedMapOf(vibeAId to (1f - weightB), vibeBId to weightB), limit, minScore)

    /** Scores a weighted combination of 2–6 distinct current Main Moods using saved per-track profiles. */
    fun evaluateBlend(
        moodWeights: Map<String, Float>,
        limit: Int = 30,
        minScore: Float = DEFAULT_MIN_SCORE
    ): VibeBlendEvaluation {
        check(SoundprintProGate.hasPro) { "Vibe Blender requires Soundprint Pro." }
        require(moodWeights.size in 2..MAX_BLEND_MOODS) { "Choose between 2 and $MAX_BLEND_MOODS distinct moods." }
        require(moodWeights.keys.all { it.isNotBlank() } && moodWeights.values.all { it.isFinite() && it >= 0f }) {
            "Mood IDs must be valid and weights must be finite and non-negative."
        }
        require(moodWeights.keys.all { id ->
            SoundprintMood.entries.any { it.id == id && it.category == "Main Mood" }
        }) { "Vibe Blender only supports the nine current Main Moods. Moments are not blend inputs." }
        require(moodWeights.values.sumOf { it.toDouble() } > 0.0) { "At least one mood must have a positive blend weight." }
        require(limit in 0..MAX_RESULTS) { "Playlist limit must be between 0 and $MAX_RESULTS." }
        require(minScore.isFinite() && minScore in -1f..1f) {
            "Minimum cosine similarity must be between -1 and 1."
        }
        val blendMagnitude = blendedMoodVectorMagnitude(moodWeights)
        require(blendMagnitude.isFinite() && blendMagnitude > 1e-12f) {
            "These moods cannot form a stable blend. Choose a different combination."
        }
        // Read source-validated saved mood profiles one track at a time.
        // Missing scores contribute neutral similarity, so one absent mood does not discard a track.
        val ordering = compareBy<ScoredTrack> { it.score }.thenByDescending { it.track.title }
        val top = java.util.PriorityQueue<ScoredTrack>(limit.coerceAtLeast(1), ordering)
        var count = 0
        library.forEachClapMoodProfile { track, profile ->
            val score = weightedMainMoodProfileScore(profile, moodWeights, blendMagnitude)
                ?: return@forEachClapMoodProfile
            if (score >= minScore) {
                count++
                if (limit > 0) {
                    val candidate = ScoredTrack(track, score)
                    if (top.size < limit) top.add(candidate)
                    else if (ordering.compare(candidate, top.peek()) > 0) {
                        top.poll()
                        top.add(candidate)
                    }
                }
            }
        }
        val ranked = top.toList().sortedWith(
            compareByDescending<ScoredTrack> { it.score }.thenBy { it.track.title }.thenBy { it.track.artist }
        )
        return VibeBlendEvaluation(ranked, count)
    }

    /** Count uses the same active-track filter and saved-profile scoring as playlist generation. */
    fun previewMatchCount(
        vibeAId: String,
        vibeBId: String,
        weightB: Float,
        minScore: Float = DEFAULT_MIN_SCORE
    ): Int = evaluateBlend(vibeAId, vibeBId, weightB, limit = 0, minScore = minScore).matchingTrackCount

    companion object {
        const val DEFAULT_MIN_SCORE = 0.22f
        const val MAX_RESULTS = 500
        const val MAX_BLEND_MOODS = 6

        fun blendVectors(vibeA: FloatArray, vibeB: FloatArray, weightB: Float): FloatArray =
            ClapVibeMath.blendVectors(vibeA, vibeB, weightB)
    }
}
