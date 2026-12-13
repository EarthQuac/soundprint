package digital.anchorstudio.soundprint

/**
 * One Discover choice: a plain-word mood or moment that ranks songs by the best of its CLAP2
 * vibes. Scoring and the 36-vibe catalogue are unchanged; this only decides what Discover shows.
 */
internal data class DiscoverMood(
    val id: String,
    val title: String,
    val vibeIds: List<String>
) {
    fun score(profile: ClapMoodProfile?, correction: String?): Float? =
        vibeIds.mapNotNull { clapMoodMatchScore(profile, correction, it) }.maxOrNull()
}

/** The big buttons at the top of Discover. */
internal val discoverMainMoods = listOf(
    DiscoverMood("work_out", "Work out", listOf("gym_beast_mode", "pre_game_hype", "unstoppable", "heavy_and_aggressive")),
    DiscoverMood("feel_good", "Feel good", listOf("feel_good_singalong", "euphoric_rush", "cloud_nine", "golden_hour", "beach_and_poolside")),
    DiscoverMood("energize", "Energize", listOf("club_and_festival", "pre_game_hype", "boss_mode", "main_character_walk", "euphoric_rush")),
    DiscoverMood("wind_down", "Wind down", listOf("lo_fi_chill", "cozy_rainy_window", "sunday_morning_coffee", "acoustic_unplugged", "afterhours_lounge")),
    DiscoverMood("focus", "Focus", listOf("deep_focus", "code_and_grind", "ambient_drift")),
    DiscoverMood("sleep", "Sleep", listOf("sleep_and_wind_down", "ambient_drift", "classical_and_piano"))
)

/** Smaller situation chips below the big buttons. */
internal val discoverMoments = listOf(
    DiscoverMood("morning_run", "Morning Run", listOf("unstoppable", "euphoric_rush", "pre_game_hype")),
    DiscoverMood("after_work", "After Work", listOf("afterhours_lounge", "lo_fi_chill", "golden_hour")),
    DiscoverMood("rainy_night_drive", "Rainy Night Drive", listOf("rainy_night_drive")),
    DiscoverMood("night_walking", "Night Walking", listOf("midnight_city_neon", "main_character_walk", "3_am_overthinking")),
    DiscoverMood("road_trip", "Road Trip", listOf("highway_cruise", "windows_down_sunset"))
)

/** Vibes that stand in for "no vocals" when the Instrumental filter is on. */
internal val discoverInstrumentalVibeIds = listOf("pure_instrumental", "classical_and_piano")

/** True when the song's saved profile credibly matches an instrumental vibe (or was corrected to one). */
internal fun clapSoundsInstrumental(profile: ClapMoodProfile?, correction: String?): Boolean =
    discoverInstrumentalVibeIds.any { clapMoodMatchScore(profile, correction, it) != null }
