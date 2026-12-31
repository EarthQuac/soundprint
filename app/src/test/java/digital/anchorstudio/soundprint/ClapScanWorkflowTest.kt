package digital.anchorstudio.soundprint

import androidx.work.workDataOf
import org.junit.Test

class ClapScanWorkflowTest {
    @Test fun preparingLocalModelNeverRepresentsAnalysis() {
        val module = ClapLibraryScanState(running = true, step = ClapScanStep.MODEL, modelPercent = 100)
        check(!module.analysing && !module.ready)
        val partial = module.copy(step = ClapScanStep.ANALYSIS, total = 3, completed = 1, pending = 2)
        check(partial.analysing && partial.percent == 33 && !partial.ready)
        check(!partial.copy(running = false, stage = "Paused").analysing)
    }

    @Test fun pauseFlagAloneDoesNotCreateAResumableScan() {
        val fresh = ClapLibraryScanState(stage = "Paused", total = 12, pending = 12)
        check(!fresh.canResume && !fresh.canAutoStart)
        check(fresh.copy(scanStartedAt = 1L).canResume)
        val previous = fresh.copy(completed = 1, pending = 11, lastScanAt = 50L, scanStartedAt = 40L)
        check(!previous.canResume)
        check(previous.copy(scanStartedAt = 60L).canResume)
        check(!previous.copy(scanStartedAt = 60L, stage = "New music").canResume)
        val settled = fresh.copy(completed = 12, pending = 0)
        check(!settled.canResume && settled.ready)
    }

    @Test fun emptyAndCachedLibrariesSkipModelPreparation() {
        check(clapScanAction(0, 0, false) == ClapScanAction.EMPTY)
        check(clapScanAction(1001, 0, false) == ClapScanAction.FINISHED)
        check(clapScanAction(1001, 800, false) == ClapScanAction.RECLASSIFY)
        check(!ClapLibraryScanState().ready)
    }

    @Test fun firstScanAndMixedLibraryAlwaysPrepareLocalModel() {
        check(clapScanAction(1, 1, true) == ClapScanAction.PREPARE)
        check(clapScanAction(10, 4, true) == ClapScanAction.PREPARE)
    }

    @Test fun oldDownloadPromptsAndTransferErrorsAreDiscardedWithoutHidingLocalFailures() {
        for (waiting in listOf(true, false)) {
            val legacy = workDataOf("scan_step" to "MODEL", "model_download_required" to waiting)
            check(ClapMoodScanWork.isLegacyModelStep(legacy))
        }
        val oldScan = workDataOf("scan_step" to "ANALYSIS", "model_download_required" to false)
        check(!ClapMoodScanWork.isLegacyModelStep(oldScan))
        val current = ClapMoodScanWork.progressData(ClapLibraryScanState(
            step = ClapScanStep.MODEL, stage = "Error", retryFailedOnly = true
        ))
        check(!ClapMoodScanWork.isLegacyModelStep(current))
        check(current.getBoolean("retry_failed_only", false))
    }

    @Test fun partialResultsAndInterruptionsNeverUnlockCompletion() {
        val scanning = ClapLibraryScanState(total = 1001, completed = 1000, pending = 1, running = true)
        check(!scanning.ready && !scanning.canAutoStart)
        val idle = scanning.copy(running = false)
        check(idle.canAutoStart && !idle.ready)
        for (stage in listOf("Paused", "Error", "Queued")) {
            check(!idle.copy(stage = stage).canAutoStart)
        }
        check(!idle.copy(pending = 0, failed = 1).ready)
        check(!idle.copy(pending = 0, completed = 1001, stage = "Error").ready)
        check(idle.copy(pending = 0, completed = 1001).visibleStep == ClapScanStep.RESULTS)
    }

    @Test fun failedOnlyRetrySurvivesPauseAndLocalModelError() {
        val failed = ClapLibraryScanState(total = 10, completed = 7, failed = 3, stage = "Retry needed")
        check(failed.retryOnContinue)
        val retry = failed.copy(retryFailedOnly = true, pending = 3, step = ClapScanStep.MODEL, stage = "Paused")
        check(retry.retryOnContinue && !retry.canAutoStart)
        check(retry.visibleStep == ClapScanStep.MODEL && retry.percent == 70)
        check(retry.copy(stage = "Error").retryOnContinue)
        check(!retry.copy(stage = "New music", failed = 0).retryOnContinue)
    }

    @Test fun verificationIsMeasuredAndOnlyThePreparedSessionOpensDiscover() {
        check(ClapModelProgress("Preparing", 8, -1).percent == -1)
        check(ClapModelProgress("Verifying", 0, 100).percent == 0)
        check(ClapModelProgress("Verifying", 43, 200).percent == 21)
        check(ClapModelProgress("Initializing", 3, 3).percent == 100)
        val preparing = ClapLibraryScanState(step = ClapScanStep.MODEL, running = true, pending = 3, total = 4, completed = 1)
        check(preparing.modelFraction == null && !preparing.showDiscover)
        check(preparing.copy(modelPercent = 50).modelFraction == 0.5f)
        val verified = preparing.copy(modelPercent = 100)
        check(!verified.showDiscover)
        check(!verified.copy(running = false, stage = "Error").showDiscover)
        val scanning = verified.copy(step = ClapScanStep.ANALYSIS)
        check(scanning.showDiscover && !scanning.ready && scanning.percent == 25)
        check(scanning.copy(running = false, pending = 0, completed = 4).ready)
    }

    @Test fun chargingWaitPreservesProgressWithoutShowingPreparationOrStartingAnotherScan() {
        val active = ClapLibraryScanState(step = ClapScanStep.ANALYSIS, running = true,
            completed = 60, total = 120, pending = 60, currentTitle = "In progress", currentTrackId = "track")
        val waiting = active.waitForCharge(ClapPower(false, "job"))
        check(waiting.stage == "Paused until charging")
        check(waiting.waitingForCharge && !waiting.analysing && !waiting.canAutoStart && !waiting.canResume)
        check(waiting.percent == 50 && waiting.currentTitle.isEmpty() && waiting.currentTrackId == null)
        val connected = waiting.waitForCharge(ClapPower(true, "job", 3))
        check(connected.stage == "Charger connected" && "3 minutes" in connected.message)
        check(!connected.ready && !connected.analysing && !connected.canAutoStart)
    }
}
