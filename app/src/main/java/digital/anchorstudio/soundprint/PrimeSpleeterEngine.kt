package digital.anchorstudio.soundprint

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.security.MessageDigest
import java.util.UUID
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONObject

internal data class PrimeModelFiles(val vocals: File, val accompaniment: File)

internal data class PrimeStemFiles(val vocals: File, val accompaniment: File)

internal object PrimeModelInstaller {
    private const val MODEL_DIRECTORY = "prime/models"
    private const val VOCALS_URL = "https://huggingface.co/ADI98211/spleeter-2stems-onnx-fp16/resolve/main/vocals.fp16.onnx"
    private const val ACCOMPANIMENT_URL = "https://huggingface.co/ADI98211/spleeter-2stems-onnx-fp16/resolve/main/accompaniment.fp16.onnx"
    private const val LICENSE_URL = "https://huggingface.co/ADI98211/spleeter-2stems-onnx-fp16/resolve/main/LICENSE.spleeter"
    private const val VOCALS_SHA256 = "24cef84aedcd1fe87c0b743ef3370ad34dc1fabf6c9014d6128a75a538c7b668"
    private const val ACCOMPANIMENT_SHA256 = "d14cea55793cc531a5875f5f4da08207d1c5ab9292e8e0099a104eecb014fcc0"

    fun installed(context: Context): Boolean {
        val directory = File(context.filesDir, MODEL_DIRECTORY)
        val license = runCatching { File(directory, "LICENSE.spleeter").readText() }.getOrDefault("")
        return valid(File(directory, "vocals.fp16.onnx"), VOCALS_SHA256) &&
            valid(File(directory, "accompaniment.fp16.onnx"), ACCOMPANIMENT_SHA256) &&
            license.contains("MIT License") && license.contains("Permission is hereby granted")
    }

    suspend fun ensureInstalled(
        context: Context,
        onProgress: suspend (String, Int) -> Unit
    ): PrimeModelFiles = withContext(Dispatchers.IO) {
        val directory = File(context.filesDir, MODEL_DIRECTORY).apply { mkdirs() }
        val vocals = File(directory, "vocals.fp16.onnx")
        val accompaniment = File(directory, "accompaniment.fp16.onnx")
        val license = File(directory, "LICENSE.spleeter")
        if (!valid(vocals, VOCALS_SHA256)) {
            onProgress("Installing vocals model", 1)
            download(VOCALS_URL, vocals, VOCALS_SHA256) { fraction ->
                onProgress("Downloading vocals model", (fraction * 22f).roundToInt().coerceIn(1, 22))
            }
        } else onProgress("Vocals model ready", 22)
        if (!valid(accompaniment, ACCOMPANIMENT_SHA256)) {
            onProgress("Installing accompaniment model", 23)
            download(ACCOMPANIMENT_URL, accompaniment, ACCOMPANIMENT_SHA256) { fraction ->
                onProgress("Downloading accompaniment model", (23f + fraction * 22f).roundToInt().coerceIn(23, 45))
            }
        } else onProgress("Accompaniment model ready", 45)
        if (!license.isFile || !license.readText().contains("MIT License") ||
            !license.readText().contains("Permission is hereby granted")
        ) {
            onProgress("Verifying model licence", 46)
            val text = downloadText(LICENSE_URL)
            require(text.contains("MIT License") && text.contains("Permission is hereby granted")) {
                "The Spleeter model licence could not be verified. Prime has not installed the model."
            }
            license.writeText(text)
        }
        require(valid(vocals, VOCALS_SHA256) && valid(accompaniment, ACCOMPANIMENT_SHA256)) {
            "Prime model verification failed. Please retry the installation."
        }
        onProgress("Models installed", 50)
        PrimeModelFiles(vocals, accompaniment)
    }

    private fun valid(file: File, expected: String): Boolean =
        file.isFile && runCatching { sha256(file) == expected }.getOrDefault(false)

