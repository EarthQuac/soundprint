package digital.anchorstudio.soundprint

import android.content.Context
import android.os.Bundle
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.json.JSONObject

private const val RADIO_KEY = "soundprint.radio.session"

internal fun MediaItem.inStation(token: String): MediaItem {
    val extras = Bundle(mediaMetadata.extras ?: Bundle.EMPTY).apply { putString(RADIO_KEY, token) }
    return buildUpon().setMediaMetadata(mediaMetadata.buildUpon().setExtras(extras).build()).build()
}

private val Player.stationToken get() = currentMediaItem?.mediaMetadata?.extras?.getString(RADIO_KEY)

/** The main thread serializes queue mutations. Only the service supplies the live player. */
internal object SoundprintRadio {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val stationState = MutableStateFlow<RadioStation?>(null)
    private val songState = MutableStateFlow<String?>(null)
    private val working = MutableStateFlow(false)
    val active = stationState.asStateFlow()
    val currentId = songState.asStateFlow()
    val busy = working.asStateFlow()

    private data class Session(val station: RadioStation, val owner: String?, val token: String = UUID.randomUUID().toString())
    private var pending: Session? = null
    private var session: Session? = null
    private var servicePlayer: Player? = null
    private var beforeEdit: (() -> Unit)? = null
    private var loading: Session? = null
    private var generation = 0L
    private fun currentOwner() = SoundprintProAccess.currentUserId()
    private fun Session.allowed(context: Context) = owner == currentOwner() &&
        SoundprintListeningPreferences.musicRecommendationsEnabled(context) &&
        (!station.requiresPro || SoundprintProGate.hasVerifiedProAccess())

    private val json = Json { ignoreUnknownKeys = true }
    private fun store(context: Context) =
        context.getSharedPreferences("soundprint_radio_${currentOwner() ?: "device"}", Context.MODE_PRIVATE)

    fun saved(context: Context): Map<String, RadioStation> = store(context).all.mapNotNull { (name, value) ->
        val data = value as? String ?: return@mapNotNull null
        runCatching { name to json.decodeFromString<RadioStation>(data) }.getOrNull()
    }.toMap().toSortedMap()

    fun save(context: Context, name: String, station: RadioStation): Boolean {
        if (!BuildConfig.RADIO_BUILDER_ENABLED) return false
        if (station.requiresPro && !SoundprintProGate.require("Radio Builder")) return false
        if (name.isBlank() || !station.hasSeeds) {
            SoundprintNotificationCenter.error("Choose a station name and inspiration")
            return false
        }
        store(context).edit().putString(name.trim(), json.encodeToString(station)).apply()
        SoundprintNotificationCenter.success("Station saved", name.trim())
        return true
    }

    fun delete(context: Context, name: String) {
        store(context).edit().remove(name).apply()
        SoundprintNotificationCenter.success("Station removed", name)
    }

    fun saveQueue(library: MusicLibraryManager, name: String) {
        val player = servicePlayer ?: return
        val live = session ?: return
        if (player.stationToken != live.token || live.owner != currentOwner()) return
        if (live.station.requiresPro && !SoundprintProGate.require("Radio Builder")) return
        val ids = player.queueIds().distinct()
        scope.launch {
            runCatching { withContext(Dispatchers.IO) { library.createPlaylist(name, ids) } }
                .onSuccess { SoundprintNotificationCenter.success("Playlist saved", name) }
                .onFailure { SoundprintNotificationCenter.error("Couldn’t save the playlist", it.message) }
        }
    }

    private fun Player.queueIds() = List(mediaItemCount) { getMediaItemAt(it).mediaId }

    private suspend fun select(
        context: Context, library: MusicLibraryManager, station: RadioStation,
        played: List<String> = emptyList(), refill: Boolean = false
    ): List<MusicTrack> = withContext(Dispatchers.IO) {
        val cutoff = SoundprintImportPreferences.playbackCutoffSeconds(context)
        val songs = library.allSongs().filter { it.uri.isNotBlank() && !isShortTrack(it.durationMs, cutoff) }
        val byId = songs.associateBy { it.id }
        val profiles = mutableMapOf<String, FloatArray>()
        val pro = SoundprintProGate.hasVerifiedProAccess()
        if (pro && station.requiresPro) {
            val prefs = context.getSharedPreferences("soundprint_clap_scan", Context.MODE_PRIVATE)
            val corrections = runCatching { JSONObject(prefs.getString("mood_corrections", null) ?: "{}") }
                .getOrDefault(JSONObject())
            library.forEachClapMoodProfile { track, profile ->
                profiles[track.id] = radioProfile(profile, corrections.optString(track.id).ifBlank { null })
            }
            for (id in corrections.keys()) if (id !in profiles && id in byId) {
                profiles[id] = radioProfile(null, corrections.getString(id))
            }
        }
        val playlists = if (station.playlistIds.isEmpty()) emptyMap() else
            library.playlists().filter { it.id in station.playlistIds }.associate { it.id to it.trackIds.toSet() }
        val history = SoundprintListeningPreferences.historyEnabled(context)
        val remaining = if (station.minutes == 0 || played.isEmpty()) null else
            station.minutes * 60_000L - played.sumOf { byId[it]?.durationMs?.takeIf { ms -> ms > 0 } ?: 180_000L }
        if (remaining != null && remaining <= 0L) return@withContext emptyList()
        fun choose(excluded: Set<String>) = rankRadio(
            station, songs, profiles, playlists, pro, history, excludeIds = excluded,
            lastArtist = played.lastOrNull()?.let { byId[it]?.artist }, remainingMs = remaining
        )
        val result = choose(played.toSet())
        if (result.isNotEmpty() || !refill) result else {
            // Small libraries may cycle once all eligible songs have played.
            choose(played.takeLast(1).toSet()).ifEmpty { choose(emptySet()) }
        }
    }

