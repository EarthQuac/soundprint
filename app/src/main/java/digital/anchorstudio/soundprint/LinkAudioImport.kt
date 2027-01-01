package digital.anchorstudio.soundprint

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import java.io.IOException
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible

// Only fixed, user-facing messages may cross the worker boundary. Server
// exceptions can contain the original URL, including private query parameters.
internal class LinkImportError(val detail: String) : IOException(detail)
internal class RetryableDownload(val status: Int? = null) : IOException()

internal fun linkFailure(error: Exception, stage: String): String = when (error) {
    is LinkImportError -> error.detail
    is java.net.UnknownHostException -> "Could not reach the audio host. Check your connection."
    is javax.net.ssl.SSLException -> "Could not establish a secure connection to the audio host."
    is java.net.SocketTimeoutException -> "The audio download timed out. Try again."
    is java.net.SocketException -> "The audio connection was interrupted. Try again."
    is RetryableDownload -> error.status?.let { "The audio server returned HTTP $it. Try again later." }
        ?: "The audio download was incomplete. Try again."
    is android.database.sqlite.SQLiteFullException -> "Free some storage to add this song."
    else -> stage
}

internal data class LinkFile(val name: String, val mime: String)

internal fun linkFile(original: URL, resolved: URL, header: String?): LinkFile {
    val mime = header.orEmpty().substringBefore(';').trim().lowercase(Locale.ROOT)
    val fromType = when (mime) {
        "audio/mpeg", "audio/mp3", "audio/x-mp3", "application/mp3" -> "mp3"
        "audio/mp4", "audio/x-m4a" -> "m4a"
        "application/ogg", "audio/ogg" -> "ogg"
        "audio/wave", "audio/x-wav", "audio/vnd.wave" -> "wav"
        "audio/x-flac" -> "flac"
        else -> mime.removePrefix("audio/").takeIf { mime.startsWith("audio/") && it in MusicLibraryRepository.AUDIO_EXTENSIONS }
    }
    val generic = mime in setOf("", "application/octet-stream", "binary/octet-stream", "application/x-download")
    if (fromType == null && !mime.startsWith("audio/") && !generic) {
        throw LinkImportError("The server did not send audio. Use a direct audio file link.")
    }
    val names = listOf(original, resolved).map { Uri.decode(it.path.substringAfterLast('/')).orEmpty() }
    val named = names.firstOrNull { it.substringAfterLast('.', "").lowercase(Locale.ROOT) in MusicLibraryRepository.AUDIO_EXTENSIONS }
    val suffix = named?.substringAfterLast('.')?.lowercase(Locale.ROOT)
    val ext = when {
        suffix == "opus" && fromType == "ogg" -> suffix
        suffix == "m4b" && fromType == "m4a" -> suffix
        else -> fromType ?: suffix ?: throw LinkImportError("This link has no supported audio format.")
    }
    val base = named?.substringBeforeLast('.')?.filter { it.isLetterOrDigit() || it in " ._()-" }
        ?.trim(' ', '.')?.take(110).orEmpty().ifBlank { "SoundPrint-audio" }
    val mediaType = when (ext) {
        "mp3", "mp2", "mpa", "mpeg", "mpg" -> "audio/mpeg"
        "m4a", "m4b" -> "audio/mp4"
        "ogg", "opus" -> "audio/ogg"
        else -> "audio/$ext"
    }
    return LinkFile("$base.$ext", mediaType)
}

private fun secureLink(url: URL): URL {
    if (!url.protocol.equals("https", true) || url.host.isNullOrBlank() || url.userInfo != null) {
        throw LinkImportError("Use a direct HTTPS audio link without embedded credentials.")
    }
    return url
}

