package digital.anchorstudio.soundprint

import android.content.Context
import org.json.JSONArray
import kotlin.math.sqrt

data class ClapVibeDefinition(
    val mood: SoundprintMood,
    val prompt: String,
    val vector: FloatArray
)

/** Validated, shared source of truth for all 36 CLAP2 vibe vectors. */
class ClapVibeCatalog(context: Context) {
    val vibes: List<ClapVibeDefinition>
    val byMood: Map<SoundprintMood, FloatArray>
    private val byId: Map<String, ClapVibeDefinition>

    init {
        val json = JSONArray(context.applicationContext.assets.open("mood_embeddings.json")
            .bufferedReader().use { it.readText() })
        require(json.length() == SoundprintMood.entries.size) {
            "The CLAP2 catalog must contain exactly 36 vibes."
        }
        val expected = SoundprintMood.entries.associateBy { it.id }
        val seen = HashSet<String>(json.length())
        val parsed = ArrayList<ClapVibeDefinition>(json.length())
        var dimension: Int? = null
        for (index in 0 until json.length()) {
            val item = json.getJSONObject(index)
            val id = item.getString("id")
            require(seen.add(id)) { "Duplicate CLAP2 vibe id: $id." }
            val mood = expected[id] ?: error("Unknown CLAP2 vibe id: $id.")
            require(item.getString("label") == mood.title && item.getString("category") == mood.category) {
                "CLAP2 vibe metadata does not match the app catalog for $id."
            }
            val prompt = item.optString("prompt").trim()
            require(prompt.isNotEmpty()) { "The CLAP2 vibe prompt is missing for $id." }
            val values = item.getJSONArray("vector")
            require(values.length() > 0 && (dimension == null || dimension == values.length())) {
                "CLAP2 vibe vectors must have one consistent, non-zero dimension."
            }
            dimension = values.length()
            val vector = ClapVibeMath.normalize(FloatArray(values.length()) {
                values.getDouble(it).toFloat()
            })
            parsed += ClapVibeDefinition(mood, prompt, vector)
        }
        require(seen == expected.keys) { "The CLAP2 catalog is missing one or more of the 36 vibes." }
        vibes = parsed
        byId = parsed.associateBy { it.mood.id }
        byMood = parsed.associate { it.mood to it.vector }
    }

    fun vibe(id: String): ClapVibeDefinition =
        byId[id] ?: throw IllegalArgumentException("Unknown Soundprint vibe: $id")

    fun similarity(audioEmbedding: FloatArray, mood: SoundprintMood): Float? =
        ClapVibeMath.cosineSimilarity(audioEmbedding, vibe(mood.id).vector)
}

/** Shared, unit-tested vector operations for Mood Discovery and Vibe Blender. */
object ClapVibeMath {
    fun normalize(values: FloatArray): FloatArray {
        require(values.isNotEmpty() && values.all(Float::isFinite)) {
            "Embedding vectors must be non-empty and contain only finite values."
        }
        val norm = sqrt(values.sumOf { it.toDouble() * it.toDouble() })
        require(norm.isFinite() && norm > 1e-12) { "Embedding vectors must have a non-zero norm." }
        return FloatArray(values.size) { (values[it] / norm).toFloat() }
    }

    fun cosineSimilarity(a: FloatArray, b: FloatArray): Float? {
        if (a.isEmpty() || a.size != b.size || a.any { !it.isFinite() } || b.any { !it.isFinite() }) return null
        val normA = sqrt(a.sumOf { it.toDouble() * it.toDouble() })
        val normB = sqrt(b.sumOf { it.toDouble() * it.toDouble() })
        if (!normA.isFinite() || !normB.isFinite() || normA <= 1e-12 || normB <= 1e-12) return null
        var dot = 0.0
        for (index in a.indices) dot += (a[index] / normA) * (b[index] / normB)
        return dot.toFloat().coerceIn(-1f, 1f)
    }

    /** weightB=0.3 produces a normalized 70% A / 30% B blend. */
    fun blendVectors(vibeA: FloatArray, vibeB: FloatArray, weightB: Float): FloatArray {
        require(vibeA.isNotEmpty() && vibeA.size == vibeB.size) {
            "Vibe vectors must be non-empty and have matching dimensions."
        }
        require(vibeA.all(Float::isFinite) && vibeB.all(Float::isFinite)) {
            "Vibe vectors must contain only finite values."
        }
        require(weightB.isFinite() && weightB in 0f..1f) {
            "Blend weight must be between 0 and 1."
        }
        val mixed = FloatArray(vibeA.size) { index ->
            (1f - weightB) * vibeA[index] + weightB * vibeB[index]
        }
        return normalize(mixed)
    }
}
