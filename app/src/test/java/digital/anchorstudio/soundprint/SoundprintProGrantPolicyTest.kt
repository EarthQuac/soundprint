package digital.anchorstudio.soundprint

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SoundprintProGrantPolicyTest {
    private val day = 24L * 60 * 60 * 1000
    private val t0 = 1_800_000_000_000L
    private val fakeSigner = ProGrantSigner { "sig(" + it.hashCode() + ")" }
    private val noKeySigner = ProGrantSigner { null }

    private fun grant(expires: Long = 0L, verified: Long = t0, account: String = "user-1", artwork: Boolean = true) =
        ProGrant(account, artwork, verified, expires)

    // ---- expiry / TTL -----------------------------------------------------------------------------

    @Test fun openEndedGrantNeverExpiresOffline() {
        assertTrue(ProGrantPolicy.isActive(grant(), t0 + 3650 * day, t0 + 3650 * day))
    }

    @Test fun expiringGrantActiveBeforeEnd() {
        assertTrue(ProGrantPolicy.isActive(grant(expires = t0 + 30 * day), t0 + 29 * day, 0L))
    }

    @Test fun expiringGrantHonouredThroughGraceThenLapses() {
        val g = grant(expires = t0 + 30 * day)
        assertTrue(ProGrantPolicy.isActive(g, t0 + 30 * day + ProGrantPolicy.EXPIRY_GRACE_MS, 0L))
        assertFalse(ProGrantPolicy.isActive(g, t0 + 30 * day + ProGrantPolicy.EXPIRY_GRACE_MS + 1, 0L))
    }

    @Test fun rollingClockBackDoesNotExtendAnExpiringGrant() {
        val g = grant(expires = t0 + 30 * day)
        val highWater = t0 + 40 * day // clock was last seen well past expiry + grace
        assertFalse(ProGrantPolicy.isActive(g, t0 + 1 * day, highWater))
    }

    @Test fun rollingClockBackNeverLocksOutOpenEndedGrant() {
        assertTrue(ProGrantPolicy.isActive(grant(), t0 - 400 * day, t0 + 400 * day))
    }

    @Test fun neverVerifiedOrAnonymousGrantIsRejected() {
        assertFalse(ProGrantPolicy.isActive(grant(verified = 0L), t0, t0))
        assertFalse(ProGrantPolicy.isActive(grant(account = " "), t0, t0))
    }

    // ---- signature ---------------------------------------------------------------------------------

    @Test fun signedGrantRoundTrips() {
        val g = grant(expires = t0 + day)
        assertTrue(ProGrantPolicy.verify(g, ProGrantPolicy.sign(g, fakeSigner), fakeSigner))
    }

    @Test fun anyEditedFieldInvalidatesSignature() {
        val g = grant(expires = t0 + day)
        val sig = ProGrantPolicy.sign(g, fakeSigner)
        assertFalse(ProGrantPolicy.verify(g.copy(accountId = "user-2"), sig, fakeSigner))
        assertFalse(ProGrantPolicy.verify(g.copy(canWriteArtwork = !g.canWriteArtwork), sig, fakeSigner))
        assertFalse(ProGrantPolicy.verify(g.copy(expiresAtMillis = 0L), sig, fakeSigner))
        assertFalse(ProGrantPolicy.verify(g.copy(verifiedAtMillis = g.verifiedAtMillis + 1), sig, fakeSigner))
    }

    @Test fun unsignedRecordRejectedWhenDeviceHasKey() {
        assertFalse(ProGrantPolicy.verify(grant(), null, fakeSigner))
    }

    @Test fun forgedSignatureRejected() {
        assertFalse(ProGrantPolicy.verify(grant(), "sig(0)", fakeSigner))
    }

    @Test fun deviceWithoutKeyAcceptsUnsignedRecordInsteadOfLockingOutPaidUser() {
        assertTrue(ProGrantPolicy.verify(grant(), null, noKeySigner))
        assertNull(ProGrantPolicy.sign(grant(), noKeySigner))
    }

    @Test fun deviceWithoutKeyRejectsRecordThatWasSignedElsewhere() {
        assertFalse(ProGrantPolicy.verify(grant(), "sig(1)", noKeySigner))
    }

    // ---- server timestamps ---------------------------------------------------------------------------

    @Test fun parsesPostgresOffsetAndZuluTimestamps() {
        val expected = 1_798_761_600_000L // 2027-01-01T00:00:00Z
        assertEquals(expected, ProGrantPolicy.parseIsoMillis("2027-01-01T00:00:00+00:00"))
        assertEquals(expected, ProGrantPolicy.parseIsoMillis("2027-01-01T00:00:00Z"))
        assertEquals(expected, ProGrantPolicy.parseIsoMillis("2027-01-01T00:00:00.000000+00:00"))
        assertEquals(expected, ProGrantPolicy.parseIsoMillis("2027-01-01T02:00:00+02:00"))
    }

    @Test fun blankNullAndGarbageTimestampsParseToNull() {
        assertNull(ProGrantPolicy.parseIsoMillis(null))
        assertNull(ProGrantPolicy.parseIsoMillis(""))
        assertNull(ProGrantPolicy.parseIsoMillis("null"))
        assertNull(ProGrantPolicy.parseIsoMillis("not a date"))
    }

    @Test fun noEndDateMeansOpenEnded() {
        assertEquals(0L, ProGrantPolicy.expiryMillis(null, t0))
        assertEquals(0L, ProGrantPolicy.expiryMillis("null", t0))
    }

    @Test fun unreadableEndDateIsBoundedNotOpenEnded() {
        assertEquals(
            t0 + ProGrantPolicy.UNPARSEABLE_EXPIRY_FALLBACK_MS,
            ProGrantPolicy.expiryMillis("garbage", t0)
        )
    }

    // ---- monotonic clock and maximum offline age -----------------------------------------------------

    @Test fun monotonicElapsedTimeDefeatsAWallClockRollbackWithinABoot() {
        val g = grant(expires = t0 + 30 * day)
        // Wall clock was rolled back to the day of verification, but 40 real days have elapsed since.
        assertFalse(ProGrantPolicy.isActive(g, t0, 0L, elapsedSinceVerifiedMillis = 40 * day))
    }

    @Test fun monotonicElapsedTimeKeepsAValidGrantActive() {
        val g = grant(expires = t0 + 30 * day)
        assertTrue(ProGrantPolicy.isActive(g, t0 + 10 * day, 0L, elapsedSinceVerifiedMillis = 10 * day))
    }

    @Test fun unknownOrNegativeElapsedTimeIsIgnored() {
        val g = grant(expires = t0 + 30 * day)
        assertTrue(ProGrantPolicy.isActive(g, t0 + 1 * day, 0L, elapsedSinceVerifiedMillis = null))
        assertTrue(ProGrantPolicy.isActive(g, t0 + 1 * day, 0L, elapsedSinceVerifiedMillis = -5L))
    }

    @Test fun expiringGrantMustBeReconfirmedWithinMaxOfflineAge() {
        val g = grant(expires = t0 + 400 * day)
        assertTrue(ProGrantPolicy.isActive(g, t0 + 59 * day, 0L))
        assertFalse(ProGrantPolicy.isActive(g, t0 + 61 * day, 0L))
    }

    @Test fun openEndedGrantIgnoresMaxOfflineAge() {
        assertTrue(ProGrantPolicy.isActive(grant(), t0 + 500 * day, 0L, elapsedSinceVerifiedMillis = 500 * day))
    }
}
