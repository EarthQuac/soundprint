package digital.anchorstudio.soundprint

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.fadeOut
import androidx.compose.animation.fadeIn
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.expandVertically
import androidx.compose.animation.AnimatedVisibility
import android.content.Context
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkInfo
import androidx.work.workDataOf
import org.json.JSONObject

data class ClapLibraryScanState(
    val running: Boolean = false,
    val downloadingModel: Boolean = false,
    val modelDownloadRequired: Boolean = false,
    val modelDownloadBytes: Long? = null,
    val modelPercent: Int = 0,
    val completed: Int = 0,
    val total: Int = 0,
    val failed: Int = 0,
    val pending: Int = 0,
    val moodRevision: Int = 0,
    val currentTitle: String = "",
    val currentTrackId: String? = null,
    val lastCompletedTrackId: String? = null,
    val stage: String = "",
    val message: String = "",
    val failureMessages: Map<String,String> = emptyMap()
) {
    val percent: Int get() = if (total <= 0) 0 else ((completed + failed) * 100 / total).coerceIn(0,100)
}

/**
 * One sequential scanner shared by Discover and Settings. Each completed track
 * is committed immediately; cancelling or process death never discards work.
 */
class ClapLibraryScanner(context: Context, private val library: MusicLibraryManager) : AutoCloseable {
    private val app = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val modelManager = ClapModelManager(app)
    private val preferences = app.getSharedPreferences("soundprint_clap_scan", Context.MODE_PRIVATE)
    private val mutableState = MutableStateFlow(ClapLibraryScanState(
        failed = readFailures().size, failureMessages = readFailures(),
        lastCompletedTrackId = preferences.getString("last_scanned_track_id", null)
    ))
    val state: StateFlow<ClapLibraryScanState> = mutableState
    private var scanJob: Job? = null
    private var pendingScanMode: Boolean? = null

    fun refreshSummary() {
        if (mutableState.value.running) return
        scope.launch {
            val tracks = library.allSongs()
            val ids = tracks.map { it.id }.toSet()
            val corrected = moodCorrections().keys.intersect(ids)
            val cached = tracks.filter { library.clapMoodProfile(it) != null }.map { it.id }.toSet()
            val completedIds = cached + corrected
            val failures = readFailures().filterKeys { it in ids && it !in corrected && it !in cached }
            val completed = completedIds.size
            mutableState.value = mutableState.value.copy(
                completed = completed, total = tracks.size, failed = failures.size,
                pending = (tracks.size - completed - failures.size).coerceAtLeast(0),
                lastCompletedTrackId = preferences.getString("last_scanned_track_id", null),
                failureMessages = failures
            )
        }
    }

    init {
        // Remove the retired optional mood-bookmark setting; it is not part of Discover.
        preferences.edit().remove("saved_moods").apply()
        scope.launch {
            WorkManager.getInstance(app).getWorkInfosForUniqueWorkFlow(ClapMoodScanWork.WORK_NAME).collect { workInfos ->
                val active = workInfos.lastOrNull { !it.state.isFinished }
                if (active != null) {
                    val data = active.progress
                    val stage = data.getString(ClapMoodScanWork.PROGRESS_STAGE)
                        ?: if (active.state == WorkInfo.State.ENQUEUED) "Queued" else "Preparing"
                    mutableState.value = mutableState.value.copy(
                        running = true,
                        downloadingModel = stage == "Downloading offline model",
                        modelDownloadRequired = false,
                        modelPercent = data.getInt(ClapMoodScanWork.PROGRESS_MODEL_PERCENT, 0),
                        completed = data.getInt(ClapMoodScanWork.PROGRESS_COMPLETED, mutableState.value.completed),
                        total = data.getInt(ClapMoodScanWork.PROGRESS_TOTAL, mutableState.value.total),
                        failed = data.getInt(ClapMoodScanWork.PROGRESS_FAILED, mutableState.value.failed),
                        pending = data.getInt(ClapMoodScanWork.PROGRESS_PENDING, mutableState.value.pending),
                        currentTitle = data.getString(ClapMoodScanWork.PROGRESS_TITLE).orEmpty(),
                        currentTrackId = data.getString(ClapMoodScanWork.PROGRESS_TRACK_ID),
                        lastCompletedTrackId = data.getString(ClapMoodScanWork.PROGRESS_LAST_COMPLETED_TRACK_ID)
                            ?: mutableState.value.lastCompletedTrackId,
                        stage = stage,
                        message = data.getString(ClapMoodScanWork.PROGRESS_MESSAGE).orEmpty()
                    )
                } else if (workInfos.isNotEmpty()) {
                    val latest = workInfos.last()
                    val output = latest.outputData
                    when (latest.state) {
                        WorkInfo.State.SUCCEEDED -> {
                            refreshSummary()
                            mutableState.value = mutableState.value.copy(
                                running = false,
                                downloadingModel = false,
                                modelDownloadRequired = output.getBoolean(ClapMoodScanWork.OUTPUT_MODEL_REQUIRED, false),
                                completed = output.getInt(ClapMoodScanWork.PROGRESS_COMPLETED, mutableState.value.completed),
                                total = output.getInt(ClapMoodScanWork.PROGRESS_TOTAL, mutableState.value.total),
                                failed = output.getInt(ClapMoodScanWork.PROGRESS_FAILED, mutableState.value.failed),
                                pending = output.getInt(ClapMoodScanWork.PROGRESS_PENDING, 0),
                                currentTitle = "",
                                currentTrackId = null,
                                lastCompletedTrackId = output.getString(ClapMoodScanWork.PROGRESS_LAST_COMPLETED_TRACK_ID)
                                    ?: mutableState.value.lastCompletedTrackId,
                                stage = output.getString(ClapMoodScanWork.PROGRESS_STAGE).orEmpty(),
                                message = output.getString(ClapMoodScanWork.PROGRESS_MESSAGE).orEmpty()
                            )
                        }
                        WorkInfo.State.FAILED -> mutableState.value = mutableState.value.copy(
                            running = false, downloadingModel = false, currentTitle = "", currentTrackId = null,
                            stage = "Error",
                            message = output.getString("error") ?: "The background mood scan could not finish."
                        )
                        WorkInfo.State.CANCELLED -> mutableState.value = mutableState.value.copy(
                            running = false, downloadingModel = false, currentTitle = "", currentTrackId = null,
                            stage = "Paused",
                            message = "Scan paused. Completed profiles are saved and will be reused next time."
                        )
                        else -> Unit
                    }
                }
            }
        }
    }

