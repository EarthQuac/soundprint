package digital.anchorstudio.soundprint

/**
 * One user-facing Discover choice. Every mood and moment owns exactly one CLAP2 text
 * description and embedding; no hidden legacy vibe list is used for matching.
 */
internal data class DiscoverMood(
    val id: String,
    val title: String,
    val vibeIds: List<String>
) {
    fun score(profile: ClapMoodProfile?, correction: String?): Float? =
        vibeIds.mapNotNull { clapMoodMatchScore(profile, correction, it) }.maxOrNull()
}

/** The nine main mood choices. */
internal val discoverMainMoods = listOf(
    DiscoverMood("work_out", "Work out", listOf("work_out")),
    DiscoverMood("feel_good", "Feel good", listOf("feel_good")),
    DiscoverMood("energize", "Energize", listOf("energize")),
    DiscoverMood("wind_down", "Wind down", listOf("wind_down")),
    DiscoverMood("focus", "Focus", listOf("focus")),
    DiscoverMood("sleep", "Sleep", listOf("sleep")),
    DiscoverMood("peaceful", "Peaceful", listOf("peaceful")),
    DiscoverMood("sad_melancholy", "Sad / Melancholy", listOf("sad_melancholy")),
    DiscoverMood("party", "Party", listOf("party"))
)

/** The five distinct situation-based moment choices. */
internal val discoverMoments = listOf(
    DiscoverMood("morning_run", "Morning Run", listOf("morning_run")),
    DiscoverMood("after_work", "After Work", listOf("after_work")),
    DiscoverMood("rainy_night_drive", "Rainy Night Drive", listOf("rainy_night_drive")),
    DiscoverMood("night_walking", "Night Walking", listOf("night_walking")),
    DiscoverMood("road_trip", "Road Trip", listOf("road_trip"))
)

/** Instrumental-leaning matches are approximated by the low-vocal Focus and Sleep prompts. */
internal val discoverInstrumentalVibeIds = listOf("focus", "sleep")

/** True when the saved profile credibly matches an instrumental-leaning choice or was corrected to one. */
internal fun clapSoundsInstrumental(profile: ClapMoodProfile?, correction: String?): Boolean =
    discoverInstrumentalVibeIds.any { clapMoodMatchScore(profile, correction, it) != null }
