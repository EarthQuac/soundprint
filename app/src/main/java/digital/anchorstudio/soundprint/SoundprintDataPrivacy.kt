package digital.anchorstudio.soundprint

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

internal enum class PrivacyCategory(val key: String, val label: String, val detail: String, val deviceOnly: Boolean = false) {
    HISTORY("history", "Listening history", "This account’s plays, skips and listening time"),
    ROUTINES("routines", "Learned routines", "Listening patterns and routine suggestions"),
    PROFILE("profile", "SoundPrint profile", "Reset username, display name and profile photo"),
    OFFLINE("offline", "Signed-out history", "Plays recorded without an account", true),
    ANALYSIS("analysis", "Mood analysis", "Scan results and embeddings. Pauses scanning.", true),
    CORRECTIONS("corrections", "Mood corrections", "Manual mood choices. Pauses scanning.", true),
    PLAYLISTS("playlists", "Playlists", "Saved lists and their song order", true),
    SMART("smart", "Smart playlists", "Your custom rules, excluding presets", true),
    FAVORITES("favorites", "Favourites", "Remove hearts from songs", true)
}

internal class DataRequestError(val feedback: String) : Exception(feedback)

internal object SoundprintDataPrivacy {
    private class NotProvisioned : Exception()
    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences("soundprint_account_security", Context.MODE_PRIVATE)

    fun boundary(context: Context, owner: String, kind: String): Long =
        prefs(context).getLong("erased_${kind}_$owner", 0L)

    suspend fun request(owner: String, action: String, categories: Set<PrivacyCategory> = emptySet(),
                        code: String = "", proof: String = "", phrase: String = ""): JSONObject {
        require(owner.isNotBlank() && (action == "status" || categories.isNotEmpty()))
        val keys = categories.map { it.key }.sorted()
        val payload = JSONObject().put("action", action).put("categories", JSONArray(keys))
        when (action) {
            "verify" -> payload.put("token", code)
            "erase" -> payload.put("proof", proof).put("confirmation", phrase)
            "status" -> Unit
            else -> error("Invalid request")
        }
        val (status, body) = SoundprintSupabase.postFunction("manage-data", payload.toString(), owner)
        if (action == "status" && status == 404 && JSONObject(body).optString("code") == "NOT_FOUND") {
            throw NotProvisioned()
        }
        if (status != 200) throw DataRequestError(when (status) {
            400 -> if (action == "verify") "Invalid or expired code." else "Check your selection."
            401 -> "Verification expired. Start again."
            429 -> "Please wait before trying again."
            else -> "Couldn’t confirm the request. Check your data."
        })
        val result = JSONObject(body)
        check(result.opt("success") == true && SoundprintProAccess.currentUserId() == owner)
        if (action == "verify") {
            check(result.getString("proof").isNotBlank() && result.getInt("expires_in_seconds") == 300)
        } else {
            check(result.getString("owner") == owner)
            val confirmed = result.getJSONArray("categories")
            check((0 until confirmed.length()).map { confirmed.getString(it) } == keys)
        }
        return result
    }

    // Both sync workers consult the server before reading outbound queues.
    suspend fun reconcile(context: Context, owner: String, response: JSONObject? = null) {
        val result = response ?: try {
            request(owner, "status")
        } catch (missing: NotProvisioned) {
            // A pre-rollout installation has no erasure service. Once seen, always require it.
            if (prefs(context).getBoolean("erasure_service_seen", false)) throw missing
            return
        }
        withContext(Dispatchers.IO) {
            synchronized(SoundprintTimeAwareIntelligence.deliveryLock) {
                check(owner == SoundprintProAccess.currentUserId() && owner == ListeningStatsSync.activeAccountId(context))
                check(result.getString("owner") == owner)
                val store = prefs(context)
                val edit = store.edit().putBoolean("erasure_service_seen", true)
                for (kind in listOf("history", "routines", "profile")) {
                    val stamp = result.getLong(kind)
                    val previous = boundary(context, owner, kind)
                    check(stamp >= previous)
                    if (stamp == previous) continue
                    when (kind) {
                        "history" -> {
                            ListeningStatsSync.undoReset(context, owner)
                            MusicLibraryManager.getInstance(context).eraseHistoryThrough(owner, stamp)
                        }
                        "routines" -> {
                            SoundprintRoutineStore.clearAll(context)
                            SoundprintTimeAwareIntelligence.clearPersonalRoutineRecommendations(context)
                            RoutineIntelligenceSync.markCloudEmpty(context, owner, RoutineIntelligenceSync.pendingReset(context, owner))
                        }
                        "profile" -> {
                            if (store.getLong("pending_username_at_$owner", 0L) <= stamp) {
                                edit.remove("pending_username_$owner").remove("pending_username_at_$owner")
                            }
                            edit.putBoolean("profile_reset_$owner", true)
                        }
                    }
                    edit.putLong("erased_${kind}_$owner", stamp)
                }
                check(edit.commit())
            }
        }
    }
}
