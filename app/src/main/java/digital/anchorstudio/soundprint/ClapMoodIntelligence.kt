package digital.anchorstudio.soundprint

import android.content.Context
import com.google.android.play.core.assetpacks.AssetPackManagerFactory
import com.google.android.play.core.assetpacks.AssetPackState
import com.google.android.play.core.assetpacks.AssetPackStateUpdateListener
import com.google.android.play.core.assetpacks.model.AssetPackStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest

const val CLAP_MODEL_VERSION = "clap2-small-audioxl-s1b-int8-dynamic30-v3"
const val CLAP_PROFILE_VERSION = "clap2-small-audioxl-s1b-17-curated-moods-moments-32khz-center20-v8"
const val CLAP_MOOD_CONFIDENCE_THRESHOLD = 0.20f
private const val CLAP2_AUDIO_MODEL_SHA256 = BuildConfig.CLAP_MODEL_SHA256

enum class SoundprintMood(val id: String, val title: String, val category: String) {
    WORK_OUT("work_out", "Working out", "Moment"),
    FEEL_GOOD("feel_good", "Feel good", "Main Mood"),
    ENERGIZE("energize", "Energize", "Main Mood"),
    ROMANTIC("romantic", "Romantic", "Main Mood"),
    FOCUS("focus", "Focus", "Main Mood"),
    SLEEP("sleep", "Sleep", "Main Mood"),
    PEACEFUL("peaceful", "Peaceful", "Main Mood"),
    SAD_MELANCHOLY("sad_melancholy", "Sad", "Main Mood"),
    PARTY("party", "Party", "Main Mood"),
    HYPE("hype", "Hype", "Main Mood"),
    MORNING_RUN("morning_run", "Running in the morning", "Moment"),
    AFTER_WORK("after_work", "Unwinding after work", "Moment"),
    RAINY_NIGHT_DRIVE("rainy_night_drive", "Driving on a rainy night", "Moment"),
    NIGHT_WALKING("night_walking", "Walking at night", "Moment"),
    ROAD_TRIP("road_trip", "On the road", "Moment"),
    STUDYING("studying", "Studying", "Moment"),
    WINDING_DOWN("winding_down", "Winding down", "Moment")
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
    /** Stored profile values are (cosine + 1) / 2; return the original cosine for thresholding. */
    fun similarity(mood: SoundprintMood): Float? = scores[mood.id]?.let { ((it * 2f) - 1f).takeIf(Float::isFinite) }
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

    internal suspend fun downloadState(): AssetPackState? = kotlinx.coroutines.withTimeoutOrNull(8_000L) {
        suspendCancellableCoroutine { continuation ->
            assetPackManager.getPackStates(listOf(PACK_NAME))
                .addOnSuccessListener { states ->
                    if (continuation.isActive) continuation.resumeWith(Result.success(states.packStates()[PACK_NAME]))
                }
                .addOnFailureListener { if (continuation.isActive) continuation.resumeWith(Result.success(null)) }
        }
    }

    internal fun inProgress(state: AssetPackState?): Boolean = when (state?.status()) {
        AssetPackStatus.PENDING, AssetPackStatus.DOWNLOADING, AssetPackStatus.TRANSFERRING,
        AssetPackStatus.WAITING_FOR_WIFI -> true
        else -> false
    }

    suspend fun install(onProgress: (ClapModelInstallProgress) -> Unit = {}): ClapModelFiles = withContext(Dispatchers.IO) {
        val packed = packFiles()
        if (packed != null && runCatching { verifyIfNeeded(packed) }.isSuccess) {
            return@withContext packed
        }
        if (BuildConfig.DEBUG) {
            val cached = debugFiles()
            if (cached != null && runCatching { verifyIfNeeded(cached) }.isSuccess) {
                return@withContext cached
            }
            // A stale .verified marker or a partially corrupted copy must not strand debug builds.
            return@withContext installDebugAssets(onProgress).also(::verifyIfNeeded)
        }
        if (packed != null) {
            error("The installed CLAP2 Play Asset Pack failed its SHA-256 check. Remove and reinstall the model pack.")
        }
        val files = kotlinx.coroutines.withTimeoutOrNull(30 * 60_000L) {
            fetchPlayAssetPack(onProgress)
        } ?: error("The offline model download timed out. Retry to resume.")
        files.also(::verifyIfNeeded)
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
            val backup = File(debugModelFile.parentFile, debugModelFile.name + ".previous")
            backup.delete()
            if (debugModelFile.exists()) {
                check(debugModelFile.renameTo(backup)) { "Could not safely stage the previous CLAP2 model." }
            }
            if (!temporary.renameTo(debugModelFile)) {
                if (backup.exists()) backup.renameTo(debugModelFile)
                error("Could not prepare the CLAP2 audio model.")
            }
            backup.delete()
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
                if (continuation.isActive) continuation.resumeWith(Result.failure(IllegalStateException(message)))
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
                        if (continuation.isActive) continuation.resumeWith(Result.success(files))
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
            // Observe an existing Play transfer after process recreation. Register first so
            // completion between the state query and the response cannot be missed.
            manager.getPackStates(listOf(PACK_NAME))
                .addOnSuccessListener { states ->
                    if (!continuation.isActive) return@addOnSuccessListener
                    val current = states.packStates()[PACK_NAME]
                    if (current != null && (inProgress(current) || current.status() == AssetPackStatus.COMPLETED)) {
                        handle(current)
                    } else {
                        manager.fetch(listOf(PACK_NAME))
                            .addOnSuccessListener { result ->
                                val started = result.packStates()[PACK_NAME]
                                if (started != null) handle(started) else fail("Google Play returned no model status. Retry.")
                            }
                            .addOnFailureListener { fail(it.message ?: "Google Play could not start the offline mood model download.") }
                    }
                }
                .addOnFailureListener { fail("Could not check the model in Google Play. Check your connection and retry.") }
        }

    private fun verifyIfNeeded(files: ClapModelFiles) {
        // Verify the actual bytes whenever a model is opened. A persisted "verified" flag
        // must never allow a replaced or damaged on-disk model to bypass the checksum.
        check(sha256(files.audioModel) == CLAP2_AUDIO_MODEL_SHA256) {
            "The CLAP2 audio model failed its integrity check."
        }
        preferences.edit().putString("verified_model_version", CLAP_MODEL_VERSION).apply()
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
