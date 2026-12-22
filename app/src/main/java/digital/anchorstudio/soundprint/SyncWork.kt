package digital.anchorstudio.soundprint

import android.util.Log
import androidx.work.ListenableWorker
import io.github.jan.supabase.exceptions.RestException
import java.io.IOException
import kotlin.random.Random
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** WorkManager owns retries for durable sync. Never nest a second network retry loop. */
internal object SyncWork {
    private const val ATTEMPTS = 3
    fun initialBackoffSeconds(): Long = Random.nextLong(30L, 61L)

    fun shouldRetry(attempt: Int, error: Exception? = null): Boolean =
        attempt in 0 until (ATTEMPTS - 1) && when (error) {
            null, is IOException -> true
            is RestException -> error.statusCode == 408 || error.statusCode == 429 || error.statusCode in 500..599
            else -> false
        }

    fun failure(tag: String, attempt: Int, error: Exception? = null): ListenableWorker.Result {
        // Supabase's exception text can contain the request headers, URL and response data.
        val retry = shouldRetry(attempt, error)
        Log.w(tag, "Sync attempt ${attempt + 1} failed. Retry scheduled: $retry")
        return if (retry) ListenableWorker.Result.retry() else ListenableWorker.Result.failure()
    }
}

/**
 * Consume every page, including a short page from a server with a lower row limit.
 * A cursor advances only after the page has been accepted by the local store.
 */
internal suspend fun <Row, Cursor : Any> consumeSyncPages(
    allowed: () -> Boolean,
    fetch: suspend (Cursor?) -> List<Row>,
    cursor: (Row) -> Cursor,
    accept: (List<Row>) -> Unit
) {
    var previous: Cursor? = null
    while (allowed()) {
        currentCoroutineContext().ensureActive()
        val page = fetch(previous)
        currentCoroutineContext().ensureActive()
        if (!allowed() || page.isEmpty()) return
        check(page.size <= SoundprintLimits.MAX_BATCH_SIZE) { "Oversized sync page." }
        val next = cursor(page.last())
        check(next != previous) { "Sync cursor did not advance." }
        accept(page)
        previous = next
    }
}
