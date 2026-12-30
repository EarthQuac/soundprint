package digital.anchorstudio.soundprint

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.sqrt

data class ClapVibeDefinition(
    val mood: SoundprintMood,
    val prompt: String,
    val vector: FloatArray
)

/** Validated, shared source of truth for the 17 curated CLAP2 mood and moment vectors. */
class ClapVibeCatalog(context: Context) {
    private val assets = context.applicationContext.assets
    val vibes: List<ClapVibeDefinition>
    val byMood: Map<SoundprintMood, FloatArray>
    private val byId: Map<String, ClapVibeDefinition>

    init {
        val json = JSONArray(assets.open("mood_embeddings.json")
            .bufferedReader().use { it.readText() })
        require(json.length() == SoundprintMood.entries.size) {
            "The CLAP2 catalog must contain exactly one vector for each of the 17 curated choices."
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
        require(seen == expected.keys) { "The CLAP2 catalog is missing one or more curated mood or moment vectors." }
        vibes = parsed
        byId = parsed.associateBy { it.mood.id }
        byMood = parsed.associate { it.mood to it.vector }
    }

    // Kept separate from the user-facing catalogue and Vibe Blender.
    internal val nonMusic by lazy {
        val controls = JSONArray(assets.open("clap_non_music.json").bufferedReader().use { it.readText() })
        require(controls.length() > 0)
        List(controls.length()) { index ->
            val control = controls.getJSONObject(index)
            val values = control.getJSONArray("vector")
            require(control.getString("prompt").isNotBlank() && values.length() == vibes.first().vector.size)
            ClapVibeMath.normalize(FloatArray(values.length()) { values.getDouble(it).toFloat() })
        }
    }

    private val dimensions by lazy {
        val json = JSONObject(assets.open("clap_dimensions.json").bufferedReader().use { it.readText() })
        fun vector(values: JSONArray): FloatArray {
            require(values.length() == vibes.first().vector.size)
            return ClapVibeMath.normalize(FloatArray(values.length()) { values.getDouble(it).toFloat() })
        }
        listOf("energy", "valence", "vocals").associateWith { name ->
            val axis = json.getJSONObject(name)
            val high = vector(axis.getJSONArray("high"))
            val low = vector(axis.getJSONArray("low"))
            require(!high.contentEquals(low))
            high to low
        }
    }

    private fun contrast(audio: FloatArray, name: String): Float {
        val (high, low) = dimensions.getValue(name)
        return requireNotNull(ClapVibeMath.cosineSimilarity(audio, high)) -
            requireNotNull(ClapVibeMath.cosineSimilarity(audio, low))
    }

    internal fun vocalContrast(audio: FloatArray) = contrast(audio, "vocals")

    internal fun instrumentalSimilarity(audio: FloatArray) =
        requireNotNull(ClapVibeMath.cosineSimilarity(audio, dimensions.getValue("vocals").second))

    internal fun dimensionsOf(audio: FloatArray) =
        ClapDimensions(contrast(audio, "energy"), contrast(audio, "valence"), vocalContrast(audio))

    fun vibe(id: String): ClapVibeDefinition =
        byId[id] ?: throw IllegalArgumentException("Unknown Soundprint vibe: $id")

    fun similarity(audioEmbedding: FloatArray, mood: SoundprintMood): Float? =
        ClapVibeMath.cosineSimilarity(audioEmbedding, vibe(mood.id).vector)
}

/** Shared, unit-tested CLAP2 vector operations used by mood discovery and blend normalization. */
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

    /** Weighted blend of any number of vibe vectors; weights are normalized before mixing. */
    fun blendWeightedVectors(weightedVectors: List<Pair<FloatArray, Float>>): FloatArray {
        require(weightedVectors.size in 2..VibeBlender.MAX_BLEND_MOODS) {
            "Choose between 2 and ${VibeBlender.MAX_BLEND_MOODS} moods."
        }
        val dimension = weightedVectors.first().first.size
        require(dimension > 0 && weightedVectors.all { it.first.size == dimension }) {
            "Vibe vectors must be non-empty and have matching dimensions."
        }
        require(weightedVectors.all { (vector, weight) -> vector.all(Float::isFinite) && weight.isFinite() && weight >= 0f }) {
            "Vibe vectors and blend weights must be finite; weights cannot be negative."
        }
        val totalWeight = weightedVectors.sumOf { it.second.toDouble() }
        require(totalWeight.isFinite() && totalWeight > 0.0) { "At least one mood must have a positive blend weight." }
        val mixed = FloatArray(dimension) { index ->
            weightedVectors.sumOf { (vector, weight) -> vector[index].toDouble() * weight.toDouble() / totalWeight }.toFloat()
        }
        return normalize(mixed)
    }

    /** Backwards-compatible two-mood blend API. */
    fun blendVectors(vibeA: FloatArray, vibeB: FloatArray, weightB: Float): FloatArray {
        require(weightB.isFinite() && weightB in 0f..1f) {
            "Blend weight must be between 0 and 1."
        }
        return blendWeightedVectors(listOf(vibeA to (1f - weightB), vibeB to weightB))
    }
}
