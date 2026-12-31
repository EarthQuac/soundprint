package digital.anchorstudio.soundprint

import android.os.Looper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@LooperMode(LooperMode.Mode.PAUSED)
class DiscoverFeedbackTest {
    private val main get() = shadowOf(Looper.getMainLooper())
    private val visible get() = SoundprintToast.message.value

    @Test fun rapidEmptyResultsShowOnlyTheLatestMoodWithoutAdvancingTime() {
        val taps = listOf("Energize", "Romantic", "Peaceful", "Party", "Sleep",
            "Focus", "Sad", "Energize", "Sleep", "Party")
        taps.forEach { mood ->
            SoundprintNotificationCenter.moodFeedback("No matches yet", "No scanned songs currently match $mood.")
            main.idle()
            assertEquals("No scanned songs currently match $mood.", visible?.description)
        }
        SoundprintNotificationCenter.dismiss()
        main.idle()
        assertNull(visible)
    }

    @Test fun replacingFeedbackRestartsTimeoutAndDoesNotReplayPreviousResults() {
        SoundprintNotificationCenter.moodFeedback("3 songs match Focus")
        main.idleFor(4, TimeUnit.SECONDS)
        SoundprintNotificationCenter.moodFeedback("Couldn't play this mood", "Try again", error = true)
        main.idle()
        assertEquals(SoundprintToastKind.ERROR, visible?.kind)
        SoundprintNotificationCenter.moodFeedback("No matches yet", "No scanned songs currently match Party.")
        main.idleFor(1, TimeUnit.SECONDS)
        assertEquals("No scanned songs currently match Party.", visible?.description)
        main.idleFor(4, TimeUnit.SECONDS)
        assertNull(visible)
    }

    @Test fun aFullQueueKeepsUndoAndOrdinaryMessagesInOrder() {
        var undone = false
        SoundprintNotificationCenter.successWithAction("Playlist saved", "Undo") { undone = true }
        repeat(3) { SoundprintNotificationCenter.info("Result $it") }
        SoundprintNotificationCenter.moodFeedback("Focus")
        SoundprintNotificationCenter.moodFeedback("Party")
        main.idle()
        assertEquals("Party", visible?.title)
        SoundprintNotificationCenter.clearMoodFeedback()
        main.idle()
        assertEquals("Undo", visible?.actionLabel)
        visible?.onAction?.invoke()
        assertTrue(undone)
        repeat(3) {
            SoundprintNotificationCenter.dismiss()
            main.idle()
            assertEquals("Result $it", visible?.title)
        }
        SoundprintNotificationCenter.dismiss()
        main.idle()
        assertNull(visible)
    }

    @Test fun aLoadingResultStillReplacesItsOwnProgress() {
        SoundprintNotificationCenter.loading("Updating songs")
        SoundprintNotificationCenter.moodFeedback("Party")
        main.idle()
        assertEquals("Party", visible?.title)
        SoundprintNotificationCenter.success("Songs updated")
        SoundprintNotificationCenter.clearMoodFeedback()
        main.idle()
        assertEquals("Songs updated", visible?.title)
        SoundprintNotificationCenter.dismiss()
        main.idle()
        assertNull(visible)
    }
}
