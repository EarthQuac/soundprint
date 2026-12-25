package digital.anchorstudio.soundprint

import org.junit.Test

class ClapScanWorkflowTest {
    @Test fun explicitModuleInstallWorksWithoutPendingAudioAndNeverRepresentsAnalysis() {
        for (total in listOf(0, 42)) {
            check(clapScanAction(total, 0, false, false, true, moduleOnly = true) == ClapScanAction.PREPARE)
        }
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
        check(!previous.copy(scanStartedAt = 60L, modelDownloadRequired = true).canResume)
        check(!previous.copy(scanStartedAt = 60L, stage = "New music").canResume)
        val settled = fresh.copy(completed = 12, pending = 0)
        check(!settled.canResume && settled.ready)
    }

    @Test fun emptyAndCachedLibrariesNeverRequestDownloads() {
        check(clapScanAction(0, 0, false, false, false) == ClapScanAction.EMPTY)
        check(clapScanAction(1001, 0, false, false, false) == ClapScanAction.FINISHED)
        check(clapScanAction(1001, 800, false, false, false) == ClapScanAction.RECLASSIFY)
        check(!ClapLibraryScanState().ready)
    }

    @Test fun onlyMissingAudioModelRequiresConsent() {
        check(clapScanAction(10, 4, true, false, false) == ClapScanAction.CONSENT)
        check(clapScanAction(10, 4, true, true, false) == ClapScanAction.PREPARE)
        check(clapScanAction(10, 4, true, false, true) == ClapScanAction.PREPARE)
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

    @Test fun failedOnlyRetrySurvivesConsentPauseAndDownloadFailure() {
        val failed = ClapLibraryScanState(total = 10, completed = 7, failed = 3, stage = "Retry needed")
        check(failed.retryOnContinue)
        val waiting = failed.copy(retryFailedOnly = true, pending = 3, modelDownloadRequired = true)
        check(waiting.retryOnContinue && !waiting.canAutoStart)
        check(waiting.visibleStep == ClapScanStep.MODEL && waiting.percent == 70)
        val resumed = waiting.copy(modelDownloadRequired = false, downloadApproved = true)
        check(resumed.copy(stage = "Paused").retryOnContinue)
        check(resumed.copy(stage = "Error").retryOnContinue)
        check(!resumed.copy(stage = "New music", failed = 0).retryOnContinue)
    }

    @Test fun transferIsMeasuredAndOnlyThePreparedSessionOpensDiscover() {
        check(clapTransferPercent(8, 0) == -1)
        check(clapTransferPercent(0, 100) == 0)
        check(clapTransferPercent(43, 200) == 21)
        check(clapTransferPercent(201, 200) == 100)
        val preparing = ClapLibraryScanState(step = ClapScanStep.MODEL, running = true, pending = 3, total = 4, completed = 1)
        check(preparing.modelFraction == null && !preparing.showDiscover)
        check(preparing.copy(modelPercent = 50).modelFraction == 0.5f)
        val downloaded = preparing.copy(modelPercent = 100)
        check(!downloaded.showDiscover)
        check(!downloaded.copy(running = false, stage = "Error").showDiscover)
        val scanning = downloaded.copy(step = ClapScanStep.ANALYSIS)
        check(scanning.showDiscover && !scanning.ready && scanning.percent == 25)
        check(scanning.copy(running = false, pending = 0, completed = 4).ready)
    }

    @Test fun pauseAndLatePlayCallbacksOnlyFinishOnce() {
        for (first in listOf("pause", "completed", "failed")) {
            val transfer = ClapTransferCompletion()
            val events = mutableListOf<String>()
            for (event in listOf(first, "pause", "completed", "failed")) {
                transfer.finish { events.add(event) }
            }
            check(events == listOf(first))
        }
    }
}
