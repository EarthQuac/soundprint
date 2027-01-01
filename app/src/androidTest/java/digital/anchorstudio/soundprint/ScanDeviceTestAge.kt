package digital.anchorstudio.soundprint

import android.content.Context
import android.content.ContextWrapper
import androidx.test.core.app.ApplicationProvider
import org.junit.rules.ExternalResource

/** Instrumentation starts below onboarding. Use a separate fixture preference file. */
class ScanDeviceTestAge : ExternalResource() {
    private val app = ApplicationProvider.getApplicationContext<Context>()
    private val fixture = object : ContextWrapper(app) {
        override fun getSharedPreferences(name: String?, mode: Int) =
            app.getSharedPreferences("scan_test_age", Context.MODE_PRIVATE)
    }

    override fun before() = OnlineAccess.select(fixture, "18+")

    override fun after() {
        OnlineAccess.restore(app)
        app.deleteSharedPreferences("scan_test_age")
    }
}
