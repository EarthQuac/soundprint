package digital.anchorstudio.soundprint

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.font.FontWeight
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import io.github.jan.supabase.auth.auth
import io.github.jan.supabase.auth.status.SessionStatus
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import java.security.KeyStore
import javax.crypto.KeyGenerator
import javax.crypto.Mac
import javax.crypto.SecretKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.CompletableDeferred
import org.json.JSONObject
import kotlinx.coroutines.NonCancellable
import java.util.concurrent.atomic.AtomicLong

internal data class SoundprintProStatus(
    val hasPro: Boolean = false,
    val source: String? = null,
    val expiresAt: String? = null,
    val isFounder: Boolean = false,
    val isLifetime: Boolean = false,
    val accountId: String? = null,
    /** Cached expiry (epoch ms) for this grant; 0 means no end date. */
    val expiresAtMillis: Long = 0L,
    /** Server clock at the time of the answer, if the server reported it. */
    val serverNowMillis: Long? = null,
    internal val generation: Long = 0L
) {
    // Founder and Lifetime are the only tiers allowed to write Soundprint-supplied
    // artwork into an audio file. Pro entitlement alone is deliberately insufficient.
    val canWriteSoundprintArtworkToFile: Boolean
        get() = hasPro && (isFounder || isLifetime)
}

/** Public offer data must never be reset by a reduced authenticated status response. */
internal data class FounderAvailability(
    val founderOfferEnabled: Boolean = false,
    val founderCapacity: Int = 100,
    val founderRemaining: Int = 0
)

internal fun FounderAvailability.afterClaim(result: JSONObject): FounderAvailability = when {
    result.opt("already_entitled") == true -> this
    result.opt("claimed") == true -> {
        val capacity = result.optInt("capacity", founderCapacity).coerceAtLeast(0)
        val number = result.optInt("claim_number", capacity - founderRemaining + 1).coerceIn(0, capacity)
        copy(founderCapacity = capacity, founderRemaining = capacity - number)
    }
    result.optString("reason") == "sold_out" -> copy(founderRemaining = 0)
    result.optString("reason") == "offer_unavailable" -> copy(founderOfferEnabled = false)
    else -> this
}

// Only messages we compose locally can reach the Pro screen. SDK exceptions may contain headers.
internal class ProServiceFailure(message: String) : Exception(message)

internal fun parseFounderAvailability(payload: JSONObject): FounderAvailability {
    val offer = payload.optJSONObject("availability")
        ?: error("The Founder Access availability response was incomplete.")
    val enabled = offer.opt("founder_offer_enabled") as? Boolean
    val capacity = offer.opt("founder_capacity") as? Int
    val remaining = offer.opt("founder_remaining") as? Int
    check(enabled != null && capacity != null && capacity > 0 && remaining != null && remaining in 0..capacity) {
        "The Founder Access availability response was invalid."
    }
    return FounderAvailability(enabled, capacity, remaining)
}

internal fun parseProStatus(payload: JSONObject, accountId: String): SoundprintProStatus {
    val status = payload.optJSONObject("status")
        ?: error("The Pro status response was incomplete.")
    val hasPro = status.opt("has_pro") as? Boolean
        ?: error("The Pro service did not confirm the account's status.")
    val source = (status.opt("source") as? String)?.takeIf { it.isNotBlank() && it != "null" }
    check(!hasPro || (source != null && status.has("expires_at"))) {
        "The Pro service did not confirm the grant details."
    }
    val serverNow = ProGrantPolicy.parseIsoMillis(status.optString("server_now"))
    val rawExpiresAt = status.optString("expires_at").takeUnless { it == "null" || it.isBlank() }
    return SoundprintProStatus(
        hasPro = hasPro,
        source = source,
        expiresAt = rawExpiresAt,
        expiresAtMillis = ProGrantPolicy.expiryMillis(rawExpiresAt, maxOf(System.currentTimeMillis(), serverNow ?: 0L)),
        serverNowMillis = serverNow,
        isFounder = hasPro && source == "founder",
        isLifetime = hasPro && source == "lifetime",
        accountId = accountId
    )
}