    private suspend fun download(
        address: String,
        destination: File,
        expectedSha256: String,
        onProgress: suspend (Float) -> Unit
    ) {
        val temporary = File(destination.parentFile, destination.name + ".part")
        val connection = (URL(address).openConnection() as HttpURLConnection).apply {
            connectTimeout = 20_000
            readTimeout = 90_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "Soundprint-Prime/1.0")
        }
        try {
            connection.connect()
            require(connection.responseCode in 200..299) {
                "Prime model download failed (HTTP ${connection.responseCode}). Check your connection and retry."
            }
            val total = connection.contentLengthLong
            var copied = 0L
            var lastReport = 0L
            connection.inputStream.use { input ->
                FileOutputStream(temporary).use { output ->
                    val buffer = ByteArray(256 * 1024)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val count = input.read(buffer)
                        if (count < 0) break
                        output.write(buffer, 0, count)
                        copied += count
                        if (copied - lastReport >= 1024 * 1024L) {
                            lastReport = copied
                            onProgress(if (total > 0L) (copied.toFloat() / total).coerceIn(0f, 1f) else 0f)
                        }
                    }
                    output.fd.sync()
                }
            }
            require(sha256(temporary) == expectedSha256) {
                "The downloaded Prime model failed its SHA-256 check. The incomplete file was discarded."
            }
            if (destination.exists()) destination.delete()
            check(temporary.renameTo(destination)) { "Could not install the verified Prime model." }
            onProgress(1f)
        } catch (error: Exception) {
            temporary.delete()
            if (error is java.net.UnknownHostException || error is java.net.SocketTimeoutException) {
                throw IllegalStateException("Connect to the internet to install Prime's on-device separation models, then retry.", error)
            }
            throw error
        } finally {
            connection.disconnect()
        }
    }

    private fun downloadText(address: String): String {
        val connection = (URL(address).openConnection() as HttpURLConnection).apply {
            connectTimeout = 20_000
            readTimeout = 30_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "Soundprint-Prime/1.0")
        }
        return try {
            require(connection.responseCode in 200..299) { "Could not download the Spleeter model licence." }
            connection.inputStream.bufferedReader().use { it.readText() }
        } finally {
            connection.disconnect()
        }
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { input ->
            val buffer = ByteArray(128 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}

internal object PrimeRepository {
    private const val ROOT = "prime/stems"

    fun files(context: Context, trackId: String): PrimeStemFiles {
        val directory = trackDirectory(context, trackId)
        return PrimeStemFiles(File(directory, "vocals.wav"), File(directory, "accompaniment.wav"))
    }

    fun cached(context: Context, track: MusicTrack): PrimeStemFiles? {
        val directory = trackDirectory(context, track.id)
        val metadata = File(directory, "metadata.json")
        val stems = files(context, track.id)
        if (!metadata.isFile || !stems.vocals.isFile || !stems.accompaniment.isFile) return null
        return runCatching {
            val saved = JSONObject(metadata.readText())
            if (saved.optString("trackId") != track.id ||
                saved.optLong("modifiedAt", -1L) != track.modifiedAt ||
                saved.optLong("sizeBytes", -1L) != track.sizeBytes ||
                saved.optLong("durationMs", -1L) != track.durationMs
            ) null else stems
        }.getOrNull()
    }

    fun writeMetadata(context: Context, trackId: String, modifiedAt: Long, sizeBytes: Long, durationMs: Long) {
        val directory = trackDirectory(context, trackId).apply { mkdirs() }
        File(directory, "metadata.json").writeText(
            JSONObject().put("trackId", trackId).put("modifiedAt", modifiedAt)
                .put("sizeBytes", sizeBytes).put("durationMs", durationMs)
                .put("createdAt", System.currentTimeMillis()).toString()
        )
    }

    fun hasEnoughStorage(context: Context, durationMs: Long, modelsInstalled: Boolean): Boolean {
        val available = android.os.StatFs(context.filesDir.absolutePath).availableBytes
        // Reserve room for both model downloads on first use, temporary segment WAVs and final stems.
        val modelReserve = if (modelsInstalled) 32L else 160L
        val estimate = (durationMs.coerceAtLeast(0L) * 400L) + modelReserve * 1024L * 1024L
        return available >= estimate
    }

    fun cacheSize(context: Context): Long = File(context.filesDir, ROOT).walkTopDown()
        .filter { it.isFile }.sumOf { it.length() }

    fun clear(context: Context) {
        File(context.filesDir, ROOT).deleteRecursively()
    }

    fun workName(trackId: String): String = "prime-separation-${trackId.toByteArray().sha256Hex().take(24)}"

    private fun trackDirectory(context: Context, trackId: String): File =
        File(File(context.filesDir, ROOT), trackId.toByteArray().sha256Hex())

    private fun ByteArray.sha256Hex(): String =
        MessageDigest.getInstance("SHA-256").digest(this).joinToString("") { "%02x".format(it) }
}

internal class PrimeSeparationWorker(
    context: Context,
    parameters: WorkerParameters
) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        val trackId = inputData.getString(KEY_TRACK_ID).orEmpty()
        val uri = inputData.getString(KEY_URI).orEmpty()
        val modifiedAt = inputData.getLong(KEY_MODIFIED_AT, -1L)
        val sizeBytes = inputData.getLong(KEY_SIZE_BYTES, -1L)
        val durationMs = inputData.getLong(KEY_DURATION_MS, 0L)
        if (trackId.isBlank() || uri.isBlank() || durationMs <= 0L) {
            return failure("Prime could not identify the selected track.")
        }
        return try {
            if (!SoundprintProGate.hasVerifiedProAccess()) {
                val status = SoundprintProAccess.refresh()
                if (!status.hasPro) return failure("Prime requires verified Soundprint Pro access.")
            }
            val modelsAlreadyInstalled = PrimeModelInstaller.installed(applicationContext)
            if (!PrimeRepository.hasEnoughStorage(applicationContext, durationMs, modelsAlreadyInstalled)) {
                return failure("Not enough free storage for the Prime models and both separated audio stems.")
            }
            setForeground(foreground("Preparing Prime", "Installing on-device models", 0, false))
            val models = PrimeModelInstaller.ensureInstalled(applicationContext) { stage, progress ->
                setProgress(workDataOf(KEY_PROGRESS to (progress * 2 / 5), KEY_STAGE to stage))
                setForeground(foreground("Preparing Prime", stage, progress * 2 / 5, false))
            }
            val stems = PrimeRepository.files(applicationContext, trackId)
            stems.vocals.parentFile?.mkdirs()
            val progressStart = SystemClock.elapsedRealtime()
            PrimeSpleeterEngine.separate(applicationContext, Uri.parse(uri), durationMs, models, stems) { stage, percent ->
                val value = 20 + (percent * 80 / 100)
                setProgress(workDataOf(KEY_PROGRESS to value, KEY_STAGE to stage))
                setForeground(foreground("Prime · Separating audio", stage, value, false))
            }
            PrimeRepository.writeMetadata(applicationContext, trackId, modifiedAt, sizeBytes, durationMs)
            Log.i(TAG, "Prime separated track=$trackId duration_ms=$durationMs elapsed_ms=${SystemClock.elapsedRealtime() - progressStart}")
            Result.success(
                workDataOf(
                    KEY_VOCALS_PATH to stems.vocals.absolutePath,
                    KEY_ACCOMPANIMENT_PATH to stems.accompaniment.absolutePath
                )
            )
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            PrimeRepository.files(applicationContext, trackId).let {
                it.vocals.delete()
                it.accompaniment.delete()
                File(it.vocals.parentFile, "metadata.json").delete()
            }
            throw cancelled
        } catch (error: Exception) {
            Log.e(TAG, "Prime separation failed", error)
            PrimeRepository.files(applicationContext, trackId).let {
                it.vocals.delete()
                it.accompaniment.delete()
                File(it.vocals.parentFile, "metadata.json").delete()
            }
            failure(error.message ?: "Prime could not separate this track.")
        }
    }

    private fun failure(message: String): Result = Result.failure(workDataOf(KEY_ERROR to message))

    private fun foreground(title: String, stage: String, progress: Int, indeterminate: Boolean): ForegroundInfo {
        val channel = "soundprint_prime"
        SoundprintNotificationCenter.ensureChannel(
            applicationContext, channel, "Prime audio processing",
            "On-device vocal and accompaniment separation", android.app.NotificationManager.IMPORTANCE_LOW, silent = true
        )
        val notification = NotificationCompat.Builder(applicationContext, channel)
            .setSmallIcon(R.drawable.ic_notification_soundprint)
            .setContentTitle(title)
            .setContentText(stage)
            .setColor(SoundprintNotificationCenter.accentColor(applicationContext))
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setProgress(100, progress.coerceIn(0, 100), indeterminate)
            .build()
        return SoundprintNotificationCenter.foregroundInfo(
            NOTIFICATION_ID,
            notification,
            android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        )
    }

    companion object {
        const val KEY_TRACK_ID = "track_id"
        const val KEY_URI = "track_uri"
        const val KEY_MODIFIED_AT = "modified_at"
        const val KEY_SIZE_BYTES = "size_bytes"
        const val KEY_DURATION_MS = "duration_ms"
        const val KEY_PROGRESS = "progress"
        const val KEY_STAGE = "stage"
        const val KEY_ERROR = "error"
        const val KEY_VOCALS_PATH = "vocals_path"
        const val KEY_ACCOMPANIMENT_PATH = "accompaniment_path"
        private const val TAG = "PrimeWorker"
        private const val NOTIFICATION_ID = 74021
    }
}

