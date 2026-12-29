package digital.anchorstudio.soundprint

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@UnstableApi
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AuraOrbitAudioProcessorTest {
    private fun processor(rate: Int, channels: Int = 2, headphones: Boolean = true) =
        AuraOrbitAudioProcessor(analyzeAudio = false).apply {
            setOrbitDurationSeconds(10)
            setOutputMode(headphones, forceOrbitOnSpeakers = false)
            setEnabled(true)
            configure(AudioProcessor.AudioFormat(rate, channels, C.ENCODING_PCM_16BIT))
            flush(AudioProcessor.StreamMetadata.DEFAULT)
        }

    private fun AuraOrbitAudioProcessor.render(samples: ShortArray): ShortArray {
        val input = ByteBuffer.allocateDirect(samples.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        input.asShortBuffer().put(samples)
        queueInput(input)
        assertEquals(0, input.remaining())
        val pcm = output.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        return ShortArray(pcm.remaining()).also { pcm.get(it) }
    }

    @Test fun monoTravelsRightThenLeftWithAnAudibleDelayedFarEarAndReturnsToFront() {
        for (rate in listOf(44_100, 48_000)) {
            val lap = rate * 10
            val input = ShortArray(lap + rate / 100)
            for (quarter in 1..4) input[lap * quarter / 4] = 16000
            val out = processor(rate, channels = 1).render(input)
            assertEquals(input.size * 2, out.size)
            fun peak(at: Int, ear: Int): Int =
                (0 until rate / 500).maxBy { abs(out[(at + it) * 2 + ear].toInt()) }
            for (quarter in listOf(1, 3)) {
                val at = lap * quarter / 4
                val near = if (quarter == 1) 1 else 0
                val far = 1 - near
                val nearPeak = peak(at, near)
                val farPeak = peak(at, far)
                val delayMs = (farPeak - nearPeak) * 1000f / rate
                assertTrue("far ear delay at quarter $quarter was $delayMs ms", delayMs in 0.45f..0.85f)
                val nearLevel = abs(out[(at + nearPeak) * 2 + near].toInt())
                val farLevel = abs(out[(at + farPeak) * 2 + far].toInt())
                assertTrue("one ear went silent or dominance reversed", farLevel in 600 until nearLevel)
            }
            for (at in listOf(lap / 2, lap)) {
                val frame = at + peak(at, 0)
                assertTrue(out[frame * 2] > 0)
                assertEquals(out[frame * 2].toDouble(), out[frame * 2 + 1].toDouble(), 12.0)
            }
        }
    }

    @Test fun oppositePolarityStereoDetailSurvivesTheEntireOrbit() {
        val rate = 16_000
        val out = processor(rate).render(ShortArray(20 * rate) { i ->
            val value = if (i / 2 % 16 < 8) 8000 else -8000
            (if (i % 2 == 0) value else -value).toShort()
        })
        for (start in out.indices step rate / 5) {
            val end = start + rate / 5
            assertTrue("stereo vanished at sample $start", (start until end).any { abs(out[it].toInt()) > 1000 })
        }
    }

    @Test fun bassStaysSteadyWhileHighFrequenciesMoveIntoShadowAndBehind() {
        val rate = 44_100
        fun levels(hz: Int): List<Double> {
            val out = processor(rate, channels = 1).render(ShortArray(10 * rate + rate / 20) {
                (12000 * sin(2 * PI * hz * it / rate)).roundToInt().toShort()
            })
            // Left and right RMS at the front, back and right side respectively.
            return listOf(rate * 10, rate * 5, rate * 5 / 2).flatMap { start ->
                (0..1).map { ear ->
                    val count = rate / 20
                    val energy = (start until start + count).sumOf {
                        val x = out[2 * it + ear].toDouble()
                        x * x
                    }
                    sqrt(energy / count)
                }
            }
        }
        val bass = levels(60)
        val treble = levels(11_000)
        assertTrue("bass energy $bass", bass.min() > bass.max() * .75 && bass.min() > 4800)
        assertTrue("front/rear $treble", treble[0] > treble[2] * 1.25)
        assertTrue("head shadow $treble", treble[5] > treble[4] * 2.5 && treble[4] > 250)
    }

    @Test fun routeChangesAndFlushLeaveNoDelayedAudioAndRespectSpeakerBypass() {
        val p = processor(48_000, headphones = false)
        val dry = ShortArray(8192) { (it * 7919).toShort() }
        assertArrayEquals(dry, p.render(dry))
        p.setOutputMode(headphonesConnected = false, forceOrbitOnSpeakers = true)
        assertTrue(!p.render(dry).contentEquals(dry))
        p.flush(AudioProcessor.StreamMetadata.DEFAULT)
        assertArrayEquals(ShortArray(8192), p.render(ShortArray(8192)))
        p.setOutputMode(headphonesConnected = false, forceOrbitOnSpeakers = false)
        p.render(dry)
        assertArrayEquals(dry, p.render(dry))
    }

    @Test fun pendingFormatCannotRetuneThePlayingTrackOrLeakHistoryAfterFlush() {
        val current = processor(48_000)
        val reference = processor(48_000)
        val input = ShortArray(8192) { (it * 3571).toShort() }
        current.render(input)
        reference.render(input)
        current.configure(AudioProcessor.AudioFormat(8_000, 1, C.ENCODING_PCM_16BIT))
        assertArrayEquals(reference.render(input), current.render(input))
        current.flush(AudioProcessor.StreamMetadata.DEFAULT)
        assertArrayEquals(processor(8_000, channels = 1).render(input), current.render(input))
        current.reset()
        current.configure(AudioProcessor.AudioFormat(96_000, 2, C.ENCODING_PCM_16BIT))
        current.flush(AudioProcessor.StreamMetadata.DEFAULT)
        assertArrayEquals(processor(96_000).render(input), current.render(input))
    }

    @Test fun boostedTransientPeaksStayBelowThePcmRailsAfterFadeIn() {
        val p = processor(48_000)
        p.setAudioLabEqualizer(true, List(10) { .55f }, .1f, .25f, -.1f)
        val input = ShortArray(48_000) { (it * 7919).toShort() }
        val out = p.render(input)
        val peak = (4800 until out.size).maxOf { abs(out[it].toInt()) }
        assertTrue("peak $peak", peak in 30000 until 32767)
    }

    @Test fun spatialOutputIsIndependentOfPcmBufferBoundaries() {
        val input = ShortArray(96_000) { (it * 3571).toShort() }
        val expected = processor(48_000).render(input)
        val p = processor(48_000)
        val actual = ShortArray(input.size)
        for (offset in input.indices step 514) {
            p.render(input.copyOfRange(offset, minOf(offset + 514, input.size))).copyInto(actual, offset)
        }
        assertArrayEquals(expected, actual)
    }

    @Test fun visualAnalysisDoesNotModifyOriginalStereoOrLeakAfterDisable() {
        val p = AuraOrbitAudioProcessor(analyzeAudio = true).apply {
            setEnabled(false)
            configure(AudioProcessor.AudioFormat(48_000, 2, C.ENCODING_PCM_16BIT))
            flush(AudioProcessor.StreamMetadata.DEFAULT)
        }
        val input = ShortArray(24000) { i ->
            (10500 * sin(2 * PI * (i / 2) * 8500 / 48000) + i % 2 * 87).roundToInt().toShort()
        }
        assertArrayEquals(input, p.render(input))
        assertTrue(p.readAnalysisSnapshot().treble > .25f)
        p.setAnalysisEnabled(false)
        assertArrayEquals(input, p.render(input))
        assertEquals(AuraAnalysisSnapshot(), p.readAnalysisSnapshot())
    }
}
