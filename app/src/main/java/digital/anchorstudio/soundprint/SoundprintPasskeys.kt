package digital.anchorstudio.soundprint

import android.app.Activity
import androidx.credentials.CreatePublicKeyCredentialRequest
import androidx.credentials.CreatePublicKeyCredentialResponse
import androidx.credentials.CredentialManager
import androidx.credentials.GetCredentialRequest
import androidx.credentials.GetPublicKeyCredentialOption
import androidx.credentials.PublicKeyCredential
import io.github.jan.supabase.auth.auth
import io.github.jan.supabase.auth.user.UserSession
import kotlinx.serialization.json.Json
import org.json.JSONObject

internal object SoundprintPasskeys {
    private const val RP_ID = "soundprint.anchorstuds.com"
    private val json = Json { ignoreUnknownKeys = true }

    internal fun options(challenge: JSONObject, registering: Boolean): String {
        require(challenge.getString("challenge_id").isNotBlank())
        val options = challenge.getJSONObject("options")
        val domain = if (registering) options.getJSONObject("rp").getString("id") else options.getString("rpId")
        require(domain == RP_ID)
        require(options.getString("challenge").isNotBlank())
        return options.toString()
    }

    // Only a signed-in account can register. Never turn a missing registration owner into login.
    suspend fun register(activity: Activity, owner: String) {
        val challenge = SoundprintSupabase.passkeyRequest(owner)
        val request = CreatePublicKeyCredentialRequest(options(challenge, registering = true))
        val result = CredentialManager.create(activity).createCredential(activity, request)
            as CreatePublicKeyCredentialResponse
        val verified = SoundprintSupabase.passkeyRequest(owner, verification(challenge, result.registrationResponseJson))
        check(verified.getString("id").isNotBlank())
        check(SoundprintSupabase.client.auth.currentUserOrNull()?.id == owner)
    }

    suspend fun signIn(activity: Activity) {
        val auth = SoundprintSupabase.client.auth
        auth.awaitInitialization()
        val challenge = SoundprintSupabase.passkeyRequest(null)
        val request = GetCredentialRequest.Builder()
            .addCredentialOption(GetPublicKeyCredentialOption(options(challenge, registering = false)))
            .build()
        val result = CredentialManager.create(activity).getCredential(activity, request).credential as PublicKeyCredential
        val response = SoundprintSupabase.passkeyRequest(null, verification(challenge, result.authenticationResponseJson))
        val session = json.decodeFromString(UserSession.serializer(), response.toString())
        check(session.accessToken.isNotBlank() && session.refreshToken.isNotBlank() && !session.user?.id.isNullOrBlank())
        check(auth.currentSessionOrNull() == null)
        auth.importSession(session)
    }

    internal fun verification(challenge: JSONObject, credential: String): String =
        JSONObject().put("challenge_id", challenge.getString("challenge_id"))
            .put("credential", JSONObject(credential)).toString()
}
