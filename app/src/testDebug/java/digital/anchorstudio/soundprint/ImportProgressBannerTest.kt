package digital.anchorstudio.soundprint

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "en-rUS")
class ImportProgressBannerTest {
    @get:Rule val compose = createComposeRule()

    private fun progressBar(info: ProgressBarRangeInfo) = compose.onNode(
        SemanticsMatcher.expectValue(SemanticsProperties.ProgressBarRangeInfo, info)
    )

    @Test fun deviceImportShowsRealFileProgressThenChecksSavedLocations() {
        val progress = mutableStateOf(preparingImportProgress())
        compose.setContent { SoundprintImportProgressBanner(progress.value) }
        progressBar(ProgressBarRangeInfo.Indeterminate).assertIsDisplayed()
        compose.runOnIdle {
            progress.value = progress.value.copy(stage = "Importing device music",
                total = 720, visited = 360, imported = 300, updated = 40, skipped = 20)
        }
        compose.onNodeWithText("360 of 720 files · 300 added").assertIsDisplayed()
        compose.onNodeWithText("50%").assertIsDisplayed()
        progressBar(ProgressBarRangeInfo(0.5f, 0f..1f)).assertIsDisplayed()
        compose.runOnIdle {
            progress.value = preparingImportProgress().copy(stage = "Checking saved locations")
        }
        compose.onNodeWithText("Checking saved locations").assertIsDisplayed()
        progressBar(ProgressBarRangeInfo.Indeterminate).assertIsDisplayed()
        compose.runOnIdle { progress.value = progress.value.copy(finished = true, imported = 300) }
        compose.onNodeWithText("300 songs added").assertIsDisplayed()
        progressBar(ProgressBarRangeInfo.Indeterminate).assertDoesNotExist()
    }

    @Test fun artworkCountsCheckedSongsEvenIfNoCoversChanged() {
        val scan = LibraryScanProgress("Custom artwork", 180, 0, 0, 0, total = 720)
        val progress = mutableStateOf(artworkUiProgress(true, scan))
        compose.setContent { SoundprintImportProgressBanner(progress.value) }
        compose.onNodeWithText("Applying custom artwork").assertIsDisplayed()
        compose.onNodeWithText("180 of 720 checked · 0 updated").assertIsDisplayed()
        compose.onNodeWithText("25%").assertIsDisplayed()
        compose.runOnIdle { progress.value = artworkUiProgress(false, scan.copy(visited = 540, updated = 150)) }
        compose.onNodeWithText("Hiding custom artwork").assertIsDisplayed()
        compose.onNodeWithText("540 of 720 checked · 150 updated").assertIsDisplayed()
        progressBar(ProgressBarRangeInfo(0.75f, 0f..1f)).assertIsDisplayed()
    }
}
