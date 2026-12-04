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
        require(limit >= 0) { "Playlist limit cannot be negative." }
        require(minScore.isFinite() && minScore in -1f..1f) {
            "Minimum cosine similarity must be between -1 and 1."
        }
        val vibeA = catalog.vibe(vibeAId).vector
        val vibeB = catalog.vibe(vibeBId).vector
        val blended = blendVectors(vibeA, vibeB, weightB)
        val currentTracks = library.allSongs().associateBy { it.id }
        val matches = ArrayList<ScoredTrack>()
        var count = 0
        library.clapAudioEmbeddings().forEach { (trackId, embedding) ->
            val track = currentTracks[trackId] ?: return@forEach
            val score = ClapVibeMath.cosineSimilarity(blended, embedding) ?: return@forEach
            if (score >= minScore) {
                count++
                if (limit > 0) matches += ScoredTrack(track, score)
            }
        }
        return VibeBlendEvaluation(matches.sortedByDescending { it.score }.take(limit), count)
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

        fun blendVectors(vibeA: FloatArray, vibeB: FloatArray, weightB: Float): FloatArray =
            ClapVibeMath.blendVectors(vibeA, vibeB, weightB)
    }
}
