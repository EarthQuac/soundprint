package digital.anchorstudio.soundprint

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SoundprintLegalPoliciesTest {
    @Test
    fun accountProofRequiresOnlyPrivacyAndTerms() {
        assertFalse(AccountChoices(privacy = true).complete)
        assertFalse(AccountChoices(terms = true).complete)
        val proof = AccountChoices(privacy = true, terms = true).proof()
        assertEquals(setOf("privacy", "terms", "revision"), proof.keys)
    }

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
        assertTrue(proText.contains("Google Play Billing"))
        assertTrue(refundText.contains("Cancel subscription"))
    }

    @Test
    fun privacyDescribesCurrentControlsAndPlayBilling() {
        val privacyText = documentsText("privacy")

        assertTrue(privacyText.contains("aged 13 and older"))
        assertTrue(privacyText.contains("We aim to respond within 30 days."))
        assertTrue(privacyText.contains("does not send it to us"))
        for (id in listOf("terms", "privacy")) {
            val text = documentsText(id)
            assertTrue(text.contains("13 to 17 need approval from a parent or legal guardian"))
            assertTrue(text.contains("Children under 13 cannot create accounts"))
            assertTrue(text.contains("24 hours"))
            assertFalse(text.contains("18 or older to create or use an account"))
            assertTrue(text.contains("at least 60 days’ notice"))
            assertTrue(text.contains("Your local music stays with you"))
        }
        assertFalse(privacyText.contains("under 18, do not create"))
        assertFalse(privacyText.contains("draft", ignoreCase = true))
        assertTrue(privacyText.contains("purchase token"))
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
    fun termsCoverAgeAndPlayBilling() {
        val terms = soundprintLegalDocuments.single { it.id == "terms" }
        assertEquals(terms.sections.indices.toList(), termsChapters.flatMap { it.second })
        val body = documentsText("terms")
        assertFalse(body.contains("draft", ignoreCase = true))
        assertTrue(body.contains("Google Play Billing"))
        assertTrue(body.contains("aged 13 or older"))
        assertTrue(body.contains("lifetime Pro access"))
        assertTrue(body.contains("soundprint.anchorstuds.com/privacy"))
        assertTrue(body.contains("soundprint.anchorstuds.com/account-deletion"))
    }

    private fun documentsText(id: String): String =
        soundprintLegalDocuments.single { it.id == id }.sections.joinToString(" ") { it.body }
}
