package digital.anchorstudio.soundprint

import java.util.PriorityQueue
import kotlin.math.sqrt
import kotlin.random.Random
import kotlinx.serialization.Serializable

@Serializable
internal enum class RadioRepetition { ALLOW, REDUCE, AVOID }

/** Stored as a recipe. Resolve the current library and playlist membership on each run. */
@Serializable
internal data class RadioStation(
    val artists: Set<String> = emptySet(),
    val trackIds: Set<String> = emptySet(),
    val albums: Set<String> = emptySet(),
    val genres: Set<String> = emptySet(),
    val playlistIds: Set<String> = emptySet(),
    val moods: Map<String, Float> = emptyMap(),
    val familiarity: Float = .5f,
    val variety: Float = .5f,
    val energy: Float = .5f,
    val repetition: RadioRepetition = RadioRepetition.REDUCE,
    val excludeRecent: Boolean = false,
    val minutes: Int = 60,
    val likedIds: Set<String> = emptySet(),
    val similarIds: Set<String> = emptySet(),
    val reducedArtists: Set<String> = emptySet()
) {
    val hasSeeds: Boolean get() = artists.isNotEmpty() || trackIds.isNotEmpty() ||
        albums.isNotEmpty() || genres.isNotEmpty() || playlistIds.isNotEmpty()

    // Feedback is available on basic artist radio. It cannot substitute for a missing seed.
    val requiresPro: Boolean get() = artists.size != 1 || trackIds.isNotEmpty() ||
        albums.isNotEmpty() || genres.isNotEmpty() || playlistIds.isNotEmpty() ||
        moods.isNotEmpty() || familiarity != .5f || variety != .5f || energy != .5f ||
        repetition != RadioRepetition.REDUCE || excludeRecent || minutes != 60
}

private const val RADIO_DAY_MS = 86_400_000L
private const val RADIO_BATCH = 30

/** Compact, in-memory Discover scores only. No stored audio embeddings or new analysis. */
internal fun radioProfile(profile: ClapMoodProfile?, correction: Set<String>?): FloatArray {
    val current = profile?.takeIf { it.modelVersion == CLAP_PROFILE_VERSION }
    return FloatArray(SoundprintMood.entries.size) { index ->
        clapMoodMatchScore(current, correction, SoundprintMood.entries[index].id)
            ?.takeIf { it in 0f..1f } ?: 0f
    }
}

// Use the same confidence-weighted energy estimate as smart playlists. Unknown stays neutral.
internal fun radioEnergy(scores: FloatArray): Float? {
    var total = 0f
    var weighted = 0f
    for (mood in SoundprintMood.entries) {
        val weight = CLAP_VIBE_ENERGY[mood.id]?.toFloat() ?: continue
        val similarity = scores[mood.ordinal]
        total += similarity
        weighted += similarity * weight
    }
    return if (total > 0f) weighted / total else null
}

private fun String.radioKey() = trim().lowercase()
private fun Set<String>.radioKeys() = mapTo(hashSetOf()) { it.radioKey() }.apply { remove("") }

/** Aggregate the seeds once, keeping scoring linear in library size even for large playlists. */
private class RadioInspiration {
    private val artists = hashSetOf<String>()
    private val genres = hashSetOf<String>()
    private val albums = hashSetOf<Pair<String, String>>()
    private val sum = FloatArray(SoundprintMood.entries.size)
    private val length by lazy { sqrt(sum.fold(0f) { total, value -> total + value * value }) }

    fun add(track: MusicTrack, profile: FloatArray?) {
        val artist = track.artist.radioKey()
        if (artist.isNotBlank()) artists += artist
        if (track.genre.isNotBlank()) genres += track.genre.radioKey()
        if (track.album.isNotBlank()) albums += (artist to track.album.radioKey())
        if (profile != null) for (i in sum.indices) sum[i] += profile[i]
    }

    fun affinity(track: MusicTrack, artist: String, profile: FloatArray?): Float {
        if (artists.isEmpty() && genres.isEmpty() && albums.isEmpty() && length == 0f) return 0f
        var value = if (artist in artists) .38f else 0f
        if ((artist to track.album.radioKey()) in albums) value += .13f
        if (track.genre.radioKey() in genres) value += .25f
        if (profile != null && length > 0f) {
            var dot = 0f
            var norm = 0f
            for (i in sum.indices) {
                dot += sum[i] * profile[i]
                norm += profile[i] * profile[i]
            }
            if (norm > 0f) value += .24f * dot / (sqrt(norm) * length)
        }
        return value
    }
}

private data class RadioPick(val track: MusicTrack, val artist: String, val score: Float)

/**
 * Return whole tracks, without duplicates. A timed session stops at the first track ending
 * at or after its target. Continuous sessions request another batch before running dry.
 * Exclusions include the queued tail, so they still inspire matches on the next refill.
 */
