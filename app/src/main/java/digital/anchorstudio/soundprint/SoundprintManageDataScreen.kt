package digital.anchorstudio.soundprint

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.jan.supabase.auth.auth
import io.github.jan.supabase.auth.providers.builtin.OTP
import io.github.jan.supabase.auth.status.SessionStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private enum class DataStep { CHOOSE, CODE, REVIEW, DONE }

@Composable
internal fun SoundprintManageDataScreen(
    scanner: ClapLibraryScanner, playerInset: Dp, appScope: CoroutineScope,
    onBack: () -> Unit, onAccount: () -> Unit
) {
    val session = if (OnlineAccess.adult) SoundprintSupabase.client.auth.sessionStatus.collectAsState().value else null
    val user = (session as? SessionStatus.Authenticated)?.session?.user
    // Never carry a code or selection to another account.
    key(user?.id, user?.email) {
        DataChoices(user?.id.orEmpty(), user?.email.orEmpty(), scanner, playerInset, appScope, onBack, onAccount)
    }
}

@Composable
private fun DataChoices(
    owner: String, email: String, scanner: ClapLibraryScanner, playerInset: Dp,
    appScope: CoroutineScope, onBack: () -> Unit, onAccount: () -> Unit
) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var step by remember { mutableStateOf(DataStep.CHOOSE) }
    var selected by remember { mutableStateOf(emptySet<PrivacyCategory>()) }
    var busy by remember { mutableStateOf(false) }
    var proof by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var phrase by remember { mutableStateOf("") }
    var wait by remember { mutableIntStateOf(0) }
    val canManageAccount = owner.isNotBlank() && email.isNotBlank()
    val all = remember(canManageAccount) {
        PrivacyCategory.entries.filter { it.deviceOnly || canManageAccount }.toSet()
    }
    val needsCode = selected.any { !it.deviceOnly }
    LaunchedEffect(wait) { if (wait > 0) { delay(1000); wait-- } }
    fun reset() {
        code = ""
        proof = ""
        phrase = ""
        step = DataStep.CHOOSE
    }
    fun back() {
        if (!busy) {
            if (step == DataStep.CHOOSE || step == DataStep.DONE) onBack() else reset()
        }
    }
    BackHandler { back() }
    fun runRequest(isFinal: Boolean = false, action: suspend () -> Unit) {
        if (busy) return
        busy = true
        (if (isFinal) appScope else scope).launch {
            try {
                if (needsCode) check(canManageAccount && SoundprintProAccess.currentUserId() == owner)
                action()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                if (isFinal) reset()
                SoundprintNotificationCenter.error((e as? DataRequestError)?.feedback ?:
                    if (isFinal) "Deletion not confirmed. Review your data." else "Request failed. Try again shortly.")
            } finally { busy = false }
        }
    }
    fun sendCode() {
        if (!needsCode || !canManageAccount || wait > 0) return
        runRequest {
            val address = email
            try {
                SoundprintDataPrivacy.request(owner, "status")
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                throw DataRequestError("Data deletion is unavailable. Try again later.")
            }
            SoundprintLimits.withNetwork {
                SoundprintSupabase.client.auth.signInWith(OTP,
                    redirectUrl = "https://soundprint.anchorstuds.com/data-deletion?step=confirm") {
                    this.email = address
                    createUser = false
                }
            }
            check(SoundprintProAccess.currentUserId() == owner)
            wait = 60
            code = ""
            step = DataStep.CODE
        }
    }
    Column(Modifier.fillMaxSize().clearOutsideInputFocus().padding(bottom = playerInset).imePadding()) {
        PageTitle("Manage your data", email, ::back)
        val scroll = rememberScrollState()
        LaunchedEffect(step) { scroll.scrollTo(0) }
        Column(Modifier.fillMaxSize().verticalScroll(scroll).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text("Your account, membership and music files stay.", fontSize = 14.sp)
            when (step) {
                DataStep.CHOOSE -> {
                    AccountPanel {
                        ChoiceRow("Select all", "All listed categories", selected == all, !busy) {
                            selected = if (it) all else emptySet()
                        }
                    }
                    if (!canManageAccount) {
                        TextButton(onClick = onAccount, enabled = !busy) { Text("Sign in to manage account data") }
                    }
                    for (local in listOf(false, true)) {
                        if (!local && !canManageAccount) continue
                        AccountPanel {
                            Text(if (local) "THIS DEVICE · SHARED LIBRARY" else "ACCOUNT · CLOUD & SYNCED COPIES",
                                fontWeight = FontWeight.Bold, fontSize = 12.sp, color = MaterialTheme.colorScheme.primary)
                            for (category in all.filter { it.deviceOnly == local }) {
                                ChoiceRow(category.label, category.detail, category in selected, !busy) {
                                    selected = if (it) selected + category else selected - category
                                }
                            }
                        }
                    }
                    Text("Device selections affect everyone using this library. Future listening can create new records.", fontSize = 13.sp)
                    Button(onClick = { if (needsCode) sendCode() else step = DataStep.REVIEW },
                        enabled = !busy && selected.isNotEmpty() && (!needsCode || wait == 0),
                        modifier = Modifier.fillMaxWidth()) {
                        Text(if (!needsCode) "Review deletion" else if (wait > 0) "Wait ${wait}s" else "Send verification code")
                    }
                }
                DataStep.CODE -> AccountPanel {
                    Text("Enter the six-digit code sent to $email")
                    EmailOtpCodeEntry(code) { if (!busy) code = it }
                    Button(onClick = {
                        runRequest {
                            val response = SoundprintDataPrivacy.request(owner, "verify", selected, code = code)
                            proof = response.getString("proof")
                            code = ""
                            step = DataStep.REVIEW
                        }
                    }, enabled = !busy && code.length == 6, modifier = Modifier.fillMaxWidth()) { Text("Verify and review") }
                    TextButton(onClick = ::sendCode, enabled = !busy && wait == 0) {
                        Text(if (wait > 0) "Resend in ${wait}s" else "Resend code")
                    }
                }
                DataStep.REVIEW, DataStep.DONE -> AccountPanel {
                    Text(if (step == DataStep.DONE) "Deleted data" else "Review permanent deletion",
                        fontWeight = FontWeight.Bold, fontSize = 18.sp)
                    for (category in selected) {
                        Text(category.label + if (category.deviceOnly) " · This device" else " · Account")
                    }
                    if (step == DataStep.DONE) {
                        Button(onClick = onBack) { Text("Done") }
                    } else {
                        Text(if (needsCode) "This cannot be undone. Type DELETE DATA within five minutes."
                            else "This cannot be undone. Type DELETE DATA to confirm.")
                        OutlinedTextField(phrase, { phrase = it }, enabled = !busy, singleLine = true,
                            label = { Text("DELETE DATA") }, colors = soundprintOutlinedFieldColors())
                        Button(enabled = !busy && phrase == "DELETE DATA" && selected.isNotEmpty() &&
                            (!needsCode || proof.isNotBlank()),
                            modifier = Modifier.fillMaxWidth(),
                            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error,
                                contentColor = MaterialTheme.colorScheme.onError),
                            onClick = {
                                val choices = selected
                                val ticket = proof
                                runRequest(isFinal = true) {
                                    if (needsCode) {
                                        val result = SoundprintDataPrivacy.request(owner, "erase", choices,
                                            proof = ticket, phrase = phrase)
                                        proof = ""
                                        try {
                                            SoundprintDataPrivacy.reconcile(context, owner, result)
                                            check(SoundprintProAccess.currentUserId() == owner)
                                            if (choices.any { it.deviceOnly }) scanner.eraseDeviceChoices(choices)
                                        } catch (cancelled: CancellationException) {
                                            throw cancelled
                                        } catch (_: Exception) {
                                            throw DataRequestError("Server confirmed. Device cleanup incomplete.")
                                        }
                                    } else {
                                        require(choices.isNotEmpty() && choices.all { it.deviceOnly })
                                        scanner.eraseDeviceChoices(choices)
                                    }
                                    phrase = ""
                                    step = DataStep.DONE
                                    SoundprintNotificationCenter.success("Selected data deleted.")
                                }
                            }) { Text(if (busy) "Deleting…" else "Delete selected data") }
                    }
                }
            }
            if (step == DataStep.CODE || step == DataStep.REVIEW) {
                TextButton(onClick = ::reset, enabled = !busy) { Text("Cancel and change selection") }
            }
        }
    }
}

@Composable
private fun ChoiceRow(title: String, detail: String, checked: Boolean, enabled: Boolean, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 10.dp)) {
            Text(title, fontWeight = FontWeight.SemiBold)
            Text(detail, fontSize = 13.sp, lineHeight = 18.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        SoundprintSwitch(checked, change, enabled = enabled)
    }
}
