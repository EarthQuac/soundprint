package digital.anchorstudio.soundprint

import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SettingsSearchHistoryTest {
    @Test fun committedQueriesAreLocalOrderedAndBounded() {
        fun reopen() = SettingsSearchHistory(RuntimeEnvironment.getApplication())
        val history = reopen()
        history.clear()
        for (term in listOf("theme", "   ", "Crossfade", "lock screen", "no hits", " crossFADE ")) {
            history.commit(term)
        }
        val expected = listOf("crossFADE", "no hits", "lock screen")
        assertEquals(expected, reopen().recent())
        assertEquals(expected, history.commit(""))
        history.clear()
        assertEquals(emptyList<String>(), reopen().recent())
    }
}
