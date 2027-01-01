package digital.anchorstudio.soundprint

import android.app.Application
import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.json.JSONObject

class SoundprintApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        OnlineAccess.restore(this)
    }
}

internal object OnlineAccess {
    private const val PREFS = "online_age_v1"
    var band by mutableStateOf("")
        private set
    val adult get() = band == "18+"

    fun restore(context: Context) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        band = prefs.getString("range", "").orEmpty()
        if (!adult && System.currentTimeMillis() >= prefs.getLong("review", 0L)) band = ""
    }

    fun select(context: Context, range: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("range", range)
            .putLong("review", System.currentTimeMillis() + 90L * 86400000L).apply()
        band = range
    }

    fun requireAdult() {
        if (!adult) throw java.io.IOException("Online features are for ages 18 and over.")
    }
}

@Composable
internal fun AgeQuestion(context: Context, exit: () -> Unit) {
    val tooYoung = OnlineAccess.band == "Under 13"
    SoundprintTab(
        title = if (tooYoung) "SoundPrint is for ages 13 and over" else "What is your age range?",
        onDismissRequest = exit,
        content = {
            if (tooYoung) {
                SoundprintButton(SoundprintTabAction("Close", exit))
            } else {
                Text("We save only this age range on this device.")
                for (range in listOf("Under 13", "13–17", "18+")) {
                    SoundprintButton(SoundprintTabAction(range, { OnlineAccess.select(context, range) }),
                        Modifier.fillMaxWidth().padding(top = 8.dp))
                }
            }
        }
    )
}

internal const val POLICY_REVISION = "2027-01-01"

internal data class AccountChoices(
    val adult: Boolean = false,
    val agreement: Boolean = false,
    val transfer: Boolean = false
) {
    val complete get() = adult && agreement && transfer
    fun proof() = buildJsonObject {
        check(complete && OnlineAccess.adult)
        put("adult", adult)
        put("agreement", agreement)
        put("transfer", transfer)
        put("revision", POLICY_REVISION)
    }
}

@Composable
private fun ConsentRow(label: String, checked: Boolean, update: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
        .toggleable(checked, role = Role.Checkbox, onValueChange = update),
        verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked, onCheckedChange = null)
        Text(label, Modifier.padding(12.dp))
    }
}

@Composable
internal fun AccountConfirmations(value: AccountChoices, update: (AccountChoices) -> Unit) {
    var document by remember { mutableStateOf<String?>(null) }
    ConsentRow("I am 18 or older", value.adult) { update(value.copy(adult = it)) }
    ConsentRow("I agree to the Terms of Service and have read the Privacy Policy", value.agreement) {
        update(value.copy(agreement = it))
    }
    TextButton(onClick = { document = "terms" }) { Text("Terms of Service") }
    TextButton(onClick = { document = "privacy" }) { Text("Privacy Policy") }
    ConsentRow("I consent to processing my account data outside Zimbabwe, including in the United Kingdom.", value.transfer) {
        update(value.copy(transfer = it))
    }
    document?.let { id -> SoundprintPolicyCenter(initialId = id, onDismissRequest = { document = null }) }
}

@Composable
internal fun AccountConsentTab(busy: Boolean, cancel: () -> Unit, accept: (AccountChoices) -> Unit) {
    var choices by remember { mutableStateOf(AccountChoices()) }
    SoundprintTab(
        title = "Account choices",
        context = SoundprintTabContext.ACCOUNT,
        onDismissRequest = cancel,
        dismissEnabled = !busy,
        content = {
            Text("All three choices are required for an account. You can listen locally without one.")
            AccountConfirmations(choices) { if (!busy) choices = it }
        },
        actions = listOf(
            SoundprintTabAction("Cancel", cancel, enabled = !busy),
            SoundprintTabAction("Continue", { accept(choices) }, SoundprintTabActionStyle.PRIMARY,
                enabled = choices.complete && !busy)
        )
    )
}

internal suspend fun consentRequest(action: String, owner: String? = null,
    googleToken: String? = null, choices: AccountChoices? = null): Boolean {
    val body = JSONObject().put("action", action)
    googleToken?.let { body.put("token", it) }
    choices?.let { body.put("proof", JSONObject(it.proof().toString())) }
    val (code, result) = SoundprintSupabase.postFunction("account-consent", body.toString(), owner)
    check(code == 200)
    return JSONObject(result).getBoolean("ready")
}

// Only a server receipt for the active account enables account-backed features.
@Composable
internal fun rememberAccountApproval(owner: String?, accountOpen: Boolean, close: () -> Unit): Boolean {
    if (owner == null || !OnlineAccess.adult) return false
    return key(owner) {
        var approved by remember { mutableStateOf(false) }
        var prompt by remember { mutableStateOf(false) }
        var busy by remember { mutableStateOf(false) }
        var failed by remember { mutableStateOf(false) }
        var dismissed by remember { mutableStateOf(false) }
        val scope = rememberCoroutineScope()
        suspend fun verify(choices: AccountChoices? = null) {
            busy = true
            try {
                approved = consentRequest(if (choices == null) "status" else "accept", owner, choices = choices)
                prompt = !approved
                failed = false
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                failed = true
                SoundprintNotificationCenter.error("Could not check account choices", "Try again from Account when online.")
            } finally {
                busy = false
            }
        }
        LaunchedEffect(accountOpen) {
            if (accountOpen) dismissed = false
            if (!dismissed && !approved && !busy && !prompt) verify()
        }
        if (prompt) AccountConsentTab(busy, { dismissed = true; prompt = false; if (accountOpen) close() }) {
            scope.launch { verify(it) }
        }
        if (failed && accountOpen && !prompt && !busy) {
            SoundprintTab(title = "Account unavailable", onDismissRequest = close,
                content = { Text("Connect to check your saved choices. Local music is still available.") },
                actions = listOf(SoundprintTabAction("Retry", { scope.launch { verify() } })))
        }
        approved
    }
}
