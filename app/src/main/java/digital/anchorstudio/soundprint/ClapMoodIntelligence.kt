package digital.anchorstudio.soundprint

import android.content.Context
import com.google.android.play.core.assetpacks.AssetPackManagerFactory
import com.google.android.play.core.assetpacks.AssetPackStateUpdateListener
import com.google.android.play.core.assetpacks.model.AssetPackStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.resume
import kotlinx.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest

const val CLAP_MODEL_VERSION = "clap2-small-audioxl-s1b-int8-v1"
const val CLAP_PROFILE_VERSION = "clap2-small-audioxl-s1b-moods-32khz-20s-v1"
const val CLAP_MOOD_CONFIDENCE_THRESHOLD = 0.20f
private const val CLAP2_AUDIO_MODEL_SHA256 = "3308aaefa907ad21fd4d2bb8824391ab5467628c0d6407eb816ef3767da1e16c"

enum class SoundprintMood(val id: String, val title: String) {
    WORKOUT("workout", "Workout"),
    CHILL("chill", "Chill"),
    SLEEP("sleep", "Sleep"),
    INSTRUMENTAL("instrumental", "Instrumental"),
    INTENSE("intense", "Intense"),
    CONFIDENT("confident", "Confident"),
    FOCUS("focus", "Focus"),
    SAD("sad", "Sad")
}

data class ClapMoodProfile(
    val trackId: String,
    val sourceSize: Long,
    val sourceModifiedAt: Long,
    val modelVersion: String,
    val analyzedAt: Long,
    val scores: Map<String, Float>
) {
    val primaryMood: SoundprintMood?
        get() = scores.maxByOrNull { it.value }?.key?.let { id -> SoundprintMood.entries.firstOrNull { it.id == id } }
    fun score(mood: SoundprintMood): Float = scores[mood.id] ?: 0f
}

data class ClapModelInstallProgress(
    val currentAsset: String,
    val downloadedBytes: Long,
    val totalBytes: Long,
    val percent: Int
)

data class ClapModelFiles(val audioModel: File)

/** Loads the CLAP2 audio-only model from Soundprint's on-demand Play asset pack. */
class ClapModelManager(context: Context) {
    private val app = context.applicationContext
    private val debugModelFile = File(app.codeCacheDir, "clap/$CLAP_MODEL_VERSION/clap2_audio_int8.onnx")
    private val preferences = app.getSharedPreferences("soundprint_clap_models", Context.MODE_PRIVATE)
    private val assetPackManager by lazy { AssetPackManagerFactory.getInstance(app) }

    fun isInstalled(): Boolean = packFiles() != null || (BuildConfig.DEBUG && debugFiles() != null)

    fun installedFiles(): ClapModelFiles? {
        val files = packFiles() ?: if (BuildConfig.DEBUG) debugFiles() else null
        if (files != null) verifyIfNeeded(files)
        return files
    }

    suspend fun downloadSizeBytes(): Long? = withContext(Dispatchers.IO) {
        suspendCancellableCoroutine { continuation ->
            assetPackManager.getPackStates(listOf(PACK_NAME))
                .addOnSuccessListener { states ->
                    val bytes = states.packStates()[PACK_NAME]?.totalBytesToDownload()?.takeIf { it > 0L }
                    if (continuation.isActive) continuation.resume(bytes)
                }
                .addOnFailureListener { if (continuation.isActive) continuation.resume(null) }
        }
    }

    suspend fun install(onProgress: (ClapModelInstallProgress) -> Unit = {}): ClapModelFiles = withContext(Dispatchers.IO) {
        packFiles()?.also(::verifyIfNeeded)?.let { return@withContext it }
        if (BuildConfig.DEBUG) debugFiles()?.also(::verifyIfNeeded)?.let { return@withContext it }
        if (BuildConfig.DEBUG) installDebugAssets(onProgress) else fetchPlayAssetPack(onProgress).also(::verifyIfNeeded)
    }

    fun removeInstalledModel() {
        if (BuildConfig.DEBUG) debugModelFile.parentFile?.deleteRecursively()
        else runCatching { assetPackManager.removePack(PACK_NAME) }
        preferences.edit().remove("verified_model_version").apply()
    }

    private fun packFiles(): ClapModelFiles? = runCatching {
        val location = assetPackManager.getPackLocation(PACK_NAME) ?: return null
        modelAt(File(location.assetsPath(), MODEL_FILE))
    }.getOrNull()

    private fun debugFiles(): ClapModelFiles? = runCatching {
        if (!BuildConfig.DEBUG || !File(debugModelFile.parentFile, ".verified").isFile) return null
        modelAt(debugModelFile)
    }.getOrNull()

