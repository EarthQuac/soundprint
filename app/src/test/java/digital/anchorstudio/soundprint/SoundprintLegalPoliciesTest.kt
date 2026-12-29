package digital.anchorstudio.soundprint

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SoundprintLegalPoliciesTest {
    @Test
    fun policyCenterContainsTheDocumentsAndCurrentAvailabilityFacts() {
        val documents = soundprintLegalDocuments.associateBy { it.id }

        assertEquals(
            setOf("privacy", "terms", "pro", "refunds", "copyright", "deletion"),
            documents.keys
        )
        assertTrue(documents.values.all { it.title.isNotBlank() && it.sections.isNotEmpty() })

        val proText = documents.getValue("pro").sections.joinToString(" ") { it.body }
        val refundText = documents.getValue("refunds").sections.joinToString(" ") { it.body }
        assertTrue(proText.contains("paid subscriptions are not available"))
        assertTrue(refundText.contains("there is no Soundprint purchase to cancel or refund"))
    }

    @Test
    fun privacyDescribesCurrentControlsAndFutureBilling() {
        val privacyText = documentsText("privacy")

        assertTrue(privacyText.contains("anyone under 18 is a child"))
        assertTrue(privacyText.contains("written consent"))
        assertTrue(privacyText.contains("no in-app process to verify"))
        assertFalse(privacyText.contains("draft", ignoreCase = true))
        assertTrue(privacyText.contains("Paid checkout is unavailable"))
        assertTrue(privacyText.contains("soundprint.anchorstuds.com/data-deletion"))
        assertTrue(privacyText.contains("soundprint.anchorstuds.com/account-deletion"))
    }

    @Test
    fun accountDeletionCopySeparatesCloudDeletionFromLocalLibraryData() {
        val deletionText = documentsText("deletion")

        assertTrue(deletionText.contains("SOUNDPRINT/DELETE"))
        assertTrue(deletionText.contains("local audio files and local library are not deleted"))
        assertTrue(deletionText.contains("account-deletion"))
    }

    @Test
    fun everyPrivacySectionAppearsOnceInReadingOrder() {
        val sections = soundprintLegalDocuments.single { it.id == "privacy" }.sections
        assertEquals(sections.indices.toList(), privacyChapters.flatMap { it.second })
        assertEquals(privacyChapters.size, privacyChapters.map { it.first }.distinct().size)
    }

    @Test
    fun termsShowCurrentOfferAndKeepFutureBillingConditional() {
        val terms = soundprintLegalDocuments.single { it.id == "terms" }
        assertEquals(terms.sections.indices.toList(), termsChapters.flatMap { it.second })
        val body = documentsText("terms")
        assertFalse(body.contains("draft", ignoreCase = true))
        assertTrue(body.contains("does not offer paid checkout"))
        assertTrue(body.contains("lifetime Pro access"))
        assertTrue(body.contains("soundprint.anchorstuds.com/privacy"))
        assertTrue(body.contains("soundprint.anchorstuds.com/account-deletion"))
    }

    private fun documentsText(id: String): String =
        soundprintLegalDocuments.single { it.id == id }.sections.joinToString(" ") { it.body }
}
