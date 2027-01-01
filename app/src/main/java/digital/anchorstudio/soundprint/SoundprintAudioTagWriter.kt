package digital.anchorstudio.soundprint

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import org.jaudiotagger.audio.AudioFileIO
import org.jaudiotagger.tag.FieldKey
import org.jaudiotagger.tag.images.ArtworkFactory
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.util.Locale
import org.json.JSONObject

/**
 * Metadata-only audio file editing. Jaudiotagger rewrites the container's tag blocks;
 * it does not decode, process, or re-encode the audio stream.
 */
data class SoundprintTagWriteRequest(
    val track: MusicTrack,
    val title: String,
    val artist: String,
    val album: String,
    val albumArtist: String,
    val year: Int,
    val genre: String,
    val embedArtwork: Boolean = false,
    val trackNumber: Int? = null,
    // Batch edits must never copy unrelated library-only overrides into the file.
    val batchFields: Map<FieldKey, String>? = null
)

internal data class SoundprintTagWriteResult(
    val bytesWritten: Long,
    val embeddedArtwork: Boolean,
    val recoveryBackup: SoundprintAudioTagRecoveryBackup? = null,
    val previousFields: Map<FieldKey, String>? = null
)

internal data class SoundprintAudioTagRecoveryBackup(
    val backupFile: File,
    val originalFileName: String,
    val createdAtMs: Long,
    val originalUri: String
)

internal fun listSoundprintAudioTagRecoveryBackups(context: Context): List<SoundprintAudioTagRecoveryBackup> {
    val directory = File(context.filesDir, "audio-tag-recovery")
    return directory.listFiles()
        ?.filter { it.name.endsWith(".recovery.json") }
        ?.mapNotNull { manifest ->
            runCatching {
                val data = JSONObject(manifest.readText(Charsets.UTF_8))
                val backup = File(directory, data.getString("backup_file"))
                if (!backup.isFile || backup.length() <= 0L) return@runCatching null
                SoundprintAudioTagRecoveryBackup(
                    backupFile = backup,
                    originalFileName = data.optString("original_file_name"),
                    createdAtMs = data.optLong("created_at_ms", 0L),
                    originalUri = data.getString("original_uri")
                )
            }.getOrNull()
        }
        ?.sortedByDescending { it.createdAtMs }
        .orEmpty()
}

/** Restores the exact original file bytes from a retained pre-write backup. */
internal fun restoreSoundprintAudioTagRecoveryBackup(
    context: Context,
    recovery: SoundprintAudioTagRecoveryBackup
): Long {
    require(recovery.backupFile.isFile && recovery.backupFile.length() > 0L) {
        "The audio recovery backup is no longer available."
    }
    val restoredBytes = recovery.backupFile.length()
    copyFileToUri(context, recovery.backupFile, Uri.parse(recovery.originalUri))
    File(recovery.backupFile.parentFile, recovery.backupFile.name + ".recovery.json").delete()
    recovery.backupFile.delete()
    return restoredBytes
}

internal fun exportSoundprintAudioTagRecoveryBackup(
    context: Context,
    recovery: SoundprintAudioTagRecoveryBackup,
    destination: Uri
) {
    require(recovery.backupFile.isFile && recovery.backupFile.length() > 0L) {
        "The recovery backup is no longer available."
    }
    val output = context.contentResolver.openOutputStream(destination, "wt")
        ?: error("Android could not create the recovery copy.")
    output.use { target ->
        recovery.backupFile.inputStream().buffered().use { input ->
            input.copyTo(target, 128 * 1024)
        }
        target.flush()
    }
}

internal fun discardSoundprintAudioTagRecoveryBackup(recovery: SoundprintAudioTagRecoveryBackup) {
    recovery.backupFile.delete()
    File(recovery.backupFile.parentFile, recovery.backupFile.name + ".recovery.json").delete()
}

private val SOUNDPRINT_TAG_FORMATS = setOf(
    "mp3", "flac", "ogg", "m4a", "m4b", "m4p", "mp4",
    "wma", "wav", "aif", "aiff"
)