    fun autoScanEnabled(): Boolean = preferences.getBoolean("background_scan_enabled", false)

    fun setAutoScanEnabled(enabled: Boolean) {
        preferences.edit().putBoolean("background_scan_enabled", enabled).apply()
        if (
            enabled &&
            SoundprintListeningPreferences.musicRecommendationsEnabled(app) &&
            SoundprintListeningPreferences.backgroundActivityEnabled(app)
        ) startScan() else pause()
    }

    @Synchronized
    fun startScan(retryFailedOnly: Boolean = false, allowModelDownload: Boolean = false) {
        if (!SoundprintListeningPreferences.musicRecommendationsEnabled(app)) {
            mutableState.value = mutableState.value.copy(message = "Music recommendations are disabled in Settings.")
            return
        }
        val request = OneTimeWorkRequestBuilder<ClapMoodScanWorker>()
            .setInputData(workDataOf(
                ClapMoodScanWork.INPUT_RETRY_FAILED_ONLY to retryFailedOnly,
                ClapMoodScanWork.INPUT_ALLOW_MODEL_DOWNLOAD to allowModelDownload
            ))
            .addTag(ClapMoodScanWork.WORK_NAME)
            .build()
        WorkManager.getInstance(app).enqueueUniqueWork(
            ClapMoodScanWork.WORK_NAME,
            ExistingWorkPolicy.KEEP,
            request
        )
        mutableState.value = mutableState.value.copy(
            running = true,
            modelDownloadRequired = false,
            stage = "Queued",
            message = "Your offline mood scan will continue in the background."
        )
    }

