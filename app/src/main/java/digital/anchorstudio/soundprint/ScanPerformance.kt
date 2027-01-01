package digital.anchorstudio.soundprint

import android.content.Context
import android.content.SharedPreferences
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.min
import kotlin.math.sqrt

internal enum class ScanMode {
    MOOD, BASIC, ADVANCED;
    val revision get() = if (this == MOOD) CLAP_PROFILE_VERSION else "pairs2-${TwinSenseFingerprint.CURRENT_VERSION}"
}

private const val EXPIRY = 45L * 86_400_000
private const val MAX_TRACK_MS = 30 * 60_000.0
internal const val BASIC_PACING_MS = 150L

/** Bounded influence EWMA, including a smoothed absolute deviation for the displayed range. */
internal class ScanRate(var count: Int = 0, var mean: Double = 0.0, var deviation: Double = 0.0) {
    fun add(value: Double) {
        if (!value.isFinite() || value <= 0 || value > 86_400_000) return
        val sample = if (count < 2) value else value.coerceIn(mean / 3, mean * 3)
        val residual = abs(sample - mean)
        count = min(count + 1, 1000)
        val weight = 1.0 / min(12, count)
        mean += weight * (sample - mean)
        if (count > 1) deviation += weight * (residual - deviation)
    }

    val uncertainty get() = if (mean <= 0) 0.0 else
        (deviation / mean + 1 / sqrt(count.toDouble() * 2)).coerceAtMost(.75)
}

/** Split extractor reads, codec work and downstream PCM consumption without another file pass. */
internal class ScanTiming {
    var readNs = 0L
    var bytes = 0L
    var decodeNs = 0L
    var signalNs = 0L
    var inferenceNs = 0L
    var fingerprintNs = 0L
    var sampleNs = 0L
    var restNs = 0L
    var sampledMs = 0L

    inline fun read(block: () -> Int): Int {
        val start = System.nanoTime()
        val size = block()
        readNs += System.nanoTime() - start
        bytes += size.coerceAtLeast(0)
        return size
    }

    inline fun signal(block: () -> Boolean): Boolean {
        val start = System.nanoTime()
        return block().also { signalNs += System.nanoTime() - start }
    }
}

internal fun scanFormat(mime: String) = when (mime.lowercase().substringAfter('/')) {
    "mp3", "mpeg" -> "mp3"
    "mp4", "aac", "x-m4a", "m4a" -> "aac"
    "flac", "x-flac" -> "flac"
    "ogg", "opus", "vorbis" -> "ogg"
    "wav", "x-wav", "pcm", "raw" -> "pcm"
    else -> "other"
}

internal data class TrackCost(val format: String, val audioMs: Long, val sample: Boolean) {
    companion object {
        fun of(track: MusicTrack, mode: ScanMode, audio: Boolean, sample: Boolean = false): TrackCost {
            val duration = track.durationMs.coerceIn(0, 43_200_000L)
            val units = if (!audio) 0L else
                (if (mode == ScanMode.MOOD) ScanSampling.mood(duration) else ScanSampling.twin(duration))
                    .initial.sumOf { it.length }
            return TrackCost(scanFormat(track.mimeType), units, sample)
        }
    }
}

/** Bounded metadata strata. Interleave common formats and different durations/sizes for real work. */
internal class ScanCalibration {
    private class Stratum(val candidates: MutableList<String> = mutableListOf(), var count: Int = 0)
    private val strata = linkedMapOf<String, Stratum>()
    fun offer(track: MusicTrack) {
        val length = (track.durationMs / 90_000L).coerceIn(0, 6)
        val size = (track.sizeBytes / 4_194_304L).coerceIn(0, 5)
        val complex = track.sampleRate > 48000 || track.channelCount > 2
        val key = "${scanFormat(track.mimeType)}-$length-$size-$complex"
        val bucket = strata.getOrPut(key) { Stratum() }
        bucket.count++
        if (bucket.candidates.size < 8) bucket.candidates.add(track.id)
    }
    fun selected(): List<String> {
        val ordered = strata.values.sortedByDescending { it.count }
        return buildList {
            repeat(8) { round ->
                for (bucket in ordered) {
                    bucket.candidates.getOrNull(round)?.let { add(it) }
                    if (size == 8) return@buildList
                }
            }
        }
    }
}

