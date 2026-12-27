package digital.anchorstudio.soundprint

import android.content.Context

/** Bundled fallback covers, keyed deterministically so a song keeps the same artwork. */
internal object SoundprintArtwork {
    private val resources = intArrayOf(
        R.drawable.art_01,
        R.drawable.art_02,
        R.drawable.art_03,
        R.drawable.art_04,
        R.drawable.art_05,
        R.drawable.art_06,
        R.drawable.art_07,
        R.drawable.art_08,
        R.drawable.art_09,
        R.drawable.art_10,
        R.drawable.art_11,
        R.drawable.art_12,
        R.drawable.art_13,
        R.drawable.art_14,
        R.drawable.art_15,
        R.drawable.art_16,
        R.drawable.art_17,
        R.drawable.art_18,
        R.drawable.art_19,
        R.drawable.art_20,
        R.drawable.art_21,
        R.drawable.art_22,
        R.drawable.art_23,
        R.drawable.art_24,
        R.drawable.art_25,
        R.drawable.art_26,
        R.drawable.art_27,
        R.drawable.art_28,
        R.drawable.art_29,
        R.drawable.art_30,
        R.drawable.art_31,
        R.drawable.art_32,
        R.drawable.art_33,
        R.drawable.art_34,
        R.drawable.art_35,
        R.drawable.art_36,
        R.drawable.art_37,
        R.drawable.art_38,
        R.drawable.art_39,
        R.drawable.art_40,
        R.drawable.art_41,
        R.drawable.art_42,
        R.drawable.art_43,
        R.drawable.art_44,
        R.drawable.art_45,
        R.drawable.art_46,
        R.drawable.art_47,
        R.drawable.art_48,
        R.drawable.art_49,
        R.drawable.art_50,
        R.drawable.art_51,
        R.drawable.art_52,
        R.drawable.art_53,
        R.drawable.art_54,
        R.drawable.art_55,
        R.drawable.art_56,
        R.drawable.art_57,
        R.drawable.art_58,
        R.drawable.art_59,
        R.drawable.art_60,
        R.drawable.art_61,
        R.drawable.art_62,
        R.drawable.art_63,
        R.drawable.art_64,
        R.drawable.art_65,
        R.drawable.art_66,
        R.drawable.art_67,
        R.drawable.art_68,
        R.drawable.art_69,
        R.drawable.art_70,
        R.drawable.art_71,
        R.drawable.art_72,
        R.drawable.art_73,
        R.drawable.art_74,
        R.drawable.art_75,
        R.drawable.art_76,
        R.drawable.art_77,
        R.drawable.art_78,
        R.drawable.art_79,
        R.drawable.art_80,
        R.drawable.art_81,
        R.drawable.art_82,
        R.drawable.art_83,
        R.drawable.art_84,
        R.drawable.art_85,
        R.drawable.art_86,
        R.drawable.art_87,
        R.drawable.art_88,
        R.drawable.art_89,
        R.drawable.art_90,
        R.drawable.art_91,
        R.drawable.art_92,
        R.drawable.art_93,
        R.drawable.art_94,
        R.drawable.art_95,
        R.drawable.art_96,
        R.drawable.art_97,
        R.drawable.art_98,
        R.drawable.art_99,
        R.drawable.art_100,
        R.drawable.art_101,
        R.drawable.art_102,
        R.drawable.art_103,
        R.drawable.art_104,
        R.drawable.art_105,
        R.drawable.art_106,
        R.drawable.art_107,
        R.drawable.art_108,
        R.drawable.art_109,
        R.drawable.art_110,
        R.drawable.art_111,
        R.drawable.art_112,
        R.drawable.art_113,
        R.drawable.art_114,
        R.drawable.art_115,
        R.drawable.art_116,
        R.drawable.art_117,
        R.drawable.art_118,
        R.drawable.art_119,
        R.drawable.art_120,
        R.drawable.art_121,
        R.drawable.art_122,
        R.drawable.art_123,
        R.drawable.art_124,
        R.drawable.art_125,
        R.drawable.art_126,
        R.drawable.art_127,
        R.drawable.art_128,
        R.drawable.art_129,
        R.drawable.art_130,
        R.drawable.art_131,
        R.drawable.art_132,
        R.drawable.art_133,
        R.drawable.art_134,
        R.drawable.art_135,
        R.drawable.art_136,
        R.drawable.art_137,
        R.drawable.art_138,
        R.drawable.art_139,
        R.drawable.art_140,
        R.drawable.art_141,
        R.drawable.art_142,
        R.drawable.art_143,
        R.drawable.art_144,
        R.drawable.art_145,
        R.drawable.art_146,
        R.drawable.art_147,
        R.drawable.art_148,
        R.drawable.art_149,
        R.drawable.art_150,
        R.drawable.art_151,
        R.drawable.art_152,
        R.drawable.art_153,
        R.drawable.art_154,
        R.drawable.art_155,
        R.drawable.art_156,
        R.drawable.art_157,
        R.drawable.art_158,
        R.drawable.art_159,
        R.drawable.art_160,
        R.drawable.art_161,
        R.drawable.art_162,
        R.drawable.art_163,
        R.drawable.art_164,
        R.drawable.art_165,
        R.drawable.art_166,
        R.drawable.art_167,
        R.drawable.art_168,
        R.drawable.art_169,
        R.drawable.art_170,
        R.drawable.art_171,
        R.drawable.art_172,
        R.drawable.art_173,
        R.drawable.art_174,
        R.drawable.art_175,
        R.drawable.art_176,
        R.drawable.art_177,
        R.drawable.art_178,
        R.drawable.art_179,
        R.drawable.art_180,
        R.drawable.art_181,
        R.drawable.art_182,
        R.drawable.art_183,
        R.drawable.art_184,
        R.drawable.art_185,
        R.drawable.art_186,
        R.drawable.art_187,
        R.drawable.art_188,
        R.drawable.art_189,
        R.drawable.art_190,
        R.drawable.art_191,
        R.drawable.art_192,
        R.drawable.art_193,
        R.drawable.art_194,
        R.drawable.art_195,
        R.drawable.art_196,
        R.drawable.art_197,
        R.drawable.art_198,
        R.drawable.art_199,
        R.drawable.art_200,
        R.drawable.art_201,
        R.drawable.art_202,
        R.drawable.art_203,
        R.drawable.art_204,
        R.drawable.art_205,
        R.drawable.art_206,
        R.drawable.art_207,
        R.drawable.art_208,
        R.drawable.art_209,
        R.drawable.art_210,
        R.drawable.art_211,
        R.drawable.art_212,
        R.drawable.art_213,
        R.drawable.art_214,
        R.drawable.art_215,
        R.drawable.art_216,
        R.drawable.art_217,
        R.drawable.art_218,
        R.drawable.art_219,
        R.drawable.art_220,
        R.drawable.art_221,
        R.drawable.art_222,
        R.drawable.art_223,
        R.drawable.art_224,
        R.drawable.art_225,
        R.drawable.art_226,
        R.drawable.art_227,
        R.drawable.art_228,
        R.drawable.art_229,
        R.drawable.art_230,
        R.drawable.art_231,
        R.drawable.art_232,
        R.drawable.art_233,
        R.drawable.art_234,
        R.drawable.art_235,
        R.drawable.art_236,
        R.drawable.art_237,
        R.drawable.art_238,
        R.drawable.art_239,
        R.drawable.art_240,
        R.drawable.art_241,
        R.drawable.art_242,
        R.drawable.art_243,
        R.drawable.art_244,
        R.drawable.art_245,
        R.drawable.art_246,
        R.drawable.art_247,
        R.drawable.art_248,
        R.drawable.art_249,
        R.drawable.art_250,
        R.drawable.art_251,
        R.drawable.art_252,
        R.drawable.art_253,
        R.drawable.art_254,
        R.drawable.art_255,
        R.drawable.art_256,
        R.drawable.art_257,
        R.drawable.art_258,
        R.drawable.art_259,
        R.drawable.art_260,
        R.drawable.art_261,
        R.drawable.art_262,
        R.drawable.art_263,
        R.drawable.art_264,
        R.drawable.art_265,
        R.drawable.art_266,
        R.drawable.art_267,
        R.drawable.art_268,
        R.drawable.art_269,
        R.drawable.art_270,
        R.drawable.art_271,
        R.drawable.art_272,
        R.drawable.art_273,
        R.drawable.art_274,
        R.drawable.art_275,
        R.drawable.art_276,
        R.drawable.art_277,
        R.drawable.art_278,
        R.drawable.art_279,
        R.drawable.art_280,
        R.drawable.art_281,
        R.drawable.art_282,
        R.drawable.art_283,
        R.drawable.art_284,
        R.drawable.art_285,
        R.drawable.art_286,
        R.drawable.art_287,
        R.drawable.art_288,
        R.drawable.art_289,
        R.drawable.art_290,
        R.drawable.art_291,
        R.drawable.art_292,
        R.drawable.art_293,
        R.drawable.art_294,
        R.drawable.art_295,
        R.drawable.art_296,
        R.drawable.art_297,
        R.drawable.art_298,
        R.drawable.art_299,
        R.drawable.art_300
    )

