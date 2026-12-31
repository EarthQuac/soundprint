package digital.anchorstudio.soundprint

import android.app.Activity
import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.android.billingclient.api.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import kotlin.coroutines.resume

private const val LIFETIME = "soundprint_pro_lifetime"
private const val OK = BillingClient.BillingResponseCode.OK

@Composable
internal fun rememberPlayBilling(
    account: String?,
    proOpen: Boolean,
    onPurchaseAcknowledged: (String) -> Unit,
    applyStatus: suspend (SoundprintProStatus) -> Unit
): PlayLifetimeBilling? {
    val activity = LocalActivity.current ?: return null
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val latest by rememberUpdatedState(applyStatus)
    val latestAcknowledged by rememberUpdatedState(onPurchaseAcknowledged)
    val scope = rememberCoroutineScope()
    val billing = remember(activity, account) {
        if (account == null) null else PlayLifetimeBilling(
            activity, account, scope,
            onPurchaseAcknowledged = { latestAcknowledged(it) },
            applyStatus = { latest(it) }
        )
    }
    DisposableEffect(lifecycle, billing) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) billing?.restore(false)
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            billing?.close()
        }
    }
    LaunchedEffect(billing, proOpen) {
        if (proOpen) billing?.loadPrice(false)
    }
    return billing
}

// Restore purchase and the automatic resume query can return the same token as checkout.
internal enum class PlayDelivery(val interactive: Boolean) {
    PURCHASE_UPDATE(true), RESTORE(true), RESUME(false);

    fun shouldCelebrate(status: SoundprintProStatus, voided: Boolean): Boolean =
        this == PURCHASE_UPDATE && !voided && status.hasPro && status.isLifetime
}

