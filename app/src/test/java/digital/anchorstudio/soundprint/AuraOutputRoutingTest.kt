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
            AudioDeviceInfo.TYPE_AUX_LINE
        ).forEach { assertFalse(AuraOutputRouting.isHeadphoneOutput(it)) }
    }

    @Test
    fun speakerModeBypassesOrbitUnlessExplicitlyForced() {
        assertFalse(AuraOutputRouting.shouldUseFullOrbit(AuraOutputMode.SPEAKER, false))
        assertTrue(AuraOutputRouting.shouldUseFullOrbit(AuraOutputMode.SPEAKER, true))
        assertTrue(AuraOutputRouting.shouldUseFullOrbit(AuraOutputMode.HEADPHONES, false))
        assertTrue(AuraOutputRouting.shouldUseFullOrbit(AuraOutputMode.HEADPHONES, true))
    }
}