    @Synchronized
    internal fun startScanInProcess(retryFailedOnly: Boolean = false, allowModelDownload: Boolean = false) {
        if (!SoundprintListeningPreferences.musicRecommendationsEnabled(app)) {
            mutableState.value = mutableState.value.copy(message = "Music recommendations are disabled in Settings.")
            return
        }
        if (scanJob?.isCompleted == false) {
            pendingScanMode = pendingScanMode?.let { it && retryFailedOnly } ?: retryFailedOnly
            return
        }
        val job = scope.launch(start = CoroutineStart.LAZY) {
            var engine: ClapOnnxEngine? = null
            try {
                val allTracks = library.allSongs()
                val allIds = allTracks.map { it.id }.toSet()
                val correctedIds = moodCorrections().keys.intersect(allIds)
                val cachedIds = allTracks.filter { library.clapMoodProfile(it) != null }.map { it.id }.toSet()
                val completedIds = cachedIds + correctedIds
                val errors = readFailures().filterKeys {
                    it in allIds && it !in correctedIds && it !in cachedIds
                }.toMutableMap()
                val requested = if (retryFailedOnly) {
                    allTracks.filter { errors.containsKey(it.id) }
                } else {
                    allTracks.filter { it.id !in completedIds && it.id !in errors }
                }
                if (retryFailedOnly) requested.forEach { errors.remove(it.id) }
                writeFailures(errors)

                var done = completedIds.size
                var pending = requested.size
                val total = allTracks.size
                if (requested.isEmpty()) {
                    mutableState.value = mutableState.value.copy(
                        running = false, downloadingModel = false, modelDownloadRequired = false,
                        completed = done, total = total, failed = errors.size, pending = 0,
                        failureMessages = errors.toMap(), currentTitle = "", currentTrackId = null,
                        message = when {
                            allTracks.isEmpty() -> "Your library has no tracks to analyse."
                            retryFailedOnly -> "There are no failed tracks to retry."
                            errors.isNotEmpty() -> "No new tracks are pending. Retry the failed tracks to try them again."
                            else -> "All tracks have saved CLAP profiles or manual mood assignments."
                        }
                    )
                    return@launch
                }

                // Cached audio vectors can be reclassified against updated vibe descriptions
                // without downloading the ONNX model or decoding the source audio again.
                val tracksNeedingAudio = requested.filter { library.clapAudioEmbedding(it) == null }
                if (tracksNeedingAudio.isNotEmpty() && !modelManager.isInstalled() && !allowModelDownload) {
                    val downloadBytes = modelManager.downloadSizeBytes()
                    mutableState.value = mutableState.value.copy(
                        running = false, downloadingModel = false, modelDownloadRequired = true,
                        modelDownloadBytes = downloadBytes,
                        completed = done, total = total, failed = errors.size, pending = pending,
                        failureMessages = errors.toMap(), currentTitle = "", currentTrackId = null,
                        stage = "Model download required",
                        message = "Download the one-time CLAP2 model pack to analyse new audio. Cached songs can be reclassified offline."
                    )
                    return@launch
                }

                mutableState.value = ClapLibraryScanState(
                    running = true, completed = done, total = total, failed = errors.size,
                    lastCompletedTrackId = preferences.getString("last_scanned_track_id", null),
                    pending = pending, failureMessages = errors.toMap(),
                    stage = "Preparing", message = "Preparing offline music intelligence…"
                )
                val activeEngine = ClapOnnxEngine(app)
                engine = activeEngine
                if (tracksNeedingAudio.isNotEmpty()) {
                    activeEngine.prepare { progress ->
                        mutableState.value = mutableState.value.copy(
                            downloadingModel = true, modelPercent = progress.percent,
                            stage = "Downloading offline model",
                            message = "Downloading the CLAP2 model from Google Play · " + progress.currentAsset
                        )
                    }
                }
                mutableState.value = mutableState.value.copy(
                    downloadingModel = false, stage = "Scanning your library",
                    message = if (tracksNeedingAudio.isEmpty()) "Refreshing vibe matches from cached audio embeddings."
                    else "CLAP is analysing new audio on this device."
                )
                requested.forEach { track ->
                    kotlinx.coroutines.currentCoroutineContext().ensureActive()
                    mutableState.value = mutableState.value.copy(
                        currentTitle = track.title, currentTrackId = track.id,
                        stage = "Decoding audio", message = "Analysing " + track.title
                    )
                    try {
                        val cachedEmbedding = library.clapAudioEmbedding(track)
                        val analysis = if (cachedEmbedding != null) {
                            mutableState.value = mutableState.value.copy(
                                stage = "Refreshing vibe matches",
                                message = "Reclassifying " + track.title + " with the latest vibe descriptions"
                            )
                            activeEngine.classify(cachedEmbedding)
                        } else {
                            activeEngine.analyse(track) {
                                mutableState.value = mutableState.value.copy(
                                    stage = "Scoring with CLAP",
                                    message = "Scoring the audio mood for " + track.title
                                )
                            }
                        }
                        mutableState.value = mutableState.value.copy(
                            stage = "Saving mood profile",
                            message = "Saving the mood profile for " + track.title
                        )
                        library.saveClapMoodProfile(track, analysis.scores, analysis.embedding)
                        errors.remove(track.id)
                        done++
                    } catch (cancel: CancellationException) {
                        throw cancel
                    } catch (error: Exception) {
                        errors[track.id] = error.message ?: "CLAP could not analyse this audio."
                    }
                    pending = (pending - 1).coerceAtLeast(0)
                    writeFailures(errors)
                    preferences.edit().putString("last_scanned_track_id", track.id).apply()
                    mutableState.value = mutableState.value.copy(
                        completed = done, total = total, failed = errors.size, pending = pending,
                        failureMessages = errors.toMap(), currentTitle = track.title,
                        currentTrackId = null, lastCompletedTrackId = track.id,
                        stage = "Scanning your library",
                        message = "Processed " + track.title
                    )
                }
                writeFailures(errors)
                mutableState.value = mutableState.value.copy(
                    running = false, downloadingModel = false, completed = done,
                    total = total, failed = errors.size, pending = 0,
                    failureMessages = errors.toMap(), currentTitle = "", currentTrackId = null,
                    stage = if (errors.isEmpty()) "Ready" else "Retry needed",
                    message = if (errors.isEmpty()) "Your library is ready for offline mood discovery." else "Scan finished. Some tracks need another attempt."
                )
            } catch (cancel: CancellationException) {
                mutableState.value = mutableState.value.copy(
                    running = false, downloadingModel = false, modelDownloadRequired = !modelManager.isInstalled(), currentTitle = "", currentTrackId = null,
                    stage = "Paused",
                    message = "Scan paused. Completed profiles are saved and will be reused next time."
                )
                throw cancel
            } catch (error: Exception) {
                mutableState.value = mutableState.value.copy(
                    running = false, downloadingModel = false, modelDownloadRequired = !modelManager.isInstalled(), currentTitle = "", currentTrackId = null,
                    stage = "Error",
                    message = error.message ?: "CLAP could not be prepared on this device."
                )
            } finally {
                engine?.close()
                val nextScan = synchronized(this@ClapLibraryScanner) {
                    scanJob = null
                    val queued = pendingScanMode
                    pendingScanMode = null
                    queued
                }
                if (nextScan != null) startScanInProcess(nextScan)
            }
        }
        scanJob = job
        job.start()
    }

    internal suspend fun awaitScanCompletion() {
        val activeJob = synchronized(this) { scanJob }
        activeJob?.join()
    }

    @Synchronized
    fun pause() {
        pendingScanMode = null
        scanJob?.cancel()
        WorkManager.getInstance(app).cancelUniqueWork(ClapMoodScanWork.WORK_NAME)
    }

    suspend fun clearLibraryState() {
        pause()
        val activeJob = synchronized(this) {
            pendingScanMode = null
            scanJob
        }
        activeJob?.cancelAndJoin()
        preferences.edit().remove("mood_corrections").remove("failures").remove("last_scanned_track_id").apply()
        mutableState.value = ClapLibraryScanState()
    }

    fun retryFailed() = startScan(retryFailedOnly = true)

    fun modelInstalled(): Boolean = modelManager.isInstalled()

    fun moodCorrections(): Map<String,String> = runCatching {
        val raw = preferences.getString("mood_corrections", null) ?: return emptyMap()
        val json = JSONObject(raw)
        json.keys().asSequence().associateWith { json.getString(it) }
    }.getOrDefault(emptyMap())

    fun saveMoodCorrection(trackId: String, moodId: String) {
        require(SoundprintMood.entries.any { it.id == moodId })
        val updated = moodCorrections().toMutableMap()
        updated[trackId] = moodId
        preferences.edit().putString("mood_corrections", JSONObject(updated as Map<*, *>).toString()).apply()
        val failures = readFailures().toMutableMap()
        failures.remove(trackId)
        writeFailures(failures)
        mutableState.value = mutableState.value.copy(failed = failures.size, failureMessages = failures, moodRevision = mutableState.value.moodRevision + 1)
    }

