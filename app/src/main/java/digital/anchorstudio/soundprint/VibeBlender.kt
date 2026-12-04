package digital.anchorstudio.soundprint

import android.content.Context

/** One track ranked against a blended CLAP2 vibe vector. */
data class ScoredTrack(
    val track: MusicTrack,
    val score: Float
)

data class VibeBlendEvaluation(
    val matches: List<ScoredTrack>,
    val matchingTrackCount: Int
)

/**
 * Builds on-device playlists by blending the same normalized CLAP2 text/audio space
 * used by Mood Discovery. Only source-validated cached song embeddings are considered.
 */
class VibeBlender(
    context: Context,
    private val library: MusicLibraryManager
) {
    private val catalog = ClapVibeCatalog(context.applicationContext)

    fun blendVectors(vibeA: FloatArray, vibeB: FloatArray, weightB: Float): FloatArray =
        ClapVibeMath.blendVectors(vibeA, vibeB, weightB)

    fun generateBlendedPlaylist(
        vibeAId: String,
        vibeBId: String,
        weightB: Float,
        limit: Int = 30,
        minScore: Float = DEFAULT_MIN_SCORE
    ): List<ScoredTrack> = evaluateBlend(vibeAId, vibeBId, weightB, limit, minScore).matches

    /** One SQLite snapshot supplies both the live count and the ranked preview. */
    fun evaluateBlend(
        vibeAId: String,
        vibeBId: String,
        weightB: Float,
        limit: Int = 30,
        minScore: Float = DEFAULT_MIN_SCORE
    ): VibeBlendEvaluation {
        check(SoundprintProGate.hasPro) { "Vibe Blender requires Soundprint Pro." }
        require(limit in 0..MAX_RESULTS) { "Playlist limit must be between 0 and $MAX_RESULTS." }
        require(minScore.isFinite() && minScore in -1f..1f) {
            "Minimum cosine similarity must be between -1 and 1."
        }
        val vibeA = catalog.vibe(vibeAId).vector
        val vibeB = catalog.vibe(vibeBId).vector
        val blended = blendVectors(vibeA, vibeB, weightB)
        // Keep only the best requested results in memory. SQLite streams one validated
        // active track/vector at a time; large libraries never create a second full vector map.
        val ordering = compareBy<ScoredTrack> { it.score }.thenByDescending { it.track.title }
        val top = java.util.PriorityQueue<ScoredTrack>(limit.coerceAtLeast(1), ordering)
        var count = 0
        library.forEachClapAudioEmbedding { track, embedding ->
            val score = ClapVibeMath.cosineSimilarity(blended, embedding) ?: return@forEachClapAudioEmbedding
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

    /** Count uses the same active-track filter and similarity calculation as playlist generation. */
    fun previewMatchCount(
        vibeAId: String,
        vibeBId: String,
        weightB: Float,
        minScore: Float = DEFAULT_MIN_SCORE
    ): Int = evaluateBlend(vibeAId, vibeBId, weightB, limit = 0, minScore = minScore).matchingTrackCount

    companion object {
        const val DEFAULT_MIN_SCORE = 0.22f
        const val MAX_RESULTS = 500

        fun blendVectors(vibeA: FloatArray, vibeB: FloatArray, weightB: Float): FloatArray =
            ClapVibeMath.blendVectors(vibeA, vibeB, weightB)
    }
}