internal object PrimeSpleeterEngine {
    private data class ModelSessions(val vocalsPath: String, val accompanimentPath: String, val vocals: OrtSession, val accompaniment: OrtSession)
    @Volatile private var cachedSessions: ModelSessions? = null
    private val sessionLock = Any()

    private fun sessionsFor(models: PrimeModelFiles): ModelSessions = synchronized(sessionLock) {
        val vocalsPath = models.vocals.absolutePath
        val accompanimentPath = models.accompaniment.absolutePath
        val existing = cachedSessions
        if (existing != null && existing.vocalsPath == vocalsPath && existing.accompanimentPath == accompanimentPath) {
            existing
        } else {
            val options = OrtSession.SessionOptions().apply {
                setIntraOpNumThreads(Runtime.getRuntime().availableProcessors().coerceAtLeast(1).let { (it / 2).coerceIn(1, 2) })
            }
            try {
                val environment = OrtEnvironment.getEnvironment()
                val vocals = environment.createSession(vocalsPath, options)
                try {
                    val accompaniment = environment.createSession(accompanimentPath, options)
                    try {
                        validateModel(vocals, "vocals")
                        validateModel(accompaniment, "accompaniment")
                        cachedSessions?.let { previous ->
                            runCatching { previous.vocals.close() }
                            runCatching { previous.accompaniment.close() }
                        }
                        ModelSessions(vocalsPath, accompanimentPath, vocals, accompaniment).also { cachedSessions = it }
                    } catch (error: Exception) {
                        accompaniment.close()
                        throw error
                    }
                } catch (error: Exception) {
                    vocals.close()
                    throw error
                }
            } finally {
                options.close()
            }
        }
    }
    private const val SAMPLE_RATE = 44_100
    private const val SEGMENT_MS = 15_000L
    private const val OVERLAP_MS = 2_000L
    private const val STEP_MS = SEGMENT_MS - OVERLAP_MS
    private const val MODEL_FRAMES = 512
    private const val MODEL_FRAME_OVERLAP = 64
    private const val MODEL_FRAME_STEP = MODEL_FRAMES - MODEL_FRAME_OVERLAP
    private const val MODEL_BINS = 1024
    private const val MASK_EPSILON = 1e-10
    private const val INPUT_NAME = "x"
    private const val OUTPUT_NAME = "y"