private fun SoundprintTagWriteRequest.extension(): String {
    val fromName = File(track.fileName).extension.lowercase(Locale.ROOT)
    if (fromName in SOUNDPRINT_TAG_FORMATS) return fromName
    val fromUri = File(Uri.parse(track.uri).lastPathSegment.orEmpty()).extension.lowercase(Locale.ROOT)
    if (fromUri in SOUNDPRINT_TAG_FORMATS) return fromUri
    return when (track.mimeType.lowercase(Locale.ROOT)) {
        "audio/mpeg" -> "mp3"
        "audio/flac" -> "flac"
        "audio/ogg", "application/ogg" -> "ogg"
        "audio/mp4", "audio/x-m4a" -> "m4a"
        "audio/x-ms-wma", "audio/wma" -> "wma"
        "audio/wav", "audio/x-wav" -> "wav"
        "audio/aiff", "audio/x-aiff" -> "aif"
        else -> error("This audio format is not supported for tag writing yet.")
    }
}

private fun copyOriginalToFile(context: Context, uri: Uri, destination: File) {
    val input = context.contentResolver.openInputStream(uri)
        ?: error("Soundprint could not read the original audio file.")
    input.use { source ->
        destination.outputStream().buffered().use { target ->
            source.copyTo(target, 128 * 1024)
            target.flush()
        }
    }
    require(destination.length() > 0L) { "The selected audio file is empty or unavailable." }
}

private fun copyFileToUri(
    context: Context,
    source: File,
    destination: Uri,
    onDestinationOpened: () -> Unit = {}
) {
    val output = context.contentResolver.openOutputStream(destination, "wt")
        ?: error("Android did not allow Soundprint to write to this audio file.")
    // Opening in "wt" may truncate immediately; record the rollback boundary now.
    onDestinationOpened()
    output.use { target ->
        source.inputStream().buffered().use { input -> input.copyTo(target, 128 * 1024) }
        target.flush()
    }
}

private fun openSelectedArtworkStream(context: Context, uri: Uri): InputStream? {
    return when (uri.scheme) {
        "content" -> context.contentResolver.openInputStream(uri)
        "file" -> uri.path?.let(::File)?.takeIf { it.isFile }?.inputStream()
        "android.resource" -> {
            val packageName = uri.authority
            if (packageName == null) {
                null
            } else {
                require(packageName == context.packageName) {
                    "Choose artwork from the SoundPrint catalogue or your device."
                }
                val segments = uri.pathSegments
                val resourceId = segments.lastOrNull()?.toIntOrNull()
                    ?: if (segments.size >= 2) {
                        context.resources.getIdentifier(segments.last(), segments[segments.lastIndex - 1], packageName)
                    } else 0
                if (resourceId == 0) null else context.resources.openRawResource(resourceId)
            }
        }
        else -> null
    }
}

private fun selectedArtworkAsJpeg(context: Context, uri: String): ByteArray {
    val parsed = Uri.parse(uri)
    require(parsed.scheme == "content" || parsed.scheme == "android.resource" || parsed.scheme == "file") {
        "Choose artwork from SoundPrint or your device."
    }

    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    // Bounds-only decoding returns a null Bitmap by design. Validate the stream itself,
    // then inspect the dimensions; do not mistake BitmapFactory's null result for a missing stream.
    val boundsStream = openSelectedArtworkStream(context, parsed)
        ?: error("The selected artwork could not be opened. Choose it again and retry.")
    boundsStream.use { BitmapFactory.decodeStream(it, null, bounds) }
    require(bounds.outWidth in 1..12_000 && bounds.outHeight in 1..12_000 &&
        bounds.outWidth.toLong() * bounds.outHeight.toLong() <= 80_000_000L) {
        "That image is too large to embed safely. Choose a smaller image."
    }

    var sampleSize = 1
    while (bounds.outWidth / sampleSize > 1_600 || bounds.outHeight / sampleSize > 1_600) {
        sampleSize *= 2
    }
    val options = BitmapFactory.Options().apply { inSampleSize = sampleSize }
    val bitmapStream = openSelectedArtworkStream(context, parsed)
        ?: error("The selected artwork could not be reopened. Choose it again and retry.")
    val bitmap = bitmapStream.use { BitmapFactory.decodeStream(it, null, options) }
        ?: error("The selected artwork could not be decoded. Choose another image.")

    return try {
        ByteArrayOutputStream().use { output ->
            check(bitmap.compress(Bitmap.CompressFormat.JPEG, 90, output)) {
                "The selected artwork could not be prepared for the audio file."
            }
            output.toByteArray()
        }
    } finally {
        bitmap.recycle()
    }
}

