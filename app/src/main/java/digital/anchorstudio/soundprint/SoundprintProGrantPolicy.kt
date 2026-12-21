package digital.anchorstudio.soundprint

import java.security.MessageDigest
import java.time.OffsetDateTime

/** A server-verified Pro grant as cached on the device. [expiresAtMillis] == 0 means "no end date". */
internal data class ProGrant(
    val accountId: String,
    val canWriteArtwork: Boolean,
    val verifiedAtMillis: Long,
    val expiresAtMillis: Long = 0L
)

/** Signs a payload with a device-bound key. Returns null when no key is available on this device. */
internal fun interface ProGrantSigner {
    fun sign(payload: String): String?
}

/**
 * Rules for trusting a cached Pro grant while the server cannot be reached.
 *
 * - Open-ended grants (Founder, Lifetime) never expire offline: a paid user is not locked out by time.
 * - Grants with an end date are honoured until that date plus [EXPIRY_GRACE_MS], so a late renewal or a
 *   flaky connection does not lock out someone who has paid. A confirmed Free answer from the server
 *   always wins immediately.
 * - The clock can only move forward for expiry purposes ([highWaterMillis]), so rolling the device clock
 *   back does not extend an expiring grant.
 * - The cached record carries an HMAC signature. If the device has no signing key, an unsigned record is
 *   accepted rather than locking the user out.
 */
internal object ProGrantPolicy {
    const val EXPIRY_GRACE_MS: Long = 3L * 24 * 60 * 60 * 1000
    const val UNPARSEABLE_EXPIRY_FALLBACK_MS: Long = 7L * 24 * 60 * 60 * 1000

    /** An expiring grant must be re-confirmed by the server at least this often, however the clock behaves. */
    const val MAX_OFFLINE_AGE_MS: Long = 60L * 24 * 60 * 60 * 1000

    /**
     * @param elapsedSinceVerifiedMillis time elapsed on the monotonic clock since the server verified this grant,
     *   or null if unknown (device rebooted since). Unlike the wall clock it cannot be rolled back by the user.
     */
    fun isActive(
        grant: ProGrant,
        nowMillis: Long,
        highWaterMillis: Long,
        elapsedSinceVerifiedMillis: Long? = null
    ): Boolean {
        if (grant.accountId.isBlank() || grant.verifiedAtMillis <= 0L) return false
        if (grant.expiresAtMillis <= 0L) return true
        val monotonicNow = elapsedSinceVerifiedMillis?.takeIf { it >= 0L }
            ?.let { grant.verifiedAtMillis + it } ?: 0L
        val effectiveNow = maxOf(nowMillis, highWaterMillis, monotonicNow)
        if (effectiveNow - grant.verifiedAtMillis > MAX_OFFLINE_AGE_MS) return false
        return effectiveNow <= grant.expiresAtMillis + EXPIRY_GRACE_MS
    }

    fun payload(grant: ProGrant): String =
        "v1|${grant.accountId}|${grant.canWriteArtwork}|${grant.verifiedAtMillis}|${grant.expiresAtMillis}"

    fun sign(grant: ProGrant, signer: ProGrantSigner): String? = signer.sign(payload(grant))

    /**
     * @param storedSignature the signature saved with the grant, or null if none was saved.
     */
    fun verify(grant: ProGrant, storedSignature: String?, signer: ProGrantSigner): Boolean {
        val expected = signer.sign(payload(grant))
            ?: return storedSignature == null // no key on this device: accept only an unsigned record
        if (storedSignature == null) return false
        return MessageDigest.isEqual(expected.toByteArray(), storedSignature.toByteArray())
    }

    /** Parses a Postgres timestamptz such as `2027-01-01T00:00:00+00:00` or `...Z`. Null if blank/invalid. */
    fun parseIsoMillis(value: String?): Long? {
        val text = value?.trim()?.takeUnless { it.isEmpty() || it == "null" } ?: return null
        return runCatching { OffsetDateTime.parse(text).toInstant().toEpochMilli() }.getOrNull()
    }

    /**
     * Converts the server's `expires_at` into a cached expiry. No end date -> 0 (open-ended). A value that is
     * present but unreadable is bounded rather than treated as open-ended.
     */
    fun expiryMillis(rawExpiresAt: String?, anchorMillis: Long): Long {
        val text = rawExpiresAt?.trim()?.takeUnless { it.isEmpty() || it == "null" } ?: return 0L
        return parseIsoMillis(text) ?: (anchorMillis + UNPARSEABLE_EXPIRY_FALLBACK_MS)
    }
}
