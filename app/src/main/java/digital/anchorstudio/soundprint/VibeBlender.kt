package digital.anchorstudio.soundprint

import android.content.Context
import org.json.JSONArray
import kotlin.math.sqrt

/** One track ranked against a blended CLAP2 vibe vector. */
data class ScoredTrack(
    val track: MusicTrack,
    val score: Float
)

/**
 * Builds on-device playlists by blending the same normalized CLAP2 text/audio space
 * used by Mood Discovery. It reads cached song embeddings only; no audio is re-decoded.
 */
class VibeBlender(
    context: Context,
    private val library: MusicLibraryManager
) {
    private val vibeVectors: Map<String, FloatArray> = loadVibeVectors(context.applicationContext)

    fun blendVectors(vibeA: FloatArray, vibeB: FloatArray, weightB: Float): FloatArray =
        VibeBlender.blendVectors(vibeA, vibeB, weightB)

    fun generateBlendedPlaylist(
        vibeAId: String,
        vibeBId: String,
        weightB: Float,
        limit: Int = 30,
        minScore: Float = DEFAULT_MIN_SCORE
    ): List<ScoredTrack> {
        check(SoundprintProGate.hasPro) { "Vibe Blender requires Soundprint Pro." }
        require(limit >= 0) { "Playlist limit cannot be negative." }
        require(minScore.isFinite()) { "Minimum similarity must be finite." }
        val blended = blendedVector(vibeAId, vibeBId, weightB)
        val songs = library.allSongs().associateBy { it.id }
        return library.clapAudioEmbeddings().mapNotNull { (trackId, embedding) ->
            val track = songs[trackId] ?: return@mapNotNull null
            if (embedding.size != blended.size || embedding.isEmpty()) return@mapNotNull null
            val score = dot(blended, embedding)
            if (score < minScore) null else ScoredTrack(track, score)
        }.sortedByDescending { it.score }.take(limit)
    }

    /** Count of cached tracks above the same threshold used by the generated mix. */
    fun previewMatchCount(
        vibeAId: String,
        vibeBId: String,
        weightB: Float,
        minScore: Float = DEFAULT_MIN_SCORE
    ): Int {
        check(SoundprintProGate.hasPro) { "Vibe Blender requires Soundprint Pro." }
        require(minScore.isFinite()) { "Minimum similarity must be finite." }
        val blended = blendedVector(vibeAId, vibeBId, weightB)
        return library.clapAudioEmbeddings().values.count { embedding ->
            embedding.size == blended.size && embedding.isNotEmpty() && dot(blended, embedding) >= minScore
        }
    }

    private fun blendedVector(vibeAId: String, vibeBId: String, weightB: Float): FloatArray {
        val vibeA = vibeVectors[vibeAId] ?: throw IllegalArgumentException("Unknown Vibe A: $vibeAId")
        val vibeB = vibeVectors[vibeBId] ?: throw IllegalArgumentException("Unknown Vibe B: $vibeBId")
        return blendVectors(vibeA, vibeB, weightB)
    }

    private fun loadVibeVectors(context: Context): Map<String, FloatArray> {
        val entries = JSONArray(context.assets.open("mood_embeddings.json").bufferedReader().use { it.readText() })
        val vectors = LinkedHashMap<String, FloatArray>(entries.length())
        for (index in 0 until entries.length()) {
            val entry = entries.getJSONObject(index)
            val values = entry.getJSONArray("vector")
            val vector = normalize(FloatArray(values.length()) { values.getDouble(it).toFloat() })
            require(vector.isNotEmpty() && vector.all(Float::isFinite)) {
                "Invalid CLAP2 text embedding for ${entry.optString("id")}."
            }
            vectors[entry.getString("id")] = vector
        }
        require(vectors.size == SoundprintMood.entries.size &&
            SoundprintMood.entries.all { it.id in vectors }
        ) { "Vibe Blender requires all 36 bundled CLAP2 vibe embeddings." }
        return vectors
    }

    private fun dot(a: FloatArray, b: FloatArray): Float {
        var sum = 0f
        for (index in a.indices) sum += a[index] * b[index]
        return sum.coerceIn(-1f, 1f)
    }

    private fun normalize(values: FloatArray): FloatArray {
        val norm = sqrt(values.sumOf { it.toDouble() * it.toDouble() }).toFloat()
        if (norm <= 1e-12f) return FloatArray(values.size)
        return FloatArray(values.size) { values[it] / norm }
    }

    companion object {
        const val DEFAULT_MIN_SCORE = 0.22f

        /** Linear interpolation followed by L2 normalization. weightB=0.3 means 70/30 A/B. */
        fun blendVectors(vibeA: FloatArray, vibeB: FloatArray, weightB: Float): FloatArray {
            require(vibeA.isNotEmpty() && vibeA.size == vibeB.size) {
                "Vibe vectors must be non-empty and have matching dimensions."
            }
            require(weightB.isFinite()) { "Blend weight must be finite." }
            val weight = weightB.coerceIn(0f, 1f)
            val mixed = FloatArray(vibeA.size) { index ->
                (1f - weight) * vibeA[index] + weight * vibeB[index]
            }
            val norm = sqrt(mixed.sumOf { it.toDouble() * it.toDouble() }).toFloat()
            if (norm <= 1e-12f) return FloatArray(mixed.size)
            return FloatArray(mixed.size) { mixed[it] / norm }
        }
    }
}
