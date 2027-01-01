package digital.anchorstudio.soundprint

import android.content.Context
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MoodAssignmentsTest {
    private val prefs get() = RuntimeEnvironment.getApplication()
        .getSharedPreferences("test_mood_assignments", Context.MODE_PRIVATE)

    @Test fun failedSongMatchesSadWithoutAnalysisAndUndoRestoresUnmatchedRow() {
        prefs.edit().clear().commit()
        val failed = setOf("track")
        val sad = setOf("sad_melancholy")
        assertTrue(MoodAssignments.replace(prefs, "track", emptySet(), sad))
        val saved = MoodAssignments.read(prefs)
        assertTrue(unassignedSongIds(failed, saved).isEmpty())
        assertEquals("Sad", MoodAssignments.titles(saved.getValue("track")))
        assertEquals(1f, discoverMainMoods.single { it.title == "Sad" }.score(null, saved["track"])!!)
        assertNull(clapMoodMatchScore(null, saved["track"], "instrumental"))
        assertTrue(MoodAssignments.replace(prefs, "track", sad, emptySet()))
        assertEquals(listOf("track"), unassignedSongIds(failed, MoodAssignments.read(prefs)))
    }

    @Test fun multipleMoodsOverrideScanAndUndoPreservesOtherSongsAndLegacyValues() {
        prefs.edit().putString(MoodAssignments.KEY,
            """{"track":"focus","old":"retired","other":["party","party","retired"]}""").commit()
        val original = MoodAssignments.read(prefs)
        assertEquals(mapOf("track" to setOf("focus"), "other" to setOf("party")), original)
        val before = original.getValue("track")
        val chosen = setOf("sad_melancholy", "peaceful", "studying")
        assertTrue(MoodAssignments.replace(prefs, "track", before, chosen))
        val saved = MoodAssignments.read(prefs).getValue("track")
        assertEquals("Sad, Peaceful, Studying", MoodAssignments.titles(saved))
        val profile = ClapMoodProfile("track", 1, 1, CLAP_PROFILE_VERSION, 1, mapOf("party" to .99f))
        assertEquals(chosen, (discoverMainMoods + discoverMoments)
            .filter { it.score(profile, saved) == 1f }.map { it.id }.toSet())
        assertEquals(1f, clapMoodMatchScore(profile, saved, "sad")!!)
        assertNull(clapMoodMatchScore(profile, saved, "party"))
        assertNull(clapMoodMatchScore(profile, saved, "focus"))
        val radio = radioProfile(null, saved)
        assertEquals(chosen, SoundprintMood.entries.filter { radio[it.ordinal] == 1f }.map { it.id }.toSet())
        assertTrue(MoodAssignments.replace(prefs, "new", emptySet(), setOf("hype")))
        assertTrue(MoodAssignments.replace(prefs, "track", chosen, before))
        assertEquals(original + ("new" to setOf("hype")), MoodAssignments.read(prefs))
        assertFalse(MoodAssignments.replace(prefs, "track", chosen, emptySet()))
        assertEquals(before, MoodAssignments.read(prefs)["track"])
        MoodAssignments.clear(prefs)
        assertTrue(MoodAssignments.read(prefs).isEmpty())
    }
}
