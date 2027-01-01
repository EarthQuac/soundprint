package digital.anchorstudio.soundprint

import android.app.Application

class SoundprintApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        // Observe power even before a scan is requested. Never reuse a timestamp from
        // another process lifetime, when a disconnect could have gone unnoticed.
        scanPowerFlow(this)
    }
}
