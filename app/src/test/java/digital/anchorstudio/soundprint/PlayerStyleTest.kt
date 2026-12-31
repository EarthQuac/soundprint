package digital.anchorstudio.soundprint

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerStyleTest {
    @Test fun onlySignatureAndMinimalAreFree() {
        assertEquals(setOf(PlayerStyle.SIGNATURE, PlayerStyle.MINIMAL),
            PlayerStyle.entries.map { PlayerStyle.resolve(it.name, false) }.toSet())
        for (style in PlayerStyle.entries) {
            assertEquals(style, PlayerStyle.resolve(style.name, true))
            if (style.premium) assertEquals(PlayerStyle.SIGNATURE, PlayerStyle.resolve(style.name, false))
        }
        assertEquals(PlayerStyle.SIGNATURE, PlayerStyle.resolve(null, true))
        assertEquals(PlayerStyle.SIGNATURE, PlayerStyle.resolve("unknown", true))
    }

    @Test fun windingConservesTapeAreaAndClampsSeeks() {
        fun area(progress: Float): Float {
            val r = reelRadius(progress)
            return r * r
        }
        assertEquals(reelRadius(0f), reelRadius(-1f), 0f)
        assertEquals(reelRadius(1f), reelRadius(2f), 0f)
        for (i in 1..100) {
            val progress = i / 100f
            assertTrue(reelRadius(progress) > reelRadius(progress - .01f))
            assertEquals(area(0f) + area(1f), area(progress) + area(1f - progress), .000001f)
        }
    }

    @Test fun waveformTracksActualAudioAcrossWindows() {
        val pcm = floatArrayOf(0f, 0f, 0f, .5f, -.5f, .5f, 1f, -1f)
        val streamed = PlayerEnvelope(8, 3)
        streamed.append(pcm.copyOfRange(0, 4))
        streamed.append(pcm.copyOfRange(4, 8))
        val levels = streamed.levels()
        assertEquals(PlayerEnvelope(8, 3).apply { append(pcm) }.levels(), levels)
        assertEquals(.08f, levels.first(), .0001f)
        assertEquals(.49f, levels[1], .0001f)
        assertEquals(.90f, levels.last(), .0001f)
    }

    @Test fun silentAndShortWaveformsAreFiniteAndBounded() {
        val envelope = PlayerEnvelope(2)
        envelope.append(floatArrayOf(Float.NaN, 0f, 1f))
        assertEquals(List(72) { .08f }, envelope.levels())
    }
}
