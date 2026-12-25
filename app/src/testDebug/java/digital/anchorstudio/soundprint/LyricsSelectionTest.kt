package digital.anchorstudio.soundprint

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import kotlinx.coroutines.Job
import kotlinx.coroutines.ThreadContextElement
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], shadows = [LyricsSelectionTest.DelayedProvider::class])
class LyricsSelectionTest {
    // Expose the active IO job to the blocking fake, so negative assertions wait for
    // the response to finish even when its caller was cancelled during the fetch.
    private class JobProbe : AbstractCoroutineContextElement(Key), ThreadContextElement<Job?> {
        companion object Key : CoroutineContext.Key<JobProbe>
        val current = ThreadLocal<Job?>()
        override fun updateThreadContext(context: CoroutineContext) =
            current.get().also { current.set(context[Job]) }
        override fun restoreThreadContext(context: CoroutineContext, oldState: Job?) = current.set(oldState)
    }

    private val probe = JobProbe()
    @OptIn(ExperimentalTestApi::class)
    @get:Rule val compose = createComposeRule(effectContext = probe)

    // Only replace the blocking provider call. Keep the real click, IO dispatch and save path.
    @Implements(value = LyricsLookupRepository::class, isInAndroidSdk = false)
    class DelayedProvider {
        companion object {
            lateinit var fetch: (LyricsLookupCandidate) -> LyricsLookupResult
        }

        @Implementation
        fun fetchSelectedCandidate(candidate: LyricsLookupCandidate) = fetch(candidate)
    }

    private val track = mutableStateOf("one")
    private val visible = mutableStateOf(true)
    private val disposed = CountDownLatch(1)
    private lateinit var fetchJob: Job
    private val calls = AtomicInteger()
    private lateinit var search: LyricsSearchState
    private val row = LyricsLookupCandidate("Remote", "Artist", "", 100.0, null, null, providerTrackId = "42")

    private fun selectWithProviderBlocked(whileFetching: () -> Unit) {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        DelayedProvider.fetch = { candidate ->
            fetchJob = checkNotNull(probe.current.get())
            calls.incrementAndGet()
            assertEquals(row, candidate)
            started.countDown()
            check(release.await(15, TimeUnit.SECONDS))
            LyricsLookupResult("Provider text", "LRCLIB", false, candidate.title, candidate.artist, "")
        }
        compose.setContent {
            val id = track.value
            val owner = rememberLyricsSearch(id, "Song", "Artist")
            search = owner
            LazyColumn(Modifier.fillMaxSize().testTag("player")) {
                item { Box(Modifier.fillParentMaxSize().testTag("artwork")) }
                item {
                    if (visible.value) {
                        DisposableEffect(Unit) { onDispose { disposed.countDown() } }
                        SoundprintLyricsPanel(
                            owner, id, "Song", "Artist", "", 100_000L, null, false,
                            {}, {}, {}, { _, _, _, _ -> false }
                        )
                    }
                }
            }
        }
        compose.onNodeWithTag("player").performScrollToIndex(1)
        compose.runOnIdle { search.submit(search.query) { listOf(row) } }
        try {
            compose.onNodeWithText(row.title).performScrollTo().performClick()
            compose.waitUntil(5000) { started.count == 0L }
            whileFetching()
        } finally {
            release.countDown()
        }
        compose.waitUntil(5000) { fetchJob.isCompleted }
        compose.waitForIdle()
        assertEquals(1, calls.get())
    }

    @Test fun selectedProviderResultSurvivesPanelDisposal() {
        selectWithProviderBlocked {
            compose.onNodeWithTag("player").performScrollToIndex(0)
            compose.runOnIdle { visible.value = false }
            compose.onNodeWithTag("artwork").assertIsDisplayed()
            compose.runOnIdle { assertEquals(0L, disposed.count) }
        }
        compose.runOnIdle { visible.value = true }
        compose.onNodeWithTag("player").performScrollToIndex(1)
        assertFalse("Panel disposal cancelled selected lyrics retrieval", fetchJob.isCancelled)
        compose.onNodeWithText("Remote · Artist").assertExists()
        compose.onNodeWithText("Provider text").assertExists()
        compose.runOnIdle { assertTrue(search.matches.isEmpty()) }
    }

    @Test fun visiblePanelSavesProviderResult() {
        selectWithProviderBlocked {}
        compose.onNodeWithText("Remote · Artist").assertExists()
        compose.onNodeWithText("Provider text").assertExists()
    }

    @Test fun delayedSelectionCannotReplaceManualLyrics() {
        selectWithProviderBlocked {
            compose.onNodeWithText("Edit").performScrollTo().performClick()
            compose.onNode(hasSetTextAction()).performTextReplacement("Manual text")
            compose.onNodeWithText("Save lyrics").performScrollTo().performClick()
            compose.onNodeWithText("Manual text").assertExists()
        }
        compose.onNodeWithText("Manual text").assertExists()
        compose.onNodeWithText("Provider text").assertDoesNotExist()
    }

    @Test fun delayedSelectionCannotFollowTrackChange() {
        selectWithProviderBlocked {
            compose.runOnIdle { track.value = "two" }
            compose.onNodeWithText("Top match").assertDoesNotExist()
        }
        compose.onNodeWithText("Provider text").assertDoesNotExist()
        compose.onNodeWithText("Find lyrics online").assertExists()
    }
}
