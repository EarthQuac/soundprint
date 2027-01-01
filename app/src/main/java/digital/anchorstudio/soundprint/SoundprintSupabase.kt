package digital.anchorstudio.soundprint

import io.github.jan.supabase.createSupabaseClient
import io.github.jan.supabase.auth.Auth
import io.github.jan.supabase.auth.FlowType
import android.content.Intent
import io.github.jan.supabase.auth.auth
import io.github.jan.supabase.auth.status.SessionStatus
import io.github.jan.supabase.logging.LogLevel
import io.ktor.client.HttpClient
import io.ktor.client.engine.android.Android
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.client.request.preparePost
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsChannel
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.sync.Mutex
import kotlin.time.Duration.Companion.seconds
import io.github.jan.supabase.postgrest.Postgrest

/**
 * The publishable key is intended for client apps. All user data is protected
 * by RLS. A service-role/secret key must never be shipped in this application.
 */
internal object SoundprintSupabase {
    const val SUPABASE_URL = "https://qyhueaxhxvmnblztrizg.supabase.co"
    const val PUBLISHABLE_KEY = "sb_publishable_aATBRPe2KsHrxoWD33o9wA_DIdp7KDP"
    const val AUTH_REDIRECT = "soundprint://auth"
    const val PASSWORD_RESET_REDIRECT = "https://soundprint.anchorstuds.com/reset-password"
    const val GOOGLE_WEB_CLIENT_ID = "7349252000-0goptimqt4c6o65b9fhht19fm4s7d3me.apps.googleusercontent.com"

    @OptIn(io.github.jan.supabase.annotations.SupabaseInternal::class)
    val client by lazy {
        createSupabaseClient(
            supabaseUrl = SUPABASE_URL,
            supabaseKey = PUBLISHABLE_KEY
        ) {
            // Supabase 3.2.3 owns refresh-token rotation, retry on network/5xx failure,
            // and Android process stop/start. Never start a competing refresh timer.
            httpConfig {
                install(io.ktor.client.plugins.api.createClientPlugin("SoundprintAge") {
                    onRequest { _, _ -> OnlineAccess.requireAdult() }
                })
            }
            defaultLogLevel = LogLevel.NONE
            requestTimeout = 10.seconds
            install(Auth) {
                alwaysAutoRefresh = true
                autoLoadFromStorage = true
                autoSaveToStorage = true
                enableLifecycleCallbacks = true
                flowType = FlowType.PKCE
                scheme = "soundprint"
                host = "auth"
            }
            install(Postgrest)
        }
    }

    // An exported Activity can be launched explicitly, bypassing the manifest filters.
    fun callback(intent: Intent, authority: String): Boolean {
        val data = intent.data ?: return false
        return intent.action == Intent.ACTION_VIEW && data.isHierarchical &&
            data.scheme == "soundprint" && data.encodedAuthority == authority &&
            data.encodedPath.orEmpty() in setOf("", "/") && data.toString().length <= 4096
    }

    fun pkceCode(intent: Intent): String? {
        if (!callback(intent, "auth")) return null
        val uri = intent.data ?: return null
        if (uri.fragment != null || uri.queryParameterNames.any { it != "code" }) return null
        return uri.getQueryParameters("code").singleOrNull()
            ?.takeIf { it.matches(Regex("[A-Za-z0-9._~-]{1,1024}")) }
    }

    private val codeExchange = Mutex()

    suspend fun exchangeCode(code: String) {
        if (!codeExchange.tryLock()) return
        try {
            SoundprintLimits.withNetwork {
                client.auth.awaitInitialization()
                // The SDK checks and consumes its stored verifier on success.
                client.auth.exchangeCodeForSession(code)
            }
        } finally {
            codeExchange.unlock()
        }
    }

