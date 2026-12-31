package digital.anchorstudio.soundprint

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.google.android.play.core.appupdate.AppUpdateInfo
import com.google.android.play.core.appupdate.AppUpdateManager
import com.google.android.play.core.appupdate.AppUpdateManagerFactory
import com.google.android.play.core.appupdate.AppUpdateOptions
import com.google.android.play.core.install.model.AppUpdateType
import com.google.android.play.core.install.model.UpdateAvailability

private const val DEFERRED_VERSION = "play_update_deferred_version"
private const val DEFERRED_AT = "play_update_deferred_at"
private const val REMINDER_DELAY = 24 * 60 * 60 * 1000L

internal fun shouldOfferPlayUpdate(
    availableVersion: Int,
    deferredVersion: Int,
    deferredAt: Long,
    now: Long
): Boolean = availableVersion > BuildConfig.VERSION_CODE &&
    (availableVersion != deferredVersion || now - deferredAt !in 0L until REMINDER_DELAY)

@Composable
internal fun SoundprintAppUpdate(
    canPrompt: Boolean,
    manager: AppUpdateManager = rememberPlayUpdateManager()
) {
    val context = LocalContext.current
    val preferences = remember(context) {
        context.getSharedPreferences("soundprint_native_preferences", Context.MODE_PRIVATE)
    }
    var offer by remember(manager) { mutableStateOf<AppUpdateInfo?>(null) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        if (result.resultCode != Activity.RESULT_OK && result.resultCode != Activity.RESULT_CANCELED) {
            SoundprintNotificationCenter.error("Update failed", "Try updating Soundprint in Google Play.")
        }
    }

    fun startUpdate(info: AppUpdateInfo): Boolean = runCatching {
        info.isUpdateTypeAllowed(AppUpdateType.IMMEDIATE) && manager.startUpdateFlowForResult(
            info, launcher, AppUpdateOptions.newBuilder(AppUpdateType.IMMEDIATE).build()
        )
    }.getOrDefault(false)

    // Keep Play queries independent of navigation. A late result from a previous
    // foreground session must never open a dialog or launch an Activity.
    LifecycleResumeEffect(manager) {
        var active = true
        runCatching {
            manager.appUpdateInfo.addOnSuccessListener { info ->
                if (!active) return@addOnSuccessListener
                when (info.updateAvailability()) {
                    UpdateAvailability.DEVELOPER_TRIGGERED_UPDATE_IN_PROGRESS -> startUpdate(info)
                    UpdateAvailability.UPDATE_AVAILABLE -> {
                        val eligible = shouldOfferPlayUpdate(
                            info.availableVersionCode(),
                            preferences.getInt(DEFERRED_VERSION, -1),
                            preferences.getLong(DEFERRED_AT, 0L),
                            System.currentTimeMillis()
                        )
                        if (eligible) offer = info
                    }
                }
            }
        }
        // Missing Play services or a failed/offline query leaves the player usable.
        onPauseOrDispose {
            active = false
            offer = null
        }
    }

    val info = offer ?: return
    if (!canPrompt) return
    fun defer() {
        offer = null
        preferences.edit()
            .putInt(DEFERRED_VERSION, info.availableVersionCode())
            .putLong(DEFERRED_AT, System.currentTimeMillis())
            .apply()
    }
    SoundprintTab(
        title = "A new version of Soundprint is available",
        onDismissRequest = ::defer,
        content = {
            Text(
                "Update to get the latest features, improvements and bug fixes.",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 14.sp,
                lineHeight = 20.sp
            )
        },
        actions = listOf(
            SoundprintTabAction("Later", ::defer),
            SoundprintTabAction("Update now", {
                // AppUpdateInfo is single-use. Avoid re-prompting on return from Play.
                if (offer === info) {
                    defer()
                    if (!startUpdate(info)) openPlayListing(context)
                }
            }, SoundprintTabActionStyle.PRIMARY)
        )
    )
}

@Composable
private fun rememberPlayUpdateManager(): AppUpdateManager {
    val app = LocalContext.current.applicationContext
    return remember(app) { AppUpdateManagerFactory.create(app) }
}

private fun openPlayListing(context: Context) {
    val listing = Uri.parse("https://play.google.com/store/apps/details?id=${context.packageName}")
    runCatching {
        context.startActivity(Intent(Intent.ACTION_VIEW, listing).setPackage("com.android.vending"))
    }.recoverCatching {
        context.startActivity(Intent(Intent.ACTION_VIEW, listing))
    }.onFailure {
        SoundprintNotificationCenter.error("Couldn’t open Google Play", "Search for Soundprint in the Play Store.")
    }
}
