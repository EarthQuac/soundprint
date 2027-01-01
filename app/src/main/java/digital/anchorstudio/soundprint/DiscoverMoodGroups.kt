package digital.anchorstudio.soundprint

/**
 * One user-facing Discover choice. Every mood and moment owns exactly one CLAP2 text
 * description and embedding; no hidden legacy vibe list is used for matching.
 */
internal data class DiscoverMood(
    val id: String,
    val title: String,
    val vibeIds: List<String>,
    val description: String = ""
) {
    fun score(profile: ClapMoodProfile?, correction: Set<String>?): Float? =
        vibeIds.mapNotNull { clapMoodMatchScore(profile, correction, it) }.maxOrNull()
}

/** The nine main mood choices. */
internal val discoverMainMoods = listOf(
    DiscoverMood("feel_good", "Feel good", listOf("feel_good")),
    DiscoverMood("energize", "Energize", listOf("energize")),
    DiscoverMood("romantic", "Romantic", listOf("romantic"), "Tender love songs with warm melodies and intimate vocals."),
    DiscoverMood("focus", "Focus", listOf("focus")),
    DiscoverMood("sleep", "Sleep", listOf("sleep")),
    DiscoverMood("peaceful", "Peaceful", listOf("peaceful")),
    DiscoverMood("sad_melancholy", "Sad", listOf("sad_melancholy")),
    DiscoverMood("party", "Party", listOf("party")),
    DiscoverMood("hype", "Hype", listOf("hype"))
)

/** Eight situation-based Moments, each with a distinct CLAP2 prompt. */
internal val discoverMoments = listOf(
    DiscoverMood("morning_run", "Running in the morning", listOf("morning_run"), "Music for your morning run."),
    DiscoverMood("after_work", "Unwinding after work", listOf("after_work"), "Easy sounds to switch off after work."),
    DiscoverMood("rainy_night_drive", "Driving on a rainy night", listOf("rainy_night_drive"), "Atmospheric music for a rainy drive."),
    DiscoverMood("night_walking", "Walking at night", listOf("night_walking"), "A calm soundtrack for night walks."),
    DiscoverMood("road_trip", "On the road", listOf("road_trip"), "Music for the open road."),
    DiscoverMood("work_out", "Working out", listOf("work_out"), "Music to fuel your workout."),
    DiscoverMood("studying", "Studying", listOf("studying"), "Steady sounds for focused study."),
    DiscoverMood("winding_down", "Winding down", listOf("winding_down"), "Gentle sounds to end the day.")
)

// Manual moods never establish the absence of vocals. Require a current, musical track.
internal fun clapInstrumentalScore(profile: ClapMoodProfile?): Float? =
    profile?.takeIf { it.modelVersion == CLAP_PROFILE_VERSION }
        ?.evidence?.instrumentalScore()

internal fun clapSoundsInstrumental(profile: ClapMoodProfile?): Boolean =
    clapInstrumentalScore(profile) != null

// A failed audio scan remains retryable even when the user has already classified the song.
internal fun unassignedSongIds(failed: Set<String>, corrections: Map<String, Set<String>>) =
    failed.filterNot { it in corrections }