    suspend fun separate(
        context: Context,
        source: Uri,
        durationMs: Long,
        models: PrimeModelFiles,
        destination: PrimeStemFiles,
        onProgress: suspend (String, Int) -> Unit
    ) = withContext(Dispatchers.IO) {
        require(durationMs >= 1_000L) { "This track is too short for Prime to process." }
        val vocalsWriter = PrimeWavAppender(destination.vocals)
        val accompanimentWriter = PrimeWavAppender(destination.accompaniment)
        val totalSegments = ceil(durationMs.toDouble() / STEP_MS).toInt().coerceAtLeast(1)
        try {
            val sessions = sessionsFor(models)
            var segmentIndex = 0
            var startMs = 0L
            while (startMs < durationMs) {
                currentCoroutineContext().ensureActive()
                val segmentDuration = min(SEGMENT_MS, durationMs - startMs)
                if (segmentDuration * SAMPLE_RATE / 1_000L < SpleeterStft.FFT_SIZE) break
                val segmentStarted = SystemClock.elapsedRealtime()
                val basePercent = (segmentIndex * 100f / totalSegments)
                onProgress("Decoding audio · segment ${segmentIndex + 1} of $totalSegments", basePercent.toInt().coerceIn(0, 98))
                val pcm = decodeSegment(context, source, startMs, segmentDuration)
                require(pcm.left.size >= SpleeterStft.FFT_SIZE) { "The selected track contains too little decodable audio." }
                val decodeMs = SystemClock.elapsedRealtime() - segmentStarted
                onProgress("Analysing audio · segment ${segmentIndex + 1} of $totalSegments", (basePercent + 1f / totalSegments).toInt().coerceIn(0, 98))
                val spectrum = SpleeterStft.forward(pcm)
                val stftMs = SystemClock.elapsedRealtime() - segmentStarted - decodeMs
                val inferenceStarted = SystemClock.elapsedRealtime()
                val masks = inferMasks(sessions.vocals, sessions.accompaniment, spectrum) { stage, fraction ->
                    val segmentFraction = fraction.coerceIn(0f, 1f) * 0.8f
                    val percent = ((segmentIndex + segmentFraction) * 100f / totalSegments).toInt().coerceIn(0, 99)
                    onProgress("$stage · segment ${segmentIndex + 1} of $totalSegments", percent)
                }
                val inferenceMs = SystemClock.elapsedRealtime() - inferenceStarted
                onProgress("Rebuilding vocals and beats · segment ${segmentIndex + 1} of $totalSegments", (basePercent + 90f / totalSegments).toInt().coerceIn(0, 99))
                val vocalsTemp = File(destination.vocals.parentFile, ".prime-vocal-$segmentIndex.wav")
                val accompanimentTemp = File(destination.accompaniment.parentFile, ".prime-beat-$segmentIndex.wav")
                try {
                    SpleeterStft.writeStem(spectrum, masks, vocalsTemp, keepVocals = true)
                    SpleeterStft.writeStem(spectrum, masks, accompanimentTemp, keepVocals = false)
                    val vocalsPcm = readStem(vocalsTemp)
                    val accompanimentPcm = readStem(accompanimentTemp)
                    vocalsWriter.append(vocalsPcm.left, vocalsPcm.right)
                    accompanimentWriter.append(accompanimentPcm.left, accompanimentPcm.right)
                } finally {
                    vocalsTemp.delete()
                    accompanimentTemp.delete()
                }
                segmentIndex++
                startMs += STEP_MS
                val elapsed = SystemClock.elapsedRealtime() - segmentStarted
                android.util.Log.d("PrimeEngine", "segment=$segmentIndex/$totalSegments decode_ms=$decodeMs stft_ms=$stftMs inference_ms=$inferenceMs total_ms=$elapsed")
                onProgress("Saved segment $segmentIndex of $totalSegments", (segmentIndex * 100 / totalSegments).coerceIn(1, 99))
            }
            vocalsWriter.finish()
            accompanimentWriter.finish()
            onProgress("Prime vocals and beats are ready", 100)
        } catch (error: Exception) {
            vocalsWriter.close()
            accompanimentWriter.close()
            destination.vocals.delete()
            destination.accompaniment.delete()
            throw error
        }
    }

    private fun validateModel(session: OrtSession, label: String) {
        val input = session.inputInfo.entries.singleOrNull() ?: error("Prime $label model has an invalid input.")
        require(input.key == INPUT_NAME) { "Prime $label model input name is not supported." }
        val inputTensor = input.value.info as? TensorInfo ?: error("Prime $label model input is not a tensor.")
        val inputShape = inputTensor.shape
        require(inputShape.contentEquals(longArrayOf(2L, -1L, MODEL_FRAMES.toLong(), MODEL_BINS.toLong()))) {
            "Prime $label model input shape is not supported: ${inputShape.contentToString()}"
        }
        val outputName = session.outputNames.singleOrNull() ?: error("Prime $label model output is invalid.")
        require(outputName == OUTPUT_NAME) { "Prime $label model output name is not supported." }
        val outputTensor = session.outputInfo[outputName]?.info as? TensorInfo ?: error("Prime $label output is not a tensor.")
        require(outputTensor.shape.contentEquals(longArrayOf(2L, -1L, MODEL_FRAMES.toLong(), MODEL_BINS.toLong()))) {
            "Prime $label model output shape is not supported: ${outputTensor.shape.contentToString()}"
        }
        require(inputTensor.type.toString().contains("FLOAT", true) && outputTensor.type.toString().contains("FLOAT", true)) {
            "Prime model tensors must be float32."
        }
    }