internal object SoundprintProAccess {
    private val claimMutex = Mutex()
    private val statusGeneration = AtomicLong()
    private val statusRefreshMutex = Mutex()
    private val inFlightStatusRefreshes = mutableMapOf<String, CompletableDeferred<SoundprintProStatus>>()

    fun hasSession(): Boolean = SoundprintSupabase.client.auth.currentAccessTokenOrNull() != null

    fun currentUserId(): String? = SoundprintSupabase.client.auth.currentUserOrNull()?.id

    /**
     * Waits (bounded) for Supabase to finish restoring its stored session. Background workers call this
     * before trusting the cached grant, so "no session yet" is never mistaken for "signed out".
     * Returns null if restoration did not finish in time; callers then rely on the cached grant.
     */
    suspend fun awaitSessionResolved(timeoutMillis: Long = 10_000L): SessionStatus? =
        withTimeoutOrNull(timeoutMillis) {
            SoundprintSupabase.client.auth.sessionStatus.first { it !is SessionStatus.Initializing }
        }

    fun isCurrent(status: SoundprintProStatus): Boolean =
        status.accountId != null && currentUserId() == status.accountId && statusGeneration.get() == status.generation

    suspend fun refresh(): SoundprintProStatus {
        // Concurrent callers for the same account await one shared request rather than
        // serially hitting the Pro endpoint. Requests for different accounts stay isolated.
        val accountId = currentUserId()
            ?: error("Sign in to your verified Soundprint account to continue.")
        val (sharedResult, isRequestOwner, generation) = statusRefreshMutex.withLock {
            val generation = statusGeneration.get()
            val existing = inFlightStatusRefreshes[accountId]
            if (existing != null && !existing.isCompleted) {
                Triple(existing, false, generation)
            } else {
                val pending = CompletableDeferred<SoundprintProStatus>()
                inFlightStatusRefreshes[accountId] = pending
                Triple(pending, true, generation)
            }
        }
        if (!isRequestOwner) {
            val result = try {
                sharedResult.await()
            } catch (cancelled: CancellationException) {
                // Cancellation of the request owner is not cancellation of a waiting worker.
                currentCoroutineContext().ensureActive()
                throw java.io.IOException("Pro verification was interrupted.", cancelled)
            }
            check(isCurrent(result)) {
                "The active account changed while Pro access was being checked."
            }
            return result
        }
        try {
            val result = withContext(Dispatchers.IO) {
                val payload = invoke("status", accountId)
                parseProStatus(payload, accountId).copy(generation = generation)
            }
            check(isCurrent(result)) { "The active account or entitlement changed during verification." }
            sharedResult.complete(result)
            return result
        } catch (error: Throwable) {
            sharedResult.completeExceptionally(error)
            throw error
        } finally {
            withContext(NonCancellable) {
                statusRefreshMutex.withLock {
                    if (inFlightStatusRefreshes[accountId] === sharedResult) {
                        inFlightStatusRefreshes.remove(accountId)
                    }
                }
            }
        }
    }

    suspend fun refreshFounderAvailability(): FounderAvailability =
        parseFounderAvailability(invoke("founder-availability"))

    suspend fun claimFounder(expectedAccountId: String? = currentUserId()): JSONObject {
        val accountId = expectedAccountId?.takeIf { it.isNotBlank() }
            ?: error("Sign in to your verified Soundprint account to continue.")
        check(claimMutex.tryLock()) { "A Founder claim is already in progress." }
        try {
            val result = invoke("claim-founder", accountId).optJSONObject("result")
                ?: error("The founder claim response was incomplete.")
            check(currentUserId() == accountId) { "The active account changed while Founder Access was being claimed." }
            check(result.opt("claimed") is Boolean &&
                (!result.has("already_entitled") || result.opt("already_entitled") is Boolean)) {
                "The founder claim response was invalid."
            }
            if (result.opt("claimed") == true || result.opt("already_entitled") == true) {
                check(result.opt("source") is String && result.has("ends_at")) {
                    "The founder claim response was incomplete."
                }
                // A Free check started before the claim cannot revoke the new grant.
                statusRefreshMutex.withLock {
                    statusGeneration.incrementAndGet()
                    inFlightStatusRefreshes.remove(accountId)
                }
            }
            return result
        } finally {
            claimMutex.unlock()
        }
    }

