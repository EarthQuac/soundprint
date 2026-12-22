package digital.anchorstudio.soundprint

/** Parallel scans retain bounded diagnostics without changing the actual failure count. */
internal class MusicScanErrors {
    private val details = ArrayList<LibraryScanError>()

    @Volatile
    var total: Int = 0
        private set

    @Synchronized
    operator fun plusAssign(error: LibraryScanError) {
        total++
        retain(error)
    }

    @Synchronized
    fun merge(result: LibraryScanResult) {
        total += result.errorCount
        result.errors.forEach(::retain)
    }

    private fun retain(error: LibraryScanError) {
        if (details.size < SoundprintLimits.MAX_ERRORS) {
            details.add(error.copy(message = error.message.take(1000)))
        }
    }

    @Synchronized
    fun snapshot(): List<LibraryScanError> = details.toList()
}
