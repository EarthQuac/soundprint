package digital.anchorstudio.soundprint

import android.media.AudioDeviceInfo
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AuraOutputRoutingTest {
    @Test
    fun wiredUsbAndBluetoothHeadsetsAreHeadphoneOutputs() {
        listOf(
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
            AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_USB_HEADSET,
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
            AudioDeviceInfo.TYPE_BLE_HEADSET
        ).forEach { assertTrue(AuraOutputRouting.isHeadphoneOutput(it)) }
    }

    @Test
    fun builtInAndNonHeadphoneOutputsAreNotHeadphones() {
        listOf(
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
            AudioDeviceInfo.TYPE_HDMI,
            AudioDeviceInfo.TYPE_AUX_LINE,
            AudioDeviceInfo.TYPE_USB_DEVICE
        ).forEach { assertFalse(AuraOutputRouting.isHeadphoneOutput(it)) }
    }

    @Test
    fun virtualizerIsRestrictedToHeadphoneOutput() {
        assertFalse(shouldEnableAuraVirtualizer(headphonesConnected = false, spatialAudioEnabled = true))
        assertFalse(shouldEnableAuraVirtualizer(headphonesConnected = true, spatialAudioEnabled = false))
        assertTrue(shouldEnableAuraVirtualizer(headphonesConnected = true, spatialAudioEnabled = true))
    }

    @Test
    fun auraReverbPresetLevelsStayWithinAndroidEnvironmentalReverbRange() {
        listOf("Off", "Pulse", "Dreamspace", "Slowed + Reverb", "Custom").forEach { preset ->
            val level = auraReverbLevelForPreset(preset).toInt()
            assertTrue("reverb level must stay within Android's -9000..2000 mB range", level in -9_000..2_000)
        }
    }

    @Test
    fun speakerModeBypassesOrbitUnlessExplicitlyForced() {
        assertFalse(AuraOutputRouting.shouldUseFullOrbit(AuraOutputMode.SPEAKER, false))
        assertTrue(AuraOutputRouting.shouldUseFullOrbit(AuraOutputMode.SPEAKER, true))
        assertTrue(AuraOutputRouting.shouldUseFullOrbit(AuraOutputMode.HEADPHONES, false))
        assertTrue(AuraOutputRouting.shouldUseFullOrbit(AuraOutputMode.HEADPHONES, true))
    }

    @Test
    fun routeSwitchAlwaysFadesOutAndResetsBeforeFadingBackIn() {
        var mix = 1f
        repeat(10) {
            mix = nextAuraOrbitMix(mix, requestedMix = 1f, resetPending = true, step = 0.2f)
            assertTrue("must fade toward bypass before reset", mix < 1f)
        }
        assertTrue(shouldCompleteAuraDspReset(resetPending = true, currentMix = 0f))
        val resumed = nextAuraOrbitMix(0f, requestedMix = 1f, resetPending = false, step = 0.2f)
        assertTrue(resumed > 0f)
        assertTrue(resumed < 1f)
    }

    @Test
    fun rapidRouteChangeStillCompletesFadeOutBeforeRestartingOrbit() {
        var mix = 1f
        // A second route change back to headphones must not cancel a pending reset.
        mix = nextAuraOrbitMix(mix, requestedMix = 1f, resetPending = true, step = 0.25f)
        assertTrue(mix < 1f)
        repeat(4) {
            mix = nextAuraOrbitMix(mix, requestedMix = 1f, resetPending = true, step = 0.25f)
        }
        assertTrue(shouldCompleteAuraDspReset(resetPending = true, currentMix = mix))
        val restarted = nextAuraOrbitMix(0f, requestedMix = 1f, resetPending = false, step = 0.25f)
        assertTrue(restarted > 0f)
        assertTrue(restarted < 1f)
    }

    @Test
    fun routeSwitchCanFinishWhenAlreadyAtBypass() {
        assertTrue(shouldCompleteAuraDspReset(resetPending = true, currentMix = 0f))
        assertFalse(shouldCompleteAuraDspReset(resetPending = false, currentMix = 0f))
    }

    @Test
    fun resetArrivingDuringFadeCompletionIsNotAcknowledgedEarly() {
        val generationObservedAtBufferStart = 4
        val generationAfterConcurrentRequest = 5
        val handledAfterReset = generationObservedAtBufferStart

        assertTrue(
            hasUnprocessedAuraDspReset(
                generationAfterConcurrentRequest,
                handledAfterReset
            )
        )
        assertFalse(
            hasUnprocessedAuraDspReset(
                generationObservedAtBufferStart,
                handledAfterReset
            )
        )
    }

    @Test
    fun rampNeverOvershootsOrProducesNegativeMix() {
        assertTrue(nextAuraOrbitMix(0.9f, 1f, false, 0.2f) <= 1f)
        assertTrue(nextAuraOrbitMix(0.1f, 0f, false, 0.2f) >= 0f)
    }
}
