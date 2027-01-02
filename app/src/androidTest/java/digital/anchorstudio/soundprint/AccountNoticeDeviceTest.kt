package digital.anchorstudio.soundprint

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class AccountNoticeDeviceTest {
    @get:Rule val compose = createComposeRule()

    private fun readable(text: String) {
        val node = compose.onNodeWithText(text, useUnmergedTree = true).assertIsDisplayed()
        val layouts = mutableListOf<TextLayoutResult>()
        node.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        val layout = layouts.single()
        val bounds = node.fetchSemanticsNode().boundsInRoot
        assertEquals(text, text.length, layout.getLineEnd(layout.lineCount - 1))
        assertTrue("Clipped $text at $bounds", bounds.width + 2 >= layout.size.width &&
            bounds.height + 2 >= layout.size.height)
        for (line in 0 until layout.lineCount) {
            assertFalse(text, layout.isLineEllipsized(line))
            assertTrue(text, layout.getLineLeft(line) >= -1f &&
                layout.getLineRight(line) <= layout.size.width + 1f &&
                layout.getLineBottom(line) <= layout.size.height + 1f)
        }
    }

    @Test fun messagesFitAndReplaceEachOther() {
        val config = mutableStateOf(320 to 1f)
        compose.setContent {
            MaterialTheme {
                BoxWithConstraints {
                    val (width, scale) = config.value
                    val density = minOf(LocalDensity.current.density, constraints.maxWidth.toFloat() / width)
                    CompositionLocalProvider(LocalDensity provides Density(density, scale)) {
                        Box(Modifier.width(width.dp)) { SoundprintNotificationHost() }
                    }
                }
            }
        }
        val today = LocalDate.of(2027, 1, 1)
        val notices = listOf(
            GateStep.Policies.backNotice() to "Read and accept both policies to continue.",
            birthdayRoute(today.minusYears(13), today).birthdayNotice() to "Guardian approval required.",
            birthdayRoute(today.minusYears(12), today).birthdayNotice() to "Accounts aren't available for your age yet.",
            GateStep.Guardian.backNotice() to "Guardian approval required.",
            AccountNotice.Pending to "Guardian approval pending."
        )
        assertNull(birthdayRoute(today.minusYears(18), today).birthdayNotice())
        assertNull(GateStep.Welcome.backNotice())
        assertEquals(AccountNotice.Guardian, GateStep.Waiting.backNotice())
        for (size in listOf(320 to 1f, 360 to 1.3f, 400 to 1.5f, 320 to 2f)) {
            compose.runOnIdle { config.value = size }
            for ((notice, text) in notices) {
                compose.runOnIdle { SoundprintNotificationCenter.accountFeedback(notice) }
                compose.waitForIdle()
                readable(text)
            }
        }
        compose.runOnIdle { SoundprintNotificationCenter.accountFeedback(null) }
        compose.waitForIdle()
        compose.onNodeWithText("Guardian approval pending.").assertDoesNotExist()
    }

    @Test fun localPlaybackIsSilent() {
        var local = false
        compose.setContent {
            MaterialTheme {
                Box {
                    AccountAgeGate("tester@example.com", cancel = { fail() }, local = { local = true }) { fail() }
                    SoundprintNotificationHost()
                }
            }
        }
        compose.onNodeWithText("Play without an account").performScrollTo().performClick()
        compose.waitForIdle()
        assertTrue(local)
        compose.onNodeWithContentDescription("Dismiss notification").assertDoesNotExist()
    }

    @Test fun titleAndDetailStayTogetherPastFourSeconds() {
        compose.setContent {
            MaterialTheme {
                Box(Modifier.width(320.dp)) { SoundprintNotificationHost() }
            }
        }
        val title = "Checking account choices"
        val detail = "Waiting for your connection"
        try {
            compose.runOnIdle { SoundprintNotificationCenter.loading(title, detail) }
            compose.waitForIdle()
            readable(title)
            readable(detail)
            compose.mainClock.advanceTimeBy(5_000)
            readable(title)
            readable(detail)
        } finally {
            compose.runOnIdle { SoundprintNotificationCenter.dismiss() }
        }
    }
}
