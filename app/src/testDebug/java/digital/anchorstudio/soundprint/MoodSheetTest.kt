package digital.anchorstudio.soundprint

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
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
        val saves = mutableListOf<Set<String>>()
        compose.setContent {
            AssignMoodDialog("Test song", setOf("peaceful"), onDismiss = {}, onSave = { saves.add(it) })
        }
        compose.mainClock.advanceTimeBy(500)
        compose.onNodeWithText("Save").assertIsNotEnabled()
        compose.onNodeWithText("Peaceful").assertIsOn()
        val sad = compose.onNodeWithText("Sad")
        // Exercise the checkbox action independently of touch coordinates in the scrollable dialog.
        // The touch test below covers row hit targets and the Save button.
        sad.performScrollTo().assertIsOff()
        sad.performSemanticsAction(SemanticsActions.OnClick)
        sad.assertIsOn()
        compose.onNodeWithText("Peaceful").assertIsOn()
        compose.runOnIdle { assertEquals(0, saves.size) }
        sad.performSemanticsAction(SemanticsActions.OnClick)
        sad.assertIsOff()
        compose.onNodeWithText("Save").assertIsNotEnabled()
        sad.performSemanticsAction(SemanticsActions.OnClick)
        sad.assertIsOn()
        compose.onNodeWithText("Peaceful").assertIsOn()
        val save = compose.onNodeWithText("Save").assertIsDisplayed().assertIsEnabled()
        compose.runOnIdle { assertEquals(0, saves.size) }
        save.performSemanticsAction(SemanticsActions.OnClick)
        compose.runOnIdle { assertEquals(listOf(setOf("peaceful", "sad_melancholy")), saves) }
    }

    @Test
    @Config(sdk = [35], qualifiers = "w360dp-h800dp")
    fun tappingSaveAssignsSadToAnUnmatchedSong() {
        val saves = mutableListOf<Set<String>>()
        val open = mutableStateOf(true)
        compose.setContent {
            if (open.value) {
                AssignMoodDialog("Unmatched song", saves.lastOrNull().orEmpty(), onDismiss = {}, onSave = {
                    saves.add(it)
                    open.value = false
                })
            }
        }
        compose.mainClock.advanceTimeBy(500)
        val sad = compose.onNodeWithText("Sad").performScrollTo().assertIsOff()
        sad.performTouchInput { click() }
        sad.assertIsOn()
        compose.mainClock.advanceTimeBy(250)
        compose.onNodeWithText("Save").assertIsDisplayed().assertIsEnabled().performTouchInput { click() }
        compose.runOnIdle {
            assertEquals(listOf(setOf("sad_melancholy")), saves)
            open.value = true
        }
        compose.mainClock.advanceTimeBy(500)
        sad.performScrollTo().assertIsOn()
        val peaceful = compose.onNodeWithText("Peaceful").performScrollTo().assertIsOff()
        peaceful.performTouchInput { click() }
        peaceful.assertIsOn()
        sad.assertIsOn()
        compose.runOnIdle { assertEquals(1, saves.size) }
        compose.mainClock.advanceTimeBy(250)
        compose.onNodeWithText("Save").assertIsEnabled().performTouchInput { click() }
        compose.runOnIdle {
            assertEquals(listOf(setOf("sad_melancholy"), setOf("sad_melancholy", "peaceful")), saves)
            open.value = true
        }
        compose.mainClock.advanceTimeBy(500)
        sad.assertIsOn()
        peaceful.assertIsOn()
        compose.onNodeWithText("Save").assertIsNotEnabled()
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
