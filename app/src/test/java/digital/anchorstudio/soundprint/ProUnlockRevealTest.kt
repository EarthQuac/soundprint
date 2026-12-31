package digital.anchorstudio.soundprint

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProUnlockRevealTest {
    @Test fun notificationsNeverTriggerAReveal() {
        for (key in listOf("intelligence-mix", "twinsense_advanced_scan", "other")) {
            assertFalse(shouldRevealProFeature(true, key, openedFromNotification = true))
        }
    }

    @Test fun blenderStaysStillWhenScanResultsAppear() {
        assertFalse(shouldRevealProFeature(true, "discover.vibe_blender", openedFromNotification = false))
    }

    @Test fun ordinaryFeatureVisitsRemainEligibleOnlyForPro() {
        val key = "twinsense_advanced_scan"
        assertFalse(shouldRevealProFeature(false, key, openedFromNotification = false))
        assertTrue(shouldRevealProFeature(true, key, openedFromNotification = false))
    }
}
