package digital.anchorstudio.soundprint

import android.app.Activity
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.content.ContextWrapper
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Brush
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.KeyboardCapitalization
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import io.github.jan.supabase.auth.status.SessionStatus
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.platform.LocalContext
import androidx.credentials.CredentialManager
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.GetCredentialException
import androidx.credentials.exceptions.GetCredentialProviderConfigurationException
import androidx.credentials.exceptions.NoCredentialException
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import io.github.jan.supabase.auth.providers.Google
import io.github.jan.supabase.auth.providers.builtin.IDToken
import io.github.jan.supabase.auth.auth
import io.github.jan.supabase.auth.providers.builtin.Email
import io.github.jan.supabase.auth.providers.builtin.OTP
import io.github.jan.supabase.auth.OtpType
import io.github.jan.supabase.postgrest.from
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.CancellationException
import java.security.MessageDigest
import java.util.UUID
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.put
import kotlinx.serialization.json.buildJsonObject

private fun accountEmailValidationMessage(value: String): String? {
    val candidate = value.trim()
    if (candidate.length > 320) return "Enter a valid email address."
    val atIndex = candidate.indexOf('@')
    val localPart = candidate.substringBefore('@')
    val domain = candidate.substringAfter('@', "")
    val domainLabels = domain.split('.')
    val structurallyValid = atIndex > 0 &&
        candidate.lastIndexOf('@') == atIndex &&
        localPart.isNotBlank() &&
        localPart.length <= 64 &&
        !localPart.startsWith('.') &&
        !localPart.endsWith('.') &&
        !localPart.contains("..") &&
        domainLabels.size >= 2 &&
        domainLabels.all { label ->
            label.isNotBlank() &&
                label.length <= 63 &&
                label.first().isLetterOrDigit() &&
                label.last().isLetterOrDigit() &&
                label.all { it.isLetterOrDigit() || it == '-' }
        } &&
        domainLabels.last().length >= 2

    return when {
        candidate.isBlank() -> "Enter your email address."
        !structurallyValid ||
            !android.util.Patterns.EMAIL_ADDRESS.matcher(candidate).matches() ->
            "That doesn't look like a valid email address. Enter an address like name@example.com."
        else -> null
    }
}

internal fun registrationAcknowledgement(error: Throwable): Boolean {
    val details = generateSequence(error) { it.cause }.take(8)
        .joinToString(" ") { it.message.orEmpty() }.lowercase()
    return listOf("already registered", "user already exists", "email address is already",
        "user_already_exists", "email_exists").any { it in details }
}

private fun accountFriendlyError(error: Throwable, googleSignIn: Boolean = false): String {
    if (error is DeletionVerificationExpired) return "Verification expired. Request a new account deletion code."
    val details = generateSequence(error) { it.cause }.take(8)
        .flatMap { sequenceOf(it.message.orEmpty(), it.javaClass.simpleName) }
        .joinToString(" ").lowercase()

    return when {
        details.contains("invalid login credentials") || details.contains("invalid_credentials") ||
            details.contains("wrong password") ->
            "Check your email and password."
        details.contains("email not confirmed") || details.contains("email_not_confirmed") ->
            "Check your email and password."
        details.contains("already registered") || details.contains("user already exists") ||
            details.contains("email address is already") ->
            "Check your email to continue."
        details.contains("weak password") || details.contains("password should") ||
            details.contains("password is too") ->
            "Choose a stronger password with at least 8 characters."
        (details.contains("otp") && (details.contains("expired") || details.contains("invalid"))) ||
            details.contains("token has expired") || details.contains("invalid token") ->
            "Invalid or expired code."
        details.contains("session has expired") ->
            "Your session has expired. Sign in again and restart account deletion."
        details.contains("rate limit") || details.contains("too many requests") ||
            details.contains("over_email_send_rate_limit") ->
            "Too many attempts. Please wait a little before trying again."
        details.contains("username") && (details.contains("duplicate") || details.contains("unique")) ->
            "That username is already taken. Choose another one."
        details.contains("unknownhost") || details.contains("connectexception") ||
            details.contains("sockettimeoutexception") || details.contains("timed out") ||
            details.contains("network is unreachable") || details.contains("no address associated") ->
            "We couldn't connect. Check your internet connection and try again."
        googleSignIn && (details.contains("developer_error") || details.contains("developererror") ||
            details.contains("configuration") || details.contains("oauth")) ->
            "Google sign-in isn't configured correctly yet. Please try again later or use email sign-in."
        googleSignIn ->
            "Google sign-in couldn't start. Check that Google Play services are up to date, then try again."
        else -> "We couldn't complete that account request. Please try again."
    }
}

private class DeletionVerificationExpired : Exception()

internal fun requireDeletionVerification(response: JSONObject) {
    check(response.opt("success") == true && response.opt("verified") == true &&
        response.optInt("expires_in_seconds", 0) in 1..600) {
        "The account service did not confirm verification."
    }
}

internal fun deletionConfirmationValid(verifiedAt: Long, now: Long): Boolean =
    verifiedAt > 0L && now >= verifiedAt && now - verifiedAt < 600_000L

internal fun otpCooldownKey(email: String): String {
    val digest = MessageDigest.getInstance("SHA-256")
        .digest(email.trim().lowercase().toByteArray(Charsets.UTF_8))
    return "otp_cooldown_" + digest.joinToString("") { "%02x".format(it.toInt() and 0xff) }
}

@Serializable
private data class SoundprintProfileUpdate(@SerialName("display_name") val displayName: String)

