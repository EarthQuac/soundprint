package digital.anchorstudio.soundprint

import java.io.IOException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.random.Random

/** Process-wide limits. Acquire a scan slot before a decoder slot, never the reverse. */
internal object SoundprintLimits {
    const val BATCH_SIZE = 100
    const val MAX_BATCH_SIZE = 500
    const val MAX_ERRORS = 500
    const val SCAN_WORKERS = 4
    const val DECODERS = 2
    const val NETWORK_SLOTS = 4
    const val REQUEST_TIMEOUT_MS = 30_000L
    const val MAX_ATTEMPTS = 3
    // Take this before either permit. Advanced holds it for the run, CLAP for one song.
    private val heavyAudio = Semaphore(1)
    suspend fun <T> withHeavyAudio(block: suspend () -> T): T = heavyAudio.withPermit {
        currentCoroutineContext().ensureActive()
        block()
    }

    // A multi-hour Advanced scan must not keep an idle CLAP foreground
    // service, wake lock and ONNX session alive. The worker retries later.
    suspend fun <T> withHeavyScanWorker(block: suspend () -> T): T {
        if (!heavyAudio.tryAcquire()) throw ClapDeferred("Waiting for the other audio scan")
        return try { withScanWorker(block) } finally { heavyAudio.release() }
    }

    private val scans = Semaphore(SCAN_WORKERS)
    private val decoders = Semaphore(DECODERS)
    private val network = Semaphore(NETWORK_SLOTS)

    suspend fun <T> withScanWorker(block: suspend () -> T): T = scans.withPermit {
        currentCoroutineContext().ensureActive()
        block()
    }

    suspend fun <T> withDecoder(block: suspend () -> T): T = decoders.withPermit {
        currentCoroutineContext().ensureActive()
        block()
    }

    private class Response<T>(val value: T)
    suspend fun <T> withNetwork(timeoutMillis: Long = REQUEST_TIMEOUT_MS, block: suspend () -> T): T {
        require(timeoutMillis > 0)
        return network.withPermit {
            val response = withTimeoutOrNull(timeoutMillis) { Response(block()) }
                ?: throw SocketTimeoutException("Network request timed out")
            response.value
        }
    }

    /** Only for reads or idempotent requests. No retries on protocol, TLS or application errors. */
    suspend fun <T> retryNetwork(block: suspend () -> T): T {
        var attempt = 1
        while (true) {
            try {
                return withNetwork(block = block)
            } catch (failure: IOException) {
                currentCoroutineContext().ensureActive()
                if (attempt >= MAX_ATTEMPTS || (failure !is UnknownHostException &&
                    failure !is SocketTimeoutException && failure !is SocketException)) throw failure
                val base = 250L shl (attempt - 1)
                delay(Random.nextLong(base, 2 * base))
                attempt++
            }
        }
    }
}
