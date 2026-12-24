package digital.anchorstudio.soundprint

internal fun clapTransferPercent(bytes: Long, total: Long): Int =
    if (total <= 0L) -1 else (bytes.coerceIn(0L, total) * 100.0 / total).toInt()

enum class ClapScanStep { LIBRARY, MODEL, ANALYSIS, RESULTS }

internal enum class ClapScanAction { EMPTY, FINISHED, CONSENT, PREPARE, RECLASSIFY }

internal fun clapScanAction(
    total: Int, requested: Int, needsAudio: Boolean, modelAvailable: Boolean, downloadApproved: Boolean,
    moduleOnly: Boolean = false
): ClapScanAction = when {
    moduleOnly && downloadApproved -> ClapScanAction.PREPARE
    total == 0 -> ClapScanAction.EMPTY
    requested == 0 -> ClapScanAction.FINISHED
    !needsAudio -> ClapScanAction.RECLASSIFY
    modelAvailable || downloadApproved -> ClapScanAction.PREPARE
    else -> ClapScanAction.CONSENT
}

data class ClapLibraryScanState(
    val step: ClapScanStep = ClapScanStep.LIBRARY,
    val retryFailedOnly: Boolean = false,
    val downloadApproved: Boolean = false,
    val scanDevice: Boolean = false,
    val libraryPercent: Int? = null,
    val running: Boolean = false,
    val downloadingModel: Boolean = false,
    val modelDownloadRequired: Boolean = false,
    val modelDownloadBytes: Long? = null,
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
    val scanStartedAt: Long = 0L
) {
    val percent: Int get() = if (total <= 0) 0 else
        ((completed + if (retryFailedOnly) 0 else failed) * 100L / total).toInt().coerceIn(0, 100)

    // A boot, sign-out or disabled background setting can pause even a pristine library.
    val canResume: Boolean get() = !running && stage == "Paused" && !modelDownloadRequired &&
        (pending > 0 || failed > 0) && scanStartedAt > lastScanAt

    val ready: Boolean get() = !running && !modelDownloadRequired && stage != "Error" &&
        total > 0 && completed == total && pending == 0 && failed == 0

    val retryOnContinue: Boolean get() = (failed > 0 && pending == 0) ||
        (retryFailedOnly && (modelDownloadRequired || stage == "Paused" || stage == "Error"))

    val analysing: Boolean get() = running && step == ClapScanStep.ANALYSIS

    val canAutoStart: Boolean get() = !running && !modelDownloadRequired && pending > 0 &&
        stage !in setOf("Error", "Queued", "Paused")

    // Transfer completion alone does not mean the ONNX session can analyse audio.
    val showDiscover: Boolean get() = ready || visibleStep == ClapScanStep.ANALYSIS

    val modelFraction: Float? get() = modelPercent.takeIf { it in 0..100 }?.div(100f)

    val visibleStep: ClapScanStep get() = when {
        ready -> ClapScanStep.RESULTS
        modelDownloadRequired -> ClapScanStep.MODEL
        !running && stage == "Retry needed" -> ClapScanStep.ANALYSIS
        step == ClapScanStep.RESULTS -> ClapScanStep.LIBRARY
        else -> step
    }
}
