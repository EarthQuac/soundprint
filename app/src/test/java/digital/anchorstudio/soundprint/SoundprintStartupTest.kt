package digital.anchorstudio.soundprint

import android.Manifest
import android.app.Activity
import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SoundprintStartupTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val permission = Manifest.permission.POST_NOTIFICATIONS

    @Before fun reset() {
        app.getSharedPreferences("soundprint_native_preferences", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @Test fun freshInstallReopenLastSongRemovalAndRestoreUseOnlyActiveTracks() {
        assertEquals(HomeLibraryState.LOADING, HomeLibraryState.fromCount(null))
        MusicLibraryDatabase(app).use { db ->
            assertEquals(HomeLibraryState.EMPTY, HomeLibraryState.fromCount(db.count()))
            val song = MusicTrack("song", "content://music/1", "Title", "Artist", "Album", "", "",
                60000, 1, 2025, "audio/mpeg", 1234, 0, "", null, 0, false, 0, null)
            db.upsert(song.copy(id = "unavailable", uri = "content://music/2", isAvailable = false))
            assertEquals(HomeLibraryState.EMPTY, HomeLibraryState.fromCount(db.count()))
            db.upsert(song)
            assertEquals(HomeLibraryState.POPULATED, HomeLibraryState.fromCount(db.count()))
        }
        MusicLibraryDatabase(app).use { reopened ->
            assertEquals(HomeLibraryState.POPULATED, HomeLibraryState.fromCount(reopened.count()))
            reopened.moveToTrash("song")
            assertEquals(HomeLibraryState.EMPTY, HomeLibraryState.fromCount(reopened.count()))
            reopened.restoreFromTrash("song")
            assertEquals(HomeLibraryState.POPULATED, HomeLibraryState.fromCount(reopened.count()))
        }
    }

    @Test fun deniedOrDismissedNotificationPromptIsNotRepeatedOnSecondImportOrRecreation() {
        shadowOf(app).denyPermissions(permission)
        val activity = Robolectric.buildActivity(Activity::class.java).setup()
        val requests = mutableListOf<String>()
        repeat(2) {
            SoundprintNotificationCenter.requestOnFirstImport(activity.get()) { requests.add(it) }
        }
        activity.recreate()
        SoundprintNotificationCenter.requestOnFirstImport(activity.get()) { requests.add(it) }
        assertEquals(listOf(permission), requests)
    }

    @Test fun existingGrantAndLaterRevocationDoNotProduceAnImportPrompt() {
        shadowOf(app).grantPermissions(permission)
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        SoundprintNotificationCenter.requestOnFirstImport(activity) { error("Already granted") }
        shadowOf(app).denyPermissions(permission)
        SoundprintNotificationCenter.requestOnFirstImport(activity) { error("Already handled") }
    }

    @Test @Config(sdk = [32]) fun olderAndroidNeedsNoRequest() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        SoundprintNotificationCenter.requestOnFirstImport(activity) { error("No runtime notification permission") }
    }
}
