package digital.anchorstudio.soundprint

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EqualizerCustomPresetsTest {
    @Test
    fun customPresetRoundTripsUnicodeNamesAndTenBands() {
        val original = listOf(CustomEqPreset("  夜 Mix  ", List(10) { (it - 5) / 5f }, bass = 0.2f, treble = -0.3f, preamp = 0.1f))

        val decoded = decodeCustomEqPresets(encodeCustomEqPresets(original))

        assertEquals("夜 Mix", decoded.single().name)
        assertEquals(original.single().levels, decoded.single().levels)
        assertEquals(original.single().bass, decoded.single().bass, 0f)
        assertEquals(original.single().treble, decoded.single().treble, 0f)
        assertEquals(original.single().preamp, decoded.single().preamp, 0f)
    }

    @Test
    fun malformedPresetsAreSkippedAndExtremeGainsAreClamped() {
        val decoded = decodeCustomEqPresets("bad|1,2\nSafe|" + List(10) { "99" }.joinToString(",") + "|0|0|0")

        assertEquals(1, decoded.size)
        assertEquals(List(10) { 1f }, decoded.single().levels)
    }

    @Test
    fun presetNamesAreBoundedAndUpdatesDoNotCreateDuplicates() {
        val first = CustomEqPreset("Room", List(10) { 0f })
        val changed = CustomEqPreset("room", List(10) { 0.5f })

        val updated = upsertCustomEqPreset(listOf(first), changed)

        assertEquals(1, updated.size)
        assertEquals(List(10) { 0.5f }, updated.single().levels)
        assertEquals(MAX_CUSTOM_EQ_PRESET_NAME_LENGTH, normalizeCustomEqPresetName("x".repeat(200)).length)
    }

    @Test
    fun presetLimitDoesNotEvictAnExistingPreset() {
        val full = List(MAX_CUSTOM_EQ_PRESETS) { CustomEqPreset("Preset $it", List(10) { 0f }) }

        val unchanged = upsertCustomEqPreset(full, CustomEqPreset("One too many", List(10) { 0.3f }))

        assertEquals(full, unchanged)
        assertFalse(unchanged.any { it.name == "One too many" })
        assertTrue(encodeCustomEqPresets(unchanged).isNotBlank())
    }
}