@Composable
internal fun SoundprintAccountScreen(
    onBack: () -> Unit,
    resetToSignInKey: Int = 0,
    onManageData: () -> Unit = {}
) {
    val supabase = remember { SoundprintSupabase.client }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var loading by remember { mutableStateOf(true) }
    var busy by remember { mutableStateOf(false) }
    var signedIn by remember { mutableStateOf(false) }
    var userId by remember { mutableStateOf<String?>(null) }
    var accountEmail by remember { mutableStateOf("") }
    var displayName by remember { mutableStateOf("") }
    var username by remember { mutableStateOf("") }
    var nameDraft by remember { mutableStateOf("") }
    var usernameActionsOpen by remember { mutableStateOf(false) }
    var usernameEditorOpen by remember { mutableStateOf(false) }
    var usernameSyncPending by remember { mutableStateOf(false) }
    var hasValidatedNetwork by remember { mutableStateOf(false) }
    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var confirmPassword by remember { mutableStateOf("") }
    var passwordVisible by remember { mutableStateOf(false) }
    var confirmPasswordVisible by remember { mutableStateOf(false) }
    var mode by remember { mutableStateOf("sign-in") }
    var emailPasswordExpanded by remember { mutableStateOf(false) }
    var usePassword by remember { mutableStateOf(false) }
    var lastUsedMethod by remember { mutableStateOf("") }
    val authMethodPreferences = remember {
        context.getSharedPreferences("soundprint_account_security", Context.MODE_PRIVATE)
    }
    LaunchedEffect(Unit) {
        lastUsedMethod = authMethodPreferences.getString("last_auth_method", "").orEmpty()
    }
    fun rememberAuthMethod(method: String) {
        lastUsedMethod = method
        authMethodPreferences.edit().putString("last_auth_method", method).apply()
    }
    var message by remember { mutableStateOf<String?>(null) }
    var messageError by remember { mutableStateOf(false) }
    var otpRequested by remember { mutableStateOf(false) }
    var otpCode by remember { mutableStateOf("") }
    var otpCooldownRemaining by remember { mutableIntStateOf(0) }
    var otpIsSignup by remember { mutableStateOf(false) }
    var otpIsRecovery by remember { mutableStateOf(false) }
    var resetOtpVerified by remember { mutableStateOf(false) }
    var recoveryUserId by remember { mutableStateOf<String?>(null) }
    val usernameSync = remember { Mutex() }
    var queuedEditRevision by remember { mutableIntStateOf(0) }
    var deletionStep by remember { mutableStateOf("idle") }
    var deletionEmail by remember { mutableStateOf("") }
    var deletionCode by remember { mutableStateOf("") }
    var deletionConfirmation by remember { mutableStateOf("") }
    var deletionOriginalUserId by remember { mutableStateOf<String?>(null) }
    var signOutConfirmationOpen by remember { mutableStateOf(false) }
    val authSessionState by supabase.auth.sessionStatus.collectAsState()
    val accountSecurityPreferences = remember {
        context.getSharedPreferences("soundprint_account_security", Context.MODE_PRIVATE)
    }
    val normalizedOtpEmail = email.trim().lowercase()
    LaunchedEffect(accountSecurityPreferences) {
        // Retire legacy raw-address keys, preserving only unexpired cooldowns.
        withContext(Dispatchers.IO) {
            val now = System.currentTimeMillis()
            val edit = accountSecurityPreferences.edit()
            accountSecurityPreferences.all.forEach { (key, value) ->
                if (key.startsWith("otp_signin_cooldown_")) {
                    val hashed = otpCooldownKey(key.removePrefix("otp_signin_cooldown_"))
                    if (value is Long && value > now) {
                        edit.putLong(hashed, maxOf(value, accountSecurityPreferences.getLong(hashed, 0L)))
                    }
                    edit.remove(key)
                } else if (key.startsWith("otp_cooldown_") && value is Long && value <= now) {
                    edit.remove(key)
                }
            }
            edit.apply()
        }
    }
    LaunchedEffect(normalizedOtpEmail) {
        val key = if (normalizedOtpEmail.isNotBlank()) otpCooldownKey(normalizedOtpEmail) else null
        while (true) {
            val deadline = if (key != null) accountSecurityPreferences.getLong(key, 0L) else 0L
            val remainingMillis = deadline - System.currentTimeMillis()
            otpCooldownRemaining = if (remainingMillis > 0L) {
                ((remainingMillis + 999L) / 1000L).toInt().coerceAtMost(60)
            } else 0
            delay(1_000L)
        }
    }
    fun startOtpCooldown(requestedEmail: String) {
        val normalized = requestedEmail.trim().lowercase()
        if (normalized.isBlank()) return
        accountSecurityPreferences.edit()
            .putLong(otpCooldownKey(normalized), System.currentTimeMillis() + 60_000L)
            .apply()
        if (normalized == normalizedOtpEmail) otpCooldownRemaining = 60
    }
    fun isRateLimitError(error: Throwable): Boolean =
        generateSequence(error) { it.cause }.take(8)
            .any { cause ->
                val details = (cause.message.orEmpty() + " " + cause.javaClass.simpleName).lowercase()
                details.contains("rate limit") || details.contains("too many requests") ||
                    details.contains("over_email_send_rate_limit") || details.contains("429")
            }
    val connectivityManager = remember {
        context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    }

    DisposableEffect(connectivityManager) {
        fun updateNetworkState() {
            val network = connectivityManager.activeNetwork
            val capabilities = network?.let(connectivityManager::getNetworkCapabilities)
            hasValidatedNetwork = capabilities?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true &&
                capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        }
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                val capabilities = connectivityManager.getNetworkCapabilities(network)
                hasValidatedNetwork = capabilities?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true &&
                    capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            }
            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                hasValidatedNetwork = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                    capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            }
            override fun onLost(network: Network) { updateNetworkState() }
        }
        updateNetworkState()
        connectivityManager.registerDefaultNetworkCallback(callback)
        onDispose { runCatching { connectivityManager.unregisterNetworkCallback(callback) } }
    }

    // Account feedback belongs in the app-wide notification host, never in the form layout.
    LaunchedEffect(message, messageError) {
        val feedback = message?.trim()?.takeIf { it.isNotBlank() }
        if (feedback != null) {
            when {
                messageError -> SoundprintNotificationCenter.error(feedback)
                feedback.contains("signed in", ignoreCase = true) ||
                    feedback.contains("saved", ignoreCase = true) ||
                    feedback.contains("updated", ignoreCase = true) ||
                    feedback.contains("verified", ignoreCase = true) ||
                    feedback.contains("deleted", ignoreCase = true) ||
                    feedback.contains("sent", ignoreCase = true) ||
                    feedback.contains("success", ignoreCase = true) ->
                    SoundprintNotificationCenter.success(feedback)
                else -> SoundprintNotificationCenter.info(feedback)
            }
            message = null
        }
    }

    LaunchedEffect(resetToSignInKey) {
        if (resetToSignInKey > 0) {
            mode = "sign-in"
            otpRequested = false
            otpCode = ""
            otpIsSignup = false
            otpIsRecovery = false
            resetOtpVerified = false
            password = ""
            confirmPassword = ""
            message = null
            messageError = false
        }
    }

    suspend fun refreshAccount() {
        val user = supabase.auth.currentUserOrNull()
        if (user == null) {
            signedIn = false
            userId = null
            accountEmail = ""
            displayName = ""
            username = ""
            usernameSyncPending = false
        } else {
            signedIn = true
            userId = user.id
            accountEmail = user.email.orEmpty()
            val preferences = context.getSharedPreferences("soundprint_account_security", Context.MODE_PRIVATE)
            val pendingUsername = preferences.getString("pending_username_$userId", null).orEmpty()
            usernameSyncPending = pendingUsername.isNotBlank()
            val reset = preferences.getBoolean("profile_reset_$userId", false)
            username = if (reset && !usernameSyncPending) "" else pendingUsername.ifBlank {
                user.userMetadata?.get("username")?.toString()?.trim('"').orEmpty()
            }
            displayName = if (reset && !usernameSyncPending) "Listener" else username.ifBlank {
                user.userMetadata?.get("display_name")?.toString()?.trim('"')
                    ?.ifBlank { null } ?: accountEmail.substringBefore("@").ifBlank { "Listener" }
            }
            nameDraft = username
        }
    }

    // A web reset can arrive while the Account screen is already visible.
    androidx.compose.runtime.DisposableEffect(accountSecurityPreferences, userId) {
        val owner = userId
        val observer = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (owner != null && key == "erased_profile_$owner" && userId == owner) {
                scope.launch { refreshAccount() }
            }
        }
        accountSecurityPreferences.registerOnSharedPreferenceChangeListener(observer)
        onDispose { accountSecurityPreferences.unregisterOnSharedPreferenceChangeListener(observer) }
    }

    fun clearDeletionState() {
        deletionOriginalUserId?.let { accountSecurityPreferences.edit().remove("delete_verified_at_$it").apply() }
        deletionOriginalUserId = null
        deletionStep = "idle"
        deletionEmail = ""
        deletionCode = ""
        deletionConfirmation = ""
    }

    LaunchedEffect(authSessionState) {
        // Supabase suspends and restores its session on Android process stop/start.
        if (authSessionState.isRestoringOrRetrying()) {
            loading = authSessionState is SessionStatus.Initializing
            return@LaunchedEffect
        }
        try {
            val previousUserId = userId
            refreshAccount()
            val activeUserId = userId
            if (previousUserId != null && previousUserId != activeUserId) {
                clearDeletionState()
                signOutConfirmationOpen = false
                usernameActionsOpen = false
                usernameEditorOpen = false
                if (activeUserId == null) nameDraft = ""
                resetOtpVerified = false
                recoveryUserId = null
                password = ""
                confirmPassword = ""
                otpCode = ""
                email = ""
            }
            if (activeUserId != null) {
                val preferences = context.getSharedPreferences("soundprint_account_security", Context.MODE_PRIVATE)
                val verifiedAtMillis = preferences.getLong("delete_verified_at_$activeUserId", 0L)
                val stillValid = deletionConfirmationValid(verifiedAtMillis, System.currentTimeMillis())
                if (stillValid && deletionStep == "idle") {
                    deletionOriginalUserId = activeUserId
                    deletionEmail = accountEmail
                    deletionCode = ""
                    deletionConfirmation = ""
                    deletionStep = "confirm"
                } else if (!stillValid) {
                    preferences.edit().remove("delete_verified_at_$activeUserId").apply()
                    if (deletionStep == "confirm") deletionStep = "idle"
                }
            }
        }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) {
            message = accountFriendlyError(error)
            messageError = true
        } finally { loading = false }
    }

    fun perform(sdkRequest: Boolean = true, action: suspend () -> Unit) {
        // Close the double-tap window before the coroutine is dispatched.
        if (busy) return
        busy = true
        scope.launch {
            message = null
            try {
                if (sdkRequest) SoundprintLimits.withNetwork { action() } else action()
            }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) {
                message = accountFriendlyError(error)
                messageError = true
            } finally { busy = false }
        }
    }

    suspend fun requestPasswordResetForKnownAccount(requestedEmail: String): Boolean {
        val (status, body) = SoundprintSupabase.postFunction(
            "request-password-reset", JSONObject().put("email", requestedEmail).toString()
        )
        if (status == 429) error("Too many requests.")
        check(status in 200..299) { "PASSWORD_RESET_REQUEST_FAILED" }
        val result = JSONObject(body)
        return result.opt("accepted") == true || result.opt("sent") == true
    }

    suspend fun callDeleteAccountFunction(payload: String, expectedUserId: String): JSONObject {
        val (status, body) = SoundprintSupabase.postFunction("delete-account", payload, expectedUserId)
        check(supabase.auth.currentUserOrNull()?.id == expectedUserId) {
            "Your signed-in account changed while account verification was running."
        }
        if (status !in 200..299) {
            if (status == 401 && JSONObject(body).optString("code") == "recent_verification_required") {
                throw DeletionVerificationExpired()
            }
            error(when (status) {
                400 -> "Invalid OTP or confirmation."
                401, 403 -> "Your session has expired. Sign in again and restart account deletion."
                429 -> "Too many requests."
                else -> "We couldn't complete the account request. Please try again."
            })
        }
        return JSONObject(body)
    }

    fun requestAccountDeletionCode() {
        val requestedEmail = deletionEmail.trim().lowercase()
        val currentId = userId
        val emailError = accountEmailValidationMessage(requestedEmail)
        if (currentId == null || emailError != null) {
            message = emailError ?: "Sign in again before requesting account deletion."
            messageError = true
            return
        }
        if (requestedEmail != accountEmail.trim().lowercase()) {
            message = "Enter the email address associated with this SoundPrint account."
            messageError = true
            return
        }
        perform {
            check(supabase.auth.currentUserOrNull()?.id == currentId)
            supabase.auth.signInWith(OTP, redirectUrl = "https://soundprint.anchorstuds.com/account-deletion?step=confirm") {
                this.email = requestedEmail
                createUser = false
            }
            check(supabase.auth.currentUserOrNull()?.id == currentId)
            deletionEmail = requestedEmail
            deletionOriginalUserId = currentId
            deletionCode = ""
            deletionConfirmation = ""
            deletionStep = "code"
            message = "A six-digit verification code has been sent to $requestedEmail."
            messageError = false
        }
    }

    fun verifyAccountDeletionCode() {
        if (deletionCode.length != 6) {
            message = "Enter all six digits."
            messageError = true
            return
        }
        perform(sdkRequest = false) {
            val payload = buildJsonObject {
                put("action", "verify")
                put("email", deletionEmail)
                put("token", deletionCode)
            }.toString()
            val expectedUserId = deletionOriginalUserId
                ?: error("Restart account deletion and verify the correct account.")
            requireDeletionVerification(callDeleteAccountFunction(payload, expectedUserId))
            val verifiedUserId = supabase.auth.currentUserOrNull()?.id
                ?.takeIf { it == expectedUserId }
                ?: error("Your signed-in account changed. Restart account deletion and verify the correct account.")
            context.getSharedPreferences("soundprint_account_security", Context.MODE_PRIVATE)
                .edit()
                .putLong("delete_verified_at_$verifiedUserId", System.currentTimeMillis())
                .apply()
            deletionOriginalUserId = verifiedUserId
            deletionCode = ""
            deletionConfirmation = ""
            deletionStep = "confirm"
            message = "Email verified. Enter SOUNDPRINT/DELETE to permanently delete your account."
            messageError = false
        }
    }

    fun resendAccountDeletionCode() {
        val owner = deletionOriginalUserId ?: return
        perform {
            check(supabase.auth.currentUserOrNull()?.id == owner)
            supabase.auth.signInWith(OTP, redirectUrl = "https://soundprint.anchorstuds.com/account-deletion?step=confirm") {
                this.email = deletionEmail
                createUser = false
            }
            deletionCode = ""
            message = "A new six-digit verification code has been sent."
            messageError = false
        }
    }

    fun permanentlyDeleteAccount() {
        if (deletionConfirmation != "SOUNDPRINT/DELETE") {
            message = "Type SOUNDPRINT/DELETE exactly to confirm."
            messageError = true
            return
        }
        val verifiedUserId = deletionOriginalUserId
        if (verifiedUserId.isNullOrBlank() || userId != verifiedUserId) {
            message = "Your signed-in account changed. Restart account deletion and verify the correct account."
            messageError = true
            deletionStep = "idle"
            deletionCode = ""
            deletionConfirmation = ""
            deletionOriginalUserId = null
            return
        }
        perform(sdkRequest = false) {
            // Re-check the live Supabase session inside the operation, not only Compose state.
            val currentUserId = supabase.auth.currentUserOrNull()?.id
            if (currentUserId != verifiedUserId) {
                error("Your signed-in account changed. Restart account deletion and verify the correct account.")
            }
            val payload = buildJsonObject {
                put("action", "delete")
                put("confirmation", "SOUNDPRINT/DELETE")
            }.toString()
            val verifiedAt = accountSecurityPreferences.getLong("delete_verified_at_$verifiedUserId", 0L)
            try {
                if (!deletionConfirmationValid(verifiedAt, System.currentTimeMillis())) {
                    throw DeletionVerificationExpired()
                }
                val response = callDeleteAccountFunction(payload, verifiedUserId)
                check(response.opt("success") == true) { "The account service did not confirm deletion." }
            } finally {
                // A failed or interrupted request may have already consumed its proof.
                clearDeletionState()
            }
            // The account is gone. No second authenticated network call is necessary.
            withContext(NonCancellable) {
                accountSecurityPreferences.edit().remove("pending_username_$verifiedUserId").apply()
                if (supabase.auth.currentUserOrNull()?.id == verifiedUserId) {
                    withContext(Dispatchers.IO) { SoundprintProGate.clearForAccountChange(verifiedUserId) }
                    try {
                        supabase.auth.clearSession()
                        refreshAccount()
                    } catch (error: Exception) {
                        message = "Account deleted. Local sign-out failed. Please sign out on this device."
                        messageError = true
                        return@withContext
                    }
                }
                message = "Your SoundPrint account has been permanently deleted."
                messageError = false
            }
        }
    }

    var passkeysAvailable by remember { mutableStateOf(false) }
    LaunchedEffect(hasValidatedNetwork) {
        passkeysAvailable = false
        if (hasValidatedNetwork && android.os.Build.VERSION.SDK_INT >= 28) {
            try {
                passkeysAvailable = SoundprintSupabase.passkeysEnabled()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Optional capability. Keep Google and email available.
            }
        }
    }

    fun usePasskey(register: Boolean) {
        val owner = userId
        if (register != (owner != null) || !passkeysAvailable) return
        perform(sdkRequest = false) {
            messageError = false
            try {
                val activity = checkNotNull(context.findActivity())
                if (register) {
                    SoundprintPasskeys.register(activity, checkNotNull(owner))
                    message = "Passkey saved. You can use it next time you sign in."
                } else {
                    SoundprintPasskeys.signIn(activity)
                    refreshAccount()
                    rememberAuthMethod("passkey")
                    message = "You're signed in with a passkey."
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: androidx.credentials.exceptions.GetCredentialCancellationException) {
                message = null
            } catch (_: androidx.credentials.exceptions.CreateCredentialCancellationException) {
                message = null
            } catch (_: NoCredentialException) {
                messageError = true
                message = "No SoundPrint passkey found. Sign in with Google or email, then add one in Account."
            } catch (_: Exception) {
                messageError = true
                message = if (register) "Couldn't add a passkey. Check your connection and screen lock, then try again."
                    else "Couldn't sign in with a passkey. Try again or use Google or email."
            }
        }
    }

    var googlePrompt by remember { mutableStateOf<kotlinx.coroutines.CompletableDeferred<AccountChoices?>?>(null) }
    var googleAddress by remember { mutableStateOf("") }
    var emailGate by remember { mutableStateOf(false) }
    googlePrompt?.let { pending ->
        AccountAgeGate(googleAddress, cancel = { pending.complete(null) },
            local = { pending.complete(null); onBack() }, finish = { pending.complete(it) })
        return
    }
    if (emailGate) {
        AccountAgeGate(email, cancel = { emailGate = false }, local = onBack) { approved ->
            emailGate = false
            if (!usePassword) perform {
                supabase.auth.signInWith(OTP) {
                    this.email = email.trim()
                    createUser = true
                    data = kotlinx.serialization.json.buildJsonObject {
                        put("soundprint_consent", approved.proof(signup = true))
                    }
                }
                startOtpCooldown(email)
                otpIsSignup = false
                otpIsRecovery = false
                otpRequested = true
                otpCode = ""
                message = "Check your email to continue."
                messageError = false
            } else perform {
                try {
                    supabase.auth.signUpWith(Email, redirectUrl = SoundprintSupabase.AUTH_REDIRECT) {
                        this.email = email.trim()
                        this.password = password
                        data = kotlinx.serialization.json.buildJsonObject {
                            put("soundprint_consent", approved.proof(signup = true))
                        }
                    }
                } catch (e: Exception) {
                    if (e is CancellationException || !registrationAcknowledgement(e)) throw e
                }
                otpIsSignup = true
                otpRequested = true
                otpCode = ""
                message = "Check your email to continue."
                messageError = false
            }
        }
        return
    }
    var emailChoices by remember(mode, email) { mutableStateOf(AccountChoices()) }

    fun signInWithGoogle() {
        if (busy) return
        busy = true
        scope.launch {
            message = "Opening Google sign-in…"
            messageError = false
            try {
                val activity = context.findActivity()
                    ?: error("Google sign-in needs an active Android screen. Close and reopen SoundPrint, then try again.")

                val rawNonce = UUID.randomUUID().toString()
                val hashedNonce = MessageDigest.getInstance("SHA-256")
                    .digest(rawNonce.toByteArray(Charsets.UTF_8))
                    .joinToString("") { byte -> "%02x".format(byte.toInt() and 0xff) }
                val googleOption = GetSignInWithGoogleOption.Builder(SoundprintSupabase.GOOGLE_WEB_CLIENT_ID)
                    .setNonce(hashedNonce)
                    .build()
                val request = GetCredentialRequest.Builder()
                    .addCredentialOption(googleOption)
                    .build()

                // Keep one identity flow. The old Activity-result fallback classified every
                // RESULT_CANCELED response as a user cancellation, masking provider/config errors.
                val credentialManager = CredentialManager.create(activity)
                val result = credentialManager.getCredential(context = activity, request = request)
                if (result.credential.type != GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL) {
                    error("Google returned an unsupported sign-in credential. Try the Google account picker again.")
                }
                var googleCredential = GoogleIdTokenCredential.createFrom(result.credential.data)
                val pickedAt = android.os.SystemClock.elapsedRealtime()

                if (!consentRequest("google", googleToken = googleCredential.idToken)) {
                    message = null
                    val pending = kotlinx.coroutines.CompletableDeferred<AccountChoices?>()
                    googleAddress = googleCredential.id
                    googlePrompt = pending
                    val choices = try { pending.await() } finally { googlePrompt = null }
                    if (choices == null) {
                        message = GOOGLE_POLICY_CANCELED
                        return@launch
                    }
                    // A parent may take longer than the five-minute Google proof window.
                    if (android.os.SystemClock.elapsedRealtime() - pickedAt > 240_000L) {
                        val refreshed = credentialManager.getCredential(context = activity, request = request)
                        check(refreshed.credential.type == GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL)
                        val next = GoogleIdTokenCredential.createFrom(refreshed.credential.data)
                        check(next.id.equals(googleAddress, true))
                        googleCredential = next
                    }
                    check(consentRequest("google", googleToken = googleCredential.idToken, choices = choices))
                }
                SoundprintLimits.withNetwork {
                    supabase.auth.signInWith(IDToken) {
                        idToken = googleCredential.idToken
                        provider = Google
                        nonce = rawNonce
                    }
                }
                refreshAccount()
                rememberAuthMethod("google")
                message = "You're signed in with Google."
                messageError = false
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: NoCredentialException) {
                message = "No eligible Google account was found on this device. Add a Google account in Android settings, then try again."
                messageError = true
            } catch (error: GetCredentialProviderConfigurationException) {
                message = "Google sign-in is unavailable on this device. Check Google Play services and try again."
                messageError = true
            } catch (error: GetCredentialException) {
                message = when (error) {
                    is androidx.credentials.exceptions.GetCredentialCancellationException ->
                        "Google sign-in canceled."
                    else -> accountFriendlyError(error, googleSignIn = true)
                }
                messageError = true
            } catch (error: Exception) {
                message = accountFriendlyError(error, googleSignIn = true)
                messageError = true
            } finally {
                busy = false
            }
        }
    }

    Column(
        Modifier.fillMaxSize().background(
            Brush.verticalGradient(
                0f to MaterialTheme.colorScheme.primary.copy(alpha = .075f),
                .34f to MaterialTheme.colorScheme.background,
                1f to MaterialTheme.colorScheme.background
            )
        )
    ) {
        Row(
            Modifier.fillMaxWidth().padding(start = 8.dp, end = 18.dp, top = 12.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack) {
                SoundprintIcon(SoundprintIcons.ArrowLeft, contentDescription = "Back")
            }
            Column(Modifier.weight(1f)) {
                Text("Account", fontSize = 23.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurface)
                Text("Your SoundPrint identity", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (signedIn) Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.primary.copy(alpha = .12f),
                modifier = Modifier.border(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = .22f), CircleShape)
            ) {
                SoundprintIcon(
                    SoundprintIcons.UserRound,
                    null,
                    Modifier.padding(10.dp).size(18.dp),
                    tint = MaterialTheme.colorScheme.primary
                )
            }
        }
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 18.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp)
        ) {
            if (loading) {
                Column(Modifier.fillMaxWidth().padding(vertical = 48.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    CircularProgressIndicator()
                    Text("Checking your account…", Modifier.padding(top = 14.dp), fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            } else if (signedIn && !resetOtpVerified && username.isBlank() &&
                !accountSecurityPreferences.getBoolean("profile_reset_$userId", false)) {
                AccountIntroPanel(
                    title = "Choose your username",
                    description = "You're signed in. Set the username SoundPrint will use to address you. You can change it later.",
                    icon = SoundprintIcons.UserRound
                )
                AccountPanel {
                    Text("YOUR USERNAME", fontSize = 10.sp, letterSpacing = 1.4.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                    OutlinedTextField(
                        value = nameDraft,
                        onValueChange = { nameDraft = it.lowercase().filter { ch -> ch.isLetterOrDigit() || ch == '_' }.take(20) },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("Username") },
                        leadingIcon = { SoundprintIcon(SoundprintIcons.UserRound, null) },
                        supportingText = { Text("3–20 characters · letters, numbers and underscores") },
                        singleLine = true,
                                colors = soundprintOutlinedFieldColors()
                    )
                    Button(
                        onClick = {
                            val clean = nameDraft.trim()
                            if (!clean.matches(Regex("[a-z0-9_]{3,20}"))) {
                                message = "Choose 3–20 characters using letters, numbers or underscores."
                                messageError = true
                            } else perform {
                                val initiatingUserId = userId
                                    ?: error("Sign in again before choosing your username.")
                                check(SoundprintProAccess.currentUserId() == initiatingUserId) {
                                    "Your account changed. Sign in again before choosing a username."
                                }
                                supabase.auth.updateUser { data { put("username", clean) } }
                                check(SoundprintProAccess.currentUserId() == initiatingUserId) {
                                    "Your account changed before the username update could finish."
                                }
                                username = clean
                                displayName = clean
                                nameDraft = clean
                                message = "Username saved. Welcome to SoundPrint, @$clean."
                                messageError = false
                            }
                        },
                        enabled = !busy && nameDraft.matches(Regex("[a-z0-9_]{3,20}")),
                        modifier = Modifier.fillMaxWidth()
                    ) { Text(if (busy) "Saving…" else "Continue") }
                }
                SoundprintButton(
                    action = SoundprintTabAction("Sign out", { signOutConfirmationOpen = true }, enabled = !busy),
                    modifier = Modifier.fillMaxWidth(),
                    tonal = true
                )
            } else if (signedIn && !resetOtpVerified) {
                AccountPanel {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        Box(
                            Modifier.size(58.dp).clip(CircleShape)
                                .background(Brush.linearGradient(listOf(
                                    MaterialTheme.colorScheme.primary.copy(alpha = .30f),
                                    MaterialTheme.colorScheme.primary.copy(alpha = .10f)
                                )))
                                .border(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = .28f), CircleShape),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(username.firstOrNull()?.uppercase() ?: "S", fontSize = 24.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                        }
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Surface(
                                color = MaterialTheme.colorScheme.primary.copy(alpha = .11f),
                                shape = CircleShape
                            ) {
                                Text("ACCOUNT CONNECTED", Modifier.padding(horizontal = 9.dp, vertical = 5.dp), fontSize = 9.sp, letterSpacing = 1.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                            }
                            TextButton(onClick = { usernameActionsOpen = true }, contentPadding = PaddingValues(0.dp), enabled = !busy) {
                                Text(if (username.isBlank()) "Listener" else "@$username", fontSize = 24.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurface, maxLines = 1)
                                Spacer(Modifier.width(6.dp))
                                Text("✎", fontSize = 16.sp, color = MaterialTheme.colorScheme.primary)
                            }
                            Text(accountEmail, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                            if (usernameSyncPending) {
                                Text("Saved on this device · waiting to sync", fontSize = 11.sp, color = MaterialTheme.colorScheme.tertiary)
                            }
                        }
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = .42f))
                    Text("Your music files and playback library stay on this device unless you choose to sync supported data.", fontSize = 13.sp, lineHeight = 19.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (deletionStep == "idle") {
                    if (passkeysAvailable) {
                        AccountPanel {
                            Text("Passkeys", fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                            Text("Sign in with your fingerprint, face or device PIN. You can still use Google or email.",
                                fontSize = 13.sp, lineHeight = 19.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            SoundprintButton(
                                action = SoundprintTabAction(
                                    label = "Add a passkey",
                                    onClick = { usePasskey(true) },
                                    enabled = !busy
                                ),
                                modifier = Modifier.fillMaxWidth(),
                                tonal = true
                            )
                        }
                    }
                    AccountPanel {
                        Text("SENSITIVE", fontSize = 10.sp, letterSpacing = 1.5.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.error)
                        SoundprintButton(
                            action = SoundprintTabAction(
                                label = "Keep your account?\nManage your data",
                                onClick = onManageData,
                                enabled = !busy
                            ),
                            modifier = Modifier.fillMaxWidth(),
                            tonal = true
                        )
                        HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = .42f))
                        Text("Delete account", fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
                        Text("Permanently delete your SoundPrint account and its cloud profile. This cannot be undone. Music files and your local library stored on this device are not deleted.", fontSize = 13.sp, lineHeight = 19.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Button(
                            onClick = {
                                deletionEmail = accountEmail
                                deletionOriginalUserId = userId
                                deletionCode = ""
                                deletionConfirmation = ""
                                userId?.let { activeUserId ->
                                    context.getSharedPreferences("soundprint_account_security", Context.MODE_PRIVATE)
                                        .edit().remove("delete_verified_at_$activeUserId").apply()
                                }
                                deletionStep = "email"
                                message = null
                                messageError = false
                            },
                            enabled = !busy,
                            modifier = Modifier.fillMaxWidth(),
                            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error, contentColor = MaterialTheme.colorScheme.onError)
                        ) { Text("Request account deletion") }
                    }
                } else {
                    AccountPanel {
                        Text("SENSITIVE · DELETE ACCOUNT", fontSize = 10.sp, letterSpacing = 1.3.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.error)
                        Text(
                            when (deletionStep) {
                                "email" -> "Verify your email"
                                "code" -> "Enter your verification code"
                                else -> "Confirm permanent deletion"
                            },
                            fontSize = 20.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface
                        )
                        SoundprintButton(
                            action = SoundprintTabAction(
                                label = "Delete selected data instead",
                                onClick = { clearDeletionState(); onManageData() },
                                enabled = !busy
                            ),
                            modifier = Modifier.fillMaxWidth()
                        )
                        if (deletionStep == "confirm") {
                            Text(
                                buildAnnotatedString {
                                    append("Your email is verified. To permanently delete this account, enter ")
                                    withStyle(SpanStyle(color = MaterialTheme.colorScheme.error, fontWeight = FontWeight.Bold)) {
                                        append("SOUNDPRINT/DELETE")
                                    }
                                    append(" below. This action cannot be undone.")
                                },
                                fontSize = 13.sp, lineHeight = 19.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                "If this account has Founder Access, deleting it will release its Founder spot back into the available pool. Another eligible listener can claim it after creating an account and verifying their email.",
                                fontSize = 12.sp,
                                lineHeight = 18.sp,
                                color = MaterialTheme.colorScheme.error
                            )
                        } else {
                            Text(
                                if (deletionStep == "email")
                                    "Enter the email address linked to this SoundPrint account. We'll send a six-digit security code before continuing."
                                else
                                    "Enter the six-digit code sent to $deletionEmail. You can paste the full code into the boxes.",
                                fontSize = 13.sp, lineHeight = 19.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        if (deletionStep == "email") {
                            OutlinedTextField(
                                value = deletionEmail,
                                onValueChange = { deletionEmail = it.trim() },
                                modifier = Modifier.fillMaxWidth(),
                                label = { Text("Account email") },
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                                singleLine = true,
                                colors = soundprintOutlinedFieldColors()
                            )
                            Button(
                                onClick = { requestAccountDeletionCode() },
                                enabled = !busy && deletionEmail.isNotBlank(),
                                modifier = Modifier.fillMaxWidth()
                            ) { Text(if (busy) "Sending code…" else "Send verification code") }
                        }
                        if (deletionStep == "code") {
                            EmailOtpCodeEntry(code = deletionCode, onCodeChange = { deletionCode = it })
                            Button(
                                onClick = { verifyAccountDeletionCode() },
                                enabled = !busy && deletionCode.length == 6,
                                modifier = Modifier.fillMaxWidth()
                            ) { Text(if (busy) "Verifying…" else "Verify email") }
                            TextButton(onClick = { resendAccountDeletionCode() }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                                Text("Resend code")
                            }
                        }
                        if (deletionStep == "confirm") {
                            OutlinedTextField(
                                value = deletionConfirmation,
                                onValueChange = { deletionConfirmation = it.uppercase() },
                                modifier = Modifier.fillMaxWidth(),
                                label = { Text("Confirmation phrase") },
                                placeholder = { Text("SOUNDPRINT/DELETE", color = MaterialTheme.colorScheme.error.copy(alpha = 0.85f)) },
                                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters),
                                singleLine = true,
                                colors = soundprintOutlinedFieldColors()
                            )
                            Button(
                                onClick = { permanentlyDeleteAccount() },
                                enabled = !busy && deletionConfirmation == "SOUNDPRINT/DELETE",
                                modifier = Modifier.fillMaxWidth(),
                                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error, contentColor = MaterialTheme.colorScheme.onError)
                            ) { Text(if (busy) "Deleting account…" else "Permanently delete account") }
                        }
                        TextButton(
                            onClick = {
                                userId?.let { activeUserId ->
                                    context.getSharedPreferences("soundprint_account_security", Context.MODE_PRIVATE)
                                        .edit().remove("delete_verified_at_$activeUserId").apply()
                                }
                                clearDeletionState()
                                message = null
                                messageError = false
                            },
                            enabled = !busy,
                            modifier = Modifier.fillMaxWidth()
                        ) { Text("Cancel") }
                    }
                }
                SoundprintButton(
                    action = SoundprintTabAction("Sign out", { signOutConfirmationOpen = true }, enabled = !busy),
                    modifier = Modifier.fillMaxWidth(),
                    tonal = true
                )
            } else {
                if (resetOtpVerified) {
                    AccountPanel {
                        Text("Choose a new password", fontSize = 25.sp, lineHeight = 30.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurface)
                        Text("Your email has been verified. Set a new password for your SoundPrint account.", fontSize = 13.sp, lineHeight = 19.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    OutlinedTextField(
                        password, { password = it }, Modifier.fillMaxWidth(),
                        label = { Text("New password") },
                        leadingIcon = { SoundprintIcon(SoundprintIcons.ShieldCheck, null) },
                        visualTransformation = if (passwordVisible) VisualTransformation.None else PasswordVisualTransformation(),
                        trailingIcon = { TextButton(onClick = { passwordVisible = !passwordVisible }) { Text(if (passwordVisible) "Hide" else "Show") } },
                        singleLine = true,
                                colors = soundprintOutlinedFieldColors()
                    )
                    OutlinedTextField(
                        confirmPassword, { confirmPassword = it }, Modifier.fillMaxWidth(),
                        label = { Text("Confirm new password") },
                        visualTransformation = if (confirmPasswordVisible) VisualTransformation.None else PasswordVisualTransformation(),
                        trailingIcon = { TextButton(onClick = { confirmPasswordVisible = !confirmPasswordVisible }) { Text(if (confirmPasswordVisible) "Hide" else "Show") } },
                        singleLine = true,
                                colors = soundprintOutlinedFieldColors()
                    )
                    Button(
                        onClick = {
                            if (password.length < 8 || password != confirmPassword) {
                                message = "Use at least 8 characters and make sure both passwords match."
                                messageError = true
                            } else perform {
                                val owner = recoveryUserId ?: error("Verify the recovery code again.")
                                check(supabase.auth.currentUserOrNull()?.id == owner)
                                supabase.auth.updateUser { this.password = password }
                                check(supabase.auth.currentUserOrNull()?.id == owner)
                                supabase.auth.signOut()
                                recoveryUserId = null
                                resetOtpVerified = false
                                otpIsRecovery = false
                                mode = "sign-in"
                                password = ""
                                confirmPassword = ""
                                otpRequested = false
                                otpCode = ""
                                message = "Password reset successfully. You can now sign in."
                                messageError = false
                            }
                        },
                        enabled = !busy && password.isNotBlank() && confirmPassword.isNotBlank(),
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Save new password") }
                    TextButton(
                        onClick = {
                            perform {
                                if (recoveryUserId != null && recoveryUserId == supabase.auth.currentUserOrNull()?.id) {
                                    supabase.auth.signOut()
                                }
                                recoveryUserId = null
                                resetOtpVerified = false
                                otpIsRecovery = false
                                mode = "sign-in"
                            }
                            password = ""
                            confirmPassword = ""
                            message = null
                        },
                        enabled = !busy,
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Back to sign in") }
                } else {
                AccountIntroPanel(
                    title = when (mode) {
                        "sign-up" -> "Create your account"
                        "forgot" -> "Reset your password"
                        else -> "Sign in to SoundPrint"
                    },
                    description = when (mode) {
                        "sign-up" -> "Create an account to keep your SoundPrint identity available across devices."
                        "forgot" -> "We'll email you a six-digit recovery code to verify before choosing a new password."
                        else -> "Sign in to manage your account. Your music library stays on this device by default."
                    },
                    icon = if (mode == "forgot") SoundprintIcons.Mail else SoundprintIcons.UserRound
                )
                if (mode != "forgot") {
                    if (passkeysAvailable && mode == "sign-in") {
                        Box(Modifier.fillMaxWidth().padding(top = 8.dp)) {
                            SoundprintButton(
                                action = SoundprintTabAction(
                                    label = "Continue with a passkey",
                                    onClick = { usePasskey(false) },
                                    enabled = !busy
                                ),
                                modifier = Modifier.fillMaxWidth(),
                                tonal = true
                            )
                            if (lastUsedMethod == "passkey") LastUsedBadge(Modifier.align(Alignment.TopEnd))
                        }
                    }
                    val googleLastUsed = lastUsedMethod == "google"
                    Box(Modifier.fillMaxWidth().padding(top = 8.dp)) {
                        OutlinedButton(
                            onClick = { signInWithGoogle() },
                            enabled = !busy,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp),
                            shape = RoundedCornerShape(14.dp)
                        ) {
                            Text("G", fontSize = 19.sp, fontWeight = FontWeight.Bold, color = androidx.compose.ui.graphics.Color(0xFF4285F4))
                            Spacer(Modifier.width(12.dp))
                            Text("Continue with Google", fontWeight = FontWeight.SemiBold)
                        }
                        if (googleLastUsed) LastUsedBadge(Modifier.align(Alignment.TopEnd))
                    }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        HorizontalDivider(Modifier.weight(1f), color = MaterialTheme.colorScheme.outline.copy(alpha = .5f))
                        Text("OR", Modifier.padding(horizontal = 14.dp), fontSize = 10.sp, letterSpacing = 1.2.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        HorizontalDivider(Modifier.weight(1f), color = MaterialTheme.colorScheme.outline.copy(alpha = .5f))
                    }
                    Box(Modifier.fillMaxWidth().padding(top = 8.dp)) {
                        OutlinedButton(
                            onClick = {
                                emailPasswordExpanded = !emailPasswordExpanded
                                if (emailPasswordExpanded) mode = "sign-in"
                                message = null
                            },
                            enabled = !busy,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp),
                            shape = RoundedCornerShape(14.dp)
                        ) {
                            SoundprintIcon(SoundprintIcons.Mail, null)
                            Spacer(Modifier.width(12.dp))
                            Text("Continue with email", fontWeight = FontWeight.SemiBold)
                        }
                        if (lastUsedMethod == "email") LastUsedBadge(Modifier.align(Alignment.TopEnd))
                    }
                }
                if (emailPasswordExpanded && mode == "sign-in" && !usePassword && !otpRequested) {
                    Text(
                        "Enter your account email for a six-digit sign-in code. New here? Choose Create account below.",
                        fontSize = 13.sp,
                        lineHeight = 18.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (emailPasswordExpanded && usePassword && mode != "forgot" && !otpRequested) {
                    Text(
                        if (mode == "sign-up") "Choose a new password for your SoundPrint account. It's separate from your Google password."
                        else "Use the email and password you created for SoundPrint. This is not your Google password.",
                        fontSize = 13.sp,
                        lineHeight = 18.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (mode == "forgot" || emailPasswordExpanded) {
                    OutlinedTextField(email, { email = it.trim() }, Modifier.fillMaxWidth(), label = { Text("Email address") }, placeholder = { Text("name@example.com") }, leadingIcon = { SoundprintIcon(SoundprintIcons.Mail, null) }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email), singleLine = true, enabled = !busy && !otpRequested,
                        colors = soundprintOutlinedFieldColors()
                    )
                }
                if (emailPasswordExpanded && mode == "sign-in" && !otpRequested) {
                    AccountConfirmations(emailChoices) { if (!busy) emailChoices = it }
                }
                val emailActionsEnabled = !busy && email.isNotBlank() && (mode != "sign-in" || emailChoices.complete)
                if (emailPasswordExpanded && usePassword && (mode == "sign-up" || (mode == "sign-in" && !otpRequested))) OutlinedTextField(password, { password = it }, Modifier.fillMaxWidth(), label = { Text(if (mode == "sign-up") "Create a SoundPrint password" else "SoundPrint password") }, leadingIcon = { SoundprintIcon(SoundprintIcons.ShieldCheck, null) }, visualTransformation = if (passwordVisible) VisualTransformation.None else PasswordVisualTransformation(), trailingIcon = { TextButton(onClick = { passwordVisible = !passwordVisible }) { Text(if (passwordVisible) "Hide" else "Show") } }, singleLine = true,
                    colors = soundprintOutlinedFieldColors()
                )
                if (emailPasswordExpanded && usePassword && mode == "sign-up" && !otpRequested) OutlinedTextField(confirmPassword, { confirmPassword = it }, Modifier.fillMaxWidth(), label = { Text("Confirm password") }, visualTransformation = if (confirmPasswordVisible) VisualTransformation.None else PasswordVisualTransformation(), trailingIcon = { TextButton(onClick = { confirmPasswordVisible = !confirmPasswordVisible }) { Text(if (confirmPasswordVisible) "Hide" else "Show") } }, singleLine = true,
                    colors = soundprintOutlinedFieldColors()
                )
                if (otpRequested) {
                    Text(
                        if (otpIsRecovery) "Enter the 6-digit password reset code sent to ${email.trim()}"
                        else "Enter the 6-digit code sent to ${email.trim()}",
                        fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    EmailOtpCodeEntry(code = otpCode, onCodeChange = { otpCode = it })
                    Button(onClick = {
                        val emailError = accountEmailValidationMessage(email)
                        when {
                            emailError != null -> {
                                message = emailError
                                messageError = true
                            }
                            otpCode.length != 6 -> {
                                message = "Enter all six digits."
                                messageError = true
                            }
                            else -> perform {
                            supabase.auth.verifyEmailOtp(
                                type = when {
                                    otpIsRecovery -> OtpType.Email.RECOVERY
                                    otpIsSignup -> OtpType.Email.SIGNUP
                                    else -> OtpType.Email.EMAIL
                                },
                                email = email.trim(), token = otpCode
                            )
                            otpRequested = false
                            otpCode = ""
                            if (otpIsRecovery) {
                                recoveryUserId = supabase.auth.currentUserOrNull()
                                    ?.takeIf { it.email.equals(email.trim(), ignoreCase = true) }?.id
                                    ?: error("Verify the recovery code again.")
                                resetOtpVerified = true
                                message = "Code verified. Choose a new password below."
                            } else {
                                refreshAccount()
                                rememberAuthMethod("email")
                                message = "Email verified. You're signed in."
                                password = ""
                                confirmPassword = ""
                            }
                            messageError = false
                            }
                        }
                    }, enabled = !busy && otpCode.length == 6, modifier = Modifier.fillMaxWidth()) {
                        Text(if (otpIsRecovery) "Verify reset code" else "Verify email")
                    }
                    TextButton(
                        onClick = {
                            val emailError = accountEmailValidationMessage(email)
                            if (emailError != null) {
                                message = emailError
                                messageError = true
                            } else perform(sdkRequest = !otpIsRecovery) {
                                try {
                                    when {
                                        otpIsRecovery -> {
                                            val sent = requestPasswordResetForKnownAccount(email.trim().lowercase())
                                            if (!sent) error("Password recovery is currently unavailable.")
                                        }
                                        otpIsSignup -> supabase.auth.resendEmail(OtpType.Email.SIGNUP, email.trim())
                                        else -> supabase.auth.signInWith(OTP) {
                                            this.email = email.trim()
                                            createUser = false
                                        }
                                    }
                                    if (!otpIsRecovery && !otpIsSignup) startOtpCooldown(email)
                                    otpCode = ""
                                    message = if (otpIsRecovery) "If an account exists, a new recovery code will be sent."
                                        else "A new verification code has been sent."
                                    messageError = false
                                } catch (error: Exception) {
                                    if (error is CancellationException) throw error
                                    if (!otpIsRecovery && !otpIsSignup && isRateLimitError(error)) {
                                        startOtpCooldown(email)
                                        message = "Please wait 60 seconds before requesting another sign-in code."
                                        messageError = true
                                    } else throw error
                                }
                            }
                        },
                        enabled = !busy && (otpIsRecovery || otpIsSignup || otpCooldownRemaining == 0),
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.textButtonColors(
                            disabledContentColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = .42f)
                        )
                    ) {
                        Text(
                            when {
                                otpIsRecovery -> "Resend reset code"
                                otpIsSignup -> "Resend code"
                                otpCooldownRemaining > 0 -> "Resend code · ${otpCooldownRemaining}s"
                                else -> "Resend code"
                            }
                        )
                    }
                }
                if (!otpRequested && (mode == "forgot" || emailPasswordExpanded)) Button(
                    onClick = {
                        when (mode) {
                            "forgot" -> {
                                val emailError = accountEmailValidationMessage(email)
                                if (emailError != null) {
                                    message = if (emailError == "Enter your email address.") {
                                        "Enter the email address on your account."
                                    } else emailError
                                    messageError = true
                                } else perform(sdkRequest = false) {
                                    val requestedEmail = email.trim().lowercase()
                                    val resetEmailSent = requestPasswordResetForKnownAccount(requestedEmail)
                                    otpIsRecovery = true
                                    otpIsSignup = false
                                    resetOtpVerified = false
                                    otpRequested = resetEmailSent
                                    otpCode = ""
                                    password = ""
                                    confirmPassword = ""
                                    if (resetEmailSent) {
                                        message = "Check your email for a recovery code."
                                        messageError = false
                                    } else {
                                        otpRequested = false
                                        message = "Check your email or try again shortly."
                                        messageError = true
                                    }
                                }
                            }
                            "sign-up" -> {
                                val emailError = accountEmailValidationMessage(email)
                                when {
                                    emailError != null -> {
                                        message = emailError
                                        messageError = true
                                    }
                                    usePassword && (password.length < 8 || password != confirmPassword) -> {
                                        message = "Use matching passwords with at least 8 characters."
                                        messageError = true
                                    }
                                    else -> emailGate = true
                                }
                            }
                            else -> {
                                val emailError = accountEmailValidationMessage(email)
                                if (emailError != null) {
                                    message = emailError
                                    messageError = true
                                } else if (!usePassword) perform {
                                    try {
                                        supabase.auth.signInWith(OTP) {
                                            this.email = email.trim()
                                            createUser = false
                                        }
                                        startOtpCooldown(email)
                                        otpIsSignup = false
                                        otpIsRecovery = false
                                        otpRequested = true
                                        otpCode = ""
                                        message = "Code sent. Enter it below to continue."
                                        messageError = false
                                    } catch (error: Exception) {
                                        if (error is CancellationException) throw error
                                        if (isRateLimitError(error)) {
                                            startOtpCooldown(email)
                                            message = "Please wait 60 seconds before requesting another code."
                                            messageError = true
                                        } else throw error
                                    }
                                } else if (password.isBlank()) {
                                    message = "Enter your SoundPrint password, or use an email code instead."
                                    messageError = true
                                } else perform {
                                    supabase.auth.signInWith(Email) {
                                        this.email = email.trim()
                                        this.password = password
                                    }
                                    refreshAccount()
                                    rememberAuthMethod("email")
                                    password = ""
                                    message = "You're signed in."
                                    messageError = false
                                }
                            }
                        }
                    },
                    enabled = emailActionsEnabled &&
                        (mode == "forgot" || if (usePassword) password.isNotBlank() else otpCooldownRemaining == 0),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    if (busy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    else Text(when (mode) { "sign-up" -> "Continue"; "forgot" -> "Send recovery code"; else -> if (usePassword) "Sign in" else if (otpCooldownRemaining > 0) "Email me a code · ${otpCooldownRemaining}s" else "Email me a one-time code" })
                }
                if (emailPasswordExpanded && mode != "forgot" && !otpRequested) OutlinedButton(
                    onClick = {
                        usePassword = !usePassword
                        password = ""
                        confirmPassword = ""
                        message = null
                    },
                    enabled = emailActionsEnabled,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Text(
                        when {
                            usePassword -> "Use a one-time code"
                            mode == "sign-up" -> "Use a sign-up password"
                            else -> "Use a password"
                        },
                        fontWeight = FontWeight.SemiBold
                    )
                }
                if (emailPasswordExpanded && usePassword && mode != "forgot" && !otpRequested) TextButton(onClick = { mode = "forgot"; message = null }, modifier = Modifier.fillMaxWidth()) { Text("Forgot password?") }
                if (emailPasswordExpanded && mode != "forgot" && !otpRequested) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                    Text(if (mode == "sign-up") "Already have an account?" else "New to SoundPrint?", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    TextButton(enabled = !busy, onClick = { mode = if (mode == "sign-up") "sign-in" else "sign-up"; message = null }) { Text(if (mode == "sign-up") "Sign in" else "Create account") }
                }
                if (otpRequested) TextButton(enabled = !busy, onClick = { otpRequested = false; otpCode = ""; message = null }, modifier = Modifier.fillMaxWidth()) { Text("Back") }
                if (mode == "forgot") TextButton(onClick = {
                    mode = "sign-in"
                    otpRequested = false
                    otpCode = ""
                    otpIsRecovery = false
                    otpIsSignup = false
                    resetOtpVerified = false
                    password = ""
                    confirmPassword = ""
                    message = null
                    messageError = false
                }, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text("Back to sign in") }
                }
            }
            if (busy) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(10.dp))
                Text("Working securely…", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
    if (usernameActionsOpen) SoundprintAlertTab(
            context = SoundprintTabContext.ACCOUNT,
        onDismissRequest = { usernameActionsOpen = false },
        title = { Text("Username") },
        text = { Text("Would you like to change your SoundPrint username?") },
        confirmButton = {
            TextButton(onClick = {
                usernameActionsOpen = false
                nameDraft = username
                usernameEditorOpen = true
            }) { Text("Edit my username") }
        },
        dismissButton = { TextButton(onClick = { usernameActionsOpen = false }) { Text("Cancel") } }
    )
    if (usernameEditorOpen) SoundprintAlertTab(
            context = SoundprintTabContext.ACCOUNT,
        onDismissRequest = { if (!busy) usernameEditorOpen = false },
        title = { Text("Edit my username") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = nameDraft,
                    onValueChange = { nameDraft = it.lowercase().filter { ch -> ch.isLetterOrDigit() || ch == '_' }.take(20) },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Username") },
                    supportingText = { Text("3–20 characters · letters, numbers and underscores") },
                    singleLine = true,
                                colors = soundprintOutlinedFieldColors()
                )
                if (!hasValidatedNetwork) {
                    Text("You're offline. Your change will be saved on this device and synced to Supabase when you're back online.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val clean = nameDraft.trim()
                val id = userId
                if (!clean.matches(Regex("[a-z0-9_]{3,20}")) || id == null) {
                    message = "Choose a username with 3–20 letters, numbers or underscores."
                    messageError = true
                } else perform(sdkRequest = false) {
                    // Journal both online and offline edits before either remote write.
                    // A restarted screen can replay the two idempotent assignments.
                    check(SoundprintProAccess.currentUserId() == id || authSessionState.isRestoringOrRetrying())
                    usernameSync.withLock {
                        withContext(Dispatchers.IO) {
                            check(accountSecurityPreferences.edit().putString("pending_username_$id", clean).putLong("pending_username_at_$id", System.currentTimeMillis()).commit())
                        }
                    }
                    if (userId == id) {
                        username = clean
                        displayName = clean
                        usernameSyncPending = true
                        queuedEditRevision++
                        usernameEditorOpen = false
                        if (!hasValidatedNetwork) {
                            message = "Username change queued on this device. It will sync to Supabase when you're back online."
                            messageError = false
                        }
                    }
                }
            }, enabled = !busy && nameDraft.matches(Regex("[a-z0-9_]{3,20}"))) {
                Text(if (busy) "Saving…" else "Save")
            }
        },
        dismissButton = { TextButton(onClick = { usernameEditorOpen = false }, enabled = !busy) { Text("Cancel") } }
    )
    if (usernameSyncPending && hasValidatedNetwork && signedIn && userId != null &&
        authSessionState is SessionStatus.Authenticated
    ) {
        LaunchedEffect(userId, queuedEditRevision) {
            val id = userId ?: return@LaunchedEffect
            val key = "pending_username_$id"
            try {
                usernameSync.withLock {
                    SoundprintDataPrivacy.reconcile(context, id)
                    val pending = accountSecurityPreferences.getString(key, null) ?: run {
                        refreshAccount()
                        return@withLock
                    }
                    check(pending.matches(Regex("[a-z0-9_]{3,20}")))
                    fun stillCurrent() = SoundprintProAccess.currentUserId() == id &&
                        accountSecurityPreferences.getString(key, null) == pending
                    SoundprintLimits.withNetwork {
                        if (!stillCurrent()) return@withNetwork
                        supabase.auth.updateUser { data { put("username", pending); put("display_name", pending) } }
                        if (!stillCurrent()) return@withNetwork
                        val saved = supabase.from("account_profiles").update(SoundprintProfileUpdate(pending)) {
                            filter { eq("id", id) }
                            select()
                        }.decodeSingle<SoundprintProfileUpdate>()
                        check(saved.displayName == pending)
                        if (!stillCurrent()) return@withNetwork
                        accountSecurityPreferences.edit().remove(key).remove("pending_username_at_$id")
                            .remove("profile_reset_$id").apply()
                        username = pending
                        displayName = pending
                        usernameSyncPending = false
                        message = "Your username has synced to Supabase."
                        messageError = false
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                message = accountFriendlyError(error)
                messageError = true
            }
        }
    }
    if (signOutConfirmationOpen) {
        val dismiss = { signOutConfirmationOpen = false }
        SoundprintTab(
            context = SoundprintTabContext.ACCOUNT,
            title = "Sign out of SoundPrint?",
            onDismissRequest = dismiss,
            dismissEnabled = !busy,
            content = {
                Text(
                    "You’ll sign out on this device. Your music files and local library will stay here.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 14.sp,
                    lineHeight = 21.sp
                )
            },
            actionsContent = {
                SoundprintButton(
                    action = SoundprintTabAction("Cancel", dismiss, enabled = !busy),
                    modifier = Modifier.weight(1f),
                    tonal = true
                )
                SoundprintButton(
                    action = SoundprintTabAction(
                        label = "Sign out",
                        style = SoundprintTabActionStyle.DESTRUCTIVE,
                        enabled = !busy,
                        onClick = {
                            dismiss()
                            perform {
                                supabase.auth.signOut()
                                clearDeletionState()
                                refreshAccount()
                                message = "Signed out."
                                messageError = false
                            }
                        }
                    ),
                    modifier = Modifier.weight(1f),
                    tonal = true
                )
            }
        )
    }
}

@Composable
private fun LastUsedBadge(modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(9.dp)
    val accent = MaterialTheme.colorScheme.primary
    Text(
        "Last used",
        modifier = modifier
            .offset(x = 4.dp, y = (-11).dp)
            .background(MaterialTheme.colorScheme.surface, shape)
            .background(accent.copy(alpha = .14f), shape)
            .border(1.dp, accent.copy(alpha = .55f), shape)
            .padding(horizontal = 8.dp, vertical = 3.dp),
        fontSize = 12.sp,
        lineHeight = 14.sp,
        fontWeight = FontWeight.Medium,
        color = accent
    )
}

@Composable
internal fun AccountPanel(content: @Composable ColumnScope.() -> Unit) {
    val shape = RoundedCornerShape(24.dp)
    Column(
        Modifier.fillMaxWidth()
            .then(
                if (LocalSoundprintDarkTheme.current) {
                    Modifier.shadow(5.dp, shape, ambientColor = Color.Black.copy(alpha = .12f), spotColor = Color.Black.copy(alpha = .08f))
                } else {
                    Modifier.shadow(12.dp, shape, ambientColor = MaterialTheme.colorScheme.primary.copy(alpha = .06f), spotColor = MaterialTheme.colorScheme.primary.copy(alpha = .06f))
                }
            )
            .clip(shape)
            .background(MaterialTheme.colorScheme.surface)
            .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = .72f), shape)
            .padding(22.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) { content(this) }
}

@Composable
private fun AccountIntroPanel(title: String, description: String, icon: Int) {
    AccountPanel {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = MaterialTheme.colorScheme.primary.copy(alpha = .13f),
                modifier = Modifier.size(54.dp).border(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = .28f), RoundedCornerShape(18.dp))
            ) {
                Box(contentAlignment = Alignment.Center) {
                    SoundprintIcon(icon, null, Modifier.size(25.dp), tint = MaterialTheme.colorScheme.primary)
                }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Text("SOUNDPRINT ACCOUNT", fontSize = 10.sp, letterSpacing = 1.5.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                Text(title, fontSize = 25.sp, lineHeight = 30.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurface)
            }
        }
        Text(description, fontSize = 13.sp, lineHeight = 19.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

private fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}


@Composable
internal fun EmailOtpCodeEntry(code: String, onCodeChange: (String) -> Unit) {
    val colors = MaterialTheme.colorScheme
    BasicTextField(
        value = code,
        onValueChange = { incoming -> onCodeChange(incoming.filter(Char::isDigit).take(6)) },
        modifier = Modifier.fillMaxWidth(),
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
        cursorBrush = SolidColor(Color.Transparent),
        textStyle = LocalTextStyle.current.copy(color = Color.Transparent),
        decorationBox = { innerTextField ->
            Box(Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    repeat(6) { index ->
                        Box(
                            modifier = Modifier.weight(1f).height(58.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(colors.surface)
                                .border(
                                    width = 1.5.dp,
                                    color = if (code.getOrNull(index) != null) colors.primary
                                    else colors.primary.copy(alpha = 0.92f),
                                    shape = RoundedCornerShape(12.dp)
                                ),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                code.getOrNull(index)?.toString().orEmpty(),
                                fontSize = 23.sp,
                                fontWeight = FontWeight.Bold,
                                color = colors.onSurface
                            )
                        }
                    }
                }
                Box(Modifier.matchParentSize()) { innerTextField() }
            }
        }
    )
}