    private fun modelAt(file: File): ClapModelFiles {
        require(file.isFile && file.length() >= MIN_MODEL_BYTES) { "The CLAP2 audio model is not available yet." }
        return ClapModelFiles(file)
    }

    private suspend fun installDebugAssets(onProgress: (ClapModelInstallProgress) -> Unit): ClapModelFiles {
        debugModelFile.parentFile?.mkdirs()
        if (!debugModelFile.isFile || sha256(debugModelFile) != CLAP2_AUDIO_MODEL_SHA256) {
            val temporary = File(debugModelFile.parentFile, debugModelFile.name + ".copy")
            temporary.delete()
            app.assets.open(MODEL_FILE).use { input ->
                FileOutputStream(temporary).use { output ->
                    val buffer = ByteArray(1024 * 1024)
                    var copied = 0L
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        output.write(buffer, 0, count)
                        copied += count
                        onProgress(ClapModelInstallProgress(MODEL_FILE, copied, MIN_MODEL_BYTES, 99))
                    }
                    output.fd.sync()
                }
            }
            check(sha256(temporary) == CLAP2_AUDIO_MODEL_SHA256) { "The bundled CLAP2 model failed its integrity check." }
            check(temporary.renameTo(debugModelFile)) { "Could not prepare the CLAP2 audio model." }
        }
        File(debugModelFile.parentFile, ".verified").writeText(CLAP_MODEL_VERSION)
        onProgress(ClapModelInstallProgress(MODEL_FILE, debugModelFile.length(), debugModelFile.length(), 100))
        return modelAt(debugModelFile)
    }

    private suspend fun fetchPlayAssetPack(onProgress: (ClapModelInstallProgress) -> Unit): ClapModelFiles =
        suspendCancellableCoroutine { continuation ->
            val manager = assetPackManager
            lateinit var listener: AssetPackStateUpdateListener

            fun fail(message: String) {
                manager.unregisterListener(listener)
                if (continuation.isActive) continuation.resumeWithException(IllegalStateException(message))
            }

            fun handle(state: com.google.android.play.core.assetpacks.AssetPackState) {
                if (state.name() != PACK_NAME || !continuation.isActive) return
                val total = state.totalBytesToDownload()
                val downloaded = state.bytesDownloaded()
                val percent = if (total > 0L) ((downloaded * 100L) / total).toInt().coerceIn(0, 100)
                else state.transferProgressPercentage()
                onProgress(ClapModelInstallProgress("CLAP2 audio model", downloaded, total, percent))
                when (state.status()) {
                    AssetPackStatus.COMPLETED -> {
                        val files = runCatching {
                            val location = manager.getPackLocation(PACK_NAME)
                                ?: error("Google Play completed the CLAP2 download but its files are not available.")
                            modelAt(File(location.assetsPath(), MODEL_FILE))
                        }.getOrElse { fail(it.message ?: "The downloaded CLAP2 model could not be opened."); return }
                        manager.unregisterListener(listener)
                        if (continuation.isActive) continuation.resume(files)
                    }
                    AssetPackStatus.FAILED -> fail("Google Play could not download the offline mood model (error ${state.errorCode()}). Check your connection and try again.")
                    AssetPackStatus.CANCELED -> fail("The offline mood model download was cancelled.")
                    AssetPackStatus.WAITING_FOR_WIFI -> fail("Google Play is waiting for Wi-Fi before downloading the offline mood model. Connect to Wi-Fi, then try again.")
                    AssetPackStatus.REQUIRES_USER_CONFIRMATION -> fail("Google Play needs to confirm this installation before it can deliver the offline mood model. Install Soundprint from Google Play, then try again.")
                }
            }

            listener = AssetPackStateUpdateListener(::handle)
            manager.registerListener(listener)
            continuation.invokeOnCancellation { manager.unregisterListener(listener) }
            manager.fetch(listOf(PACK_NAME))
                .addOnSuccessListener { states -> states.packStates()[PACK_NAME]?.let(::handle) }
                .addOnFailureListener { fail(it.message ?: "Google Play could not start the offline mood model download.") }
        }

    private fun verifyIfNeeded(files: ClapModelFiles) {
        if (preferences.getString("verified_model_version", null) != CLAP_MODEL_VERSION) {
            check(sha256(files.audioModel) == CLAP2_AUDIO_MODEL_SHA256) { "The CLAP2 audio model failed its integrity check." }
            preferences.edit().putString("verified_model_version", CLAP_MODEL_VERSION).apply()
        }
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered(1024 * 1024).use { input ->
            val buffer = ByteArray(1024 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }
    }

    private companion object {
        const val PACK_NAME = "clapmodels"
        const val MODEL_FILE = "clap2_audio_int8.onnx"
        const val MIN_MODEL_BYTES = 1L
    }
}
