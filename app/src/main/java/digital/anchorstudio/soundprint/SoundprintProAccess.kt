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
import io.github.jan.supabase.auth.auth
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.CompletableDeferred
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

internal data class SoundprintProStatus(
    val hasPro: Boolean = false,
    val source: String? = null,
    val expiresAt: String? = null,
    val isFounder: Boolean = false,
    val isLifetime: Boolean = false,
    val founderOfferEnabled: Boolean = false,
    val founderCapacity: Int = 100,
    val founderRemaining: Int = 0,
    val accountId: String? = null
) {
    // Founder and Lifetime are the only tiers allowed to write Soundprint-supplied
    // artwork into an audio file. Pro entitlement alone is deliberately insufficient.
    val canWriteSoundprintArtworkToFile: Boolean
        get() = hasPro && (isFounder || isLifetime)
}

internal object SoundprintProAccess {
    private val statusRefreshMutex = Mutex()
    private val inFlightStatusRefreshes = mutableMapOf<String, CompletableDeferred<SoundprintProStatus>>()

    fun hasSession(): Boolean = SoundprintSupabase.client.auth.currentAccessTokenOrNull() != null

    fun currentUserId(): String? = SoundprintSupabase.client.auth.currentUserOrNull()?.id

    suspend fun refresh(): SoundprintProStatus {
        // Concurrent callers for the same account await one shared request rather than
        // serially hitting the Pro endpoint. Requests for different accounts stay isolated.
        val accountId = currentUserId()
            ?: error("Sign in to your verified Soundprint account to continue.")
        val token = SoundprintSupabase.client.auth.currentAccessTokenOrNull()
            ?: error("Your session expired. Sign in again.")
        val (sharedResult, isRequestOwner) = statusRefreshMutex.withLock {
            val existing = inFlightStatusRefreshes[accountId]
            if (existing != null && !existing.isCompleted) {
                existing to false
            } else {
                CompletableDeferred<SoundprintProStatus>().also {
                    inFlightStatusRefreshes[accountId] = it
                } to true
            }
        }
        if (!isRequestOwner) {
            val result = sharedResult.await()
            check(currentUserId() == accountId) {
                "The active account changed while Pro access was being checked."
            }
            return result
        }
        try {
            val result = withContext(Dispatchers.IO) {
                val payload = invoke("status", token = token)
                check(currentUserId() == accountId) {
                    "The active account changed while Pro access was being checked."
                }
                val status = payload.optJSONObject("status")
                    ?: error("The Pro status response was incomplete.")
                SoundprintProStatus(
                    hasPro = status.optBoolean("has_pro", false),
                    source = status.optString("source").takeUnless { it == "null" || it.isBlank() },
                    expiresAt = status.optString("expires_at").takeUnless { it == "null" || it.isBlank() },
                    isFounder = status.optString("source") == "founder",
                    isLifetime = status.optString("source") == "lifetime",
                    founderOfferEnabled = status.optBoolean("founder_offer_enabled", false),
                    founderCapacity = status.optInt("founder_capacity", 100).coerceAtLeast(0),
                    founderRemaining = status.optInt("founder_remaining", 0).coerceAtLeast(0),
                    accountId = accountId
                )
            }
            sharedResult.complete(result)
            return result
        } catch (error: Throwable) {
            sharedResult.completeExceptionally(error)
            throw error
        } finally {
            statusRefreshMutex.withLock {
                if (inFlightStatusRefreshes[accountId] === sharedResult) {
                    inFlightStatusRefreshes.remove(accountId)
                }
            }
        }
    }

    suspend fun refreshFounderAvailability(): SoundprintProStatus = withContext(Dispatchers.IO) {
        val payload = invoke("founder-availability", requireSession = false)
        val status = payload.optJSONObject("availability")
            ?: error("The Founder Access availability response was incomplete.")
        SoundprintProStatus(
            founderOfferEnabled = status.optBoolean("founder_offer_enabled", false),
            founderCapacity = status.optInt("founder_capacity", 100).coerceAtLeast(0),
            founderRemaining = status.optInt("founder_remaining", 0).coerceAtLeast(0)
        )
    }