    private suspend fun invoke(action: String, accountId: String? = null): JSONObject {
        check(accountId != null || action == "founder-availability")
        val (code, body) = SoundprintSupabase.postFunction(
            "soundprint-pro", JSONObject().put("action", action).toString(), accountId
        )
        val json = runCatching { JSONObject(body) }.getOrElse {
            error("The Pro service returned an unreadable response ($code).")
        }
        if (code !in 200..299) {
            val reason = json.optString("error")
            throw ProServiceFailure(
                when (reason) {
                    "verified_email_required" -> "Verify your email address before claiming Pro access."
                    "invalid_session", "authentication_required" -> "Your session expired. Sign in again."
                    "founder_claim_unavailable" -> "Founder Access is temporarily unavailable. Please try again."
                    "status_unavailable", "service_unavailable" -> "Pro status is temporarily unavailable. Please try again."
                    else -> "The Pro request could not be completed ($code)."
                }
            )
        }
        if (json.opt("ok") != true) error("The Pro service could not complete the request.")
        return json
    }
}

internal sealed interface SoundprintProEntitlementState {
    data object Loading : SoundprintProEntitlementState
    data class Pro(
        val accountId: String,
        val canWriteArtwork: Boolean,
        val verifiedAtMillis: Long,
        val expiresAtMillis: Long = 0L
    ) : SoundprintProEntitlementState
    data class Free(val accountId: String? = null) : SoundprintProEntitlementState
}

/** HMAC-SHA256 with a non-exportable Android Keystore key; null if the Keystore is unusable. */
internal object KeystoreProGrantSigner : ProGrantSigner {
    private const val ALIAS = "soundprint_pro_grant_hmac_v1"

    override fun sign(payload: String): String? = runCatching {
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val key = (keyStore.getKey(ALIAS, null) as? SecretKey) ?: run {
            val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_HMAC_SHA256, "AndroidKeyStore")
            generator.init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_SIGN).build())
            generator.generateKey()
        }
        val mac = Mac.getInstance("HmacSHA256").apply { init(key) }
        Base64.encodeToString(mac.doFinal(payload.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)
    }.getOrNull()
}

/**
 * App-wide entitlement state. A previously server-verified, account-bound, signed Pro grant is
 * restored synchronously from local storage and survives auth refresh/network failures.
 * Only a confirmed Free response, explicit sign-out, an account change, or the grant's own end date
 * (plus grace, see [ProGrantPolicy]) clears that grant. This object is the only writer of the grant;
 * it lives in a preferences file that is excluded from Android backup.
 */
internal object SoundprintProGate {
    private const val PREFS = "soundprint_pro_grant"
    private const val KEY_ACCOUNT = "account"
    private const val KEY_ARTWORK = "artwork"
    private const val KEY_VERIFIED_AT = "verified_at"
    private const val KEY_EXPIRES_AT = "expires_at"
    private const val KEY_SIGNATURE = "sig"
    private const val KEY_HIGH_WATER = "clock_high_water"
    private const val KEY_VERIFIED_ELAPSED = "verified_elapsed_realtime"
    private const val KEY_VERIFIED_BOOT = "verified_boot_count"
    private const val HIGH_WATER_PERSIST_INTERVAL_MS = 15L * 60 * 1000

    internal var signer: ProGrantSigner = KeystoreProGrantSigner

    private var appContext: Context? = null
    @Volatile private var highWaterMillis: Long = 0L
    @Volatile private var verifiedElapsedRealtime: Long = 0L
    @Volatile private var verifiedBootCount: Int = -1
    @Volatile private var highWaterPersistedAt: Long = 0L
    private var entitlement by mutableStateOf<SoundprintProEntitlementState>(
        SoundprintProEntitlementState.Loading
    )