    /**
     * Stored cover URIs use the drawable's NAME (android.resource://pkg/drawable/art_12), never its numeric
     * id. Android reassigns numeric ids whenever a drawable is added or removed, so ids saved by an older
     * build can silently point at a different cover (or nothing) after an update.
     */
    private fun nameUri(context: Context, resource: Int): String =
        "android.resource://${context.packageName}/drawable/${context.resources.getResourceEntryName(resource)}"

    fun catalogueUris(context: Context): List<String> = resources.map { nameUri(context, it) }

    fun resourceFor(seed: String): Int {
        var hash = 0
        seed.forEach { character -> hash = (hash * 31 + character.code) and 0x7fffffff }
        return resources[hash % resources.size]
    }

    fun uri(context: Context, seed: String): String = nameUri(context, resourceFor(seed))

    private fun resourceIdOf(context: Context, uri: String): Int? {
        val prefix = "android.resource://${context.packageName}/"
        if (!uri.startsWith(prefix)) return null
        val last = uri.removePrefix(prefix).substringAfterLast('/')
        last.toIntOrNull()?.let { return it } // legacy numeric form
        return context.resources.getIdentifier(last, "drawable", context.packageName).takeIf { it != 0 }
    }

    fun isBundledUri(context: Context, uri: String?): Boolean {
        if (uri.isNullOrBlank()) return false
        val resourceId = resourceIdOf(context, uri) ?: return false
        return resources.contains(resourceId)
    }

