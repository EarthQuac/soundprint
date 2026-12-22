package digital.anchorstudio.soundprint

import java.net.SocketTimeoutException
import java.net.ConnectException
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class SoundprintLimitsTest {
    @Test fun processLimitsAndCancellation() = runBlocking {
        suspend fun verify(expected: Int, enter: suspend (suspend () -> Unit) -> Unit) = coroutineScope {
            val active = AtomicInteger()
            val peak = AtomicInteger()
            val gate = CompletableDeferred<Unit>()
            val jobs = List(20) {
                launch(start = CoroutineStart.UNDISPATCHED) {
                    enter {
                        val count = active.incrementAndGet()
                        peak.updateAndGet { maxOf(it, count) }
                        try { gate.await() } finally { active.decrementAndGet() }
                    }
                }
            }
            assertEquals(expected, active.get())
            jobs.last().cancelAndJoin()
            jobs.first().cancelAndJoin()
            gate.complete(Unit)
            withTimeout(5000) { jobs.joinAll() }
            assertEquals(expected, peak.get())
            assertEquals(0, active.get())
        }
        verify(4) { SoundprintLimits.withScanWorker(it) }
        verify(2) { SoundprintLimits.withDecoder(it) }
        verify(4) { SoundprintLimits.withNetwork(block = it) }
    }

    @Test fun boundedTimeoutRetriesAndReconnect() = runBlocking {
        var calls = 0
        val result = SoundprintLimits.retryNetwork {
            if (++calls < 3) throw ConnectException()
            "online"
        }
        assertEquals("online", result)
        assertEquals(3, calls)
        calls = 0
        try {
            SoundprintLimits.retryNetwork<Unit> { calls++; throw ConnectException() }
            fail("offline")
        } catch (_: ConnectException) { assertEquals(3, calls) }
        calls = 0
        try {
            SoundprintLimits.retryNetwork<Unit> { calls++; throw javax.net.ssl.SSLException("certificate") }
            fail("TLS")
        } catch (_: javax.net.ssl.SSLException) { assertEquals(1, calls) }
        try {
            SoundprintLimits.withNetwork(10) { delay(5000) }
            fail("timeout")
        } catch (_: SocketTimeoutException) { }
        calls = 0
        val job = launch(start = CoroutineStart.UNDISPATCHED) {
            SoundprintLimits.retryNetwork<Unit> { calls++; throw ConnectException() }
        }
        job.cancelAndJoin()
        assertEquals(1, calls)
        assertNull(SoundprintLimits.withNetwork<String?> { null })
    }
}
