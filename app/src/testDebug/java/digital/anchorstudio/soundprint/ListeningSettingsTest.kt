package digital.anchorstudio.soundprint

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ListeningSettingsTest {
    @get:Rule val compose = createComposeRule()

    @Test fun pausedChoiceIsDisabledAndRestoresWithoutWritingConsent() {
        val history = mutableStateOf(false)
        val changes = mutableListOf<Boolean>()
        compose.setContent {
            SettingsToggleRow(
                "Learn my listening routines", "Learn when you listen", checked = true,
                enabled = history.value
            ) { changes.add(it) }
        }
        val toggle = compose.onNode(isToggleable())
        compose.onNodeWithText("Learn when you listen").assertExists()
        toggle.assertIsNotEnabled().assertIsOff().performTouchInput { click() }
        compose.runOnIdle {
            assertEquals(0, changes.size)
            history.value = true
        }
        compose.onNodeWithText("Learn when you listen").assertExists()
        toggle.assertIsEnabled().assertIsOn().performClick()
        compose.runOnIdle { assertEquals(listOf(false), changes) }
    }
}