    val state: SoundprintProEntitlementState get() = entitlement

    @get:Synchronized
    val hasPro: Boolean
        get() {
            val grant = entitlement as? SoundprintProEntitlementState.Pro ?: return false
            val session = SoundprintSupabase.client.auth.sessionStatus.value
            if (session is SessionStatus.NotAuthenticated) return false
            val activeAccount = (session as? SessionStatus.Authenticated)?.session?.user?.id
            if (session is SessionStatus.Authenticated && activeAccount == null) return false
            // activeAccount == null covers the short window while Supabase restores its session.
            // Background workers wait for the session to resolve (awaitSessionResolved) before relying on this.
            if (activeAccount != null && activeAccount != grant.accountId) return false
            val now = System.currentTimeMillis()
            if (now > highWaterMillis) highWaterMillis = now
            return ProGrantPolicy.isActive(grant.toGrant(), now, highWaterMillis, elapsedSinceVerification())
        }
    val isResolved: Boolean
        get() = entitlement !is SoundprintProEntitlementState.Loading
    val canWriteSoundprintArtworkToFile: Boolean
        get() = (entitlement as? SoundprintProEntitlementState.Pro)
            ?.takeIf { hasPro }?.canWriteArtwork == true
    /** Account the cached grant belongs to, if any. */
    val cachedAccountId: String?
        get() = (entitlement as? SoundprintProEntitlementState.Pro)?.accountId
    var lockedFeature by mutableStateOf<String?>(null)

    private fun SoundprintProEntitlementState.Pro.toGrant() =
        ProGrant(accountId, canWriteArtwork, verifiedAtMillis, expiresAtMillis)

    private fun prefs() = appContext?.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    // A running process cannot survive a device reboot. Avoid reading Settings
    // through the content resolver on every entitlement-gated recomposition.
    private val currentBootCount by lazy {
        try {
            android.provider.Settings.Global.getInt(
                requireNotNull(appContext).contentResolver, android.provider.Settings.Global.BOOT_COUNT, -1
            )
        } catch (unavailable: SecurityException) {
            // The existing wall-clock high-water protection still applies.
            -1
        }
    }

    /** Monotonic time since the last server verification, or null if it cannot be trusted (reboot, unknown). */
    private fun elapsedSinceVerification(): Long? {
        if (verifiedElapsedRealtime <= 0L || verifiedBootCount < 0) return null
        if (currentBootCount != verifiedBootCount) return null
        return (android.os.SystemClock.elapsedRealtime() - verifiedElapsedRealtime).takeIf { it >= 0L }
    }

    /** Call before the first entitlement-gated composition. */
    @Synchronized
    fun restoreCached(context: Context) {
        // Restore once per process; never overwrite a freshly verified in-memory grant
        // with an older cache snapshot during Compose recomposition.
        if (appContext != null) return
        appContext = context.applicationContext
        val prefs = prefs()!!
        highWaterMillis = prefs.getLong(KEY_HIGH_WATER, 0L)
        verifiedElapsedRealtime = prefs.getLong(KEY_VERIFIED_ELAPSED, 0L)
        verifiedBootCount = prefs.getInt(KEY_VERIFIED_BOOT, -1)
        migrateLegacyGrantIfNeeded(prefs)
        val accountId = prefs.getString(KEY_ACCOUNT, null)?.takeIf { it.isNotBlank() }
        val grant = accountId?.let {
            ProGrant(
                accountId = it,
                canWriteArtwork = prefs.getBoolean(KEY_ARTWORK, false),
                verifiedAtMillis = prefs.getLong(KEY_VERIFIED_AT, 0L),
                expiresAtMillis = prefs.getLong(KEY_EXPIRES_AT, 0L)
            )
        }
        // Missing, unsigned-when-a-key-exists, tampered, or never-verified records are not authoritative Free;
        // they simply grant nothing until an authenticated server answer arrives.
        entitlement = if (grant != null && grant.verifiedAtMillis > 0L &&
            ProGrantPolicy.verify(grant, prefs.getString(KEY_SIGNATURE, null), signer)
        ) {
            SoundprintProEntitlementState.Pro(
                grant.accountId, grant.canWriteArtwork, grant.verifiedAtMillis, grant.expiresAtMillis
            )
        } else {
            SoundprintProEntitlementState.Loading
        }
    }

