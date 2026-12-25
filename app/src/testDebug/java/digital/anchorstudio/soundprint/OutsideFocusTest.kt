package digital.anchorstudio.soundprint

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.OutlinedTextField
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class OutsideFocusTest {
    @get:Rule val compose = createComposeRule()

    @Test fun transfersThenClearsFocusWithoutSwallowingSave() {
        var saves = 0
        compose.setContent {
            Column(Modifier.fillMaxSize().clearOutsideInputFocus()) {
                BasicTextField("notes", {}, Modifier.size(180.dp, 48.dp).testTag("notes"))
                OutlinedTextField("title", {}, Modifier.testTag("title"))
                Box(Modifier.size(80.dp).testTag("save").clickable { saves++ })
            }
        }
        val notes = compose.onNodeWithTag("notes")
        val title = compose.onNodeWithTag("title")
        notes.performTouchInput { click() }.assertIsFocused()
        notes.performTouchInput { click() }.assertIsFocused()
        title.performTouchInput { click() }.assertIsFocused()
        notes.assertIsNotFocused().assertTextEquals("notes")
        compose.onNodeWithTag("save").performTouchInput { click() }
        title.assertIsNotFocused().assertTextEquals("title")
        compose.runOnIdle { assertEquals(1, saves) }
    }

    @Test fun settingsReportsFocusAndCommitsOnlyOnSearch() {
        val term = mutableStateOf("")
        var focused = false
        val committed = mutableListOf<String>()
        compose.setContent {
            Column(Modifier.fillMaxSize().clearOutsideInputFocus()) {
                SettingsSearchBox(term.value, { term.value = it }, { focused = it }, { committed.add(term.value) })
            }
        }
        val field = compose.onNode(hasSetTextAction())
        field.performTouchInput { click() }.assertIsFocused()
        field.performTextInput("no matches")
        compose.runOnIdle {
            assertEquals(true, focused)
            assertEquals(emptyList<String>(), committed)
        }
        field.performImeAction()
        compose.runOnIdle { assertEquals(listOf("no matches"), committed) }
    }
}