    fun start(
        context: Context, library: MusicLibraryManager, playback: SoundprintPlaybackConnection,
        station: RadioStation, retune: Boolean = false
    ) {
        if (!BuildConfig.RADIO_BUILDER_ENABLED || working.value) return
        if (station.requiresPro && !SoundprintProGate.require("Radio Builder")) return
        val app = context.applicationContext
        val original = session
        val target = if (retune) original?.copy(station = station) ?: return else Session(station, currentOwner())
        if (!target.allowed(app)) return
        val player = servicePlayer
        val index = player?.currentMediaItemIndex ?: -1
        val queue = if (retune && player != null) player.queueIds() else emptyList()
        val ticket = ++generation
        working.value = true
        scope.launch {
            try {
                val tracks = select(app, library, station, queue.take(index + 1), refill = retune && station.minutes == 0)
                if (ticket != generation || !target.allowed(app)) return@launch
                val feedbackOnly = retune && original != null && original.station.copy(
                    likedIds = station.likedIds, similarIds = station.similarIds, reducedArtists = station.reducedArtists
                ) == station
                val shortened = retune && station.minutes > 0 && original != null &&
                    (original.station.minutes == 0 || station.minutes < original.station.minutes)
                if (tracks.isEmpty() && !feedbackOnly && !shortened) {
                    SoundprintNotificationCenter.info("No songs match this station", "Try different inspiration or looser filters.")
                    return@launch
                }
                if (retune) {
                    if (player == null || session !== original || player !== servicePlayer ||
                        player.stationToken != target.token || index != player.currentMediaItemIndex || queue != player.queueIds()) {
                        SoundprintNotificationCenter.info("The queue changed", "Try tuning your station again.")
                        return@launch
                    }
                    beforeEdit?.invoke()
                    player.shuffleModeEnabled = false
                    player.replaceMediaItems(index + 1, player.mediaItemCount, tracks.map { it.toSoundprintMediaItem().inStation(target.token) })
                    session = target
                    stationState.value = station
                    SoundprintNotificationCenter.success("Station updated", if (tracks.isEmpty()) "No more matches after this song." else null)
                    observe(app, library, player, beforeEdit ?: {})
                } else {
                    pending = target
                    playback.playTracks(tracks, replaceQueue = true, radioToken = target.token)
                }
            } catch (error: Exception) {
                SoundprintNotificationCenter.error("Couldn’t tune this station", error.message)
            } finally {
                working.value = false
            }
        }
    }

    fun canStart(context: Context, token: String): Boolean =
        BuildConfig.RADIO_BUILDER_ENABLED && pending?.let { it.token == token && it.allowed(context) } == true

    fun otherPlaybackRequested() {
        generation++
        pending = null
    }

    fun validate(context: Context) {
        if (session?.allowed(context) == false) clear()
    }

    fun clear() {
        session = null
        servicePlayer = null
        beforeEdit = null
        stationState.value = null
        songState.value = null
    }

    /** Called on Media3 transitions and explicit crossfade handovers, including with no Activity. */
    fun observe(context: Context, library: MusicLibraryManager, player: Player, cancelFade: () -> Unit) {
        if (!BuildConfig.RADIO_BUILDER_ENABLED) return
        val token = player.stationToken
        pending?.takeIf { it.token == token }?.let {
            session = it
            pending = null
        }
        val live = session ?: return
        if (token != live.token || !live.allowed(context)) {
            clear()
            return
        }
        servicePlayer = player
        beforeEdit = cancelFade
        stationState.value = live.station
        songState.value = player.currentMediaItem?.mediaId
        if (live.station.minutes != 0 || loading === live || player.shuffleModeEnabled ||
            player.mediaItemCount - player.currentMediaItemIndex > 5) return
        val queue = player.queueIds()
        val app = context.applicationContext
        loading = live
        scope.launch {
            try {
                val more = select(app, library, live.station, queue, refill = true)
                val current = servicePlayer ?: return@launch
                if (more.isEmpty() || session !== live || !live.allowed(app) || current.stationToken != live.token ||
                    current.shuffleModeEnabled || current.queueIds() != queue) return@launch
                beforeEdit?.invoke()
                current.addMediaItems(more.map { it.toSoundprintMediaItem().inStation(live.token) })
                // Keep a bounded window of previous songs for Back and queue export.
                val trim = current.currentMediaItemIndex - 60
                if (trim > 0) current.removeMediaItems(0, trim)
            } catch (error: Exception) {
                if (session === live) SoundprintNotificationCenter.error("Couldn’t extend this station", error.message)
            } finally {
                if (loading === live) loading = null
            }
        }
    }
}
