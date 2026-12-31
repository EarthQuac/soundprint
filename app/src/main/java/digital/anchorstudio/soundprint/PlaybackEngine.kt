package digital.anchorstudio.soundprint

import android.content.ComponentName
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.audiofx.BassBoost
import android.media.audiofx.LoudnessEnhancer
import android.media.audiofx.Equalizer
import android.media.audiofx.DynamicsProcessing
import android.media.audiofx.EnvironmentalReverb
import android.media.audiofx.Virtualizer
import android.os.Build
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.util.LruCache
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.CommandButton
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaController
import androidx.media3.session.MediaNotification
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionToken
import androidx.core.content.ContextCompat
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Random
import com.google.common.collect.ImmutableList
import java.util.concurrent.Executor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.first

enum class SoundprintRepeatMode { OFF, ALL, ONE }

internal fun android.content.SharedPreferences.validateAuraSession(accountId: String?, entitled: Boolean): Boolean {
    if (!getBoolean("aura_mode_active", false)) return false
    if (entitled && accountId != null && accountId == getString("aura_session_account", null)) return true
    endAuraSession()
    return false
}

internal fun android.content.SharedPreferences.endAuraSession() {
    edit().remove("aura_session_account").putBoolean("aura_mode_active", false).apply()
}

internal fun auraReverbLevelForPreset(preset: String): Short = AuraPresets.find(preset).reverbLevel

internal fun shouldEnableAuraVirtualizer(headphonesConnected: Boolean, spatialAudioEnabled: Boolean): Boolean =
    headphonesConnected && spatialAudioEnabled

internal fun shouldAppendToExistingQueue(replaceQueueOverride: Boolean?, preferenceAppend: Boolean, currentQueueCount: Int): Boolean =
    !(replaceQueueOverride ?: !preferenceAppend) && currentQueueCount > 0

@UnstableApi
internal fun gaplessPreloadConfiguration(
    proEntitled: Boolean,
    gaplessEnabled: Boolean,
    stopAfterCurrent: Boolean,
    crossfadeSeconds: Int
): ExoPlayer.PreloadConfiguration =
    if (proEntitled && gaplessEnabled && !stopAfterCurrent && crossfadeSeconds <= 0) {
        ExoPlayer.PreloadConfiguration(5_000_000L) // Five seconds of the next playlist item.
    } else {
        ExoPlayer.PreloadConfiguration.DEFAULT
    }

internal fun shouldPauseAtEndOfMediaItems(proEntitled: Boolean, stopAfterCurrent: Boolean): Boolean =
    proEntitled && stopAfterCurrent

/** Legacy queue shuffle is restored only when an explicit user shuffle choice was saved. */
internal fun shouldRestoreSavedShuffle(
    savedShuffleEnabled: Boolean,
    explicitlyEnabled: Boolean,
    savedMoodShuffle: Boolean = false
): Boolean = savedShuffleEnabled && (explicitlyEnabled || savedMoodShuffle)

/** Only an explicit Shuffle action or a saved Discover mood choice may enable shuffle. */
internal fun shouldEnablePlaybackShuffle(explicitShuffle: Boolean, savedMoodShuffle: Boolean): Boolean =
    explicitShuffle || savedMoodShuffle

/** Advance to the next queued item without losing an active playback state. */
internal fun skipToNextAndPreservePlaybackState(player: Player?) {
    val activePlayer = player ?: return
    if (activePlayer.nextMediaItemIndex == C.INDEX_UNSET) return
    val shouldResume = activePlayer.playWhenReady || activePlayer.isPlaying
    activePlayer.seekToNextMediaItem()
    if (shouldResume) activePlayer.play()
}


data class PlaybackQueueSnapshot(
    val queueIds: List<String> = emptyList(),
    val currentIndex: Int = -1,
    val positionMs: Long = 0L,
    val shuffleEnabled: Boolean = false,
    val repeatMode: SoundprintRepeatMode = SoundprintRepeatMode.OFF,
    val savedAtMs: Long = 0L,
    val shuffleIndices: List<Int> = emptyList(),
    val wasPlaying: Boolean = false,
    val shuffleContextKey: String? = null
)

/**
 * Picks a fresh starting song for an explicit Shuffle action. Avoids starting with the
 * previous shuffle action's first song whenever at least one alternative is available.
 */
internal fun chooseShuffleStartIndex(
    trackIds: List<String>,
    previousStartTrackId: String?,
    currentlyPlayingTrackId: String? = null,
    random: Random = Random()
): Int {
    if (trackIds.isEmpty()) return -1
    val freshCandidates = trackIds.indices.filter {
        trackIds[it] != previousStartTrackId && trackIds[it] != currentlyPlayingTrackId
    }
    val notPreviousCandidates = trackIds.indices.filter { trackIds[it] != previousStartTrackId }
    val candidates = when {
        freshCandidates.isNotEmpty() -> freshCandidates
        notPreviousCandidates.isNotEmpty() -> notPreviousCandidates
        else -> trackIds.indices.toList()
    }
    return candidates[random.nextInt(candidates.size)]
}

data class PlaybackResumePrompt(
    val trackId: String,
    val title: String,
    val artist: String,
    val positionMs: Long
) {
    internal fun matches(currentId: String?, currentPositionMs: Long, playRequested: Boolean): Boolean =
        !playRequested && trackId.isNotBlank() && trackId == currentId &&
            positionMs > 0L && positionMs == currentPositionMs
}

internal fun shouldOfferResumePrompt(
    savedAtMs: Long,
    nowMs: Long,
    positionMs: Long,
    rememberPosition: Boolean
): Boolean = rememberPosition && positionMs > 0L && savedAtMs > 0L &&
    nowMs - savedAtMs > 30L * 60L * 1000L

/** Persists queue occurrences (including duplicate songs), the selected item and resume position. */
class PlaybackQueueStore(context: Context) {
    private val preferences = context.applicationContext.getSharedPreferences("soundprint_playback_queue", Context.MODE_PRIVATE)

    fun read(): PlaybackQueueSnapshot {
        val raw = preferences.getString(KEY_SNAPSHOT, null) ?: return PlaybackQueueSnapshot()
        return runCatching {
            val json = JSONObject(raw)
            val ids = json.optJSONArray("queueIds") ?: JSONArray()
            PlaybackQueueSnapshot(
                queueIds = (0 until ids.length()).mapNotNull { index -> ids.optString(index).takeIf(String::isNotBlank) },
                currentIndex = json.optInt("currentIndex", -1),
                positionMs = json.optLong("positionMs", 0L).coerceAtLeast(0L),
                shuffleEnabled = json.optBoolean("shuffleEnabled", false),
                repeatMode = runCatching { SoundprintRepeatMode.valueOf(json.optString("repeatMode", "OFF")) }.getOrDefault(SoundprintRepeatMode.OFF),
                savedAtMs = json.optLong("savedAtMs", 0L).coerceAtLeast(0L),
                shuffleIndices = (json.optJSONArray("shuffleIndices") ?: JSONArray()).let { array ->
                    (0 until array.length()).map { array.optInt(it, -1) }.filter { it >= 0 }
                },
                wasPlaying = json.optBoolean("wasPlaying", false),
                shuffleContextKey = json.optString("shuffleContextKey").takeIf { it.isNotBlank() && it != "null" }
            )
        }.getOrDefault(PlaybackQueueSnapshot())
    }

    fun write(snapshot: PlaybackQueueSnapshot) {
        val json = JSONObject().apply {
            put("queueIds", JSONArray(snapshot.queueIds))
            put("currentIndex", snapshot.currentIndex)
            put("positionMs", snapshot.positionMs.coerceAtLeast(0L))
            put("shuffleEnabled", snapshot.shuffleEnabled)
            put("repeatMode", snapshot.repeatMode.name)
            put("savedAtMs", System.currentTimeMillis())
            put("shuffleIndices", JSONArray(snapshot.shuffleIndices))
            put("wasPlaying", snapshot.wasPlaying)
            put("shuffleContextKey", snapshot.shuffleContextKey)
        }
        // A play request counts even while buffering. Pausing later must not revive the offer.
        val editor = preferences.edit().putString(KEY_SNAPSHOT, json.toString())
        pendingResumePrompt()?.let { prompt ->
            val currentId = snapshot.queueIds.getOrNull(snapshot.currentIndex)
            if (!prompt.matches(currentId, snapshot.positionMs, snapshot.wasPlaying)) {
                editor.remove(KEY_RESUME_PROMPT)
            }
        }
        editor.apply()
    }

    fun setShuffleContextKey(key: String?) {
        preferences.edit().putString(KEY_SHUFFLE_CONTEXT, key).apply()
    }

    fun shuffleContextKey(): String? = preferences.getString(KEY_SHUFFLE_CONTEXT, null)

    fun clear() {
        preferences.edit().remove(KEY_SNAPSHOT).remove(KEY_RESUME_PROMPT).remove(KEY_SHUFFLE_CONTEXT).apply()
    }

    fun writePendingResumePrompt(prompt: PlaybackResumePrompt) {
        val json = JSONObject().apply {
            put("trackId", prompt.trackId)
            put("title", prompt.title)
            put("artist", prompt.artist)
            put("positionMs", prompt.positionMs.coerceAtLeast(0L))
        }
        preferences.edit().putString(KEY_RESUME_PROMPT, json.toString()).apply()
    }

    fun pendingResumePrompt(): PlaybackResumePrompt? {
        val raw = preferences.getString(KEY_RESUME_PROMPT, null) ?: return null
        return runCatching {
            val json = JSONObject(raw)
            PlaybackResumePrompt(
                trackId = json.optString("trackId"),
                title = json.optString("title"),
                artist = json.optString("artist"),
                positionMs = json.optLong("positionMs", 0L).coerceAtLeast(0L)
            )
        }.getOrNull()
    }

    fun clearPendingResumePrompt() {
        if (preferences.contains(KEY_RESUME_PROMPT)) preferences.edit().remove(KEY_RESUME_PROMPT).apply()
    }

    internal fun resumePromptFor(player: Player): PlaybackResumePrompt? =
        pendingResumePrompt()?.takeIf {
            it.matches(player.currentMediaItem?.mediaId, player.currentPosition, player.playWhenReady || player.isPlaying)
        }

    internal fun consumeResumePrompt(prompt: PlaybackResumePrompt, player: Player): Boolean {
        if (resumePromptFor(player) != prompt) return false
        clearPendingResumePrompt()
        return true
    }

    private companion object {
        const val KEY_SNAPSHOT = "snapshot_v1"
        const val KEY_RESUME_PROMPT = "resume_prompt_v1"
        const val KEY_SHUFFLE_CONTEXT = "shuffle_context_key"
    }
}

internal fun playbackTitle(hasItem: Boolean, libraryTitle: String?, itemTitle: CharSequence?, sessionTitle: CharSequence?): String {
    if (!hasItem) return "Nothing playing"
    return libraryTitle?.takeIf(String::isNotBlank)
        ?: itemTitle?.toString()?.takeIf(String::isNotBlank)
        ?: sessionTitle?.toString()?.takeIf(String::isNotBlank)
        ?: "Unknown title"
}

internal fun canPublishCatalogueArtwork(uri: String?, verifiedPro: Boolean): Boolean =
    uri?.startsWith("android.resource://") != true || verifiedPro

fun MusicTrack.toSoundprintMediaItem(artworkData: ByteArray? = null): MediaItem {
    // Restored/legacy catalogue selections can remain in the local database without
    // leaking Pro artwork into the system player during initial session construction.
    val artworkAllowed = canPublishCatalogueArtwork(artworkUri, SoundprintProGate.hasVerifiedProAccess())
    val artwork = artworkUri?.takeIf { artworkAllowed }?.let { raw -> if (raw.startsWith("/")) Uri.fromFile(File(raw)) else Uri.parse(raw) }
    val metadata = MediaMetadata.Builder()
        .setTitle(title.ifBlank { "Unknown title" })
        .setArtist(artist.ifBlank { "Unknown artist" })
        .setAlbumTitle(album.ifBlank { "Soundprint" })
        .apply {
            if (artwork != null) setArtworkUri(artwork)
            if (artworkAllowed && artworkData != null && artworkData.isNotEmpty()) {
                setArtworkData(artworkData, MediaMetadata.PICTURE_TYPE_FRONT_COVER)
            }
        }
        .build()
    return MediaItem.Builder()
        .setMediaId(id)
        .setUri(Uri.parse(uri))
        .setMediaMetadata(metadata)
        .build()
}

/**
 * Owns the ExoPlayer and MediaSession for background playback.
 * Media3 handles audio focus, noisy-route changes, media notifications and lock-screen actions.
 */