private fun readArtworkBytes(file: File): List<ByteArray> =
    AudioFileIO.read(file).tag?.getArtworkList()?.map { it.binaryData.copyOf() }.orEmpty()

private fun verifyWrittenTags(
    file: File,
    request: SoundprintTagWriteRequest,
    expectedArtwork: ByteArray? = null,
    preservedArtwork: List<ByteArray>? = null
) {
    val tag = AudioFileIO.read(file).tag
    val expectedFields = request.batchFields ?: mapOf(
        FieldKey.TITLE to request.title.trim(),
        FieldKey.ARTIST to request.artist.trim(),
        FieldKey.ALBUM to request.album.trim(),
        FieldKey.ALBUM_ARTIST to request.albumArtist.trim(),
        FieldKey.YEAR to request.year.takeIf { it in 1000..2100 }?.toString().orEmpty(),
        FieldKey.GENRE to request.genre.trim()
    )
    expectedFields.forEach { (key, expected) ->
        val actual = tag?.getFirst(key)?.trim().orEmpty()
        check(actual == expected.trim()) {
            "The updated ${key.name.lowercase(Locale.ROOT).replace('_', ' ')} tag could not be verified. The original file has not been changed."
        }
    }

    request.trackNumber?.let { expected ->
        val actual = tag?.getFirst(FieldKey.TRACK)?.toIntOrNull() ?: 0
        check(actual == expected) { "The updated track number could not be verified. The original file has not been changed." }
    }
    val actualArtwork = tag?.getArtworkList()?.map { it.binaryData } .orEmpty()
    if (expectedArtwork != null) {
        check(actualArtwork.any { it.contentEquals(expectedArtwork) }) {
            "Soundprint cover artwork could not be verified in the updated file."
        }
    } else if (preservedArtwork != null) {
        val unmatchedArtwork = actualArtwork.toMutableList()
        val allOriginalArtworkPreserved = preservedArtwork.all { originalImage ->
            val matchingIndex = unmatchedArtwork.indexOfFirst { it.contentEquals(originalImage) }
            if (matchingIndex < 0) false else {
                unmatchedArtwork.removeAt(matchingIndex)
                true
            }
        }
        check(actualArtwork.size == preservedArtwork.size && allOriginalArtworkPreserved) {
            "Existing embedded artwork was not preserved. The original file has not been changed."
        }
    }
}

private fun ensureArtworkWriteStillAuthorized(embeddedArtwork: Boolean) {
    check(!embeddedArtwork || SoundprintProGate.hasVerifiedArtworkWriteAccess()) {
        "Founder or Lifetime artwork permission changed before the file could be saved. No audio file was changed."
    }
}

