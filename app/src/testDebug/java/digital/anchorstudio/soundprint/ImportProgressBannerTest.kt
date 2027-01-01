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

    @Test fun emptyDiscoverUsesAddMusicBeforeOfferingAnEstimateOrScan() {
        val app = org.robolectric.RuntimeEnvironment.getApplication()
        val scanner = ClapLibraryScanner(app, MusicLibraryManager.getInstance(app), notifyOnScanResults = false)
        val state = mutableStateOf(ClapLibraryScanState())
        var opened = false
        try {
            compose.setContent {
                ClapScanProgress(scanner, state.value, discover = true, onAddMusic = { opened = true })
            }
            compose.onNodeWithText("Scan device").assertDoesNotExist()
            compose.onNodeWithText("When charging").assertDoesNotExist()
            compose.onNodeWithText("ETA:", substring = true).assertDoesNotExist()
            compose.onNodeWithText("Add music").performClick()
            compose.runOnIdle {
                check(opened && !scanner.state.value.running)
                state.value = ClapLibraryScanState(total = 12, pending = 12,
                    preview = ScanPreview(12, ScanEstimate(60_000, 0.1), ScanCondition.NORMAL))
            }
            compose.onNodeWithText("ETA:", substring = true).assertIsDisplayed()
            compose.onNodeWithText("Start Scan").assertIsDisplayed()
        } finally {
            scanner.close()
        }
    }

    @Test fun folderDiscoveryThenImportUsesTheSameProgressBar() {
        val progress = mutableStateOf(preparingImportProgress().copy(stage = "Scanning folders",
            workId = java.util.UUID.randomUUID()))
        compose.setContent { SoundprintImportProgressBanner(progress.value) }
        compose.onNodeWithText("Finding your music").assertIsDisplayed()
        progressBar(ProgressBarRangeInfo.Indeterminate).assertIsDisplayed()
        compose.runOnIdle {
            progress.value = progress.value.copy(stage = "Importing tracks", visited = 3, total = 12)
        }
        compose.onNodeWithText("25% · 3 of 12 songs").assertIsDisplayed()
        progressBar(ProgressBarRangeInfo(0.25f, 0f..1f)).assertIsDisplayed()
        compose.onNodeWithContentDescription("Pause import").assertIsDisplayed()
        compose.onNodeWithContentDescription("Cancel import").assertIsDisplayed()
    }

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

    @Test fun iconOnlyControlsReflectTheActiveRequestAndDisappearWhenFinished() {
        val id = java.util.UUID.randomUUID()
        val context = org.robolectric.RuntimeEnvironment.getApplication()
        val progress = mutableStateOf(preparingImportProgress().copy(workId = id))
        compose.setContent { SoundprintImportProgressBanner(progress.value) }
        compose.onNodeWithText("Pause").assertDoesNotExist()
        compose.onNodeWithContentDescription("Pause import").performClick()
        compose.onNodeWithContentDescription("Resume import").assertIsDisplayed().performClick()
        compose.onNodeWithContentDescription("Pause import").assertIsDisplayed()
        compose.onNodeWithContentDescription("Cancel import").performClick()
        compose.onNodeWithText("Cancelling import…").assertIsDisplayed()
        compose.runOnIdle { progress.value = progress.value.copy(finished = true) }
        compose.onNodeWithContentDescription("Cancel import").assertDoesNotExist()
        compose.onNodeWithContentDescription("Pause import").assertDoesNotExist()
        MusicImportControl.clear(context, id)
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