internal fun rankRadio(
    station: RadioStation,
    tracks: List<MusicTrack>,
    profiles: Map<String, FloatArray>,
    playlists: Map<String, Set<String>>,
    pro: Boolean,
    historyEnabled: Boolean,
    excludeIds: Set<String> = emptySet(),
    lastArtist: String? = null,
    remainingMs: Long? = null,
    now: Long = System.currentTimeMillis(),
    random: Random = Random.Default
): List<MusicTrack> {
    if (!station.hasSeeds || (!pro && station.requiresPro)) return emptyList()
    if (station.minutes !in setOf(0, 30, 60, 120) ||
        listOf(station.energy, station.familiarity, station.variety).any { it !in 0f..1f } ||
        station.moods.values.any { it !in 0f..1f }) return emptyList()

    val artists = station.artists.radioKeys()
    val genres = station.genres.radioKeys()
    val albums = station.albums.radioKeys()
    val reduced = station.reducedArtists.radioKeys()
    val seedIds = station.trackIds.toMutableSet()
    station.playlistIds.forEach { seedIds.addAll(playlists[it].orEmpty()) }
    val seeds = RadioInspiration()
    val similar = RadioInspiration()
    val liked = RadioInspiration()
    val direct = hashSetOf<String>()
    for (track in tracks) {
        if (!track.isAvailable) continue
        if (track.id in seedIds || track.artist.radioKey() in artists ||
            track.genre.radioKey() in genres || track.album.radioKey() in albums) {
            if (direct.add(track.id)) seeds.add(track, profiles[track.id])
        }
        if (track.id in station.similarIds) similar.add(track, profiles[track.id])
        if (track.id in station.likedIds) liked.add(track, profiles[track.id])
    }
    if (direct.isEmpty()) return emptyList() // Saved sources were removed.
    val weights = SoundprintMood.entries.mapNotNull { mood ->
        station.moods[mood.id]?.let { mood.ordinal to it }
    }
    val seen = hashSetOf<String>()
    val picks = mutableListOf<RadioPick>()
    for (track in tracks) {
        if (!track.isAvailable || track.id in excludeIds || !seen.add(track.id)) continue
        val played = if (historyEnabled) track.lastPlayedAt?.takeIf { it > 0 } else null
        if (station.excludeRecent && played != null && played > now - RADIO_DAY_MS) continue

        val artist = track.artist.radioKey()
        val profile = profiles[track.id]
        var score = if (track.id in direct) 1f else seeds.affinity(track, artist, profile)
        score *= 1.1f - .8f * station.variety
        score += similar.affinity(track, artist, profile) * 1.3f
        score += liked.affinity(track, artist, profile) * .5f
        if (track.id in station.likedIds) score += .3f
        if (artist in reduced) score -= 2f
        if (profile != null) {
            for ((index, weight) in weights) score += profile[index] * weight * 2f
            if (station.energy != .5f) {
                val energy = radioEnergy(profile)
                if (energy != null) score += (station.energy - .5f) * (energy - .5f) * 4f
            }
        }
        if (station.familiarity < .5f) {
            val familiar = if (track.isFavorite) 1f
                else if (historyEnabled) track.playCount.coerceIn(0, 10) / 12f else 0f
            score += (.5f - station.familiarity) * 2f * familiar
        } else if (played != null) {
            val age = ((now - played) / (90f * RADIO_DAY_MS)).coerceIn(0f, 1f)
            score += (station.familiarity - .5f) * 2f * age
        }
        score += random.nextFloat() * (.03f + station.variety * station.variety * .68f)
        picks += RadioPick(track, artist, score)
    }

    // Only the highest-ranked song per artist competes at each step. Skipping the previous
    // artist costs one extra heap operation, including at a continuous batch boundary.
    val groups = picks.sortedByDescending { it.score }.groupBy { it.artist }
    val heads = PriorityQueue<RadioPick>(compareByDescending<RadioPick> { it.score }.thenBy { it.track.id })
    val positions = hashMapOf<String, Int>()
    groups.values.forEach { heads.add(it.first()) }
    val result = mutableListOf<MusicTrack>()
    var previous = lastArtist?.radioKey()
    var left = remainingMs ?: if (station.minutes == 0) Long.MAX_VALUE else station.minutes * 60_000L
    while (heads.isNotEmpty() && left > 0 && (station.minutes != 0 || result.size < RADIO_BATCH)) {
        var pick = heads.remove()
        if (pick.artist == previous && station.repetition != RadioRepetition.ALLOW) {
            val alternative = heads.peek()
            if (station.repetition == RadioRepetition.AVOID && alternative == null) break
            if (alternative != null && (station.repetition == RadioRepetition.AVOID ||
                    alternative.score >= pick.score - .65f)) {
                heads.remove()
                heads.add(pick)
                pick = alternative
            }
        }
        result.add(pick.track)
        previous = pick.artist
        left -= pick.track.durationMs.takeIf { it > 0L } ?: 180_000L
        val next = (positions[pick.artist] ?: 0) + 1
        positions[pick.artist] = next
        groups.getValue(pick.artist).getOrNull(next)?.let { heads.add(it) }
    }
    return result
}