private fun applyTagsToStagedFile(
    context: Context,
    stagedFile: File,
    request: SoundprintTagWriteRequest,
    canEmbedArtwork: Boolean
): Boolean {
    require(request.title.isNotBlank()) { "A song title is required." }
    val audioFile = AudioFileIO.read(stagedFile)
    val tag = audioFile.getTagOrCreateAndSetDefault()
    val originalArtwork = tag.getArtworkList().map { it.binaryData.copyOf() }

    fun replaceField(key: FieldKey, value: String) {
        tag.deleteField(key)
        if (value.isNotBlank()) tag.setField(key, value.trim())
    }

    if (request.batchFields != null) {
        request.batchFields.forEach { (key, value) -> replaceField(key, value) }
    } else {
        replaceField(FieldKey.TITLE, request.title)
        replaceField(FieldKey.ARTIST, request.artist)
        replaceField(FieldKey.ALBUM, request.album)
        replaceField(FieldKey.ALBUM_ARTIST, request.albumArtist)
        replaceField(FieldKey.YEAR, request.year.takeIf { it in 1000..2100 }?.toString().orEmpty())
        replaceField(FieldKey.GENRE, request.genre)
        request.trackNumber?.let { number ->
            tag.deleteField(FieldKey.TRACK)
            if (number > 0) tag.setField(FieldKey.TRACK, number.toString())
        }
    }

    // This second, process-wide check prevents a stale UI entitlement or a forged
    // request parameter from unlocking Soundprint artwork writes.
    val embedArtwork = request.embedArtwork &&
        canEmbedArtwork &&
        SoundprintProGate.hasVerifiedArtworkWriteAccess() &&
        !request.track.artworkUri.isNullOrBlank()

    var expectedArtwork: ByteArray? = null
    if (embedArtwork) {
        val artworkUri = request.track.artworkUri
            ?: error("The selected artwork is no longer available. No audio file was changed.")
        val jpegArtwork = selectedArtworkAsJpeg(context, artworkUri)
        expectedArtwork = jpegArtwork
        val artwork = ArtworkFactory.getNew().apply {
            binaryData = jpegArtwork
            mimeType = "image/jpeg"
            description = if (SoundprintArtwork.isBundledUri(context, artworkUri)) "SoundPrint artwork" else "Custom artwork"
            pictureType = 3 // Front cover
        }
        tag.deleteArtworkField()
        tag.setField(artwork)
    }

    audioFile.commit()

    // Verify every field and the artwork policy on the staged file before any
    // write to the user's original URI is attempted.
    verifyWrittenTags(
        stagedFile,
        request,
        expectedArtwork = expectedArtwork,
        preservedArtwork = if (embedArtwork) null else originalArtwork
    )
    return embedArtwork
}

internal fun isSameAudioFile(context: Context, first: Uri, second: Uri): Boolean {
    fun digest(uri: Uri): ByteArray {
        val input = context.contentResolver.openInputStream(uri)
            ?: error("Soundprint could not verify the selected audio file.")
        val hash = MessageDigest.getInstance("SHA-256")
        input.use { stream ->
            val buffer = ByteArray(128 * 1024)
            while (true) {
                val count = stream.read(buffer)
                if (count < 0) break
                hash.update(buffer, 0, count)
            }
        }
        return hash.digest()
    }
    return MessageDigest.isEqual(digest(first), digest(second))
}

/** Writes a tagged copy to the user-selected destination. The source file is never opened for writing. */
internal suspend fun saveTaggedAudioCopy(
    context: Context,
    request: SoundprintTagWriteRequest,
    destination: Uri,
    canEmbedArtwork: Boolean
): SoundprintTagWriteResult {
    val source = Uri.parse(request.track.uri)
    require(destination != source) { "Choose a new destination. The original file cannot be used as its own copy." }
    // Fail closed: if Android cannot read either URI for identity verification,
    // do not risk opening a destination that may be another handle to the source.
    require(!isSameAudioFile(context, source, destination)) {
        "The destination points to the original audio file. Choose a different location for the copy."
    }
    val extension = request.extension()
    val staged = File.createTempFile("soundprint-tag-", ".$extension", context.cacheDir)
    val verification = File.createTempFile("soundprint-copy-verify-", ".$extension", context.cacheDir)
    var destinationMayHaveChanged = false
    try {
        copyOriginalToFile(context, source, staged)
        val originalArtwork = readArtworkBytes(staged)
        val embedded = applyTagsToStagedFile(context, staged, request, canEmbedArtwork)
        ensureArtworkWriteStillAuthorized(embedded)
        copyFileToUri(context, staged, destination) { destinationMayHaveChanged = true }
        copyOriginalToFile(context, destination, verification)
        verifyWrittenTags(
            verification,
            request,
            expectedArtwork = if (embedded) selectedArtworkAsJpeg(context, request.track.artworkUri ?: error("The selected artwork is no longer available.")) else null,
            preservedArtwork = if (embedded) null else originalArtwork
        )
        return SoundprintTagWriteResult(staged.length(), embedded)
    } catch (error: Exception) {
        if (destinationMayHaveChanged) runCatching { context.contentResolver.delete(destination, null, null) }
        throw error
    } finally {
        staged.delete()
        verification.delete()
    }
}