    private suspend fun inferMasks(
        vocals: OrtSession,
        accompaniment: OrtSession,
        spectrum: SpleeterStft.Spectrum,
        onProgress: suspend (String, Float) -> Unit
    ): FloatArray {
        val frames = spectrum.frameCount
        val masks = FloatArray(2 * frames * MODEL_BINS)
        val inputData = FloatArray(2 * MODEL_FRAMES * MODEL_BINS)
        val inputShape = longArrayOf(2L, 1L, MODEL_FRAMES.toLong(), MODEL_BINS.toLong())
        val totalWindows = ceil(frames.toDouble() / MODEL_FRAME_STEP).toInt().coerceAtLeast(1)
        var chunkStart = 0
        var windowIndex = 0
        while (chunkStart < frames) {
            currentCoroutineContext().ensureActive()
            val inputBuffer = inputData
            inputBuffer.fill(0f)
            for (channel in 0..1) {
                val channelOffset = channel * MODEL_FRAMES * MODEL_BINS
                for (frameInChunk in 0 until MODEL_FRAMES) {
                    val frame = chunkStart + frameInChunk
                    if (frame >= frames) break
                    val spectrumOffset = (channel * frames + frame) * SpleeterStft.FFT_BINS
                    val inputOffset = channelOffset + frameInChunk * MODEL_BINS
                    for (bin in 0 until MODEL_BINS) {
                        val real = spectrum.real[spectrumOffset + bin]
                        val imaginary = spectrum.imaginary[spectrumOffset + bin]
                        inputBuffer[inputOffset + bin] = sqrt(real * real + imaginary * imaginary)
                    }
                }
            }
            val tensor = OnnxTensor.createTensor(OrtEnvironment.getEnvironment(), FloatBuffer.wrap(inputBuffer), inputShape)
            try {
                onProgress("Running vocals model · window ${windowIndex + 1} of $totalWindows", (windowIndex * 2f) / (totalWindows * 2f))
                val vocalsOutput = runModel(vocals, tensor)
                onProgress("Running accompaniment model · window ${windowIndex + 1} of $totalWindows", (windowIndex * 2f + 1f) / (totalWindows * 2f))
                val accompanimentOutput = runModel(accompaniment, tensor)
                val validFrames = min(MODEL_FRAMES, frames - chunkStart)
                for (channel in 0..1) {
                    val sourceChannelOffset = channel * MODEL_FRAMES * MODEL_BINS
                    val destinationChannelOffset = channel * frames * MODEL_BINS
                    for (frameInChunk in 0 until validFrames) {
                        val sourceOffset = sourceChannelOffset + frameInChunk * MODEL_BINS
                        val destinationOffset = destinationChannelOffset + (chunkStart + frameInChunk) * MODEL_BINS
                        for (bin in 0 until MODEL_BINS) {
                            val vocalMagnitude = vocalsOutput[sourceOffset + bin].toDouble().coerceAtLeast(0.0)
                            val accompanimentMagnitude = accompanimentOutput[sourceOffset + bin].toDouble().coerceAtLeast(0.0)
                            val vocalPower = vocalMagnitude * vocalMagnitude
                            val accompanimentPower = accompanimentMagnitude * accompanimentMagnitude
                            val denominator = vocalPower + accompanimentPower + MASK_EPSILON
                            val estimatedMask = ((vocalPower + MASK_EPSILON / 2.0) / denominator).toFloat().coerceIn(0f, 1f)
                            if (chunkStart > 0 && frameInChunk < MODEL_FRAME_OVERLAP) {
                                val blend = (frameInChunk + 1f) / (MODEL_FRAME_OVERLAP + 1f)
                                val previousMask = masks[destinationOffset + bin]
                                masks[destinationOffset + bin] = previousMask * (1f - blend) + estimatedMask * blend
                            } else masks[destinationOffset + bin] = estimatedMask
                        }
                    }
                }
            } finally {
                tensor.close()
            }
            windowIndex++
            chunkStart += MODEL_FRAME_STEP
            onProgress("Combining vocal and beat estimates · window $windowIndex of $totalWindows", windowIndex.toFloat() / totalWindows)
        }
        return masks
    }

    private fun runModel(session: OrtSession, input: OnnxTensor): FloatArray {
        val inputName = session.inputNames.single()
        val outputName = session.outputNames.single()
        session.run(mapOf(inputName to input)).use { result ->
            val output = result.get(outputName).orElseThrow { IllegalStateException("Prime model omitted output $outputName.") }
                as? OnnxTensor ?: error("Prime model output is not a tensor.")
            val buffer = output.floatBuffer
            return FloatArray(buffer.remaining()) { buffer.get() }.also {
                require(it.size == 2 * MODEL_FRAMES * MODEL_BINS) { "Prime model returned an unexpected tensor size." }
            }
        }
    }