/** Owned by the root composition, including while Play's purchase sheet covers the Activity. */
internal class PlayLifetimeBilling(
    private val activity: Activity,
    private val account: String,
    private val scope: CoroutineScope,
    private val onPurchaseAcknowledged: (String) -> Unit,
    private val applyStatus: suspend (SoundprintProStatus) -> Unit
) {
    var price by mutableStateOf<String?>(null)
        private set
    var busy by mutableStateOf(false)
        private set
    private var closed = false
    private val operations = Mutex()
    private val client: BillingClient = BillingClient.newBuilder(activity.applicationContext)
        .enablePendingPurchases(PendingPurchasesParams.newBuilder().enableOneTimeProducts().build())
        .enableAutoServiceReconnection()
        .setListener { result, purchases ->
            if (current()) {
                busy = false
                when (result.responseCode) {
                    OK -> runOperation(true) { deliver(purchases.orEmpty(), PlayDelivery.PURCHASE_UPDATE) }
                    BillingClient.BillingResponseCode.ITEM_ALREADY_OWNED -> restore(true)
                    BillingClient.BillingResponseCode.USER_CANCELED -> Unit
                    else -> failed()
                }
            }
        }.build()

    private fun current() = !closed && SoundprintProAccess.hasSession() &&
        SoundprintProAccess.currentUserId() == account

    fun close() {
        closed = true
        client.endConnection()
    }

    private fun failed() = SoundprintNotificationCenter.error(
        "Couldn’t verify Google Play", "Check your connection. If you already paid, use Restore purchase."
    )

    private fun runOperation(interactive: Boolean, block: suspend () -> Unit) {
        scope.launch {
            operations.withLock {
                if (!current()) return@withLock
                if (interactive) busy = true
                try {
                    check(withTimeoutOrNull(45_000) { block(); true } == true)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    if (interactive && current()) failed()
                } finally {
                    if (interactive) busy = false
                }
            }
        }
    }

    private suspend fun connect() {
        if (client.isReady) return
        val result = suspendCancellableCoroutine<Int> { waiter ->
            client.startConnection(object : BillingClientStateListener {
                override fun onBillingSetupFinished(result: BillingResult) {
                    if (waiter.isActive) waiter.resume(result.responseCode)
                }
                override fun onBillingServiceDisconnected() = Unit
            })
        }
        check(result == OK && current())
    }

    private suspend fun details(): ProductDetails {
        connect()
        val product = QueryProductDetailsParams.Product.newBuilder()
            .setProductId(LIFETIME).setProductType(BillingClient.ProductType.INAPP).build()
        val query = QueryProductDetailsParams.newBuilder().setProductList(listOf(product)).build()
        return checkNotNull(suspendCancellableCoroutine<ProductDetails?> { waiter ->
            client.queryProductDetailsAsync(query) { result, response ->
                if (waiter.isActive) waiter.resume(response.productDetailsList.singleOrNull {
                    result.responseCode == OK && it.productId == LIFETIME
                })
            }
        })
    }

    fun loadPrice(interactive: Boolean = true) = runOperation(interactive) {
        price = null
        price = checkNotNull(details().oneTimePurchaseOfferDetailsList?.singleOrNull()?.formattedPrice)
    }

    private suspend fun request(action: String, token: String? = null): JSONObject {
        check(current())
        val body = JSONObject().put("action", action).put("purchaseToken", token)
        val (code, raw) = SoundprintSupabase.postFunction("play-billing", body.toString(), account)
        check(current())
        val data = JSONObject(raw)
        if (code == 409 && data.optString("error") == "wrong_account") return data
        check(code == 200 && data.opt("ok") == true)
        return data
    }

    fun buy() = runOperation(true) {
        val prepared = request("prepare")
        if (prepared.optBoolean("entitled")) {
            applyStatus(SoundprintProAccess.refreshAfterPlay(account))
            return@runOperation
        }
        val product = details()
        val offer = checkNotNull(product.oneTimePurchaseOfferDetailsList?.singleOrNull())
        if (price != offer.formattedPrice) {
            price = offer.formattedPrice
            SoundprintNotificationCenter.info("Review the updated price before buying")
            return@runOperation
        }
        val item = BillingFlowParams.ProductDetailsParams.newBuilder().setProductDetails(product)
            .setOfferToken(checkNotNull(offer.offerToken)).build()
        val flow = BillingFlowParams.newBuilder().setProductDetailsParamsList(listOf(item))
            .setObfuscatedAccountId(prepared.getString("playId")).build()
        check(current() && !activity.isFinishing && !activity.isDestroyed && !SoundprintProGate.hasPro)
        when (client.launchBillingFlow(activity, flow).responseCode) {
            OK, BillingClient.BillingResponseCode.USER_CANCELED -> Unit
            BillingClient.BillingResponseCode.ITEM_ALREADY_OWNED -> restore(true)
            else -> failed()
        }
    }

    fun restore(interactive: Boolean) = runOperation(interactive) {
        connect()
        val query = QueryPurchasesParams.newBuilder().setProductType(BillingClient.ProductType.INAPP).build()
        val purchases = suspendCancellableCoroutine<List<Purchase>?> { waiter ->
            client.queryPurchasesAsync(query) { result, owned ->
                if (waiter.isActive) waiter.resume(owned.takeIf { result.responseCode == OK })
            }
        }
        deliver(checkNotNull(purchases), if (interactive) PlayDelivery.RESTORE else PlayDelivery.RESUME)
    }

    private suspend fun deliver(purchases: List<Purchase>, delivery: PlayDelivery) {
        val interactive = delivery.interactive
        if (!current()) return
        val owned = purchases.filter { LIFETIME in it.products }
        val purchase = owned.firstOrNull { it.purchaseState == Purchase.PurchaseState.PURCHASED }
        if (purchase == null) {
            if (interactive) {
                val status = SoundprintProAccess.refreshAfterPlay(account)
                applyStatus(status)
                if (current()) SoundprintNotificationCenter.info(when {
                    status.hasPro -> "Pro access restored"
                    owned.any { it.purchaseState == Purchase.PurchaseState.PENDING } -> "Payment pending in Google Play"
                    else -> "No lifetime purchase found on this Google Play account"
                })
            }
            return
        }
        if (!interactive && purchase.isAcknowledged && SoundprintProGate.hasPro) return
        val result = request("verify", purchase.purchaseToken)
        if (result.optString("error") == "wrong_account") {
            if (interactive) SoundprintNotificationCenter.warning("Sign in to the Soundprint account used for this purchase")
            return
        }
        val status = SoundprintProAccess.refreshAfterPlay(account)
        applyStatus(status)
        if (!interactive || !current() || !SoundprintProAccess.isCurrent(status)) return
        // The server acknowledges valid purchases before verify returns. The local
        // Purchase snapshot can still report isAcknowledged == false at this point.
        val voided = result.optBoolean("voided")
        when {
            delivery.shouldCelebrate(status, voided) -> onPurchaseAcknowledged(purchase.purchaseToken)
            status.isLifetime && !voided -> SoundprintNotificationCenter.success("Lifetime Pro is active")
            else -> SoundprintNotificationCenter.warning("No active lifetime purchase found")
        }
    }
}
