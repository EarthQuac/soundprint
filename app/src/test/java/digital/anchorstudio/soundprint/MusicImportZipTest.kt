package digital.anchorstudio.soundprint

import org.junit.Test

class MusicImportZipTest {
    @Test fun protectsAllEntryTypesAndAcceptsExactLimits() = ImportArchiveCases.expansionLimits()
    @Test fun countsUnsupportedEntriesAndDirectories() = ImportArchiveCases.entryCount()
    @Test fun cancellationNeverDrainsAnUnreadEntry() = ImportArchiveCases.interruption()
}
