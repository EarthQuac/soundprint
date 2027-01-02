package digital.anchorstudio.soundprint

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import io.github.jan.supabase.auth.auth
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.json.JSONObject

internal const val GOOGLE_POLICY_CANCELED = "Google sign-in canceled. Read and agree to the policies first."
internal const val POLICY_REVISION = "2027-01-02"

internal data class AccountChoices(
    val privacy: Boolean = false,
    val terms: Boolean = false,
    val approval: String? = null
) {
    val complete get() = privacy && terms
    fun proof(signup: Boolean = false) = buildJsonObject {
        check(complete)
        put("privacy", privacy)
        put("terms", terms)
        put("revision", POLICY_REVISION)
        if (signup) put("ageGate", approval ?: "adult")
    }
}

@Composable
private fun ConsentRow(
    label: String, link: String, checked: Boolean, open: () -> Unit, update: (Boolean) -> Unit
) {
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 48.dp)
                .toggleable(checked, role = Role.Checkbox, onValueChange = update),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Checkbox(checked, onCheckedChange = null, modifier = Modifier.size(24.dp))
            Text(label, color = MaterialTheme.colorScheme.onSurface, style = MaterialTheme.typography.bodyLarge)
        }
        TextButton(onClick = open, modifier = Modifier.heightIn(min = 48.dp).padding(start = 36.dp), contentPadding = PaddingValues(0.dp)) {
            Text(link, color = MaterialTheme.colorScheme.primary)
        }
    }
}

@Composable
internal fun AccountConfirmations(value: AccountChoices, update: (AccountChoices) -> Unit) {
    var document by remember { mutableStateOf<String?>(null) }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        ConsentRow("I have read and agree to the Privacy Policy", "Privacy Policy", value.privacy, { document = "privacy" }) {
            update(value.copy(privacy = it))
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        ConsentRow("I agree to the Terms of Service", "Terms of Service", value.terms, { document = "terms" }) {
            update(value.copy(terms = it))
        }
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
            Text(
                "Both choices are required for an account. You can listen locally without one.",
                modifier = Modifier.padding(bottom = 16.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodyMedium
            )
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
    if (action == "status") body.put("revision", POLICY_REVISION)
    googleToken?.let { body.put("token", it) }
    choices?.let { body.put("proof", JSONObject(it.proof(action == "google").toString())) }
    val (code, result) = SoundprintSupabase.postFunction("account-consent", body.toString(), owner)
    check(code == 200)
    return JSONObject(result).getBoolean("ready")
}

// Only a server receipt for the active account enables account-backed features.
@Composable
internal fun rememberAccountApproval(owner: String?, accountOpen: Boolean, close: () -> Unit): Boolean {
    if (owner == null) return false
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
        fun cancelApproval() {
            if (busy) return
            busy = true
            dismissed = true
            scope.launch {
                try {
                    // Drop only this device's unapproved session, even when offline.
                    val auth = SoundprintSupabase.client.auth
                    val user = auth.currentUserOrNull()
                    if (user != null && user.id == owner) {
                        val google = user.appMetadata?.get("provider") == kotlinx.serialization.json.JsonPrimitive("google")
                        auth.clearSession()
                        SoundprintNotificationCenter.info(
                            if (google) GOOGLE_POLICY_CANCELED
                            else "Account access canceled. Read and agree to the policies first."
                        )
                    }
                    prompt = false
                    if (accountOpen) close()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    dismissed = false
                    SoundprintNotificationCenter.error("Could not sign out on this device", "Tap Cancel to retry.")
                } finally {
                    busy = false
                }
            }
        }
        if (prompt) AccountConsentTab(busy, ::cancelApproval) {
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
