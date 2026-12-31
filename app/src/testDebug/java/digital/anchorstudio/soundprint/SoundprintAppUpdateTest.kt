package digital.anchorstudio.soundprint

import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.google.android.play.core.appupdate.testing.FakeAppUpdateManager
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SoundprintAppUpdateTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val next = BuildConfig.VERSION_CODE + 1

    @Test fun noOfferWhenPlayHasNoUpdate() {
        val play = FakeAppUpdateManager(compose.activity)
        play.setUpdateNotAvailable()
        compose.setContent { SoundprintAppUpdate(true, play) }
        compose.onNodeWithText("Update now").assertDoesNotExist()
    }

    @Test fun waitsForHomeAndOnlyStartsPlayAfterUpdateNow() {
        val play = FakeAppUpdateManager(compose.activity)
        play.setUpdateAvailable(next)
        val ready = mutableStateOf(false)
        compose.setContent { SoundprintAppUpdate(ready.value, play) }
        compose.onNodeWithText("Update now").assertDoesNotExist()
        compose.runOnIdle { ready.value = true }
        compose.onNodeWithText("Later").assertExists()
        compose.runOnIdle { assertFalse(play.isImmediateFlowVisible()) }
        compose.onNodeWithText("Update now").performClick()
        compose.runOnIdle { assertTrue(play.isImmediateFlowVisible()) }
        compose.onNodeWithText("Update now").assertDoesNotExist()
    }

    @Test fun laterSurvivesFreshChecksButAllowsANewerBuild() {
        fun update(version: Int) = FakeAppUpdateManager(compose.activity).apply { setUpdateAvailable(version) }
        val play = mutableStateOf(update(next))
        compose.setContent { SoundprintAppUpdate(true, play.value) }
        compose.onNodeWithText("Later").performClick()
        compose.runOnIdle {
            assertFalse(play.value.isImmediateFlowVisible())
            play.value = update(next)
        }
        compose.onNodeWithText("Update now").assertDoesNotExist()
        compose.runOnIdle { play.value = update(next + 1) }
        compose.onNodeWithText("Update now").assertExists()
    }

    @Test fun reminderExpiresAfterOneDayAndNeverOffersAnInstalledBuild() {
        val now = 100_000_000L
        assertFalse(shouldOfferPlayUpdate(next, next, now - 86_399_999L, now))
        assertTrue(shouldOfferPlayUpdate(next, next, now - 86_400_000L, now))
        assertTrue(shouldOfferPlayUpdate(next, next, now + 1L, now))
        assertFalse(shouldOfferPlayUpdate(BuildConfig.VERSION_CODE, -1, 0L, now))
    }
}