@UnstableApi
class SoundprintPlaybackService : MediaSessionService() {
    private lateinit var player: ExoPlayer
    private lateinit var standbyPlayer: ExoPlayer
    private lateinit var servicePlayerListener: Player.Listener
    private lateinit var mediaSession: MediaSession
    private lateinit var queueStore: PlaybackQueueStore
    private lateinit var library: MusicLibraryManager
    private val listeningWriteQueue = java.util.ArrayDeque<Triple<String, Long, Long>>()
    private var listeningWriteInFlight = false
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val handler = Handler(Looper.getMainLooper())
    private var screenOffReceiverRegistered = false
    private val screenOffReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != Intent.ACTION_SCREEN_OFF || Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) return
            serviceScope.launch(Dispatchers.Main.immediate) {
                val enabled = runCatching { SoundprintPreferences.themeSettings(applicationContext).first().lockScreenPlayerEnabled }
                    .getOrDefault(false)
                if (enabled && ::player.isInitialized && player.isPlaying) {
                    runCatching {
                        startActivity(Intent(this@SoundprintPlaybackService, LockScreenPlayerActivity::class.java)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP))
                    }
                }
            }
        }
    }
    private val playbackOptions by lazy {
        getSharedPreferences("soundprint_playback_options", Context.MODE_PRIVATE)
    }
    private var sleepFadeStartedAt = 0L
    private var sleepLastEndAt = 0L
    private var sleepBaseVolume = 1f
    private var crossfadePending = false
    private var crossfadeActive = false
    private var crossfadeNextIndex = C.INDEX_UNSET
    private var crossfadeSourceIndex = C.INDEX_UNSET
    private var crossfadeStartElapsedMs = 0L
    private var crossfadeDurationMs = 0L
    private var crossfadeBaseVolume = 1f
    private var crossfadeQueueItems: List<MediaItem> = emptyList()
    private var loudnessEnhancer: LoudnessEnhancer? = null
    private var dynamicsProcessing: DynamicsProcessing? = null
    private var loudnessSessionId = 0
    private var standbyLoudnessEnhancer: LoudnessEnhancer? = null
    private var standbyDynamicsProcessing: DynamicsProcessing? = null
    private var standbyLoudnessSessionId = 0
    private var playlistBassBoost: BassBoost? = null
    private var playlistBassEqualizer: Equalizer? = null
    private var playlistBassSessionId = 0
    private var standbyPlaylistBassBoost: BassBoost? = null
    private var standbyPlaylistBassEqualizer: Equalizer? = null
    private var standbyPlaylistBassSessionId = 0
    private data class AuraToneEffects(
        val bassBoost: BassBoost?,
        val reverb: EnvironmentalReverb?,
        var virtualizer: Virtualizer?,
        var preset: String
    )
    private val auraToneEffects = mutableMapOf<Int, AuraToneEffects>()
    private var activeTrackId: String? = null
    private var autoEqJob: Job? = null
    private var autoEqTrack: String? = null
    private var autoEqMood: String? = null
    private var activeOccurrenceKey: String? = null
    private var activeMediaIndex = -1
    private var transitionSequence = 0L
    private var recordedOccurrenceKey: String? = null
    private var lastSamplePositionMs = 0L
    private var lastSampleElapsedMs = 0L
    private var pendingListeningMs = 0L
    private var lastPersistElapsedMs = 0L
    private var lastTrackDurationMs = 0L
    private lateinit var playbackAudioAttributes: AudioAttributes
    private var auraAudioProcessor: AuraOrbitAudioProcessor? = null
    private var standbyAuraAudioProcessor: AuraOrbitAudioProcessor? = null
    private var auraAudioManager: AudioManager? = null
    private var auraDeviceCallback: AudioDeviceCallback? = null
    private val nativePreferences by lazy {
        getSharedPreferences("soundprint_native_preferences", Context.MODE_PRIVATE)
    }
    private fun playbackIntent() = SoundprintNotificationCenter.playbackIntent(
        this, nativePreferences.getBoolean("lock_screen_player_enabled", false)
    )
    private val playerDestinationListener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == null || key == "lock_screen_player_enabled") mediaSession.setSessionActivity(playbackIntent())
    }
    private val gaplessOptionsListener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == null || key == KEY_GAPLESS_ENABLED || key == KEY_CROSSFADE_SECONDS || key == KEY_STOP_AFTER_CURRENT) {
            applyGaplessPreloading()
        }
    }
    private val auraOptionsListener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == null || key == KEY_AURA_MODE_ACTIVE || key == KEY_AURA_ORBIT_ENABLED ||
            key == KEY_AURA_ORBIT_SECONDS || key == KEY_AURA_FORCE_SPEAKER_ORBIT ||
            key == KEY_AURA_PRESET || key == KEY_SPATIAL_AUDIO_ENABLED || key == "aura_beat_sync_enabled"
        ) {
            applyAuraProcessorOptions()
        }
    }
    private val audioLabOptionsListener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == null || key in AUDIO_LAB_PREF_KEYS) applyAudioLabEqualizer()
        if (key == null || key.startsWith(AUTO_EQ_SONG_PREF_PREFIX)) {
            applySongAutoEqualizer(player.currentMediaItem?.mediaId)
        }
    }
    @Volatile private var queueRestoreFinished = false
    private var destroyed = false
    private var artworkRequestGeneration = 0L
    private val lockScreenArtworkCache = object : LruCache<String, ByteArray>(LOCK_SCREEN_ARTWORK_CACHE_KB) {
        override fun sizeOf(key: String, value: ByteArray): Int = (value.size / 1024).coerceAtLeast(1)
    }

    private val maintenance = object : Runnable {
        override fun run() {
            if (!::player.isInitialized) return
            sampleListeningTime()
            drainListeningWrites()
            val now = SystemClock.elapsedRealtime()
            if (now - lastPersistElapsedMs >= PERSIST_INTERVAL_MS) persistQueue()
            applyPlaybackOptions()
            prepareOrCheckCrossfade()
            if (player.isPlaying || crossfadePending || crossfadeActive) handler.postDelayed(this, SAMPLE_INTERVAL_MS)
        }
    }

    // Visual demand never reapplies effects or changes either player. Beat-synced
    // audio can still require analysis after the user leaves the fullscreen view.
    private var auraNeedsTempo = false
    private fun updateAuraAnalysisDemand() {
        val active = !destroyed && auraSessionActive() && (AuraAnalysisStore.visible || auraNeedsTempo)
        auraAudioProcessor?.setAnalysisEnabled(active)
        handler.removeCallbacks(auraAnalysisTicker)
        if (active && player.isPlaying) handler.post(auraAnalysisTicker) else publishEmptyAuraAnalysis()
    }

    private val auraAnalysisTicker = object : Runnable {
        override fun run() {
            if (destroyed || !::player.isInitialized || (!AuraAnalysisStore.visible && !auraNeedsTempo) ||
                !playbackOptions.getBoolean(KEY_AURA_MODE_ACTIVE, false) || !player.isPlaying
            ) {
                publishEmptyAuraAnalysis()
                return
            }
            val snapshot = auraAudioProcessor?.readAnalysisSnapshot() ?: AuraAnalysisSnapshot()
            AuraAnalysisStore.publish(snapshot)

            val selected = AuraPresets.find(playbackOptions.getString(KEY_AURA_PRESET, "Custom") ?: "Custom")
            val beatSync = if (selected.name == "Custom") playbackOptions.getBoolean("aura_beat_sync_enabled", false)
                else selected.beatSync
            val manualSeconds = if (selected.name == "Custom") {
                playbackOptions.getInt(KEY_AURA_ORBIT_SECONDS, 15).coerceIn(10, 20)
            } else selected.orbitSeconds
            val standbySeconds = if (beatSync && snapshot.confidence > 0.6f) {
                recommendedAuraOrbitSeconds(snapshot.bpm, snapshot.confidence)
            } else manualSeconds.toFloat()
            standbyAuraAudioProcessor?.setOrbitDurationSeconds(standbySeconds)
            handler.postDelayed(this, AURA_ANALYSIS_INTERVAL_MS)
        }
    }

    private fun publishEmptyAuraAnalysis() {
        AuraAnalysisStore.reset()
    }

    /** Keep secondary controls available to expanded media surfaces without crowding the compact row. */
    private fun buildMediaButtonPreferences(): List<CommandButton> {
        val shuffleButton = CommandButton.Builder(
            if (player.shuffleModeEnabled) CommandButton.ICON_SHUFFLE_ON else CommandButton.ICON_SHUFFLE_OFF
        )
            .setDisplayName(if (player.shuffleModeEnabled) "Shuffle on" else "Shuffle off")
            .setPlayerCommand(Player.COMMAND_SET_SHUFFLE_MODE)
            .setSlots(CommandButton.SLOT_BACK_SECONDARY)
            .build()
        val nextRepeatMode = when (player.repeatMode) {
            Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
            Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
            else -> Player.REPEAT_MODE_OFF
        }
        val repeatIcon = when (player.repeatMode) {
            Player.REPEAT_MODE_ALL -> CommandButton.ICON_REPEAT_ALL
            Player.REPEAT_MODE_ONE -> CommandButton.ICON_REPEAT_ONE
            else -> CommandButton.ICON_REPEAT_OFF
        }
        val repeatLabel = when (player.repeatMode) {
            Player.REPEAT_MODE_ALL -> "Repeat all"
            Player.REPEAT_MODE_ONE -> "Repeat one"
            else -> "Repeat off"
        }
        val repeatButton = CommandButton.Builder(repeatIcon)
            .setDisplayName(repeatLabel)
            .setPlayerCommand(Player.COMMAND_SET_REPEAT_MODE, nextRepeatMode)
            .setSlots(CommandButton.SLOT_OVERFLOW)
            .build()
        val closePlaybackButton = CommandButton.Builder(CommandButton.ICON_UNDEFINED)
            .setCustomIconResId(R.drawable.ic_notification_close)
            .setDisplayName("Close player")
            .setPlayerCommand(Player.COMMAND_STOP)
            .setSlots(CommandButton.SLOT_FORWARD_SECONDARY)
            .build()
        return listOf(shuffleButton, repeatButton, closePlaybackButton)
    }

    private fun updateMediaButtonPreferences() {
        if (::mediaSession.isInitialized && ::player.isInitialized) {
            mediaSession.setMediaButtonPreferences(buildMediaButtonPreferences())
        }
    }

    /**
     * Android System UI builds its lock-screen/expanded media presentation from the active
     * MediaSession metadata. Supply compressed front-cover bytes as well as the URI so SystemUI
     * does not have to open an app-private file URI (which it cannot reliably access).
     */
    private fun refreshMediaSessionArtwork(mediaItem: MediaItem?) {
        val trackId = mediaItem?.mediaId?.takeIf(String::isNotBlank)
        if (trackId == null) {
            artworkRequestGeneration++
            return
        }
        val originalMetadata = mediaItem.mediaMetadata
        val requestGeneration = ++artworkRequestGeneration
        val originalArtworkUri = originalMetadata.artworkUri?.toString()
        serviceScope.launch {
            val latestTrack = runCatching { library.ensureArtwork(trackId) ?: library.song(trackId) }.getOrNull()
            val storedArtworkUri = latestTrack?.artworkUri?.takeIf(String::isNotBlank)
            val candidate = if (latestTrack == null) originalArtworkUri else storedArtworkUri
            val resolvedArtworkUri = candidate?.takeIf {
                it.startsWith("/") || it.startsWith("file:") || SoundprintProGate.hasVerifiedProAccess()
            }
            val artworkBytes = resolvedArtworkUri?.let { loadLockScreenArtwork(it) }
                ?: originalMetadata.artworkData?.takeIf {
                    originalArtworkUri == null && candidate == null && it.size <= MAX_LOCK_SCREEN_ARTWORK_BYTES
                }
            withContext(Dispatchers.Main) {
                if (destroyed || requestGeneration != artworkRequestGeneration || !::player.isInitialized) return@withContext
                val currentIndex = player.currentMediaItemIndex
                val currentItem = player.currentMediaItem ?: return@withContext
                if (currentIndex !in 0 until player.mediaItemCount || currentItem.mediaId != trackId) return@withContext
                val currentMetadata = currentItem.mediaMetadata
                val currentUri = currentMetadata.artworkUri?.toString()
                if (currentUri == resolvedArtworkUri && currentMetadata.artworkData.contentEquals(artworkBytes)) return@withContext
                val updatedMetadata = currentMetadata.buildUpon()
                    .setArtworkUri(resolvedArtworkUri?.let { Uri.parse(it) })
                    .setArtworkData(artworkBytes, MediaMetadata.PICTURE_TYPE_FRONT_COVER)
                    .build()
                val updatedItem = currentItem.buildUpon().setMediaMetadata(updatedMetadata).build()
                // Media3 retains the active MediaSource and playback position when only metadata
                // changes, so enriching the cover does not restart or interrupt the song.
                player.replaceMediaItem(currentIndex, updatedItem)
            }
        }
    }

    /** Decode artwork off the player thread and downsample it before publishing to System UI. */
    private fun loadLockScreenArtwork(rawUri: String): ByteArray? {
        val key = when {
            rawUri.startsWith("/") -> "$rawUri:${File(rawUri).lastModified()}"
            else -> "${SoundprintProGate.cachedAccountId}:$rawUri"
        }
        lockScreenArtworkCache.get(key)?.let { return it }
        val encoded = try {
            val stream = if (rawUri.startsWith("/")) File(rawUri).inputStream()
                else contentResolver.openInputStream(Uri.parse(rawUri))
            stream?.use { input ->
                val output = ByteArrayOutputStream()
                val buffer = ByteArray(16 * 1024)
                var total = 0
                var exceededLimit = false
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    total += count
                    if (total > MAX_LOCK_SCREEN_ARTWORK_SOURCE_BYTES) {
                        exceededLimit = true
                        break
                    }
                    output.write(buffer, 0, count)
                }
                if (exceededLimit) null else output.toByteArray()
            }
        } catch (error: Exception) {
            Log.w("SoundprintPlayback", "Could not read lock-screen artwork from $rawUri.", error)
            null
        } ?: return null
        if (encoded.isEmpty()) return null

        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(encoded, 0, encoded.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val pixels = bounds.outWidth.toLong() * bounds.outHeight.toLong()
        if (pixels > MAX_LOCK_SCREEN_ARTWORK_PIXELS) return null
        var sampleSize = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sampleSize > MAX_LOCK_SCREEN_ARTWORK_DIMENSION) {
            sampleSize *= 2
        }
        val bitmap = BitmapFactory.decodeByteArray(
            encoded,
            0,
            encoded.size,
            BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                inPreferredConfig = Bitmap.Config.RGB_565
            }
        ) ?: return null
        val compressed = try {
            ByteArrayOutputStream().use { output ->
                if (!bitmap.compress(Bitmap.CompressFormat.JPEG, LOCK_SCREEN_ARTWORK_QUALITY, output)) return null
                output.toByteArray()
            }
        } finally {
            bitmap.recycle()
        }
        if (compressed.isEmpty() || compressed.size > MAX_LOCK_SCREEN_ARTWORK_BYTES) return null
        lockScreenArtworkCache.put(key, compressed)
        return compressed
    }

    override fun onCreate() {
        super.onCreate()
        ContextCompat.registerReceiver(this, screenOffReceiver, IntentFilter(Intent.ACTION_SCREEN_OFF), ContextCompat.RECEIVER_NOT_EXPORTED)
        screenOffReceiverRegistered = true
        val defaultMediaNotificationProvider = DefaultMediaNotificationProvider.Builder(this)
            .setChannelId(MEDIA_NOTIFICATION_CHANNEL_ID)
            .setChannelName(R.string.media_playback_channel_name)
            .build()
            .apply { setSmallIcon(R.drawable.ic_stat_notification) }
        setMediaNotificationProvider(object : MediaNotification.Provider {
            private fun applyAccent(notification: MediaNotification): MediaNotification {
                notification.notification.color = SoundprintNotificationCenter.accentColor(this@SoundprintPlaybackService)
                notification.notification.contentIntent = playbackIntent()
                return notification
            }

            override fun createNotification(
                mediaSession: MediaSession,
                mediaButtonPreferences: ImmutableList<CommandButton>,
                actionFactory: MediaNotification.ActionFactory,
                onNotificationChangedCallback: MediaNotification.Provider.Callback
            ): MediaNotification = applyAccent(
                defaultMediaNotificationProvider.createNotification(
                    mediaSession,
                    mediaButtonPreferences,
                    actionFactory,
                    MediaNotification.Provider.Callback { changed ->
                        onNotificationChangedCallback.onNotificationChanged(applyAccent(changed))
                    }
                )
            )

            override fun handleCustomCommand(session: MediaSession, action: String, extras: android.os.Bundle): Boolean =
                defaultMediaNotificationProvider.handleCustomCommand(session, action, extras)

            override fun getNotificationChannelInfo(): MediaNotification.Provider.NotificationChannelInfo =
                defaultMediaNotificationProvider.notificationChannelInfo
        })
        // A stop/close action should clear the media card instead of leaving an idle player notification.
        setShowNotificationForIdlePlayer(SHOW_NOTIFICATION_FOR_IDLE_PLAYER_NEVER)
        // A new service owns a new session, even when restoring the previous queue.
        // A/B comparison is transient. Clear a stale reference bypass if Android killed
        // the process while the user was listening to the comparison side.
        playbackOptions.edit()
            .remove("aura_session_account").putBoolean(KEY_AURA_MODE_ACTIVE, false)
            .putBoolean("audio_lab_ab_reference", false)
            .apply()
        queueStore = PlaybackQueueStore(this)
        // Only this service's successful restore can offer a prompt. Drop any leftover
        // before the library lookup races a new play request.
        queueStore.clearPendingResumePrompt()
        library = MusicLibraryManager.getInstance(applicationContext)
        val audioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .build()
        playbackAudioAttributes = audioAttributes
        val mainAuraProcessor = AuraOrbitAudioProcessor(analyzeAudio = true)
        // Both sinks have analyser instances because crossfade swaps their active/standby roles.
        // applyAuraProcessorOptions enables analysis only on the current foreground player.
        val standbyAuraProcessor = AuraOrbitAudioProcessor(analyzeAudio = true)
        auraAudioProcessor = mainAuraProcessor
        standbyAuraAudioProcessor = standbyAuraProcessor
        player = ExoPlayer.Builder(this)
            .setRenderersFactory(AuraRenderersFactory(this, mainAuraProcessor))
            .setAudioAttributes(audioAttributes, true)
            .setHandleAudioBecomingNoisy(true)
            .build()
        player.shuffleOrder = NoRepeatShuffleOrder(0)
        // Two players must never compete for audio focus: the standby player stays silent until a
        // crossfade hands over, otherwise Android can tell the playing track to stop.
        standbyPlayer = ExoPlayer.Builder(this)
            .setRenderersFactory(AuraRenderersFactory(this, standbyAuraProcessor))
            .setAudioAttributes(audioAttributes, false)
            .setHandleAudioBecomingNoisy(true)
            .build()
        standbyPlayer.shuffleOrder = NoRepeatShuffleOrder(0)
        mediaSession = MediaSession.Builder(this, player)
            .setSessionActivity(playbackIntent())
            .setMediaButtonPreferences(buildMediaButtonPreferences())
            .build()
        nativePreferences.registerOnSharedPreferenceChangeListener(playerDestinationListener)
        playbackOptions.registerOnSharedPreferenceChangeListener(gaplessOptionsListener)
        applyGaplessPreloading()
        playbackOptions.registerOnSharedPreferenceChangeListener(auraOptionsListener)
        playbackOptions.registerOnSharedPreferenceChangeListener(audioLabOptionsListener)
        AuraAnalysisStore.onVisibilityChanged = ::updateAuraAnalysisDemand
        registerAuraAudioDeviceCallback()
        applyAuraProcessorOptions()
        applyAudioLabEqualizer()
        serviceScope.launch(Dispatchers.Main.immediate) {
            androidx.compose.runtime.snapshotFlow { SoundprintProGate.state }.collect {
                SoundprintRadio.validate(applicationContext)
                applyGaplessPreloading()
                lockScreenArtworkCache.evictAll()
                refreshMediaSessionArtwork(player.currentMediaItem)
                if (playbackOptions.getBoolean(KEY_AURA_MODE_ACTIVE, false)) applyAuraProcessorOptions()
            }
        }
        handler.post(maintenance)
        servicePlayerListener = object : Player.Listener {
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED &&
                    (crossfadeActive || crossfadePending)) cancelCrossfade(restoreVolume = true)
                observeRadio()
                if (mediaItem == null) playbackOptions.endAuraSession()
                refreshMediaSessionArtwork(mediaItem)
                // A new item starts a fresh spatial pass, including gapless transitions.
                auraAudioProcessor?.resetForDiscontinuity()
                standbyAuraAudioProcessor?.resetForDiscontinuity()
                publishEmptyAuraAnalysis()
                applyAuraProcessorOptions()
                if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_SEEK && (crossfadeActive || crossfadePending)) {
                    cancelCrossfade(restoreVolume = true)
                }
                val nextId = mediaItem?.mediaId?.takeIf(String::isNotBlank)
                val previousId = activeTrackId
                val nextIndex = player.currentMediaItemIndex
                if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_SEEK && previousId != null &&
                    (previousId != nextId || activeMediaIndex != nextIndex)
                ) {
                    recordSkip(previousId, lastSamplePositionMs, lastTrackDurationMs)
                }
                flushListeningTime()
                activeTrackId = nextId
                applySongAutoEqualizer(nextId)
                activeMediaIndex = nextIndex
                lastTrackDurationMs = player.duration.takeIf { it != C.TIME_UNSET }?.coerceAtLeast(0L) ?: 0L
                transitionSequence += 1L
                activeOccurrenceKey = if (nextId == null) null else "${transitionSequence}:${nextIndex}:${nextId}"
                recordedOccurrenceKey = null
                lastSamplePositionMs = player.currentPosition.coerceAtLeast(0L)
                lastSampleElapsedMs = SystemClock.elapsedRealtime()
                if (player.isPlaying) recordCurrentPlayIfNeeded()
                persistQueue()
            }

            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                if (playWhenReady) queueStore.clearPendingResumePrompt()
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (isPlaying) {
                    auraSessionActive() // Recheck expiry after a pause before resuming analysis.
                    applySongAutoEqualizer(player.currentMediaItem?.mediaId)
                    if (playbackOptions.getBoolean(KEY_AURA_MODE_ACTIVE, false)) {
                        handler.removeCallbacks(auraAnalysisTicker)
                        handler.post(auraAnalysisTicker)
                    }
                    handler.removeCallbacks(maintenance)
                    handler.postDelayed(maintenance, SAMPLE_INTERVAL_MS)
                    recordCurrentPlayIfNeeded()
                    applyPlaybackOptions()
                    lastTrackDurationMs = player.duration.takeIf { it != C.TIME_UNSET }?.coerceAtLeast(0L) ?: 0L
                    lastSamplePositionMs = player.currentPosition.coerceAtLeast(0L)
                    lastSampleElapsedMs = SystemClock.elapsedRealtime()
                } else {
                    handler.removeCallbacks(auraAnalysisTicker)
                    publishEmptyAuraAnalysis()
                    if (crossfadeActive || crossfadePending) cancelCrossfade(restoreVolume = true)
                    flushListeningTime()
                    lastSampleElapsedMs = 0L
                }
                persistQueue()
            }

            override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
                // This value is written only when shuffle changes through an explicit player action
                // or a playback request. Old queues created by automatic presets are migrated off.
                playbackOptions.edit().putBoolean(KEY_USER_SHUFFLE_ENABLED, shuffleModeEnabled).apply()
                queueStore.shuffleContextKey()?.let { contextKey ->
                    getSharedPreferences("soundprint_clap_scan", Context.MODE_PRIVATE).edit()
                        .putBoolean(contextKey, shuffleModeEnabled)
                        .apply()
                }
                updateMediaButtonPreferences()
                if (shuffleModeEnabled && player.mediaItemCount > 0 &&
                    player.currentMediaItemIndex in 0 until player.mediaItemCount
                ) {
                    // Start at the current track so enabling shuffle mid-queue doesn't skip
                    // the portion of the shuffled permutation that precedes the current item.
                    player.shuffleOrder = NoRepeatShuffleOrder.startingWith(
                        player.mediaItemCount,
                        player.currentMediaItemIndex
                    )
                }
                persistQueue()
            }

            override fun onPositionDiscontinuity(
                oldPosition: Player.PositionInfo,
                newPosition: Player.PositionInfo,
                reason: Int
            ) {
                if (reason == Player.DISCONTINUITY_REASON_SEEK) {
                    queueStore.clearPendingResumePrompt()
                    auraAudioProcessor?.resetForDiscontinuity()
                    standbyAuraAudioProcessor?.resetForDiscontinuity()
                    publishEmptyAuraAnalysis()
                }
                lastSamplePositionMs = newPosition.positionMs.coerceAtLeast(0L)
                lastSampleElapsedMs = SystemClock.elapsedRealtime()
            }

            override fun onRepeatModeChanged(repeatMode: Int) {
                updateMediaButtonPreferences()
                persistQueue()
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_IDLE || playbackState == Player.STATE_ENDED) {
                    flushListeningTime()
                    playbackOptions.endAuraSession()
                }
                persistQueue()
            }

            override fun onPlayerError(error: PlaybackException) {
                Log.e("SoundprintPlayback", "Audio playback failed for ${player.currentMediaItem?.localConfiguration?.uri}.", error)
                flushListeningTime()
                persistQueue()
            }
        }
        player.addListener(servicePlayerListener)
        applyPlaybackOptions()
        val savedQueue = queueStore.read()
        serviceScope.launch {
            val tracks = if (savedQueue.queueIds.isEmpty()) emptyList() else withContext(Dispatchers.IO) { library.allSongs() }
            withContext(Dispatchers.Main) { restoreQueue(savedQueue, tracks) }
        }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession = mediaSession

    override fun onTaskRemoved(rootIntent: Intent?) {
        persistQueue()
        // Keep the foreground service alive while playback is requested, including buffering
        // and transient audio-focus interruptions where isPlaying can temporarily be false.
        if (!player.playWhenReady || player.mediaItemCount == 0) stopSelf()
        super.onTaskRemoved(rootIntent)
    }

    private fun observeRadio() {
        SoundprintRadio.observe(applicationContext, library, player) {
            if (crossfadeActive || crossfadePending) cancelCrossfade(restoreVolume = true)
        }
    }

    override fun onDestroy() {
        SoundprintRadio.clear()
        if (screenOffReceiverRegistered) {
            runCatching { unregisterReceiver(screenOffReceiver) }
            screenOffReceiverRegistered = false
        }
        AuraAnalysisStore.onVisibilityChanged = null
        playbackOptions.endAuraSession()
        destroyed = true
        handler.removeCallbacks(maintenance)
        handler.removeCallbacks(crossfadeTicker)
        handler.removeCallbacks(auraAnalysisTicker)
        artworkRequestGeneration++
        lockScreenArtworkCache.evictAll()
        publishEmptyAuraAnalysis()
        if (::player.isInitialized && ::standbyPlayer.isInitialized && (crossfadeActive || crossfadePending)) {
            cancelCrossfade(restoreVolume = false)
        }
        flushListeningTime()
        persistQueue()
        nativePreferences.unregisterOnSharedPreferenceChangeListener(playerDestinationListener)
        playbackOptions.unregisterOnSharedPreferenceChangeListener(gaplessOptionsListener)
        playbackOptions.unregisterOnSharedPreferenceChangeListener(auraOptionsListener)
        autoEqJob?.cancel()
        playbackOptions.unregisterOnSharedPreferenceChangeListener(audioLabOptionsListener)
        auraToneEffects.keys.toList().forEach(::releaseAuraToneEffects)
        auraDeviceCallback?.let { callback ->
            runCatching { auraAudioManager?.unregisterAudioDeviceCallback(callback) }
        }
        auraDeviceCallback = null
        auraAudioManager = null
        if (::mediaSession.isInitialized) mediaSession.release()
        if (::player.isInitialized) player.release()
        if (::standbyPlayer.isInitialized) standbyPlayer.release()
        runCatching { loudnessEnhancer?.release() }
        loudnessEnhancer = null
        runCatching { dynamicsProcessing?.release() }
        dynamicsProcessing = null
        loudnessSessionId = 0
        runCatching { standbyLoudnessEnhancer?.release() }
        standbyLoudnessEnhancer = null
        runCatching { standbyDynamicsProcessing?.release() }
        standbyDynamicsProcessing = null
        standbyLoudnessSessionId = 0
        runCatching { playlistBassBoost?.release() }
        playlistBassBoost = null
        runCatching { playlistBassEqualizer?.release() }
        playlistBassEqualizer = null
        playlistBassSessionId = 0
        runCatching { standbyPlaylistBassBoost?.release() }
        standbyPlaylistBassBoost = null
        runCatching { standbyPlaylistBassEqualizer?.release() }
        standbyPlaylistBassEqualizer = null
        standbyPlaylistBassSessionId = 0
        drainListeningWrites()
        // Let queued history writes finish, then stop the scope so nothing outlives the service.
        val writesRunning = synchronized(listeningWriteQueue) { listeningWriteInFlight }
        if (!writesRunning) serviceScope.cancel()
        super.onDestroy()
    }

    private fun registerAuraAudioDeviceCallback() {
        val manager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        auraAudioManager = manager
        updateAuraOutputLatency(manager)
        val callback = object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(addedDevices: Array<AudioDeviceInfo>) {
                if (!destroyed) updateAuraOutputRoute()
            }

            override fun onAudioDevicesRemoved(removedDevices: Array<AudioDeviceInfo>) {
                if (!destroyed) updateAuraOutputRoute()
            }
        }
        auraDeviceCallback = callback
        runCatching { manager.registerAudioDeviceCallback(callback, handler) }
            .onFailure { Log.w("SoundprintPlayback", "Could not register Aura output-device callback; using the initial output scan.", it) }
        updateAuraOutputRoute()
    }

    private fun updateAuraOutputLatency(manager: AudioManager) {
        val sampleRate = manager.getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE)?.toIntOrNull() ?: 48_000
        val framesPerBuffer = manager.getProperty(AudioManager.PROPERTY_OUTPUT_FRAMES_PER_BUFFER)?.toIntOrNull() ?: 1_024
        val estimate = (framesPerBuffer * 3f / sampleRate.coerceAtLeast(1)).coerceIn(0.025f, 0.120f)
        auraAudioProcessor?.setEstimatedOutputLatencySeconds(estimate)
        standbyAuraAudioProcessor?.setEstimatedOutputLatencySeconds(estimate)
    }

    private fun updateAuraOutputRoute() {
        if (destroyed) return
        val manager = auraAudioManager ?: return
        updateAuraOutputLatency(manager)
        val headphonesConnected = runCatching {
            // GET_DEVICES_OUTPUTS already returns output devices. Avoid AudioDeviceInfo.isSink,
            // which is unavailable on some supported API 26-27 devices.
            manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { device ->
                AuraOutputRouting.isHeadphoneOutput(device.type)
            }
        }.getOrDefault(false)
        if (playbackOptions.getBoolean(KEY_AURA_HEADPHONES_CONNECTED, false) != headphonesConnected) {
            playbackOptions.edit()
                .putBoolean(KEY_AURA_HEADPHONES_CONNECTED, headphonesConnected)
                .apply()
        }
        applyAuraProcessorOptions()
    }

    private fun auraSessionActive(): Boolean {
        if (!playbackOptions.getBoolean(KEY_AURA_MODE_ACTIVE, false)) return false
        // An in-flight refresh retains the verified grant. An account change clears it.
        return playbackOptions.validateAuraSession(SoundprintProGate.cachedAccountId, SoundprintProGate.hasPro)
    }

    private fun applyAuraProcessorOptions() {
        val selectedName = playbackOptions.getString(KEY_AURA_PRESET, "Custom") ?: "Custom"
        val preset = AuraPresets.find(selectedName)
        val auraActive = auraSessionActive() && preset.name != "Off"
        val orbitEnabled = auraActive && (preset.name != "Custom" || playbackOptions.getBoolean(KEY_AURA_ORBIT_ENABLED, true))
        val headphonesConnected = playbackOptions.getBoolean(KEY_AURA_HEADPHONES_CONNECTED, false)
        val forceOrbitOnSpeakers = playbackOptions.getBoolean(KEY_AURA_FORCE_SPEAKER_ORBIT, false)
        val orbitSeconds = if (preset.name == "Custom") playbackOptions.getInt(KEY_AURA_ORBIT_SECONDS, 15).coerceIn(10, 20) else preset.orbitSeconds
        val beatSync = if (preset.name == "Custom") playbackOptions.getBoolean("aura_beat_sync_enabled", false) else preset.beatSync
        val softFilter = if (preset.name == "Dreamspace") 0.82f else 1f
        auraAudioProcessor?.apply {
            setOrbitDurationSeconds(orbitSeconds)
            setBeatSyncEnabled(beatSync)
            setLowPassSoftening(softFilter)
            setOutputMode(headphonesConnected, forceOrbitOnSpeakers)
            setEnabled(orbitEnabled)
        }
        standbyAuraAudioProcessor?.apply {
            setOrbitDurationSeconds(orbitSeconds)
            setBeatSyncEnabled(beatSync)
            setLowPassSoftening(softFilter)
            setAnalysisEnabled(false)
            setOutputMode(headphonesConnected, forceOrbitOnSpeakers)
            setEnabled(orbitEnabled)
        }
        if (::player.isInitialized) player.setPlaybackSpeed(AuraPresets.playbackSpeed(preset.name, auraActive))
        if (::standbyPlayer.isInitialized) standbyPlayer.setPlaybackSpeed(AuraPresets.playbackSpeed(preset.name, auraActive))
        auraNeedsTempo = orbitEnabled && beatSync
        updateAuraAnalysisDemand()
        applyAuraToneEffects()
    }

    /**
     * Tone effects are session-bound, so attach them to BOTH ExoPlayer sessions. The standby
     * player receives the same Aura tone during crossfade instead of briefly sounding dry.
     */
    private fun applyAuraToneEffects() {
        if (!::player.isInitialized || destroyed) return
        val selectedName = playbackOptions.getString(KEY_AURA_PRESET, "Custom") ?: "Custom"
        val preset = AuraPresets.find(selectedName)
        val enabled = auraSessionActive() && preset.name != "Off"
        val headphonesConnected = playbackOptions.getBoolean(KEY_AURA_HEADPHONES_CONNECTED, false)
        // Keep the optional virtualizer out of speaker fallback; bass and reverb remain active.
        val spatial = shouldEnableAuraVirtualizer(
            headphonesConnected,
            playbackOptions.getBoolean(KEY_SPATIAL_AUDIO_ENABLED, false)
        )
        val sessionIds = buildSet {
            player.audioSessionId.takeIf { it > 0 }?.let { add(it) }
            if (::standbyPlayer.isInitialized) standbyPlayer.audioSessionId.takeIf { it > 0 }?.let { add(it) }
        }
        val staleIds = auraToneEffects.keys.filter { it !in sessionIds || !enabled }
        staleIds.forEach { id -> releaseAuraToneEffects(id) }
        if (!enabled) return
        sessionIds.forEach { id ->
            val effects = auraToneEffects[id] ?: createAuraToneEffects(id, preset).also { auraToneEffects[id] = it }
            runCatching {
                effects.bassBoost?.apply {
                    setStrength(preset.bassBoost)
                    this.enabled = true
                }
            }.onFailure { Log.w("SoundprintAura", "Could not update Aura bass for audio session $id.", it) }
            runCatching {
                effects.reverb?.apply {
                    reverbLevel = preset.reverbLevel
                    roomLevel = (-1800).toShort()
                    this.enabled = true
                }
            }.onFailure { Log.w("SoundprintAura", "Could not update Aura reverb for audio session $id.", it) }
            if (spatial) {
                if (effects.virtualizer == null) {
                    effects.virtualizer = createAuraVirtualizer(id, preset)
                }
                runCatching {
                    effects.virtualizer?.apply {
                        setStrength((if (preset.name == "Dreamspace") 650 else 350).toShort())
                        this.enabled = true
                    }
                }.onFailure { Log.w("SoundprintAura", "Could not update Aura virtualizer for audio session $id.", it) }
            } else {
                runCatching { effects.virtualizer?.enabled = false }
            }
            effects.preset = preset.name
        }
    }

    private fun createAuraToneEffects(sessionId: Int, preset: AuraPreset): AuraToneEffects {
        val bass = runCatching {
            BassBoost(0, sessionId).also { effect ->
                try {
                    if (!effect.hasControl() || !effect.strengthSupported) {
                        throw IllegalStateException("BassBoost is unavailable on this audio session")
                    }
                    effect.setStrength(preset.bassBoost)
                    effect.enabled = true
                } catch (failure: Throwable) {
                    runCatching { effect.release() }
                    throw failure
                }
            }
        }.onFailure { Log.w("SoundprintAura", "Bass enhancement unavailable for session $sessionId.", it) }.getOrNull()
        val reverb = runCatching {
            EnvironmentalReverb(0, sessionId).also { effect ->
                try {
                    if (!effect.hasControl()) {
                        throw IllegalStateException("Environmental reverb is unavailable on this audio session")
                    }
                    effect.reverbLevel = preset.reverbLevel
                    effect.roomLevel = (-1800).toShort()
                    effect.enabled = true
                } catch (failure: Throwable) {
                    runCatching { effect.release() }
                    throw failure
                }
            }
        }.onFailure { Log.w("SoundprintAura", "Environmental reverb unavailable for session $sessionId.", it) }.getOrNull()
        return AuraToneEffects(bass, reverb, null, preset.name)
    }

    private fun createAuraVirtualizer(sessionId: Int, preset: AuraPreset): Virtualizer? = runCatching {
        Virtualizer(0, sessionId).also { effect ->
            try {
                if (!effect.hasControl() || !effect.strengthSupported) {
                    throw IllegalStateException("Virtualizer is unavailable on this audio session")
                }
                effect.setStrength((if (preset.name == "Dreamspace") 650 else 350).toShort())
                effect.enabled = true
            } catch (failure: Throwable) {
                runCatching { effect.release() }
                throw failure
            }
        }
    }.onFailure { Log.w("SoundprintAura", "Device virtualizer unavailable for session $sessionId.", it) }.getOrNull()

    private fun releaseAuraToneEffects(sessionId: Int) {
        auraToneEffects.remove(sessionId)?.let { effects ->
            runCatching { effects.bassBoost?.release() }
            runCatching { effects.reverb?.release() }
            runCatching { effects.virtualizer?.release() }
        }
    }

    private fun prepareOrCheckCrossfade() {
        if (!::player.isInitialized || !::standbyPlayer.isInitialized) return
        if (crossfadeActive) return
        if (crossfadePending) {
            if (player.currentMediaItemIndex != crossfadeSourceIndex) {
                cancelCrossfade(restoreVolume = true)
                return
            }
            if (standbyPlayer.playbackState == Player.STATE_READY && standbyPlayer.playWhenReady.not()) {
                runCatching {
                    val remaining = (player.duration - player.currentPosition).coerceAtLeast(1L)
                    crossfadeDurationMs = minOf(crossfadeDurationMs, remaining)
                    standbyPlayer.volume = 0f
                    standbyPlayer.play()
                    crossfadeActive = true
                    crossfadePending = false
                    crossfadeStartElapsedMs = SystemClock.elapsedRealtime()
                    handler.removeCallbacks(crossfadeTicker)
                    handler.post(crossfadeTicker)
                }.onFailure {
                    Log.w("SoundprintPlayback", "Crossfade could not start; continuing with the normal playlist transition.", it)
                    cancelCrossfade(restoreVolume = true)
                }
            }
            return
        }

        val fadeSeconds = if (SoundprintProGate.hasPro) {
            playbackOptions.getInt(KEY_CROSSFADE_SECONDS, 0).coerceIn(0, 8)
        } else 0
        if (fadeSeconds <= 0 || !player.isPlaying ||
            player.repeatMode == Player.REPEAT_MODE_ONE ||
            playbackOptions.getBoolean(KEY_STOP_AFTER_CURRENT, false) ||
            playbackOptions.getLong(KEY_SLEEP_ENDS_AT, 0L) > 0L
        ) return
        val duration = player.duration
        if (duration <= 0L || duration == C.TIME_UNSET) return
        val nextIndex = player.nextMediaItemIndex
        if (nextIndex == C.INDEX_UNSET || nextIndex !in 0 until player.mediaItemCount) return
        val remaining = duration - player.currentPosition
        val fadeMs = fadeSeconds * 1000L
        if (remaining <= 0L || remaining > fadeMs) return

        crossfadeQueueItems = (0 until player.mediaItemCount).map { player.getMediaItemAt(it) }
        crossfadeSourceIndex = player.currentMediaItemIndex
        crossfadeNextIndex = nextIndex
        crossfadeDurationMs = minOf(fadeMs, remaining)
        crossfadeBaseVolume = player.volume.coerceIn(0f, 1f)
        runCatching {
            standbyPlayer.stop()
            standbyPlayer.clearMediaItems()
            standbyAuraAudioProcessor?.resetForDiscontinuity()
            standbyPlayer.setMediaItems(crossfadeQueueItems, nextIndex, 0L)
            standbyPlayer.shuffleOrder = player.shuffleOrder
            standbyPlayer.shuffleModeEnabled = player.shuffleModeEnabled
            standbyPlayer.repeatMode = player.repeatMode
            standbyPlayer.volume = 0f
            standbyPlayer.prepare()
            crossfadePending = true
        }.onFailure {
            Log.w("SoundprintPlayback", "Could not preload the next track for crossfade.", it)
            cancelCrossfade(restoreVolume = true)
        }
    }

    private val crossfadeTicker = object : Runnable {
        override fun run() {
            if (!crossfadeActive || !::player.isInitialized || !::standbyPlayer.isInitialized) return
            val progress = ((SystemClock.elapsedRealtime() - crossfadeStartElapsedMs).toFloat() /
                crossfadeDurationMs.coerceAtLeast(1L).toFloat()).coerceIn(0f, 1f)
            player.volume = crossfadeBaseVolume * (1f - progress)
            standbyPlayer.volume = crossfadeBaseVolume * progress
            if (progress >= 1f) {
                completeCrossfade()
            } else {
                handler.postDelayed(this, CROSSFADE_TICK_MS)
            }
        }
    }

    private fun completeCrossfade() {
        if (!crossfadeActive) return
        val outgoing = player
        val incoming = standbyPlayer
        val position = incoming.currentPosition.coerceAtLeast(0L)
        val nextIndex = crossfadeNextIndex
        val queueItems = crossfadeQueueItems
        val shouldResumeOutgoing = outgoing.playWhenReady || outgoing.isPlaying
        var auraProcessorsSwapped = false
        runCatching {
            outgoing.removeListener(servicePlayerListener)
            outgoing.pause()
            outgoing.volume = 0f
            mediaSession.setPlayer(incoming)
            player = incoming
            updateMediaButtonPreferences()
            standbyPlayer = outgoing
            // Keep each processor reference attached to the ExoPlayer that owns its AudioSink.
            val outgoingAuraProcessor = auraAudioProcessor
            auraAudioProcessor = standbyAuraAudioProcessor
            standbyAuraAudioProcessor = outgoingAuraProcessor
            auraProcessorsSwapped = true
            standbyPlayer.setAudioAttributes(playbackAudioAttributes, false)
            player.setAudioAttributes(playbackAudioAttributes, true)
            player.addListener(servicePlayerListener)
            player.volume = crossfadeBaseVolume
            auraAudioProcessor?.resetForDiscontinuity()
            AuraAnalysisStore.reset()
            applyAuraProcessorOptions()
            applyPlaybackOptions()
            standbyPlayer.volume = 0f
            standbyPlayer.stop()
            standbyPlayer.clearMediaItems()
            standbyAuraAudioProcessor?.resetForDiscontinuity()
            standbyPlayer.setMediaItems(queueItems, nextIndex, position)
            standbyPlayer.shuffleOrder = player.shuffleOrder
            standbyPlayer.shuffleModeEnabled = player.shuffleModeEnabled
            standbyPlayer.repeatMode = player.repeatMode
            standbyPlayer.prepare()

            flushListeningTime()
            activeTrackId = player.currentMediaItem?.mediaId
            activeMediaIndex = player.currentMediaItemIndex
            lastTrackDurationMs = player.duration.takeIf { it != C.TIME_UNSET }?.coerceAtLeast(0L) ?: 0L
            transitionSequence += 1L
            activeOccurrenceKey = activeTrackId?.let { "$transitionSequence:$activeMediaIndex:$it" }
            recordedOccurrenceKey = null
            lastSamplePositionMs = position
            lastSampleElapsedMs = SystemClock.elapsedRealtime()
            recordCurrentPlayIfNeeded()
            refreshMediaSessionArtwork(player.currentMediaItem)
            observeRadio()
            persistQueue()
        }.onFailure {
            Log.e("SoundprintPlayback", "Crossfade handover failed.", it)
            if (auraProcessorsSwapped) {
                val failedIncomingProcessor = auraAudioProcessor
                auraAudioProcessor = standbyAuraAudioProcessor
                standbyAuraAudioProcessor = failedIncomingProcessor
            }
            runCatching { mediaSession.setPlayer(outgoing) }
            player = outgoing
            standbyPlayer = incoming
            runCatching {
                standbyPlayer.setAudioAttributes(playbackAudioAttributes, false)
                player.setAudioAttributes(playbackAudioAttributes, true)
            }
            player.addListener(servicePlayerListener)
            player.volume = crossfadeBaseVolume
            auraAudioProcessor?.resetForDiscontinuity()
            AuraAnalysisStore.reset()
            applyAuraProcessorOptions()
            applyPlaybackOptions()
            standbyPlayer.removeListener(servicePlayerListener)
            standbyPlayer.pause()
            if (shouldResumeOutgoing) player.play()
        }
        crossfadeActive = false
        crossfadePending = false
        crossfadeNextIndex = C.INDEX_UNSET
        crossfadeSourceIndex = C.INDEX_UNSET
        crossfadeQueueItems = emptyList()
        handler.removeCallbacks(crossfadeTicker)
    }

    private fun cancelCrossfade(restoreVolume: Boolean) {
        handler.removeCallbacks(crossfadeTicker)
        if (::standbyPlayer.isInitialized) {
            runCatching { standbyPlayer.pause(); standbyPlayer.volume = 0f; standbyPlayer.stop(); standbyPlayer.clearMediaItems() }
        }
        if (restoreVolume && ::player.isInitialized) player.volume = crossfadeBaseVolume
        crossfadePending = false
        crossfadeActive = false
        crossfadeNextIndex = C.INDEX_UNSET
        crossfadeSourceIndex = C.INDEX_UNSET
        crossfadeQueueItems = emptyList()
    }

    private fun applyGaplessPreloading() {
        if (destroyed) return
        // Crossfade prepares its own incoming player. Do not load that item twice.
        val config = gaplessPreloadConfiguration(
            proEntitled = SoundprintProGate.isResolved && SoundprintProGate.hasPro,
            gaplessEnabled = playbackOptions.getBoolean(KEY_GAPLESS_ENABLED, false),
            stopAfterCurrent = playbackOptions.getBoolean(KEY_STOP_AFTER_CURRENT, false),
            crossfadeSeconds = playbackOptions.getInt(KEY_CROSSFADE_SECONDS, 0)
        )
        // Both players can own the queue after a crossfade handoff.
        player.setPreloadConfiguration(config)
        standbyPlayer.setPreloadConfiguration(config)
    }

    /**
     * Sleep timer state is stored outside the screen, so it survives leaving Now Playing
     * and service recreation. The final 15 seconds fade down smoothly before pausing.
     */
    private fun applyPlaybackOptions() {
        if (!::player.isInitialized) return
        val proEntitled = SoundprintProGate.hasPro
        val endAt = playbackOptions.getLong(KEY_SLEEP_ENDS_AT, 0L)
        val stopAfterCurrent = proEntitled && playbackOptions.getBoolean(KEY_STOP_AFTER_CURRENT, false)
        // Gapless being disabled must never pause the playlist. Only the explicit
        // Stop after current option may pause at an item boundary.
        val pauseAtEnd = shouldPauseAtEndOfMediaItems(proEntitled, stopAfterCurrent)
        player.pauseAtEndOfMediaItems = pauseAtEnd
        if (::standbyPlayer.isInitialized) standbyPlayer.pauseAtEndOfMediaItems = pauseAtEnd
        applyLoudnessLeveling()
        applyPlaylistBassBoost()
        applyAudioLabEqualizer()
        applyAuraToneEffects()

        val wasCrossfading = crossfadePending || crossfadeActive
        if (!proEntitled && wasCrossfading) cancelCrossfade(restoreVolume = true)
        val volumeBeforeTimer = if (wasCrossfading) crossfadeBaseVolume else player.volume
        if ((endAt > 0L || stopAfterCurrent) && wasCrossfading) {
            cancelCrossfade(restoreVolume = true)
        }
        if (endAt <= 0L) {
            val hadActiveTimer = sleepLastEndAt > 0L
            sleepFadeStartedAt = 0L
            sleepLastEndAt = 0L
            if (hadActiveTimer) player.volume = sleepBaseVolume
            return
        }
        if (sleepLastEndAt != endAt) {
            if (sleepLastEndAt == 0L) sleepBaseVolume = volumeBeforeTimer
            sleepLastEndAt = endAt
            sleepFadeStartedAt = 0L
        }
        val remaining = endAt - System.currentTimeMillis()
        if (remaining <= 0L) {
            player.pause()
            player.volume = sleepBaseVolume
            playbackOptions.edit().remove(KEY_SLEEP_ENDS_AT).apply()
            sleepFadeStartedAt = 0L
            sleepLastEndAt = 0L
            return
        }
        if (remaining <= SLEEP_FADE_MS) {
            if (sleepFadeStartedAt == 0L) sleepFadeStartedAt = System.currentTimeMillis()
            player.volume = sleepBaseVolume * (remaining.toFloat() / SLEEP_FADE_MS.toFloat()).coerceIn(0f, 1f)
        } else {
            player.volume = sleepBaseVolume
        }
    }

    /**
     * The Aura audio-processor master owns the actual ten-band PCM EQ. Send the same
     * immutable settings to both sinks so crossfades preserve the exact curve.
     */
    private fun applyAudioLabEqualizer() {
        if (!::player.isInitialized) return
        val enabled = shouldApplySoundprintEq(
            playbackOptions.getBoolean("audio_lab_enabled", true),
            playbackOptions.getBoolean("audio_lab_ab_reference", false)
        )
        val settings = SoundprintEqSettings(
            levels = readAudioLabLevels("audio_lab_eq_levels"),
            preamp = playbackOptions.getFloat("audio_lab_preamp", 0f),
            bass = playbackOptions.getFloat("audio_lab_bass", 0f),
            treble = playbackOptions.getFloat("audio_lab_treble", 0f)
        ).effective(autoEqTrack != null, autoEqMood)
        with(settings) {
            auraAudioProcessor?.setAudioLabEqualizer(enabled, levels, preamp, bass, treble)
            standbyAuraAudioProcessor?.setAudioLabEqualizer(enabled, levels, preamp, bass, treble)
        }
    }

    /** The service owns the curve, even if analysis finishes while the player UI is closed. */
    private fun applySongAutoEqualizer(trackId: String?) {
        if (!::player.isInitialized) return
        val requested = trackId?.takeIf {
            it.isNotBlank() && playbackOptions.getBoolean(soundprintAutoEqPreferenceKey(it), false)
        }
        if (requested != null && requested == autoEqTrack && autoEqJob?.isActive == true) return
        autoEqJob?.cancel()
        autoEqTrack = requested
        autoEqMood = null
        applyAudioLabEqualizer()
        if (requested == null) return
        autoEqJob = serviceScope.launch {
            library.clapProfileRevision.collect {
                val mood = runCatching {
                    library.song(requested)?.let(library::clapMoodProfile)?.primaryMood?.id
                }.getOrNull()
                withContext(Dispatchers.Main.immediate) {
                    if (!destroyed && player.currentMediaItem?.mediaId == requested && autoEqMood != mood) {
                        autoEqMood = mood
                        applyAudioLabEqualizer()
                    }
                }
            }
        }
    }

    private fun readAudioLabLevels(key: String): List<Float> =
        playbackOptions.getString(key, null)?.split(",")?.let { saved ->
            List(10) { index ->
                saved.getOrNull(index)?.toFloatOrNull()?.takeIf { it.isFinite() }?.coerceIn(-1f, 1f) ?: 0f
            }
        } ?: List(10) { 0f }

    private fun applyLoudnessLeveling() {
        if (!::player.isInitialized) return
        val enabled = SoundprintProGate.hasPro &&
            playbackOptions.getBoolean(KEY_LOUDNESS_LEVELING, false)
        applyLoudnessToSession(player.audioSessionId, enabled, standby = false)
        if (::standbyPlayer.isInitialized) {
            applyLoudnessToSession(standbyPlayer.audioSessionId, enabled, standby = true)
        }
    }

    private fun applyLoudnessToSession(sessionId: Int, enabled: Boolean, standby: Boolean) {
        if (sessionId <= 0) return
        val currentSessionId = if (standby) standbyLoudnessSessionId else loudnessSessionId
        if (currentSessionId != sessionId) {
            if (standby) {
                runCatching { standbyLoudnessEnhancer?.release() }
                runCatching { standbyDynamicsProcessing?.release() }
                standbyLoudnessEnhancer = null
                standbyDynamicsProcessing = null
            } else {
                runCatching { loudnessEnhancer?.release() }
                runCatching { dynamicsProcessing?.release() }
                loudnessEnhancer = null
                dynamicsProcessing = null
            }

            // Android 9+ provides a real multi-band compressor and limiter. This reduces
            // dynamic-range jumps instead of merely applying a fixed gain value.
            val dynamics = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) runCatching {
                DynamicsProcessing(0, sessionId, null).also { effect ->
                    if (!effect.hasControl()) {
                        effect.release()
                        throw IllegalStateException("Dynamics processing is not controllable on this session")
                    }
                    effect.enabled = enabled
                }
            }.onFailure {
                Log.w("SoundprintPlayback", "Dynamics processing unavailable; using the loudness gain fallback.", it)
            }.getOrNull() else null

            val fallback = if (dynamics == null) runCatching {
                LoudnessEnhancer(sessionId).also { effect ->
                    if (!effect.hasControl()) {
                        effect.release()
                        throw IllegalStateException("Loudness enhancer is not controllable on this session")
                    }
                    effect.setTargetGain(250)
                    effect.enabled = enabled
                }
            }.onFailure {
                Log.w("SoundprintPlayback", "Loudness leveling could not attach to this audio session.", it)
            }.getOrNull() else null

            if (standby) {
                standbyDynamicsProcessing = dynamics
                standbyLoudnessEnhancer = fallback
                standbyLoudnessSessionId = sessionId
            } else {
                dynamicsProcessing = dynamics
                loudnessEnhancer = fallback
                loudnessSessionId = sessionId
            }
        } else {
            runCatching {
                if (standby) {
                    standbyDynamicsProcessing?.enabled = enabled
                    standbyLoudnessEnhancer?.enabled = enabled
                } else {
                    dynamicsProcessing?.enabled = enabled
                    loudnessEnhancer?.enabled = enabled
                }
            }.onFailure {
                Log.w("SoundprintPlayback", "Could not update the active loudness processor.", it)
            }
        }
    }

    /** Playlist bass is attached to both player sessions so crossfade keeps the same sound. */
    private fun applyPlaylistBassBoost() {
        if (!::player.isInitialized) return
        val entitled = SoundprintProGate.hasPro
        val enabled = entitled && playbackOptions.getBoolean("playlist_bass_boost_enabled", false)
        applyBassBoostToSession(player.audioSessionId, enabled, standby = false)
        if (::standbyPlayer.isInitialized) {
            applyBassBoostToSession(standbyPlayer.audioSessionId, enabled, standby = true)
        }
    }

    private fun applyBassBoostToSession(sessionId: Int, enabled: Boolean, standby: Boolean) {
        if (sessionId <= 0) return
        val currentSessionId = if (standby) standbyPlaylistBassSessionId else playlistBassSessionId
        if (currentSessionId != sessionId) {
            if (standby) {
                runCatching { standbyPlaylistBassBoost?.release() }
                runCatching { standbyPlaylistBassEqualizer?.release() }
                standbyPlaylistBassBoost = null
                standbyPlaylistBassEqualizer = null
            } else {
                runCatching { playlistBassBoost?.release() }
                runCatching { playlistBassEqualizer?.release() }
                playlistBassBoost = null
                playlistBassEqualizer = null
            }

            // Prefer Android's dedicated low-frequency processor when the device exposes a
            // controllable implementation. Several OEM effects silently report unsupported;
            // in that case use a session-bound Equalizer low shelf instead of a no-op toggle.
            val nativeBoost = runCatching {
                BassBoost(0, sessionId).also { effect ->
                    if (!effect.hasControl() || !effect.strengthSupported) {
                        effect.release()
                        throw IllegalStateException("BassBoost is not controllable on this audio session")
                    }
                    effect.setStrength(850.toShort())
                    effect.enabled = enabled
                }
            }.onFailure {
                Log.w("SoundprintPlayback", "Native BassBoost unavailable; using low-frequency EQ fallback.", it)
            }.getOrNull()

            val fallbackEq = if (nativeBoost == null) runCatching {
                Equalizer(0, sessionId).also { eq ->
                    if (!eq.hasControl() || eq.numberOfBands.toInt() <= 0) {
                        eq.release()
                        throw IllegalStateException("No controllable equalizer bands are available")
                    }
                    val range = eq.bandLevelRange
                    val boost = minOf(range[1].toInt(), 600).coerceAtLeast(0).toShort()
                    var configuredBands = 0
                    for (band in 0 until eq.numberOfBands.toInt()) {
                        if (eq.getCenterFreq(band.toShort()) <= 250_000) {
                            eq.setBandLevel(band.toShort(), boost)
                            configuredBands++
                        }
                    }
                    if (configuredBands == 0) {
                        eq.release()
                        throw IllegalStateException("The device equalizer exposes no bass bands")
                    }
                    eq.enabled = enabled
                }
            }.onFailure {
                Log.e("SoundprintPlayback", "Neither native BassBoost nor EQ fallback could attach to the audio session.", it)
            }.getOrNull() else null

            if (standby) {
                standbyPlaylistBassBoost = nativeBoost
                standbyPlaylistBassEqualizer = fallbackEq
                standbyPlaylistBassSessionId = sessionId
            } else {
                playlistBassBoost = nativeBoost
                playlistBassEqualizer = fallbackEq
                playlistBassSessionId = sessionId
            }
        } else {
            runCatching {
                if (standby) {
                    standbyPlaylistBassBoost?.enabled = enabled
                    standbyPlaylistBassEqualizer?.enabled = enabled
                } else {
                    playlistBassBoost?.enabled = enabled
                    playlistBassEqualizer?.enabled = enabled
                }
            }.onFailure {
                Log.w("SoundprintPlayback", "Could not update the active playlist bass processor.", it)
            }
        }
    }

    /**
     * Older builds persisted shuffle changes caused by automatic playlist presets as if
     * they were explicit user choices. Clear that ambiguous global flag once; Discover's
     * per-mood choices remain intact and are restored from their own keys.
     */
    private fun migrateLegacyShuffleChoice() {
        if (playbackOptions.getBoolean(KEY_EXPLICIT_SHUFFLE_MIGRATION, false)) return
        playbackOptions.edit()
            .putBoolean(KEY_USER_SHUFFLE_ENABLED, false)
            .putBoolean(KEY_EXPLICIT_SHUFFLE_MIGRATION, true)
            .commit()
    }

    private fun restoreQueue(saved: PlaybackQueueSnapshot, availableLibraryTracks: List<MusicTrack>) {
        if (destroyed || !::player.isInitialized) return
        try {
            restoreSavedQueue(saved, availableLibraryTracks)
        } finally {
            queueRestoreFinished = true
        }
    }

    private fun restoreSavedQueue(saved: PlaybackQueueSnapshot, availableLibraryTracks: List<MusicTrack>) {
        migrateLegacyShuffleChoice()
        // A user may tap a song while the service is still loading its saved queue.
        // Never let late queue restoration replace that newly requested playback.
        if (player.mediaItemCount > 0 || player.isPlaying) return
        if (!playbackOptions.getBoolean(KEY_RESUME_PLAYBACK, true)) {
            queueStore.clear()
            return
        }
        if (saved.queueIds.isEmpty()) return
        val cutoffSeconds = SoundprintImportPreferences.playbackCutoffSeconds(this)
        val availableTracks = availableLibraryTracks.associateBy { it.id }
        val resolved = saved.queueIds.mapIndexedNotNull { oldIndex, id ->
            availableTracks[id]?.takeUnless { isShortTrack(it.durationMs, cutoffSeconds) }?.let { oldIndex to it }
        }
        if (resolved.isEmpty()) {
            queueStore.clear()
            return
        }
        val requestedIndex = saved.currentIndex.coerceIn(0, saved.queueIds.lastIndex)
        val restoredIndex = resolved.indexOfFirst { it.first == requestedIndex }
            .takeIf { it >= 0 }
            ?: resolved.indexOfFirst { it.first > requestedIndex }.takeIf { it >= 0 }
            ?: resolved.lastIndex
        // Discover stores an independent explicit choice for each mood. Other queues
        // restore shuffle only when the user explicitly enabled it outside Discover.
        val savedMoodShuffle = saved.shuffleContextKey?.let { key ->
            getSharedPreferences("soundprint_clap_scan", Context.MODE_PRIVATE).getBoolean(key, false)
        } ?: false
        val explicitlyEnabled = playbackOptions.getBoolean(KEY_USER_SHUFFLE_ENABLED, false)
        player.repeatMode = saved.repeatMode.toPlayerRepeatMode()
        // Match Cadence: remember the position only when enabled. If the app has been
        // away for more than 30 minutes, ask whether to continue or restart.
        val sameTrack = resolved[restoredIndex].first == requestedIndex
        val rememberPosition = playbackOptions.getBoolean(KEY_REMEMBER_POSITION, true)
        val resumeAtMs = if (sameTrack && rememberPosition) saved.positionMs else 0L
        val offerResumePrompt = sameTrack && rememberPosition && resumeAtMs > 0L && shouldOfferResumePrompt(
            saved.savedAtMs,
            System.currentTimeMillis(),
            resumeAtMs,
            rememberPosition
        )
        player.setMediaItems(resolved.map { it.second.toSoundprintMediaItem() }, restoredIndex, resumeAtMs)
        val restoredShuffleIndices = saved.shuffleIndices.mapNotNull { savedIndex ->
            resolved.indexOfFirst { it.first == savedIndex }.takeIf { it >= 0 }
        }
        player.shuffleOrder = NoRepeatShuffleOrder.fromOrder(resolved.size, restoredShuffleIndices)
        player.shuffleModeEnabled = shouldRestoreSavedShuffle(saved.shuffleEnabled, explicitlyEnabled, savedMoodShuffle)
        player.prepare()
        if (offerResumePrompt && !player.playWhenReady) {
            val track = resolved[restoredIndex].second
            queueStore.writePendingResumePrompt(
                PlaybackResumePrompt(track.id, track.title, track.artist, resumeAtMs)
            )
        } else if (saved.wasPlaying && !offerResumePrompt) player.play()
        refreshMediaSessionArtwork(player.currentMediaItem)
        activeTrackId = player.currentMediaItem?.mediaId
        activeMediaIndex = restoredIndex
        activeOccurrenceKey = if (activeTrackId == null) null else "restored:${restoredIndex}:${activeTrackId}"
    }

    private fun persistQueue() {
        if (!::player.isInitialized) return
        // Until the saved queue has been restored, an empty player must not wipe it from storage.
        if (!queueRestoreFinished && player.mediaItemCount == 0) return
        val ids = (0 until player.mediaItemCount).map { player.getMediaItemAt(it).mediaId }
        if (ids.isEmpty()) {
            queueStore.clear()
            return
        }
        queueStore.write(
            PlaybackQueueSnapshot(
                queueIds = ids,
                currentIndex = player.currentMediaItemIndex,
                positionMs = player.currentPosition.coerceAtLeast(0L),
                shuffleEnabled = player.shuffleModeEnabled,
                repeatMode = player.repeatMode.toSoundprintRepeatMode(),
                shuffleIndices = (player.shuffleOrder as? NoRepeatShuffleOrder)?.snapshotIndices().orEmpty(),
                wasPlaying = player.playWhenReady || player.isPlaying,
                shuffleContextKey = queueStore.shuffleContextKey()
            )
        )
        lastPersistElapsedMs = SystemClock.elapsedRealtime()
    }

    private fun recordCurrentPlayIfNeeded() {
        val id = player.currentMediaItem?.mediaId ?: return
        val occurrence = activeOccurrenceKey ?: "${player.currentMediaItemIndex}:${id}"
        if (recordedOccurrenceKey == occurrence) return
        recordedOccurrenceKey = occurrence
        val duration = player.duration.takeIf { it != C.TIME_UNSET }?.coerceAtLeast(0L) ?: 0L
        serviceScope.launch {
            try {
                library.recordPlay(id, 0L, duration)
            } catch (error: Exception) {
                Log.e("SoundprintPlayback", "Play statistics write failed for track $id.", error)
            }
        }
    }

    private fun recordSkip(id: String, positionMs: Long, durationMs: Long) {
        serviceScope.launch {
            try {
                library.recordSkip(id, positionMs, durationMs)
            } catch (error: Exception) {
                Log.e("SoundprintPlayback", "Skip statistics write failed for track $id.", error)
            }
        }
    }

    private fun sampleListeningTime() {
        if (!player.isPlaying) return
        val now = SystemClock.elapsedRealtime()
        val position = player.currentPosition.coerceAtLeast(0L)
        lastTrackDurationMs = player.duration.takeIf { it != C.TIME_UNSET }?.coerceAtLeast(0L) ?: lastTrackDurationMs
        val previousPosition = lastSamplePositionMs
        val elapsed = if (lastSampleElapsedMs == 0L) 0L else now - lastSampleElapsedMs
        val delta = position - previousPosition
        if (activeTrackId != null && delta > 0L && elapsed > 0L && delta <= elapsed + 1_500L && delta <= 3_000L) {
            pendingListeningMs += delta
            if (pendingListeningMs >= LISTENING_FLUSH_MS) flushListeningTime()
        }
        lastSamplePositionMs = position
        lastSampleElapsedMs = now
    }

    private fun flushListeningTime() {
        val id = activeTrackId
        val listened = pendingListeningMs
        pendingListeningMs = 0L
        if (id != null && listened > 0L) {
            synchronized(listeningWriteQueue) {
                listeningWriteQueue.addLast(Triple(id, listened, lastTrackDurationMs))
            }
        }
        drainListeningWrites()
    }

    /** All history writes are serialized on Dispatchers.IO; transient failures are retried a few times. */
    private fun drainListeningWrites() {
        val shouldStart = synchronized(listeningWriteQueue) {
            if (listeningWriteInFlight || listeningWriteQueue.isEmpty()) false
            else {
                listeningWriteInFlight = true
                true
            }
        }
        if (!shouldStart) return
        serviceScope.launch {
            var failedAttempts = 0
            while (true) {
                val batch = synchronized(listeningWriteQueue) {
                    if (listeningWriteQueue.isEmpty()) null else listeningWriteQueue.first()
                } ?: break
                try {
                    library.recordListeningTime(batch.first, batch.second, batch.third)
                    synchronized(listeningWriteQueue) {
                        if (listeningWriteQueue.firstOrNull() == batch) listeningWriteQueue.removeFirst()
                    }
                    failedAttempts = 0
                } catch (error: Exception) {
                    failedAttempts += 1
                    // "Song not found" (the track was removed from the library) can never succeed.
                    val giveUp = error is IllegalArgumentException || failedAttempts >= MAX_LISTENING_WRITE_ATTEMPTS || destroyed
                    if (giveUp) {
                        Log.w("SoundprintPlayback", "Dropping a listening statistics write that could not be saved.", error)
                        synchronized(listeningWriteQueue) {
                            if (listeningWriteQueue.firstOrNull() == batch) listeningWriteQueue.removeFirst()
                        }
                        failedAttempts = 0
                    } else {
                        Log.e("SoundprintPlayback", "Listening statistics write failed; retrying.", error)
                        delay(5_000L)
                    }
                }
            }
            synchronized(listeningWriteQueue) { listeningWriteInFlight = false }
            if (destroyed) serviceScope.cancel()
        }
    }

    private fun SoundprintRepeatMode.toPlayerRepeatMode() = when (this) {
        SoundprintRepeatMode.ALL -> Player.REPEAT_MODE_ALL
        SoundprintRepeatMode.ONE -> Player.REPEAT_MODE_ONE
        SoundprintRepeatMode.OFF -> Player.REPEAT_MODE_OFF
    }

    private fun Int.toSoundprintRepeatMode() = when (this) {
        Player.REPEAT_MODE_ALL -> SoundprintRepeatMode.ALL
        Player.REPEAT_MODE_ONE -> SoundprintRepeatMode.ONE
        else -> SoundprintRepeatMode.OFF
    }

    private companion object {
        private val AUDIO_LAB_PREF_KEYS = setOf(
            "audio_lab_enabled", "audio_lab_eq_levels",
            "audio_lab_preamp", "audio_lab_bass", "audio_lab_treble", "audio_lab_ab_reference"
        )
        const val AUTO_EQ_SONG_PREF_PREFIX = "audio_lab_auto_song:"
        const val KEY_AURA_MODE_ACTIVE = "aura_mode_active"
        const val KEY_AURA_PRESET = "aura_preset"
        const val KEY_SPATIAL_AUDIO_ENABLED = "spatial_audio_enabled"
        const val KEY_AURA_ORBIT_ENABLED = "aura_orbit_enabled"
        const val KEY_AURA_ORBIT_SECONDS = "aura_orbit_seconds"
        const val KEY_AURA_HEADPHONES_CONNECTED = "aura_headphones_connected"
        const val KEY_AURA_FORCE_SPEAKER_ORBIT = "aura_force_speaker_orbit"
        const val AURA_ANALYSIS_INTERVAL_MS = 33L
        const val SAMPLE_INTERVAL_MS = 1_000L
        const val PERSIST_INTERVAL_MS = 5_000L
        const val LISTENING_FLUSH_MS = 10_000L
        const val RESUME_PROMPT_AFTER_MS = 30L * 60L * 1000L
        const val KEY_REMEMBER_POSITION = "remember_position"
        const val KEY_RESUME_PLAYBACK = "resume_playback"
        const val KEY_USER_SHUFFLE_ENABLED = "shuffle_user_enabled"
        const val KEY_EXPLICIT_SHUFFLE_MIGRATION = "shuffle_explicit_choice_migrated_v1"
        const val MAX_LISTENING_WRITE_ATTEMPTS = 5
        const val SLEEP_FADE_MS = 15_000L
        const val CROSSFADE_TICK_MS = 50L
        const val KEY_SLEEP_ENDS_AT = "sleep_ends_at"
        const val KEY_STOP_AFTER_CURRENT = "stop_after_current"
        const val KEY_CROSSFADE_SECONDS = "crossfade_seconds"
        const val KEY_GAPLESS_ENABLED = "gapless_enabled"
        const val KEY_LOUDNESS_LEVELING = "loudness_leveling"
        const val MEDIA_NOTIFICATION_CHANNEL_ID = "soundprint_media_playback"
        const val LOCK_SCREEN_ARTWORK_CACHE_KB = 4 * 1024
        const val MAX_LOCK_SCREEN_ARTWORK_SOURCE_BYTES = 12 * 1024 * 1024
        const val MAX_LOCK_SCREEN_ARTWORK_PIXELS = 100_000_000L
        const val MAX_LOCK_SCREEN_ARTWORK_DIMENSION = 768
        const val MAX_LOCK_SCREEN_ARTWORK_BYTES = 1024 * 1024
        const val LOCK_SCREEN_ARTWORK_QUALITY = 86
    }
}

