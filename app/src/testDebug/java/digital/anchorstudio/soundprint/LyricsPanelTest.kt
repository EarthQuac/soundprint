package digital.anchorstudio.soundprint

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LyricsPanelTest {
    @get:Rule val compose = createComposeRule()

    @Test fun scrollingRetainsSearchUntilSelectionOrTrackChange() {
        val track = mutableStateOf("one")
        val panelVisible = mutableStateOf(true)
        lateinit var state: LyricsSearchState
        var requests = 0
        val rows = LyricsLookupRepository().rankCandidates((1..5).map {
            LyricsLookupCandidate("Result $it", "Artist", "", 100.0, null, "Text $it")
        }, "Result 1", "Artist", "", 100_000L)
        compose.setContent {
            val id = track.value
            val search = rememberLyricsSearch(id, "Song", "Artist")
            state = search
            LazyColumn(Modifier.fillMaxSize().testTag("player")) {
                item { Box(Modifier.fillParentMaxSize().testTag("artwork")) }
                items(5) { Spacer(Modifier.height(200.dp)) }
                item {
                    // Force disposal at the artwork even if LazyColumn keeps off-screen items cached.
                    if (panelVisible.value) SoundprintLyricsPanel(
                        search, id, "Song", "Artist", "", 100_000L, null, false,
                        {}, {}, {}, { _, _, _, _ -> false }
                    )
                }
            }
        }
        val player = compose.onNodeWithTag("player")
        player.performScrollToIndex(6)
        compose.onNode(hasSetTextAction()).performTextReplacement("Result 1")
        fun submit(count: Int) = compose.runOnIdle {
            state.submit(state.query) { requests++; rows.take(count) }
        }
        submit(4)
        compose.onNodeWithText("Top match").assertExists()
        player.performScrollToIndex(0)
        compose.runOnIdle { panelVisible.value = false }
        compose.onNodeWithTag("artwork").assertIsDisplayed()
        compose.onNodeWithText("Top match").assertDoesNotExist()
        compose.runOnIdle { panelVisible.value = true }
        player.performScrollToIndex(6)
        compose.onNode(hasSetTextAction()).assertTextEquals("Result 1")
        compose.onAllNodesWithText("Top match").assertCountEquals(1)
        compose.onAllNodesWithText("Duration · Within 3 seconds", useUnmergedTree = true).assertCountEquals(4)
        compose.onAllNodesWithText("Plain lyrics attached", useUnmergedTree = true).assertCountEquals(4)
        compose.runOnIdle {
            assertEquals(1, requests)
            assertEquals(rows, state.matches)
        }
        compose.onNodeWithText("Result 4").performScrollTo().performClick()
        compose.waitUntil(5000) { state.matches.isEmpty() }
        compose.onNodeWithText("Result 4 · Artist").assertExists()
        compose.onNodeWithText("Change match").performClick()
        submit(2)
        compose.onNodeWithText("Result 2").assertExists()
        compose.runOnIdle { track.value = "two" }
        compose.onNodeWithText("Top match").assertDoesNotExist()
        compose.runOnIdle {
            assertTrue(state.matches.isEmpty())
            assertEquals(2, requests)
        }
    }
}