/**
 * Safely replaces only the tag data in the original URI. A private backup is retained
 * until the replacement has been re-opened and its written title verified. If anything
 * fails after the destination starts changing, the backup is copied back before failing.
 */
internal suspend fun overwriteOriginalAudioTags(
    context: Context,
    request: SoundprintTagWriteRequest,
    canEmbedArtwork: Boolean,
    retainRecoveryBackupOnSuccess: Boolean = false
): SoundprintTagWriteResult {
    val extension = request.extension()
    val source = Uri.parse(request.track.uri)
    val recoveryDirectory = File(context.filesDir, "audio-tag-recovery").apply { mkdirs() }
    val backup = File.createTempFile("soundprint-tag-backup-", ".$extension", recoveryDirectory)
    val recoveryManifest = File(recoveryDirectory, backup.name + ".recovery.json")
    val staged = File.createTempFile("soundprint-tag-stage-", ".$extension", context.cacheDir)
    val verification = File.createTempFile("soundprint-tag-verify-", ".$extension", context.cacheDir)
    var destinationMayHaveChanged = false
    var retainRecoveryBackup = false
    try {
        copyOriginalToFile(context, source, backup)
        // This manifest makes the backup discoverable after a process death mid-write.
        val createdAtMs = System.currentTimeMillis()
        recoveryManifest.writeText(
            JSONObject()
                .put("backup_file", backup.name)
                .put("original_file_name", request.track.fileName)
                .put("original_uri", source.toString())
                .put("created_at_ms", createdAtMs)
                .toString(),
            Charsets.UTF_8
        )
        val previousFields = request.batchFields?.let { fields ->
            val tag = AudioFileIO.read(backup).tag
            fields.keys.associateWith { key -> tag?.getFirst(key).orEmpty() }
        }
        val originalArtwork = readArtworkBytes(backup)
        backup.copyTo(staged, overwrite = true)
        val embedded = applyTagsToStagedFile(context, staged, request, canEmbedArtwork)
        ensureArtworkWriteStillAuthorized(embedded)

        copyFileToUri(context, staged, source) { destinationMayHaveChanged = true }
        copyOriginalToFile(context, source, verification)
        verifyWrittenTags(
            verification,
            request,
            expectedArtwork = if (embedded) selectedArtworkAsJpeg(context, request.track.artworkUri ?: error("The selected artwork is no longer available.")) else null,
            preservedArtwork = if (embedded) null else originalArtwork
        )

        val recovery = if (retainRecoveryBackupOnSuccess) {
            retainRecoveryBackup = true
            SoundprintAudioTagRecoveryBackup(
                backupFile = backup,
                originalFileName = request.track.fileName,
                createdAtMs = createdAtMs,
                originalUri = source.toString()
            )
        } else null
        return SoundprintTagWriteResult(staged.length(), embedded, recovery, previousFields)
    } catch (error: Exception) {
        if (destinationMayHaveChanged && backup.exists()) {
            try {
                copyFileToUri(context, backup, source)
                recoveryManifest.delete()
                backup.delete()
            } catch (restoreError: Exception) {
                // Keep the private backup for recovery rather than deleting the only safe copy.
                error.addSuppressed(restoreError)
                retainRecoveryBackup = true
                throw IllegalStateException(
                    "The tag update failed and Android could not restore the original automatically. " +
                        "A recovery backup has been retained inside Soundprint's private storage.",
                    error
                )
            }
        }
        throw error
    } finally {
        staged.delete()
        verification.delete()
        if (!retainRecoveryBackup) {
            recoveryManifest.delete()
            backup.delete()
        }
    }
}
