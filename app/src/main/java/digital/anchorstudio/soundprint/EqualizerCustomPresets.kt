package digital.anchorstudio.soundprint

import java.net.URLDecoder
import java.net.URLEncoder

internal const val MAX_CUSTOM_EQ_PRESETS = 20
internal const val MAX_CUSTOM_EQ_PRESET_NAME_LENGTH = 32

internal data class CustomEqPreset(
    val name: String,
    val levels: List<Float>,
    val bass: Float = 0f,
    val treble: Float = 0f,
    val preamp: Float = 0f
)

internal fun normalizeCustomEqPresetName(raw: String): String = raw
    .filterNot(Char::isISOControl)
    .trim()
    .replace(Regex("\\s+"), " ")
    .take(MAX_CUSTOM_EQ_PRESET_NAME_LENGTH)
    .trim()

internal fun decodeCustomEqPresets(raw: String?): List<CustomEqPreset> {
    if (raw.isNullOrBlank()) return emptyList()
    val names = mutableSetOf<String>()
    return raw.take(16_000)
        .lineSequence()
        .take(MAX_CUSTOM_EQ_PRESETS * 2)
        .mapNotNull { line ->
            runCatching {
                val fields = line.split('|', limit = 5)
                if (fields.size != 5) return@mapNotNull null
                val (encodedName, encodedLevels, encodedBass, encodedTreble, encodedPreamp) = fields
                val name = normalizeCustomEqPresetName(URLDecoder.decode(encodedName, Charsets.UTF_8.name()))
                if (name.isBlank() || !names.add(name.lowercase())) return@mapNotNull null
                val values = encodedLevels.split(',')
                if (values.size != 10) return@mapNotNull null
                val levels = values.map { it.toFloatOrNull()?.takeIf(Float::isFinite)?.coerceIn(-1f, 1f) ?: return@mapNotNull null }
                val toneGains = listOf(encodedBass, encodedTreble, encodedPreamp).map {
                    it.toFloatOrNull()?.takeIf(Float::isFinite)?.coerceIn(-1f, 1f) ?: return@mapNotNull null
                }
                CustomEqPreset(name, levels, toneGains[0], toneGains[1], toneGains[2])
            }.getOrNull()
        }
        .take(MAX_CUSTOM_EQ_PRESETS)
        .toList()
}

internal fun encodeCustomEqPresets(presets: List<CustomEqPreset>): String = presets
    .take(MAX_CUSTOM_EQ_PRESETS)
    .mapNotNull { preset ->
        val name = normalizeCustomEqPresetName(preset.name)
        if (name.isBlank() || preset.levels.size != 10) return@mapNotNull null
        val levels = preset.levels.joinToString(",") { value ->
            (if (value.isFinite()) value.coerceIn(-1f, 1f) else 0f).toString()
        }
        fun safeGain(value: Float) = if (value.isFinite()) value.coerceIn(-1f, 1f) else 0f
        URLEncoder.encode(name, Charsets.UTF_8.name()) + "|" + levels + "|" +
            safeGain(preset.bass) + "|" + safeGain(preset.treble) + "|" + safeGain(preset.preamp)
    }
    .joinToString("\n")

internal fun upsertCustomEqPreset(presets: List<CustomEqPreset>, preset: CustomEqPreset): List<CustomEqPreset> {
    val name = normalizeCustomEqPresetName(preset.name)
    if (name.isBlank() || preset.levels.size != 10) return presets
    fun safeGain(value: Float) = if (value.isFinite()) value.coerceIn(-1f, 1f) else 0f
    val normalized = CustomEqPreset(
        name,
        preset.levels.map(::safeGain),
        safeGain(preset.bass),
        safeGain(preset.treble),
        safeGain(preset.preamp)
    )
    val existingIndex = presets.indexOfFirst { it.name.equals(name, ignoreCase = true) }
    if (existingIndex < 0 && presets.size >= MAX_CUSTOM_EQ_PRESETS) return presets
    return if (existingIndex >= 0) presets.toMutableList().also { it[existingIndex] = normalized }
    else presets + normalized
}