    private val edgeClient by lazy {
        HttpClient(Android) {
            install(io.ktor.client.plugins.api.createClientPlugin("SoundprintEdgeAge") {
                onRequest { _, _ -> OnlineAccess.requireAdult() }
            })
            followRedirects = false
            install(HttpTimeout) {
                connectTimeoutMillis = 15_000
                requestTimeoutMillis = 30_000
                socketTimeoutMillis = 30_000
            }
        }
    }

    suspend fun passkeysEnabled(): Boolean = SoundprintLimits.withNetwork {
        edgeClient.prepareGet("$SUPABASE_URL/auth/v1/settings") {
            header("apikey", PUBLISHABLE_KEY)
        }.execute { response ->
            response.status.value == 200 &&
                org.json.JSONObject(readEdgeBody(response.bodyAsChannel())).optBoolean("passkeys_enabled")
        }
    }

    suspend fun passkeyRequest(owner: String?, verification: String? = null): org.json.JSONObject =
        SoundprintLimits.withNetwork {
            val session = client.auth.currentSessionOrNull()
            val token = if (owner != null) {
                checkNotNull(session?.takeIf { it.user?.id == owner }?.accessToken)
            } else {
                check(session == null)
                null
            }
            val flow = if (owner == null) "authentication" else "registration"
            val step = if (verification == null) "options" else "verify"
            edgeClient.preparePost("$SUPABASE_URL/auth/v1/passkeys/$flow/$step") {
                if (token != null) header("Authorization", "Bearer $token")
                header("apikey", PUBLISHABLE_KEY)
                header("Content-Type", "application/json")
                header("Cache-Control", "no-store")
                setBody((verification ?: "{}").toByteArray(Charsets.UTF_8))
            }.execute { response ->
                check(response.status.value in 200..299)
                org.json.JSONObject(readEdgeBody(response.bodyAsChannel()))
            }
        }

    // These three endpoints return a handful of scalar fields, never media or collections.
    // Stream even error bodies, avoid forwarding bearer credentials, and never replay POSTs.
    suspend fun postFunction(
        function: String,
        payload: String,
        expectedUserId: String? = null
    ): Pair<Int, String> = SoundprintLimits.withNetwork {
        require(function in setOf("account-consent", "manage-data", "delete-account", "request-password-reset", "soundprint-pro", "play-billing"))
        require((function != "delete-account" && function != "manage-data" && function != "play-billing") || !expectedUserId.isNullOrBlank())
        val token = expectedUserId?.let { id ->
            client.auth.currentSessionOrNull()?.takeIf { it.user?.id == id }?.accessToken
                ?: error("Your session has expired. Sign in again.")
        }
        edgeClient.preparePost("$SUPABASE_URL/functions/v1/$function") {
            if (token != null) header("Authorization", "Bearer $token")
            header("apikey", PUBLISHABLE_KEY)
            header("Content-Type", "application/json")
            header("Accept", "application/json")
            header("Cache-Control", "no-store")
            setBody(payload.toByteArray(Charsets.UTF_8))
        }.execute { response ->
            response.status.value to readEdgeBody(response.bodyAsChannel())
        }
    }

    private const val MAX_EDGE_BYTES = 16 * 1024

    internal suspend fun readEdgeBody(channel: ByteReadChannel): String {
        val buffer = ByteArray(MAX_EDGE_BYTES + 1)
        var size = 0
        while (size <= MAX_EDGE_BYTES) {
            val count = channel.readAvailable(buffer, size, buffer.size - size)
            if (count < 0) break
            size += count
        }
        channel.closedCause?.let { throw it }
        check(size <= MAX_EDGE_BYTES) { "Account service response exceeded its size limit." }
        return buffer.decodeToString(0, size, throwOnInvalidSequence = true)
    }
}

// Both states can have a null currentSessionOrNull(). Neither proves a sign-out.
internal fun SessionStatus.isRestoringOrRetrying(): Boolean =
    this is SessionStatus.Initializing || this is SessionStatus.RefreshFailure
