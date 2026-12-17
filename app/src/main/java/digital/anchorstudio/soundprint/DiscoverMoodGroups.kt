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
    fun score(profile: ClapMoodProfile?, correction: String?): Float? =
        vibeIds.mapNotNull { clapMoodMatchScore(profile, correction, it) }.maxOrNull()
}

/** The nine main mood choices. */
internal val discoverMainMoods = listOf(
    DiscoverMood("feel_good", "Feel good", listOf("feel_good")),
    DiscoverMood("energize", "Energize", listOf("energize")),
    DiscoverMood("wind_down", "Wind down", listOf("wind_down")),
    DiscoverMood("focus", "Focus", listOf("focus")),
    DiscoverMood("sleep", "Sleep", listOf("sleep")),
    DiscoverMood("peaceful", "Peaceful", listOf("peaceful")),
    DiscoverMood("sad_melancholy", "Sad", listOf("sad_melancholy")),
    DiscoverMood("party", "Party", listOf("party")),
    DiscoverMood("hype", "Hype", listOf("hype"))
)

/** Eight situation-based Moments, each with a distinct CLAP2 prompt. */
internal val discoverMoments = listOf(
    DiscoverMood("morning_run", "Running in the morning", listOf("morning_run"), "Steady beats for your morning run."),
    DiscoverMood("after_work", "Unwinding after work", listOf("after_work"), "Easy-going music to unwind after work."),
    DiscoverMood("rainy_night_drive", "Driving on a rainy night", listOf("rainy_night_drive"), "Atmospheric sounds for rainy night drives."),
    DiscoverMood("night_walking", "Walking at night", listOf("night_walking"), "A calm rhythm for late-night walks."),
    DiscoverMood("road_trip", "On the road", listOf("road_trip"), "Open-road music for the long miles ahead."),
    DiscoverMood("work_out", "Working out", listOf("work_out"), "High-energy music for every workout."),
    DiscoverMood("studying", "Studying", listOf("studying"), "Steady sounds for focus and study."),
    DiscoverMood("winding_down", "Winding down", listOf("winding_down"), "Gentle music to end your day.")
)

internal val discoverInstrumentalVibeIds = listOf("focus", "sleep")

internal fun clapInstrumentalScore(profile: ClapMoodProfile?, correction: String?): Float? =
    discoverInstrumentalVibeIds.mapNotNull { clapMoodMatchScore(profile, correction, it) }.maxOrNull()

internal fun clapSoundsInstrumental(profile: ClapMoodProfile?, correction: String?): Boolean =
    clapInstrumentalScore(profile, correction) != null
