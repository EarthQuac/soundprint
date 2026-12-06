package digital.anchorstudio.soundprint

import android.media.AudioDeviceInfo

/** Classifies physical output routes for Aura's headphone-specific spatial processing. */
internal enum class AuraOutputMode { HEADPHONES, SPEAKER }

internal object AuraOutputRouting {
    fun isHeadphoneOutput(deviceType: Int): Boolean = when (deviceType) {
        AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
        AudioDeviceInfo.TYPE_WIRED_HEADSET,
        AudioDeviceInfo.TYPE_USB_HEADSET,
        AudioDeviceInfo.TYPE_USB_DEVICE,
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
        AudioDeviceInfo.TYPE_BLE_HEADSET -> true
        else -> false
    }

    fun shouldUseFullOrbit(mode: AuraOutputMode, forceOrbitOnSpeakers: Boolean): Boolean =
        mode == AuraOutputMode.HEADPHONES || forceOrbitOnSpeakers
}
