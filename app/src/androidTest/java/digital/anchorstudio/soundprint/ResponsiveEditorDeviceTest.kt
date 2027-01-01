package digital.anchorstudio.soundprint

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class ResponsiveEditorDeviceTest {
    @get:Rule val compose = createComposeRule()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val track = MusicTrack(
        "layout-test", "file:///layout-test.wav", "Layout test", "Artist", "Album",
        "Artist", "", 60000L, 1, 2026, "audio/wav", 0L, 0L, "",
        SoundprintArtwork.uri(context, "layout-test"), 0L, false, 0, null
    )

    private fun readable(label: String) {
        val node = compose.onNodeWithText(label, useUnmergedTree = true)
        if (hasAnyAncestor(hasScrollAction()).matches(node.fetchSemanticsNode())) {
            node.performScrollTo()
        }
        node.assertIsDisplayed()
        val layouts = mutableListOf<TextLayoutResult>()
        node.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        val result = layouts.single()
        assertFalse("Overflow in $label", result.hasVisualOverflow)
        for (line in 1 until result.lineCount) {
            val offset = result.getLineStart(line)
            assertFalse("Broken word in $label at $offset",
                offset in 1 until label.length && label[offset - 1].isLetterOrDigit() && label[offset].isLetterOrDigit())
        }
        val bounds = node.fetchSemanticsNode().boundsInRoot
        assertTrue("Clipped $label: $bounds vs ${result.size}",
            bounds.width + 2 >= result.size.width && bounds.height + 2 >= result.size.height)
    }

    @Test fun libraryEditor() {
        compose.setContent {
            MaterialTheme {
                SoundprintEditSongInfoPanel(track, onDismiss = {}, onSave = {})
            }
        }
        readable("SoundPrint artwork selected")
        readable("Change")
        readable("Save changes")
        readable("Cancel")
    }

    @Test fun fileEditor() {
        val library = MusicLibraryManager(context)
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalSoundprintProUiAccess provides SoundprintProUiAccess(true, true)) {
                    SoundprintTagEditorScreen(library, onBack = {}, initialTrack = track)
                }
            }
        }
        readable("Artwork to embed")
        readable("SoundPrint cover selected")
        readable("Choose")
        readable("Export WAV copy")
        readable("Save tags")
    }
}