    /**
     * Builds 1.x: the grant lived unsigned in "soundprint_playback_options". Adopt a legacy account-bound grant once
     * so existing paid users are not locked out offline right after updating, then delete the legacy copy. The next
     * successful server check replaces it with a signed grant.
     */
    private fun migrateLegacyGrantIfNeeded(newPrefs: android.content.SharedPreferences) {
        val legacy = appContext?.getSharedPreferences("soundprint_playback_options", Context.MODE_PRIVATE) ?: return
        val hasNewGrant = newPrefs.getString(KEY_ACCOUNT, null) != null
        val account = legacy.getString("pro_entitled_user", null)?.takeIf { it.isNotBlank() }
        val verifiedAt = legacy.getLong("pro_entitlement_verified_at", 0L)
        if (!hasNewGrant && account != null && legacy.getBoolean("pro_entitled", false) && verifiedAt > 0L) {
            persist(ProGrant(account, legacy.getBoolean("pro_artwork_entitled", false), verifiedAt, 0L))
        }
        // The legacy copy was unsigned and nothing reads it any more; remove it so it cannot linger in backups.
        if (legacy.contains("pro_entitled") || legacy.contains("pro_artwork_entitled") ||
            legacy.contains("pro_entitled_user") || legacy.contains("pro_entitlement_verified_at")
        ) {
            legacy.edit()
                .remove("pro_entitled").remove("pro_artwork_entitled")
                .remove("pro_entitled_user").remove("pro_entitlement_verified_at")
                .apply()
        }
    }

    @Synchronized
    fun beginVerification() {
        // Keep a previously verified grant while auth refresh is in flight.
        if (entitlement !is SoundprintProEntitlementState.Pro) {
            entitlement = SoundprintProEntitlementState.Loading
        }
        lockedFeature = null
    }

    /** Applies a server status answer for the account that requested it, including expiry and server clock. */
    @Synchronized
    fun updateEntitlement(status: SoundprintProStatus) {
        val accountId = status.accountId ?: return
        if (!SoundprintProAccess.isCurrent(status)) return
        updateEntitlement(
            entitled = status.hasPro,
            canWriteSoundprintArtwork = status.canWriteSoundprintArtworkToFile,
            verifiedAccountId = accountId,
            expiresAtMillis = status.expiresAtMillis,
            serverNowMillis = status.serverNowMillis
        )
    }

    @Synchronized
    fun updateEntitlement(
        entitled: Boolean,
        canWriteSoundprintArtwork: Boolean = false,
        verifiedAccountId: String? = null,
        expiresAtMillis: Long = 0L,
        serverNowMillis: Long? = null
    ) {
        val accountId = verifiedAccountId
        if (!entitled && accountId == null &&
            SoundprintSupabase.client.auth.sessionStatus.value !is SessionStatus.NotAuthenticated
        ) return
        // Ignore a stale response if the active account changed after the request completed.
        if (SoundprintProAccess.currentUserId() != accountId) return
        if (entitled && !accountId.isNullOrBlank()) {
            // Anchor to the later of device and server time so a rolled-back device clock cannot
            // make a fresh answer look older than it is.
            val anchor = maxOf(System.currentTimeMillis(), serverNowMillis ?: 0L)
            if (anchor > highWaterMillis) highWaterMillis = anchor
            verifiedElapsedRealtime = android.os.SystemClock.elapsedRealtime()
            verifiedBootCount = currentBootCount
            val grant = ProGrant(accountId, canWriteSoundprintArtwork, anchor, expiresAtMillis.coerceAtLeast(0L))
            entitlement = SoundprintProEntitlementState.Pro(
                grant.accountId, grant.canWriteArtwork, grant.verifiedAtMillis, grant.expiresAtMillis
            )
            persist(grant)
            lockedFeature = null
        } else {
            entitlement = SoundprintProEntitlementState.Free(accountId)
            clearPersistedGrant()
        }
    }

