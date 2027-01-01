package digital.anchorstudio.soundprint

import android.app.Instrumentation
import android.content.ContentValues
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.WorkInfo
import androidx.work.WorkManager
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Run on the disposable English API 34 emulator with the system DocumentsUI picker. */
@RunWith(AndroidJUnit4::class)
class SongsFolderImportTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext
    private val work = WorkManager.getInstance(app)

    private fun clip(folder: String, index: Int): Uri {
        val uri = requireNotNull(app.contentResolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
            ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, "test-$index.wav")
                put(MediaStore.MediaColumns.RELATIVE_PATH, "Music/$folder/")
                put(MediaStore.MediaColumns.MIME_TYPE, "audio/wav")
            }))
        val size = 16_000 + 2 * index
        val wav = ByteBuffer.allocate(size + 44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray()).putInt(size + 36).put("WAVEfmt ".toByteArray()).putInt(16)
            putShort(1).putShort(1).putInt(8000).putInt(16000).putShort(2).putShort(16)
            put("data".toByteArray()).putInt(size)
        }
        requireNotNull(app.contentResolver.openOutputStream(uri)).use { it.write(wav.array()) }
        return uri
    }

    private fun pickerButton(label: String, folder: String? = null) {
        val deadline = SystemClock.elapsedRealtime() + 15_000L
        val labels = mutableListOf<String>()
        fun collect(node: AccessibilityNodeInfo?, nodes: MutableList<AccessibilityNodeInfo>) {
            if (node == null) return
            node.text?.let { labels.add(it.toString()) }
            nodes.add(node)
            for (index in 0 until node.childCount) collect(node.getChild(index), nodes)
        }
        while (SystemClock.elapsedRealtime() < deadline) {
            val nodes = mutableListOf<AccessibilityNodeInfo>()
            labels.clear()
            collect(instrumentation.uiAutomation.rootInActiveWindow, nodes)
            // Only confirm the fixture directory, never an unrelated picker default.
            if (folder == null || folder in labels || "test-0.wav" in labels) {
                val button = nodes.firstOrNull { it.isEnabled && it.text?.toString().equals(label, true) }
                if (button?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true) return
            }
            SystemClock.sleep(100)
        }
        fail("Missing picker action $label, saw $labels")
    }

    private fun waitForText(label: String) {
        try {
            compose.waitUntil(30_000) {
                compose.onAllNodesWithText(label, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
            }
        } catch (error: AssertionError) {
            val roots = compose.onAllNodes(isRoot(), useUnmergedTree = true)
                .fetchSemanticsNodes().joinToString { it.config.toString() }
            throw AssertionError("Waiting for $label in $roots", error)
        }
    }

    private fun snapshot(id: UUID, paused: Boolean, visited: Int) {
        val command = if (paused) "Resume import" else "Pause import"
        val label = "${visited * 25}% · $visited of 4 songs"
        waitForText(label)
        compose.onNodeWithText(label).assertIsDisplayed()
        compose.onNode(SemanticsMatcher.expectValue(SemanticsProperties.ProgressBarRangeInfo,
            ProgressBarRangeInfo(visited / 4f, 0f..1f))).assertIsDisplayed()
        compose.onNodeWithContentDescription(command).assertIsDisplayed()
        compose.onNodeWithContentDescription("Cancel import").assertIsDisplayed()
        assertEquals(if (paused) ImportCommand.PAUSE else ImportCommand.RUN, MusicImportControl.current(app, id))
        assertEquals(WorkInfo.State.RUNNING, work.getWorkInfoById(id).get()!!.state)
    }

    @Test fun folderProgressFollowsTabsAndRecreation() {
        val prefs = SoundprintImportPreferences.prefs(app)
        prefs.edit().putBoolean("has_seen_launch_landing", true)
            .putBoolean("import_notification_permission_handled", true).commit()
        val folder = "Soundprint-" + UUID.randomUUID().toString().take(8)
        val files = List(4) { clip(folder, it) }
        val document = DocumentsContract.buildDocumentUri(
            "com.android.externalstorage.documents", "primary:Music/$folder")
        // Only set the initial location. DocumentsUI still supplies the URI and read grant.
        val location = object : Instrumentation.ActivityMonitor() {
            override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? {
                if (intent.action == Intent.ACTION_OPEN_DOCUMENT_TREE) {
                    intent.putExtra(DocumentsContract.EXTRA_INITIAL_URI, document)
                }
                return null
            }
        }
        instrumentation.addMonitor(location)
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                compose.waitUntil(20_000) {
                    compose.onAllNodesWithContentDescription("Songs").fetchSemanticsNodes().isNotEmpty()
                }
                compose.mainClock.advanceTimeBy(5_000)
                compose.onNodeWithContentDescription("Songs").assertIsDisplayed().performClick()
                waitForText("Select")
                compose.onNodeWithText("Add music").assertIsDisplayed().performClick()
                // The chooser is a separate Android dialog window. Wait for it to attach.
                waitForText("Scan a music folder")
                listOf("Browse device & Google Drive", "Choose one audio file", "Import from link",
                    "Find all music on device").forEach {
                    compose.onNodeWithText(it, useUnmergedTree = true).assertExists()
                }
                val release = CompletableDeferred<Unit>()
                // Hold the first metadata read so even a fast emulator cannot finish before Pause.
                runBlocking {
                    val held = List(SoundprintLimits.SCAN_WORKERS) {
                        launch(Dispatchers.IO, start = CoroutineStart.UNDISPATCHED) {
                            SoundprintLimits.withScanWorker { release.await() }
                        }
                    }
                    try {
                        compose.onNodeWithText("Scan a music folder").performScrollTo().performClick()
                        pickerButton("Use this folder", folder)
                        pickerButton("Allow")
                        compose.waitUntil(15_000) {
                            instrumentation.uiAutomation.rootInActiveWindow?.packageName == app.packageName
                        }
                        waitForText("0% · 0 of 4 songs")
                        val id = work.getWorkInfosForUniqueWork(SoundprintMusicImportQueue.UNIQUE_WORK).get()
                            .single { it.state == WorkInfo.State.RUNNING }.id
                        snapshot(id, false, 0)
                        compose.onNodeWithContentDescription("Pause import").performClick()
                        release.complete(Unit)
                        held.joinAll()
                        snapshot(id, true, 1)
                        compose.onNodeWithContentDescription("Home").performClick()
                        waitForText("YOUR LIBRARY")
                        snapshot(id, true, 1)
                        compose.onNodeWithContentDescription("Discover").performClick()
                        waitForText("Your library, in a different light")
                        snapshot(id, true, 1)
                        compose.onNodeWithText("Start Scan").assertDoesNotExist()
                        compose.onNodeWithText("ETA:", substring = true).assertDoesNotExist()
                        scenario.recreate()
                        snapshot(id, true, 1)
                        val resources = ClapScanResources(app, "test")
                        val hold = runCatching { resources.checkImportQueue() }.exceptionOrNull()
                        assertEquals(ScanCondition.QUEUED, (hold as? ClapDeferred)?.condition)
                        compose.onNodeWithContentDescription("Resume import").performClick()
                        compose.waitUntil(30_000) { work.getWorkInfoById(id).get()!!.state.isFinished }
                        val result = work.getWorkInfoById(id).get()!!
                        assertEquals(WorkInfo.State.SUCCEEDED, result.state)
                        assertEquals(4, result.outputData.getInt("imported", -1))
                        resources.checkImportQueue()
                        compose.waitUntil(10_000) {
                            compose.onAllNodesWithContentDescription("Cancel import").fetchSemanticsNodes().isEmpty()
                        }
                        // Re-use the persisted grant for a second scan, then cancel just that request.
                        val tree = app.contentResolver.persistedUriPermissions.single {
                            it.isReadPermission && it.uri.lastPathSegment == "primary:Music/$folder"
                        }.uri
                        val stop = CompletableDeferred<Unit>()
                        repeat(SoundprintLimits.SCAN_WORKERS) {
                            launch(Dispatchers.IO, start = CoroutineStart.UNDISPATCHED) {
                                SoundprintLimits.withScanWorker { stop.await() }
                            }
                        }
                        try {
                            SoundprintMusicImportQueue.enqueueFolder(app, tree)
                            val next = work.getWorkInfosForUniqueWork(SoundprintMusicImportQueue.UNIQUE_WORK)
                                .get().single { !it.state.isFinished }.id
                            assertNotEquals(id, next)
                            snapshot(next, false, 0)
                            compose.onNodeWithContentDescription("Cancel import").performClick()
                            assertEquals(ImportCommand.CANCEL, MusicImportControl.current(app, next))
                            stop.complete(Unit)
                            compose.waitUntil(20_000) { work.getWorkInfoById(next).get()!!.state.isFinished }
                            assertTrue(work.getWorkInfoById(next).get()!!.outputData.getBoolean("cancelled", false))
                            compose.waitUntil(10_000) {
                                compose.onAllNodesWithContentDescription("Cancel import").fetchSemanticsNodes().isEmpty()
                            }
                            resources.checkImportQueue()
                        } finally {
                            stop.complete(Unit)
                        }
                    } finally {
                        release.complete(Unit)
                    }
                }
            }
        } finally {
            instrumentation.removeMonitor(location)
            files.forEach { app.contentResolver.delete(it, null, null) }
        }
    }
}
