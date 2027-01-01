package digital.anchorstudio.soundprint

import android.Manifest
import android.app.Activity
import android.app.RecoverableSecurityException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Process
import android.provider.MediaStore
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.RequiresApi
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private class WriteConsent {
    var pending: CompletableDeferred<Boolean>? = null

    suspend fun ask(launch: () -> Unit): Boolean {
        check(pending == null)
        val result = CompletableDeferred<Boolean>()
        pending = result
        return try {
            launch()
            result.await()
        } finally {
            pending = null
        }
    }
}

@Composable
internal fun rememberBatchWriteAccess(): suspend (List<MusicTrack>) -> Boolean {
    val context = LocalContext.current
    val consent = remember { WriteConsent() }
    val media = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) {
        consent.pending?.complete(it.resultCode == Activity.RESULT_OK)
    }
    val legacy = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        consent.pending?.complete(it)
    }
    return request@{ tracks ->
        val uris = tracks.map { Uri.parse(it.uri) }.distinct().filter { it.authority == MediaStore.AUTHORITY }
        if (uris.isEmpty()) return@request true // Document providers use their own URI grants.
        when {
            Build.VERSION.SDK_INT >= 30 -> {
                // Obtain every grant before changing any file, even for very large selections.
                val needed = withContext(Dispatchers.IO) {
                    uris.filter {
                        context.checkUriPermission(it, Process.myPid(), Process.myUid(),
                            Intent.FLAG_GRANT_WRITE_URI_PERMISSION) != PackageManager.PERMISSION_GRANTED
                    }
                }
                needed.chunked(2000).all { group ->
                    val intent = MediaStore.createWriteRequest(context.contentResolver, group)
                    consent.ask { media.launch(IntentSenderRequest.Builder(intent.intentSender).build()) }
                }
            }
            Build.VERSION.SDK_INT == 29 -> uris.all { uri ->
                val request = withContext(Dispatchers.IO) { androidTenConsent(context, uri) }
                request == null || consent.ask { media.launch(request) }
            }
            else -> context.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) ==
                PackageManager.PERMISSION_GRANTED || consent.ask { legacy.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE) }
        }
    }
}

// Android 10 offers per-item consent. Probe without truncating or writing the file.
@RequiresApi(29)
private fun androidTenConsent(context: Context, uri: Uri): IntentSenderRequest? = try {
    requireNotNull(context.contentResolver.openFileDescriptor(uri, "rw")).close()
    null
} catch (error: RecoverableSecurityException) {
    IntentSenderRequest.Builder(error.userAction.actionIntent.intentSender).build()
}