/** A small histogram, never a library of PCM, file names or comparison pairs. */
internal class ScanWorkload(val mode: ScanMode) {
    var librarySize = 0
    var tracks = 0
    var samples = 0
    var audio = 0
    val units = mutableMapOf<String, Long>()
    val calibration = ScanCalibration()
    val candidates by lazy(LazyThreadSafetyMode.NONE) { CandidateVolume() }

    fun subtract(staged: ScanWorkload) {
        tracks -= staged.tracks
        samples -= staged.samples
        audio -= staged.audio
        for ((format, time) in staged.units) units[format] = units.getValue(format) - time
    }

    fun change(cost: TrackCost, delta: Int = 1) {
        tracks += delta
        if (cost.sample) samples += delta
        if (cost.audioMs > 0) {
            audio += delta
            units[cost.format] = (units[cost.format] ?: 0L) + delta * cost.audioMs
        }
    }
}

/** Duration bins approximate the same compatibility predicate as the Advanced index.
 * Learn selectivity from actual walks, then replace this projection with the exact count. */
internal class CandidateVolume {
    private val durations = sortedMapOf<Long, Long>()
    private val names = IntArray(4096)
    private var collisions = 0.0
    var size = 0L
        private set

    fun add(duration: Long, title: String, advanced: Boolean) {
        if (advanced && duration > 0) {
            val bin = duration.coerceAtMost(43_200_000L) / 1000 + 1
            durations[bin] = (durations[bin] ?: 0L) + 1
        }
        val bucket = (title.lowercase().hashCode() and Int.MAX_VALUE) % names.size
        collisions += names[bucket]++.toDouble() - size.toDouble() / names.size
        size++
    }

    fun potential(): Double {
        var pairs = 0.0
        var active = 0L
        val window = ArrayDeque<Pair<Long, Long>>()
        for ((seconds, count) in durations) {
            while (window.isNotEmpty() && !TwinSenseCandidates.compatibleDuration(window.first().first, seconds * 1000)) {
                active -= window.removeFirst().second
            }
            pairs += count * active.toDouble() + count.toDouble() * (count - 1) / 2
            window.addLast(seconds * 1000 to count)
            active += count
        }
        return pairs + collisions.coerceAtLeast(0.0)
    }
}

data class ScanEstimate(val millis: Long, val spread: Double, val stageOnly: Boolean = false) {
    val lengthy get() = millis >= 30 * 60_000L
    val lower get() = (millis * (1 - spread)).toLong().coerceAtLeast(1)
    val upper get() = ceil(millis * (1 + spread)).toLong()
}

internal fun scanEstimate(ms: Double, spread: Double, stageOnly: Boolean = false): ScanEstimate? {
    if (!ms.isFinite() || ms <= 0 || ms > Long.MAX_VALUE / 4 || !spread.isFinite()) return null
    return ScanEstimate(ceil(ms).toLong(), spread.coerceIn(0.0, .75), stageOnly)
}

