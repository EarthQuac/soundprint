package digital.anchorstudio.soundprint

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.media3.common.Player
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PlayerRecreationDeviceTest {
    @get:org.junit.Rule val age = ScanDeviceTestAge()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    private fun await(description: String, detail: () -> String = { "" }, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 30_000L
        while (!condition()) {
            if (SystemClock.elapsedRealtime() >= deadline) fail("Timed out waiting for $description ${detail()}")
            SystemClock.sleep(100)
        }
    }

    private fun hasHeader(node: AccessibilityNodeInfo?): Boolean {
        if (node == null) return false
        if (node.isVisibleToUser && node.text?.toString() == "NOW PLAYING") return true
        return (0 until node.childCount).any { hasHeader(node.getChild(it)) }
    }

    private fun awaitPlayerScreen() = await("Now Playing header") {
        hasHeader(instrumentation.uiAutomation.rootInActiveWindow)
    }

    // Run in a fresh instrumentation process so the first Activity is a real cold entry.
    @Test fun coldOnlySplashAndLiveSessionAcrossPlayingAndPausedRecreation() {
        val context = instrumentation.targetContext
        val prefs = context.getSharedPreferences("soundprint_native_preferences", Context.MODE_PRIVATE)
        val previous = prefs.getBoolean("has_seen_launch_landing", false)
        prefs.edit().putBoolean("has_seen_launch_landing", true).commit()
        val file = File.createTempFile("player-recreation", ".wav", context.cacheDir)
        val bytes = 120 * 16000
        file.writeBytes(ByteBuffer.allocate(44 + bytes).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray()).putInt(36 + bytes).put("WAVEfmt ".toByteArray()).putInt(16)
            putShort(1).putShort(1).putInt(8000).putInt(16000).putShort(2).putShort(16)
            put("data".toByteArray()).putInt(bytes)
        }.array())
        val track = MusicTrack(
            id = file.name, uri = Uri.fromFile(file).toString(), title = "Recreation test",
            artist = "Test", album = "", albumArtist = "", genre = "", durationMs = 120_000L,
            trackNumber = 1, year = 0, mimeType = "audio/wav", sizeBytes = file.length(),
            modifiedAt = 0L, folder = "", artworkUri = null, addedAt = 0L,
            isFavorite = false, playCount = 0, lastPlayedAt = null
        )
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                lateinit var current: MainActivity
                lateinit var session: SoundprintPlayerViewModel
                scenario.onActivity {
                    assertTrue("First launch should show the animation", it.isColdLaunch)
                    current = it
                    session = it.playerSession
                    session.connection.playTracks(listOf(track), replaceQueue = true)
                }
                // Wait for a different resumed instance, not an idle rendering loop.
                fun recreatePlayer(check: (MainActivity) -> Unit) {
                    val previousActivity = current
                    instrumentation.runOnMainSync { previousActivity.recreate() }
                    await("replacement MainActivity to resume") {
                        instrumentation.runOnMainSync {
                            ActivityLifecycleMonitorRegistry.getInstance()
                                .getActivitiesInStage(Stage.RESUMED)
                                .filterIsInstance<MainActivity>()
                                .singleOrNull { it !== previousActivity }
                                ?.let { current = it }
                        }
                        current !== previousActivity
                    }
                    val assertion = java.util.concurrent.FutureTask<Unit> { check(current) }
                    instrumentation.runOnMainSync(assertion)
                    assertion.get()
                }
                // ActivityScenario.onActivity waits for an idle UI on every call. The
                // animated player can keep rendering throughout the polling window.
                var state = "waiting for controller"
                fun waitForPlayer(description: String, check: (Player) -> Boolean) = await(description, { state }) {
                    var matched = false
                    instrumentation.runOnMainSync {
                        val controller = session.connection.controller
                        state = controller?.run {
                            "id=${currentMediaItem?.mediaId} position=$currentPosition state=$playbackState " +
                                "ready=$playWhenReady suppressed=$playbackSuppressionReason error=${playerError?.errorCodeName}"
                        } ?: "controller unavailable"
                        matched = controller != null && controller.currentMediaItem?.mediaId == track.id &&
                            check(controller)
                    }
                    matched
                }
                waitForPlayer("playing") { it.isPlaying && it.currentPosition > 1_000L }
                awaitPlayerScreen()
                instrumentation.runOnMainSync { session.connection.seekTo(25_000L) }
                waitForPlayer("seek and advance") { it.isPlaying && it.currentPosition >= 25_300L }
                var before = 0L
                instrumentation.runOnMainSync { before = session.connection.controller!!.currentPosition }
                recreatePlayer {
                    assertFalse("Splash replayed while playing", it.isColdLaunch)
                    assertSame(session, it.playerSession)
                    assertTrue(it.playerSession.nowPlayingOpen.value)
                    assertTrue("Position rewound", session.connection.controller!!.currentPosition >= before - 250L)
                }
                awaitPlayerScreen()
                waitForPlayer("same song advancing after recreation") {
                    it.isPlaying && it.currentPosition > before
                }
                instrumentation.runOnMainSync { session.connection.controller!!.pause() }
                waitForPlayer("pause") { !it.playWhenReady && !it.isPlaying }
                SystemClock.sleep(500)
                instrumentation.runOnMainSync { before = session.connection.controller!!.currentPosition }
                recreatePlayer {
                    assertFalse("Splash replayed while paused", it.isColdLaunch)
                    assertSame(session, it.playerSession)
                    assertTrue(it.playerSession.nowPlayingOpen.value)
                }
                awaitPlayerScreen()
                waitForPlayer("paused at the same position") {
                    !it.playWhenReady && abs(it.currentPosition - before) <= 250L
                }
                instrumentation.runOnMainSync {
                    session.connection.clearQueue()
                    current.finish()
                }
            }
            ActivityScenario.launch(MainActivity::class.java).use { warm ->
                warm.onActivity { assertFalse("Splash replayed on warm re-entry", it.isColdLaunch) }
            }
        } finally {
            prefs.edit().putBoolean("has_seen_launch_landing", previous).commit()
            file.delete()
        }
    }
}