/** Activity-side connection to the service. Screens can share one connection and observe its Player. */
class SoundprintPlaybackConnection(
    context: Context,
    private val onConnected: (MediaController) -> Unit = {},
    private val onPlayRequested: () -> Unit = {},
    private val onSessionLost: () -> Unit = {},
    private val onPlayFailed: (String) -> Unit = {}
) {
    private val appContext = context.applicationContext
    private val queueStore = PlaybackQueueStore(appContext)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val executor = Executor { command -> mainHandler.post(command) }
    @Volatile var controller: MediaController? = null
        private set
    @Volatile private var closed = false
    @Volatile private var connectionFailure: String? = null
    private data class PendingPlay(
        val tracks: List<MusicTrack>,
        val startIndex: Int,
        val shuffle: Boolean,
        val replaceQueue: Boolean?,
        val shuffleContextKey: String?,
        val radioToken: String?
    )
    private data class PendingEnqueue(val tracks: List<MusicTrack>, val next: Boolean)
    @Volatile private var pendingPlay: PendingPlay? = null
    private val pendingEnqueues = mutableListOf<PendingEnqueue>()
    private var pauseFadeRunnable: Runnable? = null
    private var pauseFadeBaseVolume = 1f

    private val future = MediaController.Builder(
        context.applicationContext,
        SessionToken(context.applicationContext, ComponentName(context, SoundprintPlaybackService::class.java))
    ).setListener(object : MediaController.Listener {
        override fun onDisconnected(controller: MediaController) {
            if (!closed) onSessionLost()
        }
    }).buildAsync()

    init {
        future.addListener({
            val connected = try {
                future.get()
            } catch (error: Exception) {
                val message = error.message?.takeIf { it.isNotBlank() }
                    ?: "SoundPrint couldn't connect to the playback service."
                connectionFailure = message
                Log.e("SoundprintPlayback", "Could not connect to the Android playback service.", error)
                val hadPendingPlay = synchronized(this) {
                    (pendingPlay != null).also { pendingPlay = null }
                }
                if (!closed) onSessionLost()
                if (hadPendingPlay && !closed) mainHandler.post { onPlayFailed(message) }
                return@addListener
            }
            if (closed) connected.release() else {
                controller = connected
                onConnected(connected)
                val queued = synchronized(this) { pendingPlay.also { pendingPlay = null } }
                if (queued != null && !closed) startPlayback(connected, queued)
                val queuedEnqueues = synchronized(this) {
                    pendingEnqueues.toList().also { pendingEnqueues.clear() }
                }
                if (!closed) queuedEnqueues.forEach { enqueueOn(connected, it) }
            }
        }, executor)
    }

    internal fun playTracks(
        tracks: List<MusicTrack>,
        startIndex: Int = 0,
        shuffle: Boolean = false,
        playlistPreset: PlaylistPlaybackPreset? = null,
        randomStart: Boolean = false,
        replaceQueue: Boolean? = null,
        shuffleContextKey: String? = null,
        openNowPlayingIfSameTrackIsPlaying: Boolean = false,
        radioToken: String? = null
    ) {
        val telemetrySpan = SoundprintTelemetry.startSpan("playback.start")
        try {
        if (tracks.isEmpty() || closed) return
        connectionFailure?.let { message ->
            mainHandler.post { if (!closed) onPlayFailed(message) }
            return
        }
        val presetEntitled = SoundprintProGate.hasPro
        val requestedIndex = startIndex.coerceIn(tracks.indices)
        val cutoffSeconds = SoundprintImportPreferences.playbackCutoffSeconds(appContext)
        val eligible = tracks.withIndex().filterNot { isShortTrack(it.value.durationMs, cutoffSeconds) }
        if (eligible.isEmpty()) {
            mainHandler.post {
                if (!closed) onPlayFailed("Every song in this mix is shorter than your current playback limit.")
            }
            return
        }

        val mappedStartIndex = eligible.indexOfFirst { it.index >= requestedIndex }.takeIf { it >= 0 } ?: eligible.lastIndex
        val selectedTrackId = eligible[mappedStartIndex].value.id
        val activePlayer = controller
        if (openNowPlayingIfSameTrackIsPlaying && activePlayer?.isPlaying == true &&
            activePlayer.currentMediaItem?.mediaId == selectedTrackId
        ) {
            mainHandler.post { if (!closed) onPlayRequested() }
            return
        }

        // Do not mutate global playback settings until a playable queue is guaranteed.
        if (playlistPreset != null && presetEntitled) applyPlaylistPreset(playlistPreset)
        else restorePlaylistPreset()

        // Playlist sound profiles must never turn shuffle on automatically. Shuffle is
        // enabled only by an explicit Shuffle action or this Discover mood's saved choice.
        val savedMoodShuffle = shuffleContextKey?.let { key ->
            appContext.getSharedPreferences("soundprint_clap_scan", Context.MODE_PRIVATE).getBoolean(key, false)
        } ?: false
        val effectiveShuffle = shouldEnablePlaybackShuffle(shuffle, savedMoodShuffle)
        if (shuffle && shuffleContextKey != null) {
            appContext.getSharedPreferences("soundprint_clap_scan", Context.MODE_PRIVATE).edit().putBoolean(shuffleContextKey, true).apply()
        }
        val playbackTracks = if (effectiveShuffle) eligible.map { it.value }.distinctBy { it.id } else eligible.map { it.value }
        val playbackStartIndex = if (effectiveShuffle && randomStart) {
            val previousShuffleStart = pausePreferences.getString(KEY_LAST_SHUFFLE_START_TRACK, null)
            chooseShuffleStartIndex(
                playbackTracks.map { it.id },
                previousStartTrackId = previousShuffleStart,
                currentlyPlayingTrackId = controller?.currentMediaItem?.mediaId
            ).coerceAtLeast(0)
                .also { selectedIndex ->
                    pausePreferences.edit()
                        .putString(KEY_LAST_SHUFFLE_START_TRACK, playbackTracks[selectedIndex].id)
                        .apply()
                }
        } else {
            playbackTracks.indexOfFirst { it.id == selectedTrackId }.coerceAtLeast(0)
        }
        if (radioToken == null) SoundprintRadio.otherPlaybackRequested()
        val request = PendingPlay(playbackTracks, playbackStartIndex, effectiveShuffle, replaceQueue, shuffleContextKey, radioToken)
        val player = controller
        if (player == null) {
            synchronized(this) {
                val connected = controller
                if (connected == null) {
                    // A tap made while MediaController is connecting must not be discarded.
                    pendingPlay = request
                    return
                }
                startPlayback(connected, request)
            }
        } else startPlayback(player, request)
        } catch (error: Throwable) {
            telemetrySpan?.recordException(error)
            telemetrySpan?.setStatus(io.opentelemetry.api.trace.StatusCode.ERROR)
            throw error
        } finally {
            telemetrySpan?.end()
        }
    }

    private fun startPlayback(player: MediaController, request: PendingPlay) {
        if (closed || request.tracks.isEmpty()) return
        if (request.radioToken != null && !SoundprintRadio.canStart(appContext, request.radioToken)) return
        runCatching {
            queueStore.clearPendingResumePrompt()
            queueStore.setShuffleContextKey(request.shuffleContextKey)
            // Apply the stored mode after a delayed MediaController connection too.
            // restorePlaylistPreset() writes the user's pre-playlist repeat mode here, so
            // a normal Play tap cannot accidentally inherit Workout/Chill repeat settings.
            if (pausePreferences.contains("playlist_repeat_mode")) {
                val repeatPreset = runCatching {
                    PlaylistRepeatPreset.valueOf(pausePreferences.getString("playlist_repeat_mode", "OFF") ?: "OFF")
                }.getOrDefault(PlaylistRepeatPreset.OFF)
                player.repeatMode = when (repeatPreset) {
                    PlaylistRepeatPreset.ALL -> Player.REPEAT_MODE_ALL
                    PlaylistRepeatPreset.ONE -> Player.REPEAT_MODE_ONE
                    PlaylistRepeatPreset.OFF -> Player.REPEAT_MODE_OFF
                }
            }
            val mediaItems = request.tracks.map { track ->
                require(track.uri.isNotBlank()) { "The selected song has no playable file location: ${track.title}" }
                val item = track.toSoundprintMediaItem()
                if (request.radioToken == null) item else item.inStation(request.radioToken)
            }
            if (shouldAppendToExistingQueue(request.replaceQueue, pausePreferences.getBoolean("replace_queue_on_play", false), player.mediaItemCount)) {
                val targetTrackId = request.tracks[request.startIndex.coerceIn(request.tracks.indices)].id
                player.shuffleModeEnabled = false
                if (request.shuffle) deduplicateQueueByMediaId(player)
                val existingIds = if (request.shuffle) {
                    (0 until player.mediaItemCount).map { player.getMediaItemAt(it).mediaId }.toSet()
                } else emptySet()
                val tracksToAppend = if (request.shuffle) request.tracks.filterNot { it.id in existingIds } else request.tracks
                if (tracksToAppend.isNotEmpty()) player.addMediaItems(tracksToAppend.map(MusicTrack::toSoundprintMediaItem))
                if (request.shuffle) {
                    val targetIndex = (0 until player.mediaItemCount).firstOrNull { player.getMediaItemAt(it).mediaId == targetTrackId }
                    if (targetIndex != null) player.seekTo(targetIndex, 0L)
                    player.shuffleModeEnabled = true
                } else {
                    val firstAddedIndex = player.mediaItemCount - tracksToAppend.size
                    player.seekTo(firstAddedIndex + request.startIndex.coerceIn(request.tracks.indices), 0L)
                }
            } else {
                if (request.radioToken != null) player.repeatMode = Player.REPEAT_MODE_OFF
                if (request.shuffle) player.shuffleModeEnabled = false
                player.setMediaItems(mediaItems, request.startIndex.coerceIn(request.tracks.indices), 0L)
                player.shuffleModeEnabled = request.shuffle
            }
            player.prepare()
            player.play()
        }.onSuccess {
            mainHandler.post {
                if (!closed) onPlayRequested()
            }
        }.onFailure { error ->
            Log.e("SoundprintPlayback", "Could not start the requested music queue.", error)
            mainHandler.post {
                if (!closed) onPlayFailed(error.message?.takeIf { it.isNotBlank() } ?: "SoundPrint could not start this mix.")
            }
        }
    }

    fun playAt(index: Int) {
        val player = controller ?: return
        if (index !in 0 until player.mediaItemCount) return
        player.seekTo(index, 0L)
        player.play()
    }

    fun toggle() {
        val player = controller ?: return
        if (!player.isPlaying) {
            cancelPauseFade(restoreVolume = false)
            player.play()
            return
        }
        if (pauseFadeRunnable != null) {
            cancelPauseFade(restoreVolume = true)
            return
        }
        val options = pausePreferences
        if (!options.getBoolean(KEY_FADE_ON_PAUSE, false)) {
            player.pause()
            return
        }
        pauseFadeBaseVolume = player.volume.coerceIn(0f, 1f)
        val startedAt = SystemClock.elapsedRealtime()
        val durationMs = PAUSE_FADE_DURATION_MS
        lateinit var fade: Runnable
        fade = Runnable {
            if (controller !== player || !player.isPlaying) {
                cancelPauseFade(restoreVolume = true)
                return@Runnable
            }
            val progress = ((SystemClock.elapsedRealtime() - startedAt).toFloat() / durationMs).coerceIn(0f, 1f)
            player.volume = pauseFadeBaseVolume * (1f - progress)
            if (progress >= 1f) {
                pauseFadeRunnable = null
                player.pause()
                player.volume = pauseFadeBaseVolume
            } else {
                mainHandler.postDelayed(fade, PAUSE_FADE_TICK_MS)
            }
        }
        pauseFadeRunnable = fade
        mainHandler.post(fade)
    }

    private val controllerContext: Context = context.applicationContext
    private val pausePreferences: android.content.SharedPreferences by lazy {
        controllerContext.getSharedPreferences("soundprint_playback_options", Context.MODE_PRIVATE)
    }

    private fun deduplicateQueueByMediaId(player: MediaController) {
        if (player.mediaItemCount < 2) return
        val currentIndex = player.currentMediaItemIndex
        val currentId = player.currentMediaItem?.mediaId
        val seen = HashSet<String>()
        if (!currentId.isNullOrBlank()) seen.add(currentId)
        for (index in player.mediaItemCount - 1 downTo 0) {
            if (index == currentIndex) continue
            val id = player.getMediaItemAt(index).mediaId
            if (id.isBlank() || !seen.add(id)) player.removeMediaItem(index)
        }
    }

    private fun cancelPauseFade(restoreVolume: Boolean) {
        pauseFadeRunnable?.let(mainHandler::removeCallbacks)
        pauseFadeRunnable = null
        if (restoreVolume) controller?.volume = pauseFadeBaseVolume
    }

    fun next() { skipToNextAndPreservePlaybackState(controller) }

    fun previous() {
        val player = controller ?: return
        if (player.currentPosition > PREVIOUS_RESTART_THRESHOLD_MS) player.seekTo(0L)
        else player.seekToPreviousMediaItem()
    }

    fun seekTo(positionMs: Long) { controller?.seekTo(positionMs.coerceAtLeast(0L)) }

    fun enqueue(tracks: List<MusicTrack>, next: Boolean = false) {
        if (tracks.isEmpty() || closed) return
        val request = PendingEnqueue(tracks.toList(), next)
        val player = controller
        if (player == null) {
            synchronized(this) {
                val connected = controller
                if (connected == null) {
                    pendingEnqueues += request
                    return
                }
                enqueueOn(connected, request)
            }
        } else enqueueOn(player, request)
    }

    private fun enqueueOn(player: MediaController, request: PendingEnqueue) {
        val cutoffSeconds = SoundprintImportPreferences.playbackCutoffSeconds(appContext)
        val eligibleTracks = request.tracks.filterNot { isShortTrack(it.durationMs, cutoffSeconds) }
        if (eligibleTracks.isEmpty()) return
        if (player.mediaItemCount == 0) {
            playTracks(eligibleTracks)
            return
        }
        val queueTracks = if (player.shuffleModeEnabled) {
            val queuedIds = (0 until player.mediaItemCount).map { player.getMediaItemAt(it).mediaId }.toSet()
            eligibleTracks.distinctBy { it.id }.filterNot { it.id in queuedIds }
        } else eligibleTracks
        if (queueTracks.isEmpty()) return
        val insertionIndex = if (request.next) (player.currentMediaItemIndex + 1).coerceAtLeast(0) else player.mediaItemCount
        player.addMediaItems(insertionIndex, queueTracks.map(MusicTrack::toSoundprintMediaItem))
    }

    /** Replace only the upcoming tracks, keeping the currently playing item untouched. */
    fun replaceUpcoming(tracks: List<MusicTrack>) {
        val player = controller ?: return
        val currentIndex = player.currentMediaItemIndex
        if (currentIndex < 0) {
            if (tracks.isNotEmpty()) playTracks(tracks)
            return
        }
        for (index in player.mediaItemCount - 1 downTo currentIndex + 1) player.removeMediaItem(index)
        val currentId = player.currentMediaItem?.mediaId
        val cutoffSeconds = SoundprintImportPreferences.playbackCutoffSeconds(appContext)
        val eligible = tracks.filterNot { isShortTrack(it.durationMs, cutoffSeconds) }
        val replacementTracks = if (player.shuffleModeEnabled) eligible.distinctBy { it.id }.filterNot { it.id == currentId } else eligible
        if (replacementTracks.isNotEmpty()) player.addMediaItems(currentIndex + 1, replacementTracks.map(MusicTrack::toSoundprintMediaItem))
    }

    fun removeFromQueue(index: Int) {
        val player = controller ?: return
        if (index in 0 until player.mediaItemCount) player.removeMediaItem(index)
    }

    fun removeTrackFromQueue(trackId: String) = removeTracksFromQueue(setOf(trackId))

    fun removeTracksFromQueue(trackIds: Set<String>) {
        val player = controller ?: return
        for (index in player.mediaItemCount - 1 downTo 0) {
            if (player.getMediaItemAt(index).mediaId in trackIds) player.removeMediaItem(index)
        }
    }

    fun moveInQueue(from: Int, to: Int) {
        val player = controller ?: return
        if (from in 0 until player.mediaItemCount && to in 0 until player.mediaItemCount && from != to) player.moveMediaItem(from, to)
    }

    fun clearQueue() { controller?.clearMediaItems() }

    fun setShuffle(enabled: Boolean) {
        val player = controller ?: return
        if (enabled) {
            deduplicateQueueByMediaId(player)
            // Reset the bag with the current track first; all other queue entries follow once.
            player.shuffleModeEnabled = false
            player.shuffleModeEnabled = true
        } else {
            player.shuffleModeEnabled = false
        }
    }

    /** Apply an explicit per-playlist Pro preset before starting that playlist's queue. */
    internal fun applyPlaylistPreset(preset: PlaylistPlaybackPreset) {
        val entitled = SoundprintProGate.hasPro
        if (!entitled) {
            restorePlaylistPreset()
            return
        }
        if (!pausePreferences.getBoolean("playlist_preset_active", false)) {
            val player = controller
            val currentRepeat = player?.repeatMode ?: Player.REPEAT_MODE_OFF
            val repeatName = when (currentRepeat) {
                Player.REPEAT_MODE_ALL -> PlaylistRepeatPreset.ALL.name
                Player.REPEAT_MODE_ONE -> PlaylistRepeatPreset.ONE.name
                else -> PlaylistRepeatPreset.OFF.name
            }
            pausePreferences.edit()
                .putBoolean("playlist_saved_shuffle", player?.shuffleModeEnabled ?: false)
                .putString("playlist_saved_repeat", repeatName)
                .putBoolean("playlist_saved_loudness_leveling", pausePreferences.getBoolean("loudness_leveling", false))
                .putBoolean("playlist_preset_active", true)
                .apply()
        }
        pausePreferences.edit()
            .putBoolean("playlist_bass_boost_enabled", entitled && preset.extraBass)
            .putBoolean("loudness_leveling", entitled && preset.loudnessLeveling)
            .putString("playlist_repeat_mode", if (entitled) preset.repeat.name else PlaylistRepeatPreset.OFF.name)
            .apply()
        controller?.let { player ->
            player.shuffleModeEnabled = entitled && preset.shuffle
            player.repeatMode = if (!entitled) Player.REPEAT_MODE_OFF else when (preset.repeat) {
                PlaylistRepeatPreset.ALL -> Player.REPEAT_MODE_ALL
                PlaylistRepeatPreset.ONE -> Player.REPEAT_MODE_ONE
                PlaylistRepeatPreset.OFF -> Player.REPEAT_MODE_OFF
            }
        }
    }

    private fun restorePlaylistPreset() {
        if (!pausePreferences.getBoolean("playlist_preset_active", false)) return
        val savedShuffle = pausePreferences.getBoolean("playlist_saved_shuffle", false)
        val savedRepeat = runCatching {
            PlaylistRepeatPreset.valueOf(pausePreferences.getString("playlist_saved_repeat", "OFF") ?: "OFF")
        }.getOrDefault(PlaylistRepeatPreset.OFF)
        val savedLoudnessLeveling = pausePreferences.getBoolean("playlist_saved_loudness_leveling", false)
        pausePreferences.edit()
            .putBoolean("playlist_bass_boost_enabled", false)
            .putBoolean("loudness_leveling", savedLoudnessLeveling)
            .putString("playlist_repeat_mode", savedRepeat.name)
            .remove("playlist_saved_loudness_leveling")
            .putBoolean("playlist_preset_active", false)
            .apply()
        controller?.let { player ->
            player.shuffleModeEnabled = savedShuffle
            player.repeatMode = when (savedRepeat) {
                PlaylistRepeatPreset.ALL -> Player.REPEAT_MODE_ALL
                PlaylistRepeatPreset.ONE -> Player.REPEAT_MODE_ONE
                PlaylistRepeatPreset.OFF -> Player.REPEAT_MODE_OFF
            }
        }
    }

    fun cycleRepeat() {
        val player = controller ?: return
        player.repeatMode = when (player.repeatMode) {
            Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
            Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
            else -> Player.REPEAT_MODE_OFF
        }
    }

    fun close() {
        closed = true
        controller?.release()
        controller = null
        if (!future.isDone) future.cancel(true)
    }

    private companion object {
        const val PREVIOUS_RESTART_THRESHOLD_MS = 4_000L
        const val PAUSE_FADE_DURATION_MS = 320L
        const val PAUSE_FADE_TICK_MS = 20L
        const val KEY_FADE_ON_PAUSE = "fade_on_pause"
        const val KEY_LAST_SHUFFLE_START_TRACK = "last_shuffle_start_track"
    }
}