    fun removeMoodCorrection(trackId: String) {
        val updated = moodCorrections().toMutableMap()
        updated.remove(trackId)
        preferences.edit().putString("mood_corrections", JSONObject(updated as Map<*, *>).toString()).apply()
        mutableState.value = mutableState.value.copy(moodRevision = mutableState.value.moodRevision + 1)
    }

    private fun readFailures(): Map<String,String> = runCatching {
        val raw = preferences.getString("failures", null) ?: return emptyMap()
        val root = JSONObject(raw)
        root.keys().asSequence().associateWith { root.getString(it) }
    }.getOrDefault(emptyMap())

    private fun writeFailures(values: Map<String,String>) {
        preferences.edit().putString("failures", JSONObject(values as Map<*, *>).toString()).apply()
    }

    override fun close() {
        // Closing a screen only detaches its observer. WorkManager owns the durable scan.
        // The worker closes its own scanner instance after the work completes or is cancelled.
        scanJob?.cancel()
        scope.cancel()
    }
}

private data class DiscoverLegacyMood(val id: String, val title: String)

private val discoverLegacyMoods = listOf(
    DiscoverLegacyMood("workout", "Workout"),
    DiscoverLegacyMood("chill", "Chill"),
    DiscoverLegacyMood("focus", "Focus"),
    DiscoverLegacyMood("happy", "Happy"),
    DiscoverLegacyMood("sad", "Sad"),
    DiscoverLegacyMood("party", "Party"),
    DiscoverLegacyMood("sleep", "Sleep"),
    DiscoverLegacyMood("driving", "Driving"),
    DiscoverLegacyMood("romantic", "Romantic"),
    DiscoverLegacyMood("angry", "Angry"),
    DiscoverLegacyMood("upbeat", "Upbeat"),
    DiscoverLegacyMood("intense", "Intense"),
    DiscoverLegacyMood("peaceful", "Peaceful"),
    DiscoverLegacyMood("dreamy", "Dreamy"),
    DiscoverLegacyMood("nostalgic", "Nostalgic"),
    DiscoverLegacyMood("instrumental", "Instrumental")
)

private fun moodSearchMatches(query: String, id: String, title: String): Boolean =
    query.isBlank() || title.contains(query, ignoreCase = true) ||
        id.replace('_', ' ').contains(query, ignoreCase = true)

/**
 * Individual artwork restored from the original Discover screen and extended
 * across the complete 36-vibe CLAP2 catalogue. Visual mapping only.
 */
private fun moodIcon(mood: SoundprintMood): Int = when (mood.id) {
    "rainy_night_drive", "highway_cruise" -> SoundprintIcons.CarFront
    "3_am_overthinking" -> SoundprintIcons.MoonStar
    "midnight_city_neon", "villain_arc", "heavy_and_aggressive" -> SoundprintIcons.Zap
    "afterhours_lounge", "pure_instrumental", "classical_and_piano",
    "late_night_randb", "acoustic_unplugged" -> SoundprintIcons.Music2
    "windows_down_sunset", "golden_hour", "sunday_morning_coffee",
    "beach_and_poolside" -> SoundprintIcons.Sun
    "main_character_walk", "boss_mode" -> SoundprintIcons.ShieldCheck
    "gym_beast_mode" -> SoundprintIcons.Dumbbell
    "pre_game_hype", "club_and_festival" -> SoundprintIcons.PartyPopper
    "unstoppable", "euphoric_rush" -> SoundprintIcons.Flame
    "cloud_nine", "cozy_rainy_window", "bittersweet" -> SoundprintIcons.Cloud
    "lo_fi_chill", "ambient_drift" -> SoundprintIcons.Waves
    "deep_focus" -> SoundprintIcons.Brain
    "code_and_grind" -> SoundprintIcons.Gauge
    "sleep_and_wind_down", "dark_and_broody" -> SoundprintIcons.Moon
    "heartbreak_ballad", "sad_and_rainy" -> SoundprintIcons.Frown
    "nostalgic_throwback" -> SoundprintIcons.History
    "feel_good_singalong" -> SoundprintIcons.Smile
    "afro_and_amapiano_groove" -> SoundprintIcons.Music
    else -> SoundprintIcons.Music2
}

