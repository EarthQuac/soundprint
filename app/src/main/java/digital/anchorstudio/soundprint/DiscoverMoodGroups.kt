package digital.anchorstudio.soundprint

/** Discover's plain-word mood tabs. A vibe may belong to more than one group. */
internal data class DiscoverMoodGroup(
    val id: String,
    val title: String,
    val labels: Set<String>,
    val excluded: Set<String> = emptySet()
) {
    val vibes: List<SoundprintMood>
        get() = SoundprintMood.entries.filter { mood ->
            mood.id !in excluded && legacyMoodLabelsForClapVibe(mood.id).any { it in labels }
        }

    /** Best score across the group's vibes, using the shared matching contract. */
    fun score(profile: ClapMoodProfile?, correction: String?): Float? {
        if (correction != null && correction in labels) return 1f
        return vibes.mapNotNull { clapMoodMatchScore(profile, correction, it.id) }.maxOrNull()
    }
}

internal val discoverMoodGroups = listOf(
    DiscoverMoodGroup("feel_good", "Feel good", setOf("happy")),
    DiscoverMoodGroup("chill", "Chill", setOf("chill", "peaceful", "sleep", "dreamy")),
    DiscoverMoodGroup("sad", "Sad", setOf("sad", "melancholy"), setOf("nostalgic_throwback")),
    DiscoverMoodGroup("energize", "Energize", setOf("upbeat", "workout", "party", "intense", "angry", "confident"), setOf("dark_and_broody")),
    DiscoverMoodGroup("focus", "Focus", setOf("focus", "instrumental")),
    DiscoverMoodGroup("drive", "Drive", setOf("driving")),
    DiscoverMoodGroup("late_night", "Late night", setOf("late-night")),
    DiscoverMoodGroup("nostalgic", "Nostalgic", setOf("nostalgic"))
)
