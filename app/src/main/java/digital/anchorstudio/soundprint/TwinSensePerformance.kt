package digital.anchorstudio.soundprint

import java.security.MessageDigest
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.ensureActive

/** Reuse a staging index only for the same request, algorithm and ordered set of sources.
 * Listening, artwork and favourites may change without invalidating matching. */
internal class TwinSensePlan(val mode: ScanMode) {
    val work = ScanWorkload(mode)
    val staged = ScanWorkload(mode)
    private val digest = MessageDigest.getInstance("SHA-256")
    private val advanced = mode == ScanMode.ADVANCED

    suspend fun prepare(library: MusicLibraryManager, store: TwinSenseStore, calibrate: Boolean,
                        validateSources: Boolean = true, checkpoint: () -> Unit = {}): String {
        var cursor: String? = null
        val recovering = validateSources && store.hasStaging()
        while (true) {
            coroutineContext.ensureActive()
            checkpoint()
            val page = library.trackPage(cursor)
            if (page.isEmpty()) break
            val samples = store.samples(page)
            val fingerprints = if (advanced) store.fingerprintIds(page) else emptySet()
            val saved = if (recovering) store.staged(page) else emptySet()
            for (track in page) {
                if (validateSources) update(track)
                val cost = TrackCost.of(track, mode, advanced && track.id !in fingerprints, track.id !in samples)
                work.change(cost)
                if (track.id in saved) staged.change(cost)
                work.candidates.add(track.durationMs, track.title, advanced)
                if (calibrate && (cost.audioMs > 0 || (!advanced && cost.sample))) work.calibration.offer(track)
            }
            cursor = page.last().id
        }
        if (!validateSources) return ""
        return mode.revision + "-" + android.util.Base64.encodeToString(digest.digest(), android.util.Base64.NO_WRAP)
    }

    private fun update(t: MusicTrack) {
        for (field in arrayOf<Any?>(t.id, t.uri, t.sizeBytes, t.modifiedAt, t.mimeType, t.contentHash, t.duplicateOf,
                t.title, t.fileName, t.artist, t.album, t.albumArtist, t.genre, t.durationMs, t.bitrate,
                t.sampleRate, t.channelCount, t.encoding, t.year, t.trackNumber, t.discNumber, t.addedAt)) {
            val bytes = field?.toString()?.toByteArray() ?: byteArrayOf()
            for (shift in 24 downTo 0 step 8) digest.update((bytes.size ushr shift).toByte())
            digest.update(bytes)
        }
    }
}
