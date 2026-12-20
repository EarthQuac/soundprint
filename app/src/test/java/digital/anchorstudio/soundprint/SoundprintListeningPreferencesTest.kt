package digital.anchorstudio.soundprint

import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SoundprintListeningPreferencesTest {
    private lateinit var context: Context

    @Before fun setUp() {
        context = RuntimeEnvironment.getApplication()
        SoundprintListeningPreferences.preferences(context).edit().clear().commit()
    }

    @Test fun routineSuggestionLeadTimeDefaultsToTenMinutes() {
        assertEquals(10, SoundprintListeningPreferences.routineLeadTimeMinutes(context))
    }

    @Test fun routineSuggestionLeadTimeClampsUnsupportedStoredValues() {
        val preferences = SoundprintListeningPreferences.preferences(context)
        preferences.edit().putInt(SoundprintListeningPreferences.KEY_ROUTINE_LEAD_TIME_MINUTES, 1).commit()
        assertEquals(5, SoundprintListeningPreferences.routineLeadTimeMinutes(context))
        preferences.edit().putInt(SoundprintListeningPreferences.KEY_ROUTINE_LEAD_TIME_MINUTES, 90).commit()
        assertEquals(30, SoundprintListeningPreferences.routineLeadTimeMinutes(context))
    }
}