@Composable
private fun ScanStatusMark(kind: String) {
    val color = when (kind) {
        "success" -> Color(0xFF32A56A)
        "error" -> Color(0xFFD97968)
        else -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.62f)
    }
    Box(
        Modifier.size(18.dp)
            .clip(CircleShape)
            .background(if (kind == "pending") Color.Transparent else color.copy(alpha = 0.14f))
            ,
        contentAlignment = Alignment.Center
    ) {
        Text(
            when (kind) {
                "success" -> "✓"
                "error" -> "!"
                else -> "·"
            },
            color = color,
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold,
            lineHeight = 12.sp
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ClapDiscoverScreen(
    libraryManager: MusicLibraryManager,
    scanner: ClapLibraryScanner,
    playback: SoundprintPlaybackConnection,
    onBack: () -> Unit
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var musicRecommendationsEnabled by remember { mutableStateOf(SoundprintListeningPreferences.musicRecommendationsEnabled(context)) }
    var backgroundActivityEnabled by remember { mutableStateOf(SoundprintListeningPreferences.backgroundActivityEnabled(context)) }
    DisposableEffect(context) {
        val prefs = SoundprintListeningPreferences.preferences(context)
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            when (key) {
                SoundprintListeningPreferences.KEY_MUSIC_RECOMMENDATIONS_ENABLED ->
                    musicRecommendationsEnabled = SoundprintListeningPreferences.musicRecommendationsEnabled(context)
                SoundprintListeningPreferences.KEY_BACKGROUND_ACTIVITY_ENABLED ->
                    backgroundActivityEnabled = SoundprintListeningPreferences.backgroundActivityEnabled(context)
            }
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    if (!musicRecommendationsEnabled) {
        Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.Center) {
            Text("Music recommendations are off", fontSize = 20.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
            Text(
                "Turn them on in Settings → Listening & personalization to use Discover. Soundprint will not scan your library for mood recommendations while this is off.",
                Modifier.padding(top = 10.dp),
                fontSize = 13.sp,
                lineHeight = 19.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        return
    }
    if (!SoundprintProGate.hasPro) {
        ProFeatureLockedScreen("Discover music for your mood", "Explore your library through personalized mood and activity matching.")
        return
    }
    val vibeCatalog = remember(context) { ClapVibeCatalog(context) }
    val scan by scanner.state.collectAsState()
    androidx.compose.runtime.LaunchedEffect(Unit) { scanner.refreshSummary() }
    var tracks by remember { mutableStateOf(emptyList<MusicTrack>()) }
    var profiles by remember { mutableStateOf(emptyMap<String,ClapMoodProfile>()) }
    var libraryLoaded by remember { mutableStateOf(false) }
    LaunchedEffect(libraryManager, scanner) {
        var knownTrackIds = emptySet<String>()
        var firstLoad = true
        while (true) {
            val refreshedTracks = withContext(Dispatchers.IO) { libraryManager.allSongs() }
            val currentIds = refreshedTracks.map { it.id }.toSet()
            val changedIds = currentIds - knownTrackIds
            if (firstLoad) {
                val savedProfiles = withContext(Dispatchers.IO) {
                    refreshedTracks.mapNotNull { track ->
                        libraryManager.clapMoodProfile(track)?.let { track.id to it }
                    }.toMap()
                }
                profiles = savedProfiles
                firstLoad = false
                libraryLoaded = true
            } else if (changedIds.isNotEmpty()) {
                val newProfiles = withContext(Dispatchers.IO) {
                    refreshedTracks.filter { it.id in changedIds }.mapNotNull { track ->
                        libraryManager.clapMoodProfile(track)?.let { track.id to it }
                    }.toMap()
                }
                profiles = profiles.filterKeys { it in currentIds } + newProfiles
                // Newly imported songs join the same sequential scan only while background
                // activity is allowed; manual scans remain available from Discover.
                if (currentIds != knownTrackIds && backgroundActivityEnabled) scanner.startScan()
            } else {
                profiles = profiles.filterKeys { it in currentIds }
                if (currentIds != knownTrackIds && SoundprintListeningPreferences.backgroundActivityEnabled(context)) scanner.startScan()
            }
            tracks = refreshedTracks
            knownTrackIds = currentIds
            delay(2200)
        }
    }
    androidx.compose.runtime.LaunchedEffect(scan.lastCompletedTrackId) {
        val id = scan.lastCompletedTrackId ?: return@LaunchedEffect
        val profile = withContext(Dispatchers.IO) {
            libraryManager.song(id)?.let { libraryManager.clapMoodProfile(it) }
        }
        if (profile != null) profiles = profiles + (id to profile)
    }
    androidx.compose.runtime.LaunchedEffect(libraryLoaded, tracks.size, scan.running, scan.pending, scan.stage, backgroundActivityEnabled) {
        // Resume only genuinely pending work. Failed tracks stay available for manual
        // correction or an explicit retry instead of causing an automatic retry loop.
        if (libraryLoaded && tracks.isNotEmpty() && scan.pending > 0 && !scan.running && scan.stage != "Error" && !scan.modelDownloadRequired &&
            backgroundActivityEnabled
        ) {
            scanner.startScan()
        }
    }
    var corrections by remember { mutableStateOf(scanner.moodCorrections()) }
    var selectedMood by remember { mutableStateOf<SoundprintMood?>(null) }
    var selectedLegacyMood by remember { mutableStateOf<String?>(null) }
    var moodSearchQuery by remember { mutableStateOf("") }
    var vibeBlenderExpanded by remember { mutableStateOf(false) }
    var scanSongsExpanded by remember { mutableStateOf(false) }
    var editingTrack by remember { mutableStateOf<MusicTrack?>(null) }
    var insightTrackId by remember { mutableStateOf<String?>(null) }
    var recommendations by remember { mutableStateOf(emptyList<Pair<MusicTrack, Float>>()) }
    var recommendationError by remember { mutableStateOf<String?>(null) }
    var recommendationsLoading by remember { mutableStateOf(false) }
    val trackSnapshotKey = remember(tracks) {
        tracks.joinToString("|") {
            "${it.id}:${it.sizeBytes}:${it.modifiedAt}:${it.contentHash.orEmpty()}:${it.mimeType}:${it.title}:${it.artist}"
        }
    }

    // Profiles retain every credible vibe score, so discovery reuses the compact saved
    // profile instead of loading every large audio embedding into memory per selection.
    LaunchedEffect(selectedMood?.id, selectedLegacyMood, trackSnapshotKey, corrections, scan.running) {
        val mood = selectedMood
        val legacyMood = selectedLegacyMood
        if (mood == null && legacyMood == null) {
            recommendations = emptyList()
            recommendationError = null
            recommendationsLoading = false
        } else {
            val songSnapshot = tracks
            val correctionSnapshot = corrections
            recommendations = emptyList()
            recommendationsLoading = true
            recommendationError = null
            try {
                val profileSnapshot = profiles
                val ranked = withContext(Dispatchers.Default) {
                    val selectedId = mood?.id ?: legacyMood ?: return@withContext emptyList()
                    songSnapshot.mapNotNull { track ->
                        clapMoodMatchScore(
                            profile = profileSnapshot[track.id],
                            correction = correctionSnapshot[track.id],
                            selectedMoodId = selectedId
                        )?.let { track to it }
                    }.sortedByDescending { it.second }.take(30)
                }
                recommendations = ranked
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Exception) {
                recommendations = emptyList()
                recommendationError = error.message ?: "The selected vibe could not be matched."
            } finally {
                recommendationsLoading = false
            }
        }
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 18.dp, vertical = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.weight(1f)) {
                Text("Discover", fontSize = 18.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.3).sp, color = MaterialTheme.colorScheme.onSurface)
                Text("Your library, in a different light", modifier = Modifier.padding(top = 2.dp), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            VibeBlenderEntry(onClick = { vibeBlenderExpanded = !vibeBlenderExpanded })
        }
        VibeBlenderPanel(
            context = context,
            libraryManager = libraryManager,
            playback = playback,
            scanPending = scan.pending,
            expanded = vibeBlenderExpanded,
            onClose = { vibeBlenderExpanded = false }
        )
        Text(
            "Find your next mood.",
            modifier = Modifier.padding(top = 22.dp),
            fontSize = 26.sp, lineHeight = 31.sp, fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface
        )
        Text(
            "Pick a feeling or a moment. Soundprint finds the tracks in your own library that fit.",
            modifier = Modifier.padding(top = 6.dp, bottom = 22.dp),
            fontSize = 13.sp, lineHeight = 19.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        if (tracks.isNotEmpty()) {
            val processed = (scan.completed + scan.failed).coerceAtMost(scan.total)
            val waitingCount = (scan.pending - if (scan.currentTrackId != null) 1 else 0).coerceAtLeast(0)
            val progress = if (scan.total > 0) processed.toFloat() / scan.total.toFloat() else 0f
            val animatedProgress by animateFloatAsState(
                targetValue = progress,
                animationSpec = tween(durationMillis = 650),
                label = "discover-scan-progress"
            )
            val percent = if (scan.total > 0) (processed * 100 / scan.total).coerceIn(0, 100) else 0
            Column(
                Modifier.fillMaxWidth()
                    .padding(top = 4.dp, bottom = 22.dp)
                    .clip(RoundedCornerShape(18.dp))
                    .background(MaterialTheme.colorScheme.surface)
                    
                    .padding(14.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("LIBRARY SCAN", fontSize = 10.sp, letterSpacing = 1.35.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                        Text(
                            when {
                                scan.running && scan.currentTitle.isNotBlank() -> "Analysing your songs"
                                scan.running -> "Preparing your library"
                                scan.failed > 0 -> "Scan finished · attention needed"
                                percent == 100 -> "Your library is ready"
                                else -> "Ready to discover"
                            },
                            modifier = Modifier.padding(top = 4.dp),
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                    Text(
                        "$percent%",
                        fontSize = 23.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (scan.failed > 0 && !scan.running) Color(0xFFD97968) else Color(0xFF32A56A)
                    )
                }
                LinearProgressIndicator(
                    progress = { animatedProgress },
                    modifier = Modifier.fillMaxWidth().padding(top = 12.dp).height(7.dp).clip(CircleShape),
                    color = Color(0xFF32A56A),
                    trackColor = MaterialTheme.colorScheme.surfaceVariant
                )
                Row(
                    Modifier.fillMaxWidth().padding(top = 11.dp),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("✓ ${scan.completed} scanned", fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = Color(0xFF32A56A))
                    Text("◷ $waitingCount waiting", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (scan.failed > 0) Text("! ${scan.failed} failed", fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = Color(0xFFD97968))
                }
                if (scan.currentTrackId != null || scan.message.isNotBlank()) {
                    Text(
                        scan.currentTitle.takeIf { it.isNotBlank() }?.let { "Now scanning · $it" }
                            ?: scan.message,
                        modifier = Modifier.padding(top = 9.dp),
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(Modifier.height(10.dp))
                Row(
                    Modifier.fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .clickable { scanSongsExpanded = !scanSongsExpanded }
                        .padding(vertical = 9.dp, horizontal = 2.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            "SONGS IN PROGRESS",
                            fontSize = 9.sp,
                            letterSpacing = 1.2.sp,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            "${tracks.size} songs · ${waitingCount} waiting · ${scan.completed} scanned",
                            modifier = Modifier.padding(top = 3.dp),
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                    Text(
                        if (scanSongsExpanded) "Hide  ⌃" else "Show  ⌄",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                AnimatedVisibility(
                    visible = scanSongsExpanded,
                    enter = expandVertically(tween(240, easing = FastOutSlowInEasing)) + fadeIn(tween(180)),
                    exit = shrinkVertically(tween(200, easing = FastOutSlowInEasing)) + fadeOut(tween(140))
                ) {
                    Column(
                        Modifier.fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.28f))
                            .padding(horizontal = 10.dp, vertical = 4.dp)
                    ) {
                        tracks.forEach { track ->
                            val isComplete = profiles.containsKey(track.id) || corrections.containsKey(track.id)
                            val failure = scan.failureMessages[track.id]
                            val isCurrent = scan.currentTrackId == track.id
                            Row(
                                Modifier.fillMaxWidth().padding(vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                when {
                                    failure != null -> ScanStatusMark(kind = "error")
                                    isComplete -> ScanStatusMark(kind = "success")
                                    isCurrent -> CircularProgressIndicator(
                                        Modifier.size(17.dp),
                                        color = MaterialTheme.colorScheme.primary,
                                        strokeWidth = 2.dp
                                    )
                                    else -> ScanStatusMark(kind = "pending")
                                }
                                Column(Modifier.weight(1f).padding(start = 10.dp)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(
                                            track.title,
                                            modifier = Modifier.weight(1f),
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.Medium,
                                            color = MaterialTheme.colorScheme.onSurface,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        if (scan.lastCompletedTrackId == track.id && !scan.running) {
                                            Text(
                                                "LAST SCANNED",
                                                modifier = Modifier.padding(start = 7.dp)
                                                    .clip(CircleShape)
                                                    .background(MaterialTheme.colorScheme.primaryContainer)
                                                    .padding(horizontal = 7.dp, vertical = 3.dp),
                                                fontSize = 8.sp,
                                                fontWeight = FontWeight.Bold,
                                                letterSpacing = 0.4.sp,
                                                color = MaterialTheme.colorScheme.onPrimaryContainer
                                            )
                                        }
                                    }
                                    Text(
                                        when {
                                            failure != null -> failure
                                            isComplete -> "Scanned successfully"
                                            isCurrent -> scan.stage.ifBlank { "Analysing on this device" }
                                            else -> "Waiting to be scanned"
                                        },
                                        modifier = Modifier.padding(top = 2.dp),
                                        fontSize = 10.sp,
                                        color = when {
                                            failure != null -> Color(0xFFD97968)
                                            isComplete -> Color(0xFF32A56A)
                                            else -> MaterialTheme.colorScheme.onSurfaceVariant
                                        },
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Text(
                                    when {
                                        failure != null -> "Error"
                                        isComplete -> "Done"
                                        isCurrent -> "Scanning"
                                        else -> "Pending"
                                    },
                                    fontSize = 9.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = when {
                                        failure != null -> Color(0xFFD97968)
                                        isComplete -> Color(0xFF32A56A)
                                        isCurrent -> MaterialTheme.colorScheme.primary
                                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                                    }
                                )
                            }
                        }
                    }
                }
            }
        }

        Text("Choose a mood", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
        Text("16 quick moods, with the full catalogue searchable.", modifier = Modifier.padding(top = 4.dp, bottom = 10.dp), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        OutlinedTextField(
            value = moodSearchQuery,
            onValueChange = { moodSearchQuery = it },
            modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp),
            singleLine = true,
            placeholder = { Text("Search all moods…") },
            leadingIcon = { SoundprintIcon(SoundprintIcons.Search, null, modifier = Modifier.size(17.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant) },
            colors = soundprintOutlinedFieldColors()
        )
        val quickMoods = if (moodSearchQuery.isBlank()) discoverLegacyMoods
            else discoverLegacyMoods.filter { moodSearchMatches(moodSearchQuery.trim(), it.id, it.title) }
        val catalogMoods = if (moodSearchQuery.isBlank()) emptyList()
            else SoundprintMood.entries.filter { candidateMood: SoundprintMood -> moodSearchMatches(moodSearchQuery.trim(), candidateMood.id, candidateMood.title) }
        FlowRow(
            maxItemsInEachRow = 4,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(7.dp)
        ) {
            quickMoods.forEach { mood ->
                val active = selectedLegacyMood == mood.id
                Row(
                    modifier = Modifier.weight(1f).clip(CircleShape)
                        .background(if (active) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.82f))
                        .clickable {
                            selectedMood = null
                            selectedLegacyMood = mood.id
                            if (!scan.running) scanner.startScan()
                        }
                        .padding(horizontal = 6.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center
                ) {
                    Text(
                        mood.title,
                        fontSize = 10.sp,
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                        color = if (active) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            catalogMoods.forEach { mood ->
                val active = selectedMood == mood
                Row(
                    modifier = Modifier.weight(1f).clip(CircleShape)
                        .background(if (active) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.82f))
                        .clickable {
                            selectedLegacyMood = null
                            selectedMood = mood
                            if (!scan.running) scanner.startScan()
                        }
                        .padding(horizontal = 6.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center
                ) {
                    SoundprintIcon(
                        moodIcon(mood),
                        contentDescription = null,
                        modifier = Modifier.size(12.dp),
                        tint = if (active) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.width(3.dp))
                    Text(
                        mood.title,
                        fontSize = 10.sp,
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                        color = if (active) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            if (quickMoods.isEmpty() && catalogMoods.isEmpty()) {
                Text("No moods match that search.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (scan.modelDownloadRequired) {
            Column(Modifier.fillMaxWidth().padding(top = 20.dp, bottom = 10.dp)) {
                Text("One-time CLAP2 model download", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
                Text(
                    "Mood discovery needs a one-time ${scan.modelDownloadBytes?.let { "${(it + 999_999L) / 1_000_000L} MB" } ?: "about 200 MB"} download. Download it once while online; analysis then runs on this device without internet. Wi-Fi is recommended.",
                    modifier = Modifier.padding(top = 5.dp),
                    fontSize = 12.sp, lineHeight = 18.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Button(
                    onClick = { scanner.startScan(allowModelDownload = true) },
                    modifier = Modifier.padding(top = 11.dp)
                ) { Text("Download model and analyse") }
            }
        }

        if (scan.running && scan.downloadingModel) {
            Column(Modifier.fillMaxWidth().padding(top = 14.dp, bottom = 8.dp)) {
                Text("Downloading offline model · ${scan.modelPercent}%", fontSize = 12.sp, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onSurface)
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth().padding(top = 7.dp))
                Text(scan.message, modifier = Modifier.padding(top = 5.dp), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }

        if (selectedMood != null || selectedLegacyMood != null) {
            val selectedMoodTitle = selectedMood?.title
                ?: discoverLegacyMoods.firstOrNull { it.id == selectedLegacyMood }?.title.orEmpty()
            Spacer(Modifier.height(24.dp))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("PICKED FOR THIS MOOD", fontSize = 10.sp, letterSpacing = 1.2.sp, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
                    Text(selectedMoodTitle, modifier = Modifier.padding(top = 3.dp), fontSize = 21.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
                }
                if (recommendations.isNotEmpty()) {
                    TextButton(onClick = { playback.playTracks(recommendations.map { it.first }) }) { SoundprintIcon(SoundprintIcons.Play, null); Text("Play all") }
                    TextButton(onClick = { playback.playTracks(recommendations.map { it.first }, shuffle = true, randomStart = true) }) { SoundprintIcon(SoundprintIcons.Shuffle, null) }
                }
            }
            if (recommendations.isEmpty()) {
                Column(Modifier.fillMaxWidth().padding(vertical = 16.dp)) {
                    when {
                        recommendationsLoading -> {
                            Text("Comparing your cached songs with this vibe…", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        recommendationError != null -> {
                            Text("Couldn't refresh these mood matches: ${recommendationError}", fontSize = 13.sp, color = MaterialTheme.colorScheme.error)
                        }
                        scan.modelDownloadRequired -> {
                            Text("Download the offline model above to start matching your songs.", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        scan.running || (scan.pending > 0 && scan.stage != "Error") -> {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                                Text("Finding your matches…", fontSize = 13.sp, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onSurface)
                            }
                            Text(
                                "Your songs appear here as the library analysis finishes. You can leave Discover; completed results are saved.",
                                modifier = Modifier.padding(top = 7.dp),
                                fontSize = 11.sp, lineHeight = 16.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        scan.stage == "Error" -> {
                            Text("Couldn't finish analysing your library.", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurface)
                            Text(scan.message, modifier = Modifier.padding(top = 5.dp), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            TextButton(onClick = { scanner.startScan(allowModelDownload = true) }) { Text("Try again") }
                        }
                        tracks.isEmpty() -> Text("Add music to your library to discover songs by mood.", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        else -> Text("No strong matches for this mood yet. Try another mood.", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            } else {
                recommendations.forEachIndexed { index, (track, score) ->
                    Row(Modifier.fillMaxWidth().clickable { playback.playTracks(recommendations.map { it.first }, startIndex = index) }.padding(vertical = 11.dp), verticalAlignment = Alignment.CenterVertically) {
                        SoundprintIcon(SoundprintIcons.Music2, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(21.dp))
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(track.title, fontSize = 13.sp, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(track.artist, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        if (track.isFavorite) {
                            SoundprintFavoriteIcon(filled = true, modifier = Modifier.size(14.dp), tint = MaterialTheme.colorScheme.primary)
                            Spacer(Modifier.width(6.dp))
                        }
                        var expanded by remember(track.id) { mutableStateOf(false) }
                        androidx.compose.foundation.layout.Box {
                            Text("···", modifier = Modifier.clickable { expanded = true }.padding(8.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                            DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                                DropdownMenuItem(text = { Text("Song insights") }, onClick = { expanded = false; insightTrackId = if (insightTrackId == track.id) null else track.id })
                                DropdownMenuItem(text = { Text("Change mood") }, onClick = { expanded = false; editingTrack = track })
                                if (corrections.containsKey(track.id)) DropdownMenuItem(text = { Text("Reset correction") }, onClick = { scanner.removeMoodCorrection(track.id); corrections = scanner.moodCorrections(); expanded = false })
                            }
                        }
                    }
                    AnimatedVisibility(
                        visible = insightTrackId == track.id,
                        enter = expandVertically(tween(260, easing = FastOutSlowInEasing)) + fadeIn(tween(220)),
                        exit = shrinkVertically(tween(220, easing = FastOutSlowInEasing)) + fadeOut(tween(140))
                    ) {
                        val profile = profiles[track.id]
                        Column(Modifier.fillMaxWidth().padding(start = 33.dp, end = 8.dp, bottom = 10.dp)) {
                            Text("SONG INSIGHTS", fontSize = 9.sp, letterSpacing = 1.2.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary)
                            if (profile != null) {
                                Text("Primary mood · ${profile.primaryMood?.title ?: "Unclassified"}", modifier = Modifier.padding(top = 4.dp), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurface)
                                Text("Other vibes · " + profile.scores.entries.sortedByDescending { it.value }.drop(1).take(3).joinToString(" · ") { "${SoundprintMood.entries.firstOrNull { mood -> mood.id == it.key }?.title ?: it.key} ${(((it.value * 2f) - 1f).coerceIn(-1f, 1f) * 100f).toInt()}% similarity" }, modifier = Modifier.padding(top = 3.dp), fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            } else {
                                Text("This song has a manually selected mood.", modifier = Modifier.padding(top = 4.dp), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                    Spacer(Modifier.height(0.dp))
                }
            }
        }

        if (scan.failureMessages.isNotEmpty()) {
            Spacer(Modifier.height(22.dp))
            Text("SONGS WITHOUT A MATCH", fontSize = 10.sp, letterSpacing = 1.4.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurfaceVariant)
            scan.failureMessages.forEach { (id, message) ->
                val track = tracks.firstOrNull { it.id == id }
                if (track != null) {
                    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(track.title, fontSize = 13.sp, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onSurface)
                            Text(track.artist, modifier = Modifier.padding(top = 2.dp), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text("No mood match is available for this song yet.", modifier = Modifier.padding(top = 3.dp), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (track.isFavorite) {
                            SoundprintFavoriteIcon(filled = true, modifier = Modifier.size(14.dp), tint = MaterialTheme.colorScheme.primary)
                        }
                        TextButton(onClick = { editingTrack = track }) { Text("Assign mood") }
                    }
                }
            }
        }
    }

    if (editingTrack != null) {
        SoundprintAlertTab(
            context = SoundprintTabContext.LIBRARY,
            onDismissRequest = { editingTrack = null },
            title = { Text("Correct this song's mood") },
            text = {
                Column(Modifier.height(360.dp).verticalScroll(rememberScrollState())) {
                    SoundprintMood.entries.forEach { mood ->
                        TextButton(onClick = {
                            editingTrack?.let { scanner.saveMoodCorrection(it.id, mood.id) }
                            corrections = scanner.moodCorrections()
                            editingTrack = null
                        }, modifier = Modifier.fillMaxWidth()) { Text(mood.title, modifier = Modifier.fillMaxWidth()) }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { editingTrack = null }) { Text("Close") } }
        )
    }
}
