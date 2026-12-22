package digital.anchorstudio.soundprint

import android.net.Uri
import android.provider.MediaStore
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Persist complete MediaStore destinations before clearing IS_PENDING. Replaying a
 * WorkManager request must use exactly the same URIs, including after process death
 * between publishing media and committing its library metadata. The request ID and
 * selected position are stable and contain neither a signed link nor an account ID.
 */
internal class ImportMediaCheckpoint(directory: File, index: Int) {
    private val state = AtomicFile(File(directory, "$index.media"))
    data class Output(val uris: List<Uri>, val skippedEntries: Int)

    fun read(): Output? {
        if (!state.baseFile.exists()) return null
        val saved = state.openRead().bufferedReader(Charsets.UTF_8).use { JSONObject(it.readText()) }
        val rows = saved.getJSONArray("uris")
        require(rows.length() <= BoundedZipReader.MAX_ENTRIES)
        val uris = List(rows.length()) { i ->
            Uri.parse(rows.getString(i)).also { uri ->
                require(uri.scheme == "content" && uri.authority == MediaStore.AUTHORITY)
            }
        }
        return Output(uris, saved.getInt("skipped"))
    }

    fun save(output: Output) {
        require(output.uris.size <= BoundedZipReader.MAX_ENTRIES)
        val bytes = JSONObject()
            .put("uris", JSONArray().apply { output.uris.forEach { put(it.toString()) } })
            .put("skipped", output.skippedEntries)
            .toString().toByteArray(Charsets.UTF_8)
        val target = state.startWrite()
        try {
            target.write(bytes)
            state.finishWrite(target)
        } catch (error: Exception) {
            state.failWrite(target)
            throw error
        }
    }

    fun clear() = state.delete()
}
