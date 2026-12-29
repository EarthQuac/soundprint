package digital.anchorstudio.soundprint

data class AuraPreset(val name: String, val orbitSeconds: Int, val beatSync: Boolean, val reverbLevel: Short, val bassBoost: Short, val playbackSpeed: Float)

internal object AuraPresets {
    val all: List<AuraPreset> = listOf(
        AuraPreset("Off", 15, false, (-9000).toShort(), 0.toShort(), 1f),
        AuraPreset("Pulse", 12, true, (-4500).toShort(), 850.toShort(), 1f),
        AuraPreset("Dreamspace", 19, false, 2000.toShort(), 0.toShort(), 1f),
        AuraPreset("Slowed + Reverb", 18, false, 2000.toShort(), 0.toShort(), 0.85f),
        AuraPreset("Custom", 15, false, (-9000).toShort(), 0.toShort(), 1f)
    )
    // Historical identifiers remain the storage and DSP contract.
    fun label(name: String): String = when (name) {
        "Off" -> "Original"
        "Pulse" -> "Deep Bass"
        "Dreamspace" -> "Ethereal"
        else -> name
    }
    fun find(name: String): AuraPreset = all.firstOrNull { it.name == name } ?: all.last()
    fun playbackSpeed(name: String, auraEnabled: Boolean = true): Float =
        if (auraEnabled) find(name).playbackSpeed else 1f
}
