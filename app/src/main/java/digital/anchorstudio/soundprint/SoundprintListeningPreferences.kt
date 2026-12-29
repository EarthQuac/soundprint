package digital.anchorstudio.soundprint

import android.content.Context
import android.content.SharedPreferences

/**
 * Free, device-local controls for listening history and automatic personalization.
 * Only a saved opt-in enables recording, learning or cloud transfer.
 */
internal object SoundprintListeningPreferences {
    private const val PREFS_NAME = "soundprint_listening_preferences"

    const val KEY_HISTORY_ENABLED = "history_enabled"
    const val KEY_MUSIC_RECOMMENDATIONS_ENABLED = "music_recommendations_enabled"
    const val KEY_PLAYLIST_RECOMMENDATIONS_ENABLED = "playlist_recommendations_enabled"
    const val KEY_AUTOMATIC_PLAYLISTS_ENABLED = "automatic_playlists_enabled"
    const val KEY_BACKGROUND_ACTIVITY_ENABLED = "background_activity_enabled"
    const val KEY_ROUTINE_LEARNING_ENABLED = "routine_learning_enabled"
    const val KEY_ROUTINE_RECOMMENDATIONS_ENABLED = "routine_recommendations_enabled"
    const val KEY_ROUTINE_LEAD_TIME_MINUTES = "routine_lead_time_minutes"
    const val KEY_RECOMMENDATION_NOTIFICATIONS_ENABLED = "recommendation_notifications_enabled"
    const val KEY_REDISCOVERY_ENABLED = "rediscovery_enabled"
    const val KEY_CLOUD_SYNC_ENABLED = "cloud_sync_enabled"

    fun preferences(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private const val LISTENING_NOTICE_SEEN = "listening_options_notice_v1"

    fun shouldOfferListeningOptions(context: Context): Boolean =
        !preferences(context).getBoolean(LISTENING_NOTICE_SEEN, false) &&
            (!historyEnabled(context) || !routineLearningEnabled(context) || !cloudSyncEnabled(context))

    fun dismissListeningOptions(context: Context) {
        preferences(context).edit().putBoolean(LISTENING_NOTICE_SEEN, true).apply()
    }

    fun historyEnabled(context: Context): Boolean =
        preferences(context).getBoolean(KEY_HISTORY_ENABLED, false)

    fun musicRecommendationsEnabled(context: Context): Boolean =
        preferences(context).getBoolean(KEY_MUSIC_RECOMMENDATIONS_ENABLED, true)

    fun playlistRecommendationsEnabled(context: Context): Boolean =
        preferences(context).getBoolean(KEY_PLAYLIST_RECOMMENDATIONS_ENABLED, true)

    fun automaticPlaylistsEnabled(context: Context): Boolean =
        preferences(context).getBoolean(KEY_AUTOMATIC_PLAYLISTS_ENABLED, true)

    fun backgroundActivityEnabled(context: Context): Boolean =
        preferences(context).getBoolean(KEY_BACKGROUND_ACTIVITY_ENABLED, true)

    fun routineLearningEnabled(context: Context): Boolean =
        preferences(context).getBoolean(KEY_ROUTINE_LEARNING_ENABLED, false)

    fun canLearnRoutines(context: Context): Boolean = historyEnabled(context) && routineLearningEnabled(context)

    fun routineRecommendationsEnabled(context: Context): Boolean =
        preferences(context).getBoolean(KEY_ROUTINE_RECOMMENDATIONS_ENABLED, true)

    fun routineLeadTimeMinutes(context: Context): Int =
        preferences(context).getInt(KEY_ROUTINE_LEAD_TIME_MINUTES, 10).coerceIn(5, 30)

    fun recommendationNotificationsEnabled(context: Context): Boolean =
        preferences(context).getBoolean(KEY_RECOMMENDATION_NOTIFICATIONS_ENABLED, true)

    fun rediscoveryEnabled(context: Context): Boolean =
        preferences(context).getBoolean(KEY_REDISCOVERY_ENABLED, true)

    fun cloudSyncEnabled(context: Context): Boolean =
        preferences(context).getBoolean(KEY_CLOUD_SYNC_ENABLED, false)
}
