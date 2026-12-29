package digital.anchorstudio.soundprint

import android.content.Intent
import android.net.Uri
import io.github.jan.supabase.auth.status.RefreshFailureCause
import io.github.jan.supabase.auth.status.SessionStatus
import io.ktor.utils.io.ByteReadChannel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AccountSecurityTest {
    private val offerJson = """{"availability":{"founder_offer_enabled":true,"founder_capacity":100,"founder_remaining":42}}"""
    private val freeJson = """{"status":{"has_pro":false,"source":null,"expires_at":null,"server_now":"2027-01-01T00:00:00Z"}}"""

    @Test fun reducedAuthenticatedResponseCannotSupplyOrErasePublicOffer() {
        val offer = parseFounderAvailability(JSONObject(offerJson))
        val account = parseProStatus(JSONObject(freeJson), "owner")
        assertFalse(account.hasPro)
        assertEquals("owner", account.accountId)
        assertEquals(1_798_761_600_000L, account.serverNowMillis)
        assertEquals(FounderAvailability(true, 100, 42), offer)
        // Supplying the wrong response shape must never produce a closed offer or a Free grant.
        assertThrows(IllegalStateException::class.java) { parseFounderAvailability(JSONObject(freeJson)) }
        assertThrows(IllegalStateException::class.java) { parseProStatus(JSONObject(offerJson), "owner") }
    }

    @Test fun rejectedOrReplayedClaimsDoNotConsumeAnotherSpot() {
        val offer = parseFounderAvailability(JSONObject(offerJson))
        val claimed = offer.afterClaim(JSONObject("""{"claimed":true,"claim_number":59,"capacity":100}"""))
        assertEquals(41, claimed.founderRemaining)
        assertEquals(claimed, claimed.afterClaim(JSONObject("""{"claimed":true,"already_entitled":true}""")))
        assertEquals(0, offer.afterClaim(JSONObject("""{"claimed":false,"reason":"sold_out"}""")).founderRemaining)
        assertFalse(offer.afterClaim(JSONObject("""{"reason":"offer_unavailable"}""")).founderOfferEnabled)
    }

    @Test fun invalidStatusCannotRevokeOrGrantAndExpiryIsPreserved() {
        listOf("{}", """{"has_pro":"false"}""", """{"has_pro":true,"source":"monthly"}""").forEach {
            assertThrows(IllegalStateException::class.java) {
                parseProStatus(JSONObject().put("status", JSONObject(it)), "owner")
            }
        }
        val grant = parseProStatus(JSONObject("""{"status":{"has_pro":true,"source":"monthly","expires_at":"2027-01-01T00:00:00Z"}}"""), "owner")
        assertTrue(grant.hasPro)
        assertEquals(1_798_761_600_000L, grant.expiresAtMillis)
        assertFalse(grant.canWriteSoundprintArtworkToFile)
        val founder = parseProStatus(JSONObject("""{"status":{"has_pro":true,"source":"founder","expires_at":null}}"""), "owner")
        assertTrue(founder.canWriteSoundprintArtworkToFile)
        assertEquals(0L, founder.expiresAtMillis)
        assertThrows(IllegalStateException::class.java) {
            parseFounderAvailability(JSONObject(offerJson.replace("42", "101")))
        }
    }

    @Test fun transientSdkStatesDoNotCountAsSignOut() {
        val outage = SessionStatus.RefreshFailure(RefreshFailureCause.NetworkError(IOException("offline")))
        assertTrue(outage.isRestoringOrRetrying())
        assertTrue(SessionStatus.Initializing.isRestoringOrRetrying())
        assertFalse(SessionStatus.NotAuthenticated().isRestoringOrRetrying())
        assertFalse(SessionStatus.NotAuthenticated(isSignOut = true).isRestoringOrRetrying())
    }

    @Test fun cancellationEscapesAndNetworkFailuresRemainRecoverable() {
        assertThrows(CancellationException::class.java) {
            runBlocking { runCatchingSuspend<Unit> { throw CancellationException("closed") } }
        }
        runBlocking {
            assertTrue(runCatchingSuspend<Unit> { throw IOException("offline") }.isFailure)
            assertTrue(runCatchingSuspend { parseProStatus(JSONObject(freeJson), "owner") }.isSuccess)
        }
    }

    @Test fun deletionRequiresAcknowledgedFreshProofAndRejectsClockRollback() {
        assertFalse(deletionConfirmationValid(0L, 1L))
        assertFalse(deletionConfirmationValid(100L, 99L))
        assertTrue(deletionConfirmationValid(100L, 600_099L))
        assertFalse(deletionConfirmationValid(100L, 600_100L))
        val response = JSONObject("""{"success":true,"verified":true,"expires_in_seconds":600}""")
        requireDeletionVerification(response)
        assertThrows(IllegalStateException::class.java) { requireDeletionVerification(response.put("verified", false)) }
        assertThrows(IllegalStateException::class.java) { requireDeletionVerification(response.put("verified", "true")) }
        assertThrows(IllegalStateException::class.java) { requireDeletionVerification(JSONObject()) }
    }

    @Test fun otpCooldownKeyIsStableAndDoesNotExposeEmail() {
        val key = otpCooldownKey("  Person@Example.org ")
        assertFalse(key.contains("@"))
        assertEquals(key, otpCooldownKey("person@example.org"))
        assertFalse(key == otpCooldownKey("other@example.org"))
    }

    @Test fun exportedActivityAcceptsOnlyUnambiguousPkceRedirects() {
        fun callback(url: String) = Intent(Intent.ACTION_VIEW, Uri.parse(url))
        assertEquals("a1-b2", SoundprintSupabase.pkceCode(callback("soundprint://auth?code=a1-b2")))
        listOf(
            "https://auth?code=a", "soundprint://account?code=a", "soundprint://host@auth?code=a",
            "soundprint://auth:80?code=a", "soundprint://auth/unrelated?code=a",
            "soundprint://auth?code=a&code=b", "soundprint://auth?code=a#access_token=x",
            "soundprint://auth?code=", "soundprint://auth?code=%0A", "soundprint://auth?code=" + "a".repeat(4097)
        ).forEach { assertNull(SoundprintSupabase.pkceCode(callback(it))) }
        assertNull(SoundprintSupabase.pkceCode(Intent(Intent.ACTION_SEND, Uri.parse("soundprint://auth?code=a"))))
    }

    @Test fun edgeResponsesAreBoundedIncludingUnknownLengthBodies() {
        val value = "x".repeat(16 * 1024)
        assertEquals(value, runBlocking { SoundprintSupabase.readEdgeBody(ByteReadChannel(value)) })
        assertThrows(IllegalStateException::class.java) {
            runBlocking { SoundprintSupabase.readEdgeBody(ByteReadChannel(value + "y")) }
        }
    }

    @Test fun selectAllCannotDeleteAnAccount() {
        val keys = PrivacyCategory.entries.map { it.key }
        assertEquals(keys.size, keys.toSet().size)
        assertFalse("account" in keys)
        assertEquals(setOf("history", "profile", "routines"),
            PrivacyCategory.entries.filterNot { it.deviceOnly }.map { it.key }.toSet())
        assertTrue(registrationAcknowledgement(IllegalStateException("User already registered")))
        assertFalse(registrationAcknowledgement(IOException("Network unavailable")))
    }
}
