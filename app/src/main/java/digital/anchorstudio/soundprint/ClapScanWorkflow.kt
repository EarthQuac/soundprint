package digital.anchorstudio.soundprint

enum class ClapScanStep { LIBRARY, MODEL, ANALYSIS, RESULTS }

internal enum class ClapScanAction { EMPTY, FINISHED, PREPARE, RECLASSIFY }

internal fun clapScanAction(total: Int, requested: Int, needsAudio: Boolean): ClapScanAction = when {
    total == 0 -> ClapScanAction.EMPTY
    requested == 0 -> ClapScanAction.FINISHED
    !needsAudio -> ClapScanAction.RECLASSIFY
    else -> ClapScanAction.PREPARE
}

data class ClapLibraryScanState(
    val step: ClapScanStep = ClapScanStep.LIBRARY,
    val retryFailedOnly: Boolean = false,
    val scanDevice: Boolean = false,
    val libraryPercent: Int? = null,
    val running: Boolean = false,
    val modelPercent: Int = -1,
    val completed: Int = 0,
    val total: Int = 0,
    val failed: Int = 0,
    val pending: Int = 0,
    val moodRevision: Int = 0,
    val currentTitle: String = "",
    val currentTrackId: String? = null,
    val lastCompletedTrackId: String? = null,
    val stage: String = "",
    val message: String = "",
    val failureMessages: Map<String,String> = emptyMap(),
    val lastScanAt: Long = 0L,
    val timing: ScanProgressTime = ScanProgressTime(),
    val preview: ScanPreview? = null,
    val scanStartedAt: Long = 0L
) {
    val percent: Int get() = if (total <= 0) 0 else
        ((completed + if (retryFailedOnly) 0 else failed) * 100L / total).toInt().coerceIn(0, 100)

    // A boot, sign-out or disabled background setting can pause even a pristine library.
    val canResume: Boolean get() = !running && stage == "Paused" &&
        (pending > 0 || failed > 0) && scanStartedAt > lastScanAt

    val ready: Boolean get() = !running && stage != "Error" &&
        total > 0 && completed == total && pending == 0 && failed == 0

    val retryOnContinue: Boolean get() = (failed > 0 && pending == 0) ||
        (retryFailedOnly && (stage == "Paused" || stage == "Error"))

    // The request stays active in WorkManager, but no song is being analysed during this wait.
    val waitingForCharge: Boolean get() = stage == "Paused until charging" || stage == "Charger connected"
    val analysing: Boolean get() = running && !waitingForCharge && !timing.condition.waiting && step == ClapScanStep.ANALYSIS

    val canAutoStart: Boolean get() = !running && pending > 0 && preview?.lengthy != true &&
        stage !in setOf("Error", "Queued", "Paused")

    // Checksum verification alone does not mean the ONNX session can analyse audio.
    val showDiscover: Boolean get() = ready || visibleStep == ClapScanStep.ANALYSIS

    val modelFraction: Float? get() = modelPercent.takeIf { it in 0..100 }?.div(100f)

    val visibleStep: ClapScanStep get() = when {
        ready -> ClapScanStep.RESULTS
        !running && stage == "Retry needed" -> ClapScanStep.ANALYSIS
        step == ClapScanStep.RESULTS -> ClapScanStep.LIBRARY
        else -> step
    }
}

/** Also covers diagnostic text saved by older workers. Never apply this to song titles. */
internal fun String.moodScanText(): String = when {
    equals("Scoring with CLAP", ignoreCase = true) -> "Analysing mood"
    equals("CLAP could not analyse this audio.", ignoreCase = true) -> "Could not analyse this song."
    startsWith("CLAP ") || startsWith("CLAP2 ") || contains(" CLAP2 ") ||
        contains(" CLAP profiles") || contains("CLAP2.") -> "Mood scan couldn't finish. Check free storage and try again."
    else -> this
}

internal fun ClapLibraryScanState.waitForCharge(power: ClapPower) = copy(
    running = true,
    stage = if (power.plugged) "Charger connected" else "Paused until charging",
    message = power.detail,
    timing = ScanProgressTime(ScanCondition.CHARGE),
    currentTrackId = null,
    currentTitle = ""
)

internal fun ClapLibraryScanState.restoreCounts(data: androidx.work.Data) = copy(
    completed = data.getInt(ClapMoodScanWork.PROGRESS_COMPLETED, completed),
    total = data.getInt(ClapMoodScanWork.PROGRESS_TOTAL, total),
    failed = data.getInt(ClapMoodScanWork.PROGRESS_FAILED, failed),
    pending = data.getInt(ClapMoodScanWork.PROGRESS_PENDING, pending),
    scanStartedAt = data.getLong(ClapMoodScanWork.PROGRESS_SCAN_STARTED_AT, scanStartedAt)
)