    suspend fun claimFounder(expectedAccountId: String? = currentUserId()): JSONObject {
        val accountId = expectedAccountId?.takeIf { it.isNotBlank() }
            ?: error("Sign in to your verified Soundprint account to continue.")
        val token = SoundprintSupabase.client.auth.currentAccessTokenOrNull()
            ?: error("Your session expired. Sign in again.")
        return withContext(Dispatchers.IO) {
            check(currentUserId() == accountId) { "The active account changed before the Founder claim started." }
            val result = invoke("claim-founder", token = token).optJSONObject("result")
                ?: error("The founder claim response was incomplete.")
            check(currentUserId() == accountId) { "The active account changed while Founder Access was being claimed." }
            result
        }
    }

    private fun invoke(
        action: String,
        token: String? = SoundprintSupabase.client.auth.currentAccessTokenOrNull(),
        requireSession: Boolean = true
    ): JSONObject {
        if (requireSession && token == null) error("Sign in to your verified Soundprint account to continue.")
        val connection = (URL("${SoundprintSupabase.SUPABASE_URL}/functions/v1/soundprint-pro").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 15_000
            readTimeout = 30_000
            doOutput = true
            if (token != null) setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("apikey", SoundprintSupabase.PUBLISHABLE_KEY)
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("Accept", "application/json")
            setRequestProperty("Cache-Control", "no-store")
        }
        return try {
            connection.outputStream.use {
                it.write(JSONObject().put("action", action).toString().toByteArray(Charsets.UTF_8))
            }
            val code = connection.responseCode
            val body = (if (code in 200..299) connection.inputStream else connection.errorStream)
                ?.bufferedReader()?.use { it.readText() }.orEmpty()
            val json = runCatching { JSONObject(body) }.getOrElse {
                error("The Pro service returned an unreadable response ($code).")
            }
            if (code !in 200..299) {
                val reason = json.optString("error")
                error(
                    when (reason) {
                        "verified_email_required" -> "Verify your email address before claiming Pro access."
                        "invalid_session", "authentication_required" -> "Your session expired. Sign in again."
                        "founder_claim_unavailable" -> "Founder Access is temporarily unavailable. Please try again."
                        "status_unavailable", "service_unavailable" -> "Pro status is temporarily unavailable. Please try again."
                        else -> "The Pro request could not be completed ($code)."
                    }
                )
            }
            if (!json.optBoolean("ok", false)) error("The Pro service could not complete the request.")
            json
        } finally {
            connection.disconnect()
        }
    }
}

internal sealed interface SoundprintProEntitlementState {
    data object Loading : SoundprintProEntitlementState
    data class Pro(
        val accountId: String,
        val canWriteArtwork: Boolean,
        val verifiedAtMillis: Long
    ) : SoundprintProEntitlementState
    data class Free(val accountId: String? = null) : SoundprintProEntitlementState
}

/**
 * App-wide entitlement state. A previously server-verified, account-bound Pro grant is
 * restored synchronously from local storage and survives auth refresh/network failures.
 * Only a confirmed Free response, explicit sign-out, or account change clears that grant.
 */
internal object SoundprintProGate {
    private const val PREFS = "soundprint_playback_options"
    private const val KEY_PRO = "pro_entitled"
    private const val KEY_ARTWORK = "pro_artwork_entitled"
    private const val KEY_ACCOUNT = "pro_entitled_user"
    private const val KEY_VERIFIED_AT = "pro_entitlement_verified_at"

    private var appContext: Context? = null
    private var entitlement by mutableStateOf<SoundprintProEntitlementState>(
        SoundprintProEntitlementState.Loading
    )

    val state: SoundprintProEntitlementState get() = entitlement
    val hasPro: Boolean
        get() {
            val grant = entitlement as? SoundprintProEntitlementState.Pro ?: return false
            val activeAccount = SoundprintProAccess.currentUserId()
            return activeAccount == null || activeAccount == grant.accountId
        }
    val isResolved: Boolean
        get() = entitlement !is SoundprintProEntitlementState.Loading
    val canWriteSoundprintArtworkToFile: Boolean
        get() = (entitlement as? SoundprintProEntitlementState.Pro)
            ?.takeIf { hasPro }?.canWriteArtwork == true
    var lockedFeature by mutableStateOf<String?>(null)

