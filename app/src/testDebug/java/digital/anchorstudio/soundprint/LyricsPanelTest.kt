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

    @Test fun weakFirstResultNeedsBothConflictsToLoseBadge() {
        fun eligible(title: String, seconds: Double) = LyricsLookupRepository().rankCandidates(
            listOf(LyricsLookupCandidate(title, "Artist", "", seconds, null, "Text")),
            "Original", "Artist", "", 291_000L
        ).single().canShowTopMatch()
        assertFalse(eligible("Unrelated", 212.0))
        assertTrue(eligible("Original", 212.0))
        assertTrue(eligible("Unrelated", 291.0))
        assertTrue(eligible("Unrelated", 0.0))
    }

    @Test fun replacementCanBeCancelledAndOriginalRestoredAfterRemount() {
        val prefs = org.robolectric.RuntimeEnvironment.getApplication()
            .getSharedPreferences("soundprint_now_playing", 0)
        val text = (1..5).joinToString("\n") { "[00:0$it.00]Line $it" }
        val anchors = (1..5).joinToString(",", "[", "]") {
            """{"lyric":${it * 1000},"audio":${it * 1000 + 100}}"""
        }
        prefs.edit().clear().putString("lyrics:test", text)
            .putString("lyrics-source:test", "Original provider")
            .putString("lyrics-match-title:test", "Original")
            .putString("lyrics-match-artist:test", "Artist")
            .putString("lyrics-match-album:test", "Album")
            .putString("lyrics-anchors:test", anchors)
            .putFloat("lyrics-offset:test", 0.5f).commit()
        val visible = mutableStateOf(true)
        lateinit var search: LyricsSearchState
        compose.setContent {
            if (visible.value) {
                val owner = rememberLyricsSearch("test", "Original", "Artist")
                search = owner
                LazyColumn {
                    item {
                        SoundprintLyricsPanel(owner, "test", "Original", "Artist", "Album", 100_000L,
                            null, false, {}, {}, {}, { _, _, _, _ -> false })
                    }
                }
            }
        }
        fun choose() {
            compose.onNodeWithText("Change match").performScrollTo().performClick()
            compose.runOnIdle {
                search.submit("Alternative") {
                    listOf(LyricsLookupCandidate("Alternative", "Artist", "", 100.0, "[00:09.00]New", null))
                }
            }
            compose.onNodeWithText("Alternative").performScrollTo().performClick()
            compose.waitUntil(5000) {
                compose.onAllNodesWithText("Replace saved lyrics?").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithText("5 sync points and", substring = true).assertExists()
        }
        choose()
        compose.onNodeWithText("Cancel").performClick()
        compose.onNodeWithText("Original · Artist").assertExists()
        assertEquals(anchors, prefs.getString("lyrics-anchors:test", null))
        choose()
        compose.onNodeWithText("Replace").performClick()
        compose.onNodeWithText("Alternative · Artist").assertExists()
        assertEquals("[]", prefs.getString("lyrics-anchors:test", null))
        assertEquals(0f, prefs.getFloat("lyrics-offset:test", -1f), 0f)
        compose.runOnIdle { visible.value = false }
        compose.waitForIdle()
        compose.runOnIdle { visible.value = true }
        compose.onNodeWithText("Previous lyrics").performScrollTo().performClick()
        compose.onNodeWithText("Original provider", substring = true).performClick()
        compose.onNodeWithText("Original · Artist").assertExists()
        assertEquals(text, prefs.getString("lyrics:test", null))
        assertEquals("Album", prefs.getString("lyrics-match-album:test", null))
        assertEquals(anchors, prefs.getString("lyrics-anchors:test", null))
        assertEquals(0.5f, prefs.getFloat("lyrics-offset:test", 0f), 0f)
    }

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