    private suspend fun decodeSegment(context: Context, source: Uri, startMs: Long, durationMs: Long): PrimeStereoPcm {
        val startUs = startMs * 1_000L
        val endUs = (startMs + durationMs) * 1_000L
        val extractor = MediaExtractor()
        var decoder: MediaCodec? = null
        val left = FloatAccumulator()
        val right = FloatAccumulator()
        var sampleRate = 0
        var channelCount = 0
        var encoding = AudioFormat.ENCODING_PCM_16BIT
        var inputEnded = false
        var outputEnded = false
        try {
            extractor.setDataSource(context, source, null)
            var sourceFormat: MediaFormat? = null
            var audioTrack = -1
            for (index in 0 until extractor.trackCount) {
                val candidate = extractor.getTrackFormat(index)
                if (candidate.getString(MediaFormat.KEY_MIME).orEmpty().startsWith("audio/")) {
                    sourceFormat = candidate
                    audioTrack = index
                    break
                }
            }
            val format = sourceFormat ?: error("The selected file has no decodable audio stream.")
            sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            channelCount = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            extractor.selectTrack(audioTrack)
            if (startUs > 0L) extractor.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            decoder = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
            decoder.configure(format, null, null, 0)
            decoder.start()
            val info = MediaCodec.BufferInfo()
            var requiredFrames = ceil(durationMs * sampleRate / 1000.0).toInt()
            var idleCycles = 0
            while (!outputEnded && left.size < requiredFrames) {
                currentCoroutineContext().ensureActive()
                if (!inputEnded) {
                    val inputIndex = decoder.dequeueInputBuffer(10_000L)
                    if (inputIndex >= 0) {
                        val inputBuffer = decoder.getInputBuffer(inputIndex) ?: error("Prime decoder input buffer unavailable.")
                        inputBuffer.clear()
                        val sampleTime = extractor.sampleTime
                        val sampleSize = if (sampleTime < 0L || sampleTime >= endUs) -1 else extractor.readSampleData(inputBuffer, 0)
                        if (sampleSize < 0) {
                            decoder.queueInputBuffer(inputIndex, 0, 0, max(0L, sampleTime), MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputEnded = true
                        } else {
                            decoder.queueInputBuffer(inputIndex, 0, sampleSize, max(0L, sampleTime), 0)
                            extractor.advance()
                        }
                    }
                }
                when (val outputIndex = decoder.dequeueOutputBuffer(info, 10_000L)) {
                    MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val decoded = decoder.outputFormat
                        sampleRate = decoded.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        channelCount = decoded.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        requiredFrames = ceil(durationMs * sampleRate / 1000.0).toInt()
                        if (decoded.containsKey(MediaFormat.KEY_PCM_ENCODING)) encoding = decoded.getInteger(MediaFormat.KEY_PCM_ENCODING)
                    }
                    MediaCodec.INFO_TRY_AGAIN_LATER -> {
                        idleCycles++
                        if (inputEnded && idleCycles > 300) break
                    }
                    else -> if (outputIndex >= 0) {
                        idleCycles = 0
                        try {
                            val buffer = decoder.getOutputBuffer(outputIndex)
                            if (buffer != null && info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                                appendPcmInRange(buffer, info, channelCount, encoding, sampleRate, startUs, endUs, left, right, requiredFrames)
                            }
                            outputEnded = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                        } finally {
                            decoder.releaseOutputBuffer(outputIndex, false)
                        }
                    }
                }
            }
            require(left.size >= requiredFrames) {
                "Soundprint could decode only ${left.size} of $requiredFrames frames from this track segment."
            }
            val sourceLeft = left.toArray()
            val sourceRight = right.toArray()
            return PrimeStereoPcm(
                resample(sourceLeft, sampleRate, (durationMs * SAMPLE_RATE / 1000L).toInt()),
                resample(sourceRight, sampleRate, (durationMs * SAMPLE_RATE / 1000L).toInt())
            )
        } finally {
            runCatching { decoder?.stop() }
            runCatching { decoder?.release() }
            runCatching { extractor.release() }
        }
    }

    private fun appendPcmInRange(
        source: ByteBuffer,
        info: MediaCodec.BufferInfo,
        channels: Int,
        pcmEncoding: Int,
        sampleRate: Int,
        startUs: Long,
        endUs: Long,
        left: FloatAccumulator,
        right: FloatAccumulator,
        maxFrames: Int
    ) {
        val channelCount = channels.coerceAtLeast(1)
        val bytesPerSample = when (pcmEncoding) {
            AudioFormat.ENCODING_PCM_FLOAT -> 4
            AudioFormat.ENCODING_PCM_8BIT -> 1
            else -> 2
        }
        val frameBytes = bytesPerSample * channelCount
        val frameCount = min(info.size / frameBytes, maxFrames - left.size)
        val data = source.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        data.position(info.offset)
        data.limit(info.offset + frameCount * frameBytes)
        repeat(frameCount) { frame ->
            val timeUs = info.presentationTimeUs + frame * 1_000_000L / sampleRate.coerceAtLeast(1)
            var first = 0f
            var second = 0f
            repeat(channelCount) { channel ->
                val value = when (pcmEncoding) {
                    AudioFormat.ENCODING_PCM_FLOAT -> data.float
                    AudioFormat.ENCODING_PCM_8BIT -> ((data.get().toInt() and 0xff) - 128) / 128f
                    else -> data.short / 32768f
                }.coerceIn(-1f, 1f)
                if (channel == 0) first = value
                if (channel == 1) second = value
            }
            if (timeUs >= startUs && timeUs < endUs && left.size < maxFrames) {
                left.add(first)
                right.add(if (channelCount == 1) first else second)
            }
        }
    }

    private fun resample(input: FloatArray, fromRate: Int, outputCount: Int): FloatArray {
        require(input.isNotEmpty() && outputCount > 0)
        return FloatArray(outputCount) { index ->
            val position = index.toDouble() * fromRate / SAMPLE_RATE
            val lower = position.toInt().coerceIn(0, input.lastIndex)
            val upper = min(input.lastIndex, lower + 1)
            val fraction = (position - lower).toFloat()
            input[lower] * (1f - fraction) + input[upper] * fraction
        }
    }

    private fun readStem(file: File): PrimeStereoPcm {
        RandomAccessFile(file, "r").use { input ->
            require(input.length() > 44L)
            input.seek(44L)
            val frames = ((input.length() - 44L) / 4L).toInt()
            val left = FloatArray(frames)
            val right = FloatArray(frames)
            repeat(frames) { index ->
                left[index] = readShortLe(input) / 32768f
                right[index] = readShortLe(input) / 32768f
            }
            return PrimeStereoPcm(left, right)
        }
    }