    /** Call before the first entitlement-gated composition. */
    fun restoreCached(context: Context) {
        // Restore once per process; never overwrite a freshly verified in-memory grant
        // with an older cache snapshot during Compose recomposition.
        if (appContext != null) return
        appContext = context.applicationContext
        val prefs = appContext!!.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val accountId = prefs.getString(KEY_ACCOUNT, null)?.takeIf { it.isNotBlank() }
        entitlement = if (prefs.getBoolean(KEY_PRO, false) && accountId != null) {
            SoundprintProEntitlementState.Pro(
                accountId = accountId,
                canWriteArtwork = prefs.getBoolean(KEY_ARTWORK, false),
                verifiedAtMillis = prefs.getLong(KEY_VERIFIED_AT, 0L)
            )
        } else {
            // A legacy persisted false may have been written by the old refresh-failure bug.
            // Do not treat it as authoritative Free; wait for an authenticated server result.
            SoundprintProEntitlementState.Loading
        }
    }

    fun beginVerification() {
        // Keep a previously verified grant while auth refresh is in flight.
        if (entitlement !is SoundprintProEntitlementState.Pro) {
            entitlement = SoundprintProEntitlementState.Loading
        }
        lockedFeature = null
    }

    fun updateEntitlement(status: SoundprintProStatus) {
        val accountId = status.accountId ?: return
        updateEntitlement(status.hasPro, status.canWriteSoundprintArtworkToFile, accountId)
    }

    fun updateEntitlement(
        entitled: Boolean,
        canWriteSoundprintArtwork: Boolean = false,
        verifiedAccountId: String? = SoundprintProAccess.currentUserId()
    ) {
        val accountId = verifiedAccountId
        // Ignore a stale response if the active account changed after the request completed.
        if (SoundprintProAccess.currentUserId() != accountId) return
        val prefs = appContext?.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (entitled && !accountId.isNullOrBlank()) {
            val verifiedAt = System.currentTimeMillis()
            entitlement = SoundprintProEntitlementState.Pro(accountId, canWriteSoundprintArtwork, verifiedAt)
            prefs?.edit()
                ?.putBoolean(KEY_PRO, true)
                ?.putBoolean(KEY_ARTWORK, canWriteSoundprintArtwork)
                ?.putString(KEY_ACCOUNT, accountId)
                ?.putLong(KEY_VERIFIED_AT, verifiedAt)
                ?.commit()
            lockedFeature = null
        } else {
            entitlement = SoundprintProEntitlementState.Free(accountId)
            prefs?.edit()
                ?.putBoolean(KEY_PRO, false)
                ?.putBoolean(KEY_ARTWORK, false)
                ?.remove(KEY_ACCOUNT)
                ?.remove(KEY_VERIFIED_AT)
                ?.commit()
        }
    }

    /** A different authenticated account must never inherit the previous account's cached grant. */
    fun clearForAccountChange() {
        entitlement = SoundprintProEntitlementState.Loading
        appContext?.getSharedPreferences(PREFS, Context.MODE_PRIVATE)?.edit()
            ?.putBoolean(KEY_PRO, false)
            ?.putBoolean(KEY_ARTWORK, false)
            ?.remove(KEY_ACCOUNT)
            ?.remove(KEY_VERIFIED_AT)
            ?.commit()
        lockedFeature = null
    }

    fun revokeArtworkWriteAccess() {
        val grant = entitlement as? SoundprintProEntitlementState.Pro ?: return
        entitlement = grant.copy(canWriteArtwork = false)
        appContext?.getSharedPreferences(PREFS, Context.MODE_PRIVATE)?.edit()
            ?.putBoolean(KEY_ARTWORK, false)?.commit()
    }

    fun hasVerifiedProAccess(): Boolean = isResolved && hasPro

    fun hasVerifiedArtworkWriteAccess(): Boolean =
        isResolved && canWriteSoundprintArtworkToFile

    fun require(feature: String): Boolean {
        if (isResolved && hasVerifiedProAccess()) return true
        lockedFeature = feature
        return false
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
