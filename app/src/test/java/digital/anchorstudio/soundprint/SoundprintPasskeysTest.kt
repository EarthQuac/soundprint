package digital.anchorstudio.soundprint

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], manifest = Config.NONE)
class SoundprintPasskeysTest {
    private fun challenge(domain: String, register: Boolean) = JSONObject()
        .put("challenge_id", "server-id")
        .put("options", JSONObject().put("challenge", "YQ").apply {
            if (register) put("rp", JSONObject().put("id", domain)) else put("rpId", domain)
        })

    @Test fun acceptsBothSoundprintCeremonies() {
        for (register in listOf(true, false)) {
            val data = challenge("soundprint.anchorstuds.com", register)
            assertEquals("YQ", JSONObject(SoundprintPasskeys.options(data, register)).getString("challenge"))
            val body = JSONObject(SoundprintPasskeys.verification(data, """{"id":"test-id"}"""))
            assertEquals("server-id", body.getString("challenge_id"))
            assertEquals("test-id", body.getJSONObject("credential").getString("id"))
        }
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsDifferentRegistrationDomain() {
        SoundprintPasskeys.options(challenge("other.example", true), true)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsDifferentLoginDomain() {
        SoundprintPasskeys.options(challenge("other.example", false), false)
    }
}