    /**
     * Converts a legacy numeric cover URI to the stable name form. Returns null when [uri] needs no change.
     * A numeric id that no longer resolves to one of the bundled covers is replaced by the song's own
     * deterministic cover rather than left pointing at nothing.
     */
    fun migrateLegacyUri(context: Context, uri: String?, seed: String): String? {
        if (uri.isNullOrBlank()) return null
        val prefix = "android.resource://${context.packageName}/"
        if (!uri.startsWith(prefix)) return null
        val id = uri.removePrefix(prefix).toIntOrNull() ?: return null
        val entry = runCatching { context.resources.getResourceEntryName(id) }.getOrNull()
        return if (entry != null && entry.startsWith("art_")) "${prefix}drawable/$entry" else uri(context, seed)
    }
}


/** The database persists remaining names and the last assignment in the same write as the cover. */
internal data class ArtworkCyclePick(val name: String, val remaining: List<String>)

internal fun pickNextArtwork(
    catalogue: List<String>,
    remaining: List<String>,
    last: String?,
    random: kotlin.random.Random = kotlin.random.Random.Default
): ArtworkCyclePick {
    require(catalogue.isNotEmpty() && catalogue.distinct().size == catalogue.size)
    val valid = remaining.filter { it in catalogue }.distinct()
    val cycle = if (valid.isNotEmpty()) valid else catalogue.shuffled(random).toMutableList().apply {
        // A fresh shuffle must not repeat the previous cycle's final cover.
        if (size > 1 && first() == last) {
            val index = random.nextInt(1, size)
            val first = this[0]
            this[0] = this[index]
            this[index] = first
        }
    }
    return ArtworkCyclePick(cycle.first(), cycle.drop(1))
}