internal suspend fun downloadLink(
    rawUrl: String,
    open: (URL) -> HttpURLConnection,
    output: (LinkFile) -> OutputStream,
    stopped: () -> Boolean,
    report: (Long, Long) -> Unit
) {
    val job = currentCoroutineContext()
    val original = secureLink(URL(rawUrl.trim()))
    var url = original
    for (redirect in 0..5) {
        job.ensureActive()
        val connection = open(url)
        try {
            connection.connectTimeout = 15_000
            connection.readTimeout = 30_000
            connection.instanceFollowRedirects = false
            connection.setRequestProperty("User-Agent", "SoundPrint/1.0 (Android)")
            connection.setRequestProperty("Accept", "audio/*, application/ogg, application/octet-stream, */*;q=0.5")
            connection.setRequestProperty("Accept-Encoding", "identity")
            val code = runInterruptible { connection.responseCode }
            if (code == 408 || code == 429 || code in 500..599) throw RetryableDownload(code)
            if (code in listOf(301, 302, 303, 307, 308)) {
                val location = connection.getHeaderField("Location")?.takeIf { it.isNotBlank() }
                    ?: throw LinkImportError("The audio server returned an invalid redirect.")
                url = secureLink(URL(url, location))
                continue
            }
            if (code != 200) throw LinkImportError("The audio server returned HTTP $code. Check the direct link.")
            val file = linkFile(original, url, connection.getHeaderField("Content-Type"))
            val expected = connection.contentLengthLong
            val tooLarge = "Audio files must be 250 MiB or smaller."
            if (expected > BoundedZipReader.MAX_ENTRY_BYTES) throw LinkImportError(tooLarge)
            var total = 0L
            runInterruptible {
                connection.inputStream.use { input ->
                    output(file).use { out ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            job.ensureActive()
                            if (stopped()) throw CancellationException("Import cancelled.")
                            val count = input.read(buffer)
                            if (count < 0) break
                            total += count
                            if (total > BoundedZipReader.MAX_ENTRY_BYTES) throw LinkImportError(tooLarge)
                            out.write(buffer, 0, count)
                            report(total, expected)
                        }
                    }
                }
            }
            if (expected >= 0L && expected != total) throw RetryableDownload()
            if (total == 0L) throw LinkImportError("The audio server returned an empty file.")
            return
        } finally {
            connection.disconnect()
        }
    }
    throw LinkImportError("The audio link redirected too many times.")
}

internal class LinkAudioImport(
    context: Context,
    private val checkpoint: ImportMediaCheckpoint,
    private val open: (URL) -> HttpURLConnection = { it.openConnection() as HttpURLConnection }
) {
    private val resolver = context.contentResolver
    var failure = "Could not connect to the audio link."
        private set

    suspend fun run(
        url: String, repository: MusicLibraryRepository, customArtwork: Boolean,
        stopped: () -> Boolean, report: (Long, Long) -> Unit, indexing: suspend () -> Unit
    ): Pair<LibraryScanResult, String> {
        var created: Uri? = null
        var published = false
        try {
            val uri = checkpoint.read()?.uris?.single() ?: SoundprintLimits.withNetwork(600_000L) {
                OnlineAccess.requireAdult()
                downloadLink(url, open, { file ->
                    failure = "Could not save audio in Music/SoundPrint. Check storage and permissions."
                    val values = ContentValues().apply {
                        put(MediaStore.Audio.Media.DISPLAY_NAME, file.name)
                        put(MediaStore.Audio.Media.MIME_TYPE, file.mime)
                    }
                    val collection = if (Build.VERSION.SDK_INT >= 29) {
                        values.put(MediaStore.Audio.Media.RELATIVE_PATH, "Music/SoundPrint/")
                        values.put(MediaStore.Audio.Media.IS_PENDING, 1)
                        MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                    } else MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
                    val dest = checkNotNull(resolver.insert(collection, values))
                    created = dest
                    checkNotNull(resolver.openOutputStream(dest, "w"))
                }, stopped, report)
                checkNotNull(created)
            }
            currentCoroutineContext().ensureActive()
            indexing()
            failure = "Android could not read the downloaded file."
            val track = repository.readLinkAudio(uri)
            currentCoroutineContext().ensureActive()
            failure = "Android could not publish the audio in Music/SoundPrint."
            if (created != null) checkpoint.save(ImportMediaCheckpoint.Output(listOf(uri), 0))
            if (Build.VERSION.SDK_INT >= 29) {
                val values = ContentValues().apply { put(MediaStore.Audio.Media.IS_PENDING, 0) }
                check(resolver.update(uri, values, null, null) == 1)
            }
            published = true
            failure = "Audio saved in Music/SoundPrint. Scan device music to add it to the library."
            // Match the URI used by device scans. Both collections address the
            // same row on primary storage, so a rescan must not create a duplicate.
            val canonical = ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, ContentUris.parseId(uri))
            val source = if (canonical != uri && runCatching {
                resolver.openFileDescriptor(canonical, "r")?.use { true } == true
            }.getOrDefault(false)) canonical else uri
            val key = source.toString()
            val id = repository.trackByUri(key)?.id ?: java.util.UUID.nameUUIDFromBytes(key.toByteArray()).toString()
            currentCoroutineContext().ensureActive()
            return repository.commitLinkAudio(track.copy(uri = key, sourceUri = key, id = id), customArtwork)
        } catch (error: Exception) {
            // Never delete a published song or a row restored from a previous run.
            if (!published) created?.let { dest ->
                checkpoint.clear()
                try { resolver.delete(dest, null, null) } catch (cleanup: Exception) { error.addSuppressed(cleanup) }
            }
            throw error
        }
    }
}
