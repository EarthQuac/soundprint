package digital.anchorstudio.soundprint

import android.content.Context
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.security.MessageDigest

// Preserve the exact Play v11 keys for unchanged assets. Bump the corresponding
// revision for code-only changes to decoding, per-window evidence or scoring.
private const val V11_AUDIO = "clap2-small-audioxl-s1b-int8-dynamic30-v3-full20"
internal const val CLAP_FULL_SONG_PROFILE = "clap2-small-audioxl-s1b-17-curated-moods-moments-32khz-full20-v11"
private const val V11_MODEL_SHA = "f7c5a2b2151e21774f24133485877fce3b98400706acce088d46e8b23c06acda"
private const val V11_VOCAL_SHA = "40c2c7b6bc5b9afb0118fb62a4bb0ba9f878471403394a31349c32ea28d6830a"
private const val V11_SCORING_SHA = "39e6d2d5aef4e698942ca4859879a6d4a3cc8a786cb0fe6a144ce7e53e594713"

internal class ClapCacheVersions(
    modelSha: String = BuildConfig.CLAP_MODEL_SHA256,
    vocalSha: String = BuildConfig.CLAP_VOCAL_SHA,
    scoringSha: String = BuildConfig.CLAP_SCORING_SHA,
    audioRevision: Int = 3,
    evidenceRevision: Int = 1,
    scoringRevision: Int = 1
) {
    val audio = if (modelSha == V11_MODEL_SHA && audioRevision == 1) V11_AUDIO
        else "clap2-small-audioxl-s1b-int8-sampled-a$audioRevision-$modelSha" +
            (if (audioRevision >= 3) "-edge-$scoringSha" else "")
    val evidence = if (audio == V11_AUDIO && vocalSha == V11_VOCAL_SHA && evidenceRevision == 1)
        CLAP_FULL_SONG_PROFILE else "$audio-e$evidenceRevision-$vocalSha"
    val scoring = "s$scoringRevision-$scoringSha"
    val profile = if (scoringRevision == 1 && scoringSha == V11_SCORING_SHA) evidence
        else "$evidence|scores=$scoring"
}

// A single cache row per source and evidence generation, even after multiple
// rescoring updates. Its JSON records the exact profile including the score ID.
internal fun clapEvidenceKey(profile: String) = profile.substringBefore("|scores=")
// Distributed audio coverage has its own identity. Keep manual choices independent.
private val clapVersions = ClapCacheVersions()
val CLAP_MODEL_VERSION = clapVersions.audio
internal val CLAP_EVIDENCE_VERSION = clapVersions.evidence
val CLAP_PROFILE_VERSION = clapVersions.profile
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
    val scores: Map<String, Float>,
    val evidence: ClapTrackEvidence? = null
) {
    val primaryMood: SoundprintMood?
        get() = scores.maxByOrNull { it.value }?.key?.let { id -> SoundprintMood.entries.firstOrNull { it.id == id } }
    fun score(mood: SoundprintMood): Float = scores[mood.id] ?: 0f
    /** Restore the adjusted similarity from the persisted [0, 1] score. */
    fun similarity(mood: SoundprintMood): Float? = scores[mood.id]?.let { ((it * 2f) - 1f).takeIf(Float::isFinite) }
}

data class ClapModelProgress(
    val phase: String,
    val completed: Long,
    val total: Long
) {
    val percent: Int get() = if (total <= 0L) -1 else (completed.coerceIn(0L, total) * 100L / total).toInt()
}

/** Both the Play install-time split and standalone debug APK expose the model via AssetManager. */
internal class ClapModelManager(context: Context) {
    private val app = context.applicationContext

    fun <T> withVerifiedModel(
        progress: (ClapModelProgress) -> Unit,
        fromBuffer: (ByteBuffer) -> T,
        fromFile: (File) -> T
    ): T = withVerifiedClapAsset(
        expectedSha = CLAP2_AUDIO_MODEL_SHA256,
        cacheDir = app.codeCacheDir,
        mapAsset = {
            app.assets.openFd(MODEL_FILE).use { asset ->
                // The file descriptor addresses the whole APK. Map only the ONNX entry.
                FileInputStream(asset.fileDescriptor).use { input ->
                    input.channel.map(FileChannel.MapMode.READ_ONLY, asset.startOffset, asset.length)
                }
            }
        },
        openAsset = { app.assets.open(MODEL_FILE) },
        progress = progress,
        fromBuffer = fromBuffer,
        fromFile = fromFile
    )

    private companion object {
        const val MODEL_FILE = "clap2_audio_int8.onnx"
    }
}

/** Keep the buffer position intact for ONNX. Only a mapping failure permits local extraction. */
internal fun <T> withVerifiedClapAsset(
    expectedSha: String,
    cacheDir: File,
    mapAsset: () -> ByteBuffer,
    openAsset: () -> InputStream,
    progress: (ClapModelProgress) -> Unit,
    fromBuffer: (ByteBuffer) -> T,
    fromFile: (File) -> T
): T {
    val mapped = try {
        mapAsset()
    } catch (_: IOException) {
        null // A compressed entry cannot be opened with openFd.
    } catch (_: UnsupportedOperationException) {
        null
    }
    val digest = MessageDigest.getInstance("SHA-256")
    val chunk = ByteArray(256 * 1024)
    fun verify(size: Long, read: (ByteArray) -> Int) {
        var checked = 0L
        while (checked < size) {
            val count = read(chunk)
            if (count <= 0) break
            digest.update(chunk, 0, count)
            checked += count
            progress(ClapModelProgress("Verifying offline model", checked, size))
        }
        val actual = digest.digest().joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') }
        check(size > 0 && checked == size && actual == expectedSha) {
            "The included mood scanner failed verification. Update or reinstall Soundprint."
        }
    }
    if (mapped != null) {
        val reader = mapped.duplicate()
        verify(reader.remaining().toLong()) { buffer ->
            val count = minOf(reader.remaining(), buffer.size)
            reader.get(buffer, 0, count)
            count
        }
        return fromBuffer(mapped)
    }

    // Stream a compressed asset to a private temporary file. Never retain a second model.
    val temp = try {
        File.createTempFile("clap2-", ".onnx", cacheDir)
    } catch (error: IOException) {
        throw IOException("Could not prepare the mood scanner. Check free storage and try again.", error)
    }
    try {
        try {
            openAsset().use { source ->
                temp.outputStream().use { output ->
                    var copied = 0L
                    while (true) {
                        val count = source.read(chunk)
                        if (count < 0) break
                        output.write(chunk, 0, count)
                        copied += count
                        progress(ClapModelProgress("Preparing offline model", copied, -1L))
                    }
                }
            }
            temp.inputStream().use { input -> verify(temp.length()) { input.read(it) } }
        } catch (error: IOException) {
            throw IOException("Could not read the included mood scanner. Check free storage or reinstall Soundprint.", error)
        }
        return fromFile(temp)
    } finally {
        temp.delete()
    }
}
