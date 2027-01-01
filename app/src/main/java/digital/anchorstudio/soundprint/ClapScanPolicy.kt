package digital.anchorstudio.soundprint

/** Scheduling decisions only. Never change PCM, window boundaries or scoring thresholds. */
internal data class ClapLoad(
    val charging: Boolean, val battery: Int, val thermal: Int, val saver: Boolean,
    val playing: Boolean, val aura: Boolean, val smallDevice: Boolean, val chargingOnly: Boolean,
    val memoryPressure: Boolean = false, val busy: Boolean = false, val cores: Int = 4,
    val recovering: Boolean = false
) {
    val status: ScanCondition get() = when {
        !charging && chargingOnly -> ScanCondition.CHARGE
        thermal >= 3 -> ScanCondition.COOLING
        !charging && (battery in 0..19 || recovering) -> ScanCondition.BATTERY
        thermal >= 1 -> ScanCondition.WARM
        !charging && battery in 20..30 -> ScanCondition.LOW
        playing -> ScanCondition.PLAYBACK
        memoryPressure || busy -> ScanCondition.LIMITED
        saver -> ScanCondition.SAVER
        else -> ScanCondition.NORMAL
    }

    val hold: String? get() = status.takeIf { it.waiting }?.name
    val threads: Int get() = if (playing || smallDevice || saver || thermal >= 2 ||
        memoryPressure || busy || (!charging && battery in 0..30)) 1 else 2

    val workers: Int get() = when {
        threads == 1 -> 1
        thermal > 0 -> 2
        charging -> minOf(cores, SoundprintLimits.SCAN_WORKERS)
        else -> minOf(cores, 3)
    }.coerceAtLeast(1)

    val restPercent get() = maxOf(
        when { playing && aura -> 100; playing -> 50; else -> 0 },
        when { thermal >= 2 -> 100; thermal == 1 -> 25; else -> 0 },
        when { saver || memoryPressure -> 50; busy || (!charging && battery in 0..30) -> 25; else -> 0 }
    )

    fun restMillis(work: Long): Long = work.coerceIn(0, 5_000) * restPercent / 100
}

enum class ScanCondition(val waiting: Boolean = false) {
    NORMAL, WARM, LOW, PLAYBACK, LIMITED, SAVER,
    COOLING(true), CHARGE(true), BATTERY(true), BUSY(true), PAUSED(true), QUEUED(true)
}

internal class ClapDeferred(val reason: String) : Exception(reason) {
    val condition = ScanCondition.entries.find { it.name == reason } ?: ScanCondition.BUSY
}