    private fun readShortLe(input: RandomAccessFile): Short {
        val low = input.read()
        val high = input.read()
        return ((high shl 8) or low).toShort()
    }

    private class FloatAccumulator {
        private var values = FloatArray(65_536)
        var size = 0
            private set
        fun add(value: Float) {
            if (size == values.size) values = values.copyOf(values.size * 2)
            values[size++] = value
        }
        fun toArray(): FloatArray = values.copyOf(size)
    }
}

private class PrimeWavAppender(private val file: File) : AutoCloseable {
    private val output: RandomAccessFile
    private var framesWritten = 0L
    private var finished = false

    init {
        file.parentFile?.mkdirs()
        output = RandomAccessFile(file, "rw")
        output.setLength(0L)
        writeHeader(0L)
        output.seek(44L)
    }

    fun append(left: FloatArray, right: FloatArray) {
        require(left.size == right.size)
        if (left.isEmpty()) return
        val overlap = min(
            min((PrimeSpleeterEngineOverlap.frames).toInt(), left.size),
            framesWritten.toInt().coerceAtLeast(0)
        )
        if (overlap > 0) {
            val overlapStart = framesWritten - overlap
            output.seek(44L + overlapStart * 4L)
            repeat(overlap) { index ->
                val previousLeft = readShortLe().toFloat() / 32768f
                val previousRight = readShortLe().toFloat() / 32768f
                val amount = (index + 1f) / (overlap + 1f)
                writeShortLe(toPcm16(previousLeft * (1f - amount) + left[index] * amount))
                writeShortLe(toPcm16(previousRight * (1f - amount) + right[index] * amount))
            }
            output.seek(44L + framesWritten * 4L)
        }
        for (index in overlap until left.size) {
            writeShortLe(toPcm16(left[index]))
            writeShortLe(toPcm16(right[index]))
        }
        framesWritten += left.size - overlap
    }

    fun finish() {
        if (finished) return
        val dataBytes = framesWritten * 4L
        require(dataBytes <= Int.MAX_VALUE - 36L) { "Prime output exceeds the WAV size limit." }
        writeHeader(dataBytes)
        output.fd.sync()
        finished = true
        output.close()
    }

    override fun close() {
        if (!finished) {
            runCatching { writeHeader(framesWritten * 4L) }
            runCatching { output.close() }
            finished = true
        }
    }

    private fun writeHeader(dataBytes: Long) {
        output.seek(0L)
        writeAscii("RIFF")
        writeIntLe((36L + dataBytes).toInt())
        writeAscii("WAVE")
        writeAscii("fmt ")
        writeIntLe(16)
        writeShortLe(1)
        writeShortLe(2)
        writeIntLe(44_100)
        writeIntLe(44_100 * 4)
        writeShortLe(4)
        writeShortLe(16)
        writeAscii("data")
        writeIntLe(dataBytes.toInt())
    }

    private fun writeAscii(value: String) = output.write(value.toByteArray(Charsets.US_ASCII))
    private fun writeIntLe(value: Int) {
        output.write(value and 0xff)
        output.write((value ushr 8) and 0xff)
        output.write((value ushr 16) and 0xff)
        output.write((value ushr 24) and 0xff)
    }
    private fun writeShortLe(value: Int) {
        output.write(value and 0xff)
        output.write((value ushr 8) and 0xff)
    }
    private fun readShortLe(): Short {
        val low = output.read()
        val high = output.read()
        return ((high shl 8) or low).toShort()
    }
    private fun toPcm16(value: Float): Int =
        (value.coerceIn(-1f, 1f) * 32767f).roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
}

private object PrimeSpleeterEngineOverlap {
    val frames = 2_000L * 44_100L / 1_000L
}

internal data class PrimeStereoPcm(val left: FloatArray, val right: FloatArray)

internal object SpleeterStft {
    const val FFT_SIZE = 4096
    const val HOP_SIZE = 1024
    const val FFT_BINS = FFT_SIZE / 2 + 1
    private val window = FloatArray(FFT_SIZE) { index ->
        (0.5 - 0.5 * cos(2.0 * PI * index / (FFT_SIZE - 1))).toFloat()
    }

    data class Spectrum(
        val frameCount: Int,
        val real: FloatArray,
        val imaginary: FloatArray,
        val sampleCount: Int
    )

    fun forward(pcm: PrimeStereoPcm): Spectrum {
        require(pcm.left.size == pcm.right.size && pcm.left.size >= FFT_SIZE)
        val frameCount = 1 + (pcm.left.size - FFT_SIZE + HOP_SIZE - 1) / HOP_SIZE
        val real = FloatArray(2 * frameCount * FFT_BINS)
        val imaginary = FloatArray(real.size)
        val frameReal = FloatArray(FFT_SIZE)
        val frameImaginary = FloatArray(FFT_SIZE)
        for (channel in 0..1) {
            val samples = if (channel == 0) pcm.left else pcm.right
            for (frame in 0 until frameCount) {
                val start = frame * HOP_SIZE
                for (index in 0 until FFT_SIZE) {
                    frameReal[index] = (samples.getOrNull(start + index) ?: 0f) * window[index]
                    frameImaginary[index] = 0f
                }
                fft(frameReal, frameImaginary, inverse = false)
                val offset = (channel * frameCount + frame) * FFT_BINS
                for (bin in 0 until FFT_BINS) {
                    real[offset + bin] = frameReal[bin]
                    imaginary[offset + bin] = frameImaginary[bin]
                }
            }
        }
        return Spectrum(frameCount, real, imaginary, pcm.left.size)
    }

