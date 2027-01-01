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
        // Compare the actual line edges with the text node. Paragraph width may
        // include unused layout space. Allow one physical pixel for rounding.
        val bounds = node.fetchSemanticsNode().boundsInRoot
        val info = "$label: node=$bounds size=${result.size} paragraph=${result.multiParagraph.width}x${result.multiParagraph.height}"
        assertEquals(info, label.length, result.getLineEnd(result.lineCount - 1))
        for (line in 0 until result.lineCount) {
            val left = result.getLineLeft(line)
            val right = result.getLineRight(line)
            val bottom = result.getLineBottom(line)
            assertFalse("Ellipsis in $info", result.isLineEllipsized(line))
            assertTrue("Line $line edges $left..$right bottom=$bottom in $info",
                left >= -1f && right <= result.size.width + 1f && bottom <= result.size.height + 1f)
        }
        for (line in 1 until result.lineCount) {
            val offset = result.getLineStart(line)
            assertFalse("Broken word in $label at $offset",
                offset in 1 until label.length && label[offset - 1].isLetterOrDigit() && label[offset].isLetterOrDigit())
        }
        assertTrue("Clipped $info",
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