/** One writer per unique WorkManager scan. Previews read independent snapshots. */
internal class ScanProfile(
    val mode: ScanMode,
    private val prefs: SharedPreferences? = null,
    private val version: String = "",
    private val clock: () -> Long = System::currentTimeMillis
) {
    companion object {
        private const val FILE = "scan_performance_"
        fun open(app: Context, mode: ScanMode, version: String) =
            ScanProfile(mode, app.getSharedPreferences(FILE + mode.name, Context.MODE_PRIVATE), version)
        fun clear(app: Context) = ScanMode.entries.forEach {
            app.getSharedPreferences(FILE + it.name, Context.MODE_PRIVATE).edit().clear().apply()
        }
    }

    private val rates = mutableMapOf<String, ScanRate>()
    private val dirty = mutableSetOf<String>()
    private var lastFlush = 0L
    private var reset = prefs?.getString("revision", null) != version

    init {
        if (!reset) prefs?.all?.forEach { (key, value) ->
            if (key != "revision" && value is String) {
                val fields = value.split(',')
                if (fields.size != 4) return@forEach
                val time = fields[0].toLongOrNull() ?: return@forEach
                val count = fields[1].toIntOrNull() ?: return@forEach
                val mean = fields[2].toDoubleOrNull() ?: return@forEach
                val deviation = fields[3].toDoubleOrNull() ?: return@forEach
                if (time > 0 && clock() - time in 0..EXPIRY && count in 1..1000 &&
                    mean > 0 && mean <= 86_400_000 && deviation in 0.0..86_400_000.0)
                    rates[key] = ScanRate(count, mean, deviation)
            }
        }
    }

    fun save(force: Boolean = false) {
        if (prefs == null || dirty.isEmpty()) return
        val now = clock()
        if (!force && now - lastFlush in 0..4_999) return
        val edit = prefs.edit()
        if (reset) edit.clear().putString("revision", version)
        reset = false
        dirty.forEach { key ->
            val r = rates.getValue(key)
            edit.putString(key, "$now,${r.count},${r.mean},${r.deviation}")
        }
        edit.apply()
        dirty.clear()
        lastFlush = now
    }

    fun record(key: String, value: Double) {
        if (value > 0 && value <= 86_400_000) {
            rates.getOrPut(key) { ScanRate() }.add(value)
            dirty += key
        }
    }

    fun mean(key: String) = rates[key]?.mean
    private fun n(key: String) = rates[key]?.count ?: 0
    val calibrated get() = n(if (mode == ScanMode.BASIC) "signature" else "audio") >= 5

    fun track(cost: TrackCost, time: ScanTiming, elapsedNs: Long, load: ClapLoad) {
        val ms = (elapsedNs - time.restNs) / 1e6
        if (elapsedNs <= 0 || time.restNs !in 0 until elapsedNs || ms <= 0 || ms > MAX_TRACK_MS) return
        record("track", ms)
        val sample = time.sampleNs / 1e6
        if (cost.sample) record("signature", sample)
        if (time.bytes > 0 && time.readNs > 0) record("readNsPerByte", time.readNs.toDouble() / time.bytes)
        if (cost.audioMs > 0) {
            // Normalise by the initial plan. The observed rate includes the extra probes
            // actually needed for uncertain evidence, never a fixed percentage of audio.
            val duration = cost.audioMs.toDouble()
            val audio = (ms - sample) / duration
            record("audio", audio)
            record("audio.${cost.format}", audio)
            record("condition.${load.status}.${load.charging}", audio)
            record("decode.${cost.format}", time.decodeNs / 1e6 / duration)
            record("inference", time.inferenceNs / 1e6 / duration)
            record("fingerprint", time.fingerprintNs / 1e6 / duration)
            record("analysis", time.signalNs / 1e6 / duration)
            record("coverage", time.sampledMs / duration)
            record("overhead", ms - (time.decodeNs + time.inferenceNs + time.fingerprintNs +
                (if (mode == ScanMode.ADVANCED) 0L else time.signalNs) + time.readNs) / 1e6)
        } else {
            record("reuse", ms - sample)
            record("reuse.${load.status}.${load.charging}", ms - sample)
        }
    }

    fun finished(predicted: ScanEstimate?, elapsedMs: Double) {
        if (predicted != null && !predicted.stageOnly && elapsedMs > 0 && elapsedMs < 86_400_000) {
            record("predicted", predicted.millis.toDouble())
            record("actual", elapsedMs)
            record("bias", (elapsedMs / predicted.millis * correction()).coerceIn(.5, 2.0))
        }
    }

    private fun correction() = mean("bias")?.coerceIn(.75, 1.35) ?: 1.0

    fun estimate(work: ScanWorkload, load: ClapLoad, starting: Boolean,
                 potential: Double = if (mode == ScanMode.MOOD) 0.0 else work.candidates.potential()): ScanEstimate? {
        if (work.tracks <= 0 || work.mode != mode || n("track") < 5) return null
        var spread = rates.getValue("track").uncertainty
        var ms = 0.0
        val condition = "condition.${load.status}.${load.charging}"
        if (work.audio > 0) {
            if (!calibrated) return null
            val average = mean("audio") ?: return null
            val ratio = if (n(condition) >= 3) (mean(condition)!! / average).coerceIn(.5, 2.0) else {
                spread = maxOf(spread, .35)
                1.0
            }
            for ((format, units) in work.units) if (units > 0) {
                val local = rates["audio.$format"]
                val weight = min(1.0, (local?.count ?: 0) / 5.0)
                if (weight < 1) spread = maxOf(spread, .3)
                ms += units * (average + ((local?.mean ?: average) - average) * weight) * ratio
            }
        }
        val reused = (work.tracks - work.audio).coerceAtLeast(0)
        if (reused > 0) {
            val observed = "reuse.${load.status}.${load.charging}"
            val rate = if (n(observed) >= 3) mean(observed)!! else mean("reuse") ?: return null
            if (n(observed) < 3) spread = maxOf(spread, .5)
            ms += reused * rate
        }
        if (work.samples > 0) {
            if (mode == ScanMode.BASIC && !calibrated) return null
            ms += work.samples * (mean("signature") ?: return null)
        }
        val workers = if (mode == ScanMode.ADVANCED) min(load.workers, work.tracks) else 1
        val overlap = mean("overlap.$workers") ?: 1.0
        if (workers > 1 && n("overlap.$workers") < 2) spread = maxOf(spread, .5)
        ms *= (1 + load.restPercent / 100.0) / overlap.coerceIn(1.0, workers.toDouble())
        if (mode == ScanMode.BASIC) ms += BASIC_PACING_MS * work.tracks
        if (mode == ScanMode.MOOD && starting && work.audio > 0) ms += mean("model") ?: return null
        val library = maxOf(work.librarySize, work.tracks)
        if (starting) ms += (mean("plan") ?: 0.0) * library
        if (mode == ScanMode.MOOD) ms += (mean("reconcile") ?: 0.0) * library
        if (mode != ScanMode.MOOD) {
            ms += (mean("index") ?: 0.0) * work.tracks
            val size = work.candidates.size
            val pairs = projectedPairs(size, potential)
            val tail = if (mean("density") == null) null else comparison(size, potential, pairs, true)
            if (tail == null) return scanEstimate(ms, spread, true)
            ms += tail.millis
            spread = maxOf(spread, tail.spread)
        }
        return scanEstimate(ms * correction(), spread)
    }

    fun projectedPairs(size: Long, potential: Double): Long {
        val density = mean("density") ?: return 0
        return (density * (size + potential + 1) - 1).toLong().coerceIn(0L, size * (size - 1) / 2)
    }

    fun comparison(size: Long, potential: Double, remaining: Long, counting: Boolean,
                   matches: Long = 0): ScanEstimate? {
        val count = if (counting) (mean("candidate") ?: return null) * (size + potential) else 0.0
        val compare = if (remaining > 0) (mean("pair") ?: return null) * remaining else 0.0
        val groups = mean("group")
        val groupUnits = size + matches + remaining * (mean("matchFraction") ?: 0.0)
        val spread = maxOf(if (counting) .35 else 0.0, rates["pair"]?.uncertainty ?: 0.0,
            rates["group"]?.uncertainty ?: .5)
        if (groups == null) return if (counting) null else scanEstimate(compare, spread, true)
        return scanEstimate(count + compare + groups * groupUnits, spread)
    }
}