    /** A different authenticated account must never inherit the previous account's cached grant. */
    @Synchronized
    fun clearForAccountChange(previousAccount: String) {
        if (cachedAccountId != previousAccount) return
        entitlement = SoundprintProEntitlementState.Loading
        clearPersistedGrant()
        lockedFeature = null
    }

    @Synchronized
    fun revokeArtworkWriteAccess() {
        val grant = entitlement as? SoundprintProEntitlementState.Pro ?: return
        val updated = grant.copy(canWriteArtwork = false)
        entitlement = updated
        persist(updated.toGrant())
    }

    fun hasVerifiedProAccess(): Boolean {
        val active = isResolved && hasPro
        if (active) persistHighWaterThrottled()
        return active
    }

    fun hasVerifiedArtworkWriteAccess(): Boolean =
        isResolved && canWriteSoundprintArtworkToFile

    fun require(feature: String): Boolean {
        if (isResolved && hasVerifiedProAccess()) return true
        lockedFeature = feature
        return false
    }

    private fun persist(grant: ProGrant) {
        prefs()?.edit()
            ?.putString(KEY_ACCOUNT, grant.accountId)
            ?.putBoolean(KEY_ARTWORK, grant.canWriteArtwork)
            ?.putLong(KEY_VERIFIED_AT, grant.verifiedAtMillis)
            ?.putLong(KEY_EXPIRES_AT, grant.expiresAtMillis)
            ?.putLong(KEY_HIGH_WATER, highWaterMillis)
            ?.putLong(KEY_VERIFIED_ELAPSED, verifiedElapsedRealtime)
            ?.putInt(KEY_VERIFIED_BOOT, verifiedBootCount)
            ?.also { editor ->
                val signature = ProGrantPolicy.sign(grant, signer)
                if (signature != null) editor.putString(KEY_SIGNATURE, signature) else editor.remove(KEY_SIGNATURE)
            }
            ?.commit()
        highWaterPersistedAt = System.currentTimeMillis()
    }

    private fun clearPersistedGrant() {
        verifiedElapsedRealtime = 0L
        verifiedBootCount = -1
        prefs()?.edit()
            ?.remove(KEY_ACCOUNT)?.remove(KEY_ARTWORK)?.remove(KEY_VERIFIED_AT)
            ?.remove(KEY_EXPIRES_AT)?.remove(KEY_SIGNATURE)
            ?.remove(KEY_VERIFIED_ELAPSED)?.remove(KEY_VERIFIED_BOOT)
            ?.putLong(KEY_HIGH_WATER, highWaterMillis)
            ?.commit()
    }

    /** Keeps the forward-only clock reasonably fresh on disk without writing on every check. */
    @Synchronized
    private fun persistHighWaterThrottled() {
        val now = System.currentTimeMillis()
        if (now - highWaterPersistedAt < HIGH_WATER_PERSIST_INTERVAL_MS) return
        highWaterPersistedAt = now
        prefs()?.edit()?.putLong(KEY_HIGH_WATER, highWaterMillis)?.apply()
    }
}

@Composable
internal fun ProFeatureLockedScreen(feature: String, description: String) {
    // Same card as the modal upgrade prompt so every locked surface looks and behaves the same.
    val onOpenPro = LocalSoundprintProUiAccess.current.onOpenPro
    // The card can be taller than the screen on small phones or with large text. A fixed-height
    // Column squeezed the last child (the button) until its label vanished, so scroll instead and
    // centre the card only when it fits.
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val minHeight = if (maxHeight == Dp.Infinity) 0.dp else maxHeight
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = minHeight)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            UpgradeCardContent(
                feature = feature,
                primaryLabel = "Explore Pro",
                onPrimary = onOpenPro
            )
        }
    }
}
