package digital.anchorstudio.soundprint

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.unit.Velocity
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@UnstableApi
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PlaybackRevisionTest {
    @Test fun lyricsConsumeOnlyVerticalRemaindersAtBothEnds() = runBlocking {
        for (y in listOf(-500f, 500f)) {
            val delta = Offset(12f, y)
            check(LyricsScrollBoundary.onPreScroll(delta, NestedScrollSource.UserInput) == Offset.Zero)
            check(LyricsScrollBoundary.onPostScroll(Offset.Zero, delta, NestedScrollSource.UserInput) == Offset(0f, y))
            check(LyricsScrollBoundary.onPostFling(Velocity.Zero, Velocity(12f, y)) == Velocity(0f, y))
        }
    }

    @Test fun auraCannotResumeAfterAnAccountSwitchOrRevocation() {
        val prefs = RuntimeEnvironment.getApplication().getSharedPreferences("test_aura_owner", 0)
        for ((account, entitled) in listOf("two" to true, "one" to false, null to false)) {
            prefs.edit().putBoolean("aura_mode_active", true).putString("aura_session_account", "one").apply()
            check(prefs.validateAuraSession("one", true))
            check(!prefs.validateAuraSession(account, entitled))
            check(!prefs.validateAuraSession("one", true))
        }
    }

    @Test fun closingAuraClearsSessionButKeepsPresetAndEq() {
        val prefs = RuntimeEnvironment.getApplication().getSharedPreferences("test_aura_session", 0)
        prefs.edit().putBoolean("aura_mode_active", true).putString("aura_session_account", "one")
            .putString("aura_preset", "Custom").putFloat("audio_lab_bass", .5f).apply()
        prefs.endAuraSession()
        check(!prefs.getBoolean("aura_mode_active", true) && !prefs.contains("aura_session_account"))
        check(prefs.getString("aura_preset", null) == "Custom" && prefs.getFloat("audio_lab_bass", 0f) == .5f)
    }

    @Test fun pcmChangesWithEqAndOrbitAndReturnsToExactBypass() {
        val processor = AuraOrbitAudioProcessor(analyzeAudio = false)
        processor.configure(AudioProcessor.AudioFormat(48000, 2, C.ENCODING_PCM_16BIT))
        processor.flush(AudioProcessor.StreamMetadata.DEFAULT)
        val input = ByteBuffer.allocateDirect(4096 * 4).order(ByteOrder.LITTLE_ENDIAN)
        input.putShort(12000).putShort(-3000)
        fun process(): ByteArray {
            input.rewind()
            processor.queueInput(input)
            val output = processor.output
            return ByteArray(output.remaining()).also { output.get(it) }
        }
        val dry = process()
        check(dry.size == input.capacity() && dry.any { it != 0.toByte() })
        val curve = List(10) { .3f }
        processor.setAudioLabEqualizer(shouldApplySoundprintEq(true, false), curve, .1f, .2f, -.1f)
        check(!process().contentEquals(dry))
        processor.setAudioLabEqualizer(shouldApplySoundprintEq(true, true), curve, .1f, .2f, -.1f)
        check(process().contentEquals(dry))
        processor.setOutputMode(headphonesConnected = true, forceOrbitOnSpeakers = false)
        processor.setEnabled(true)
        process()
        check(!process().contentEquals(dry))
        processor.resetForDiscontinuity()
        process()
        check(!process().contentEquals(dry))
        processor.setEnabled(false)
        process()
        check(process().contentEquals(dry))
    }
}