    fun writeStem(
        spectrum: Spectrum,
        vocalMasks: FloatArray,
        destination: File,
        keepVocals: Boolean
    ) {
        val channels = arrayOfNulls<FloatArray>(2)
        for (channel in 0..1) {
            val output = FloatArray(spectrum.sampleCount)
            val normalization = FloatArray(spectrum.sampleCount)
            val frameReal = FloatArray(FFT_SIZE)
            val frameImaginary = FloatArray(FFT_SIZE)
            for (frame in 0 until spectrum.frameCount) {
                frameReal.fill(0f)
                frameImaginary.fill(0f)
                val sourceOffset = (channel * spectrum.frameCount + frame) * FFT_BINS
                val maskOffset = (channel * spectrum.frameCount + frame) * 1024
                for (bin in 0 until 1024) {
                    val vocalMask = vocalMasks[maskOffset + bin]
                    val mask = if (keepVocals) vocalMask else 1f - vocalMask
                    frameReal[bin] = spectrum.real[sourceOffset + bin] * mask
                    frameImaginary[bin] = spectrum.imaginary[sourceOffset + bin] * mask
                }
                for (bin in 1 until FFT_SIZE / 2) {
                    val mirror = FFT_SIZE - bin
                    frameReal[mirror] = frameReal[bin]
                    frameImaginary[mirror] = -frameImaginary[bin]
                }
                fft(frameReal, frameImaginary, inverse = true)
                val start = frame * HOP_SIZE
                for (index in 0 until FFT_SIZE) {
                    val sampleIndex = start + index
                    if (sampleIndex >= spectrum.sampleCount) break
                    val weight = window[index]
                    output[sampleIndex] += frameReal[index] * weight
                    normalization[sampleIndex] += weight * weight
                }
            }
            for (index in output.indices) {
                val norm = normalization[index]
                output[index] = if (norm > 1e-8f) output[index] / norm else 0f
            }
            channels[channel] = output
        }
        writePcm16StereoWav(destination, channels[0]!!, channels[1]!!)
    }

    private fun fft(real: FloatArray, imaginary: FloatArray, inverse: Boolean) {
        val size = real.size
        var j = 0
        for (i in 1 until size) {
            var bit = size shr 1
            while (j and bit != 0) {
                j = j xor bit
                bit = bit shr 1
            }
            j = j xor bit
            if (i < j) {
                val realValue = real[i]
                real[i] = real[j]
                real[j] = realValue
                val imaginaryValue = imaginary[i]
                imaginary[i] = imaginary[j]
                imaginary[j] = imaginaryValue
            }
        }
        var length = 2
        while (length <= size) {
            val angle = (if (inverse) 2.0 else -2.0) * PI / length
            val rootReal = cos(angle).toFloat()
            val rootImaginary = kotlin.math.sin(angle).toFloat()
            var block = 0
            while (block < size) {
                var twiddleReal = 1f
                var twiddleImaginary = 0f
                for (offset in 0 until length / 2) {
                    val even = block + offset
                    val odd = even + length / 2
                    val oddReal = real[odd] * twiddleReal - imaginary[odd] * twiddleImaginary
                    val oddImaginary = real[odd] * twiddleImaginary + imaginary[odd] * twiddleReal
                    real[odd] = real[even] - oddReal
                    imaginary[odd] = imaginary[even] - oddImaginary
                    real[even] += oddReal
                    imaginary[even] += oddImaginary
                    val nextTwiddleReal = twiddleReal * rootReal - twiddleImaginary * rootImaginary
                    twiddleImaginary = twiddleReal * rootImaginary + twiddleImaginary * rootReal
                    twiddleReal = nextTwiddleReal
                }
                block += length
            }
            length = length shl 1
        }
        if (inverse) {
            val scale = 1f / size
            for (index in 0 until size) {
                real[index] *= scale
                imaginary[index] *= scale
            }
        }
    }

    private fun writePcm16StereoWav(file: File, left: FloatArray, right: FloatArray) {
        require(left.size == right.size)
        val dataBytes = left.size.toLong() * 4L
        file.parentFile?.mkdirs()
        BufferedOutputStream(FileOutputStream(file)).use { output ->
            output.writeAscii("RIFF")
            output.writeIntLe((36L + dataBytes).toInt())
            output.writeAscii("WAVE")
            output.writeAscii("fmt ")
            output.writeIntLe(16)
            output.writeShortLe(1)
            output.writeShortLe(2)
            output.writeIntLe(44_100)
            output.writeIntLe(44_100 * 4)
            output.writeShortLe(4)
            output.writeShortLe(16)
            output.writeAscii("data")
            output.writeIntLe(dataBytes.toInt())
            for (index in left.indices) {
                output.writeShortLe(toPcm16(left[index]))
                output.writeShortLe(toPcm16(right[index]))
            }
        }
    }

    private fun toPcm16(sample: Float): Int =
        (sample.coerceIn(-1f, 1f) * 32767f).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())

    private fun BufferedOutputStream.writeAscii(value: String) {
        write(value.toByteArray(Charsets.US_ASCII))
    }

    private fun BufferedOutputStream.writeIntLe(value: Int) {
        write(value and 0xff)
        write((value ushr 8) and 0xff)
        write((value ushr 16) and 0xff)
        write((value ushr 24) and 0xff)
    }

    private fun BufferedOutputStream.writeShortLe(value: Int) {
        write(value and 0xff)
        write((value ushr 8) and 0xff)
    }
}
