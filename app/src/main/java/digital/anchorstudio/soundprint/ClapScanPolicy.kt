package digital.anchorstudio.soundprint

/** Scheduling decisions only. Never change the PCM, window boundaries or scoring thresholds. */
internal data class ClapLoad(
    val charging: Boolean, val battery: Int, val thermal: Int, val saver: Boolean,
    val playing: Boolean, val aura: Boolean, val smallDevice: Boolean, val chargingOnly: Boolean
) {
    // Android PowerManager thermal levels: moderate = 2, severe = 3.
    val hold: String? get() = when {
        thermal >= 3 -> "Waiting for the device to cool"
        !charging && chargingOnly -> "Waiting for charging"
        !charging && battery in 0..19 -> "Waiting for battery recovery"
        else -> null
    }
    val threads: Int get() = if (playing || smallDevice || saver || thermal >= 2 ||
        (!charging && battery in 0..30)) 1 else 2

    /** Rest in proportion to actual work, including on slower devices. */
    fun restMillis(work: Long): Long {
        val percent = maxOf(
            when { playing && aura -> 100; playing -> 50; else -> 0 },
            when { thermal >= 2 -> 100; saver -> 50; !charging && battery in 0..30 -> 25; else -> 0 }
        )
        return (work.coerceIn(0, 5_000) * percent / 100)
    }
}

internal class ClapDeferred(val reason: String) : Exception(reason)

internal class ClapScanEta {
    private var count = 0
    private var meanMs = 0.0
    fun record(ms: Long) {
        if (ms <= 0) return
        count++
        meanMs += (ms - meanMs) / minOf(count, 10)
    }
    fun minutes(pending: Int): Long? = if (count < 3 || pending <= 0) null
        else kotlin.math.ceil(meanMs * pending / 60_000.0).toLong()
}
