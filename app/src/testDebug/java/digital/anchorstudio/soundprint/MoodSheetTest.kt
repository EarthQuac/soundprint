package digital.anchorstudio.soundprint

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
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
class MoodSheetTest {
    @get:Rule val compose = createComposeRule()

    @Test fun assignmentShowsSavedTicksAndCommitsMultipleMoodsOnlyOnSave() {
        var saved: Set<String>? = null
        compose.setContent {
            AssignMoodDialog("Test song", setOf("peaceful"), onDismiss = {}, onSave = { saved = it })
        }
        compose.mainClock.advanceTimeBy(500)
        compose.onNodeWithText("Save").assertIsNotEnabled()
        compose.onNodeWithText("Peaceful").assertIsOn()
        val sad = compose.onNodeWithText("Sad")
        sad.performScrollTo().assertIsOff().performClick().assertIsOn()
        compose.onNodeWithText("Peaceful").assertIsOn()
        compose.runOnIdle { assertEquals(null, saved) }
        sad.performClick().assertIsOff()
        compose.onNodeWithText("Save").assertIsNotEnabled()
        sad.performClick()
        compose.onNodeWithText("Save").performClick()
        compose.runOnIdle { assertEquals(setOf("peaceful", "sad_melancholy"), saved) }
    }

    @Test fun onlyDeliberateOutsideTapOrDownwardSwipeDismisses() {
        var dismissals = 0
        compose.setContent {
            SoundprintTab(
                title = "Studying",
                presentation = SoundprintTabPresentation.BOTTOM_SHEET,
                sheetGestures = true,
                onDismissRequest = { dismissals++ },
                content = { Spacer(Modifier.height(120.dp)) }
            )
        }
        compose.mainClock.advanceTimeBy(500)
        val title = compose.onNodeWithText("Studying")
        title.performTouchInput { click() }
        title.performTouchInput { swipe(center, center + Offset(0f, 24.dp.toPx())) }
        compose.onNode(isDialog()).performTouchInput {
            swipe(Offset(20f, 10f), Offset(180f, 10f))
        }
        compose.runOnIdle { assertEquals(0, dismissals) }
        title.performTouchInput { swipe(center, center + Offset(0f, 96.dp.toPx())) }
        compose.runOnIdle { assertEquals(1, dismissals) }
        compose.onNode(isDialog()).performTouchInput { click(Offset(20f, 10f)) }
        compose.runOnIdle { assertEquals(2, dismissals) }
    }
}
