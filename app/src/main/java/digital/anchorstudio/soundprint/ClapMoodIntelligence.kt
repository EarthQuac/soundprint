package digital.anchorstudio.soundprint

import android.content.Context
import com.google.android.play.core.assetpacks.AssetPackManagerFactory
import com.google.android.play.core.assetpacks.AssetPackStateUpdateListener
import com.google.android.play.core.assetpacks.model.AssetPackStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest

const val CLAP_MODEL_VERSION = "clap2-small-audioxl-s1b-int8-dynamic30-v2"
const val CLAP_PROFILE_VERSION = "clap2-small-audioxl-s1b-36-vibes-all-labels-32khz-center20-v3"
const val CLAP_MOOD_CONFIDENCE_THRESHOLD = 0.20f
private const val CLAP2_AUDIO_MODEL_SHA256 = BuildConfig.CLAP_MODEL_SHA256

enum class SoundprintMood(val id: String, val title: String, val category: String) {
    RAINY_NIGHT_DRIVE("rainy_night_drive", "Rainy Night Drive", "Late Night"),
    V_3_AM_OVERTHINKING("3_am_overthinking", "3 AM Overthinking", "Late Night"),
    MIDNIGHT_CITY_NEON("midnight_city_neon", "Midnight City Neon", "Late Night"),
    AFTERHOURS_LOUNGE("afterhours_lounge", "Afterhours Lounge", "Late Night"),
    HIGHWAY_CRUISE("highway_cruise", "Highway Cruise", "Late Night"),
    WINDOWS_DOWN_SUNSET("windows_down_sunset", "Windows Down Sunset", "Late Night"),
    MAIN_CHARACTER_WALK("main_character_walk", "Main Character Walk", "Main Character"),
    VILLAIN_ARC("villain_arc", "Villain Arc", "Main Character"),
    GYM_BEAST_MODE("gym_beast_mode", "Gym Beast Mode", "Main Character"),
    PRE_GAME_HYPE("pre_game_hype", "Pre-Game Hype", "Main Character"),
    UNSTOPPABLE("unstoppable", "Unstoppable", "Main Character"),
    BOSS_MODE("boss_mode", "Boss Mode", "Main Character"),
    SUNDAY_MORNING_COFFEE("sunday_morning_coffee", "Sunday Morning Coffee", "Chill"),
    GOLDEN_HOUR("golden_hour", "Golden Hour", "Chill"),
    CLOUD_NINE("cloud_nine", "Cloud Nine", "Chill"),
    LO_FI_CHILL("lo_fi_chill", "Lo-Fi Chill", "Chill"),
    COZY_RAINY_WINDOW("cozy_rainy_window", "Cozy Rainy Window", "Chill"),
    BEACH_AND_POOLSIDE("beach_and_poolside", "Beach & Poolside", "Chill"),
    DEEP_FOCUS("deep_focus", "Deep Focus", "Focus"),
    CODE_AND_GRIND("code_and_grind", "Code & Grind", "Focus"),
    PURE_INSTRUMENTAL("pure_instrumental", "Pure Instrumental", "Focus"),
    CLASSICAL_AND_PIANO("classical_and_piano", "Classical & Piano", "Focus"),
    AMBIENT_DRIFT("ambient_drift", "Ambient Drift", "Focus"),
    SLEEP_AND_WIND_DOWN("sleep_and_wind_down", "Sleep & Wind Down", "Focus"),
    HEARTBREAK_BALLAD("heartbreak_ballad", "Heartbreak Ballad", "Feels"),
    NOSTALGIC_THROWBACK("nostalgic_throwback", "Nostalgic Throwback", "Feels"),
    SAD_AND_RAINY("sad_and_rainy", "Sad & Rainy", "Feels"),
    EUPHORIC_RUSH("euphoric_rush", "Euphoric Rush", "Feels"),
    BITTERSWEET("bittersweet", "Bittersweet", "Feels"),
    DARK_AND_BROODY("dark_and_broody", "Dark & Broody", "Feels"),
    LATE_NIGHT_RANDB("late_night_randb", "Late Night R&B", "Groove"),
    AFRO_AND_AMAPIANO_GROOVE("afro_and_amapiano_groove", "Afro & Amapiano Groove", "Groove"),
    CLUB_AND_FESTIVAL("club_and_festival", "Club & Festival", "Groove"),
    FEEL_GOOD_SINGALONG("feel_good_singalong", "Feel-Good Singalong", "Groove"),
    ACOUSTIC_UNPLUGGED("acoustic_unplugged", "Acoustic Unplugged", "Groove"),
    HEAVY_AND_AGGRESSIVE("heavy_and_aggressive", "Heavy & Aggressive", "Groove")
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

    suspend fun downloadSizeBytes(): Long? = withContext(Dispatchers.IO) {
        suspendCancellableCoroutine { continuation ->
            assetPackManager.getPackStates(listOf(PACK_NAME))
                .addOnSuccessListener { states ->
                    val bytes = states.packStates()[PACK_NAME]?.totalBytesToDownload()?.takeIf { it > 0L }
                    if (continuation.isActive) continuation.resumeWith(Result.success(bytes))
                }
                .addOnFailureListener { if (continuation.isActive) continuation.resumeWith(Result.success(null)) }
        }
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
        fetchPlayAssetPack(onProgress).also(::verifyIfNeeded)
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
            manager.fetch(listOf(PACK_NAME))
                .addOnSuccessListener { states -> states.packStates()[PACK_NAME]?.let(::handle) }
                .addOnFailureListener { fail(it.message ?: "Google Play could not start the offline mood model download.") }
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
