package digital.anchorstudio.soundprint

/**
 * Combines CLAP2 mood evidence with lyric-theme evidence. This is a
 * lightweight, explainable genre recommender; it never writes tags by itself.
 */
data class SoundprintGenreSuggestion(
    val genre: String,
    val score: Float,
    val evidence: String
)

object SoundprintGenreInference {
    val genres = listOf(
        "Alternative", "Ambient", "Blues", "Classical", "Country", "Dance",
        "Classic Rock", "Dream Pop", "Electronic", "Folk", "Funk", "Gospel", "Hard Rock", "Hip-Hop",
        "House", "Indie", "Jazz", "Metal", "Pop", "Punk", "R&B",
        "Reggae", "Rock", "Shoegaze", "Soul", "Soundtrack", "Synth-pop", "Techno",
        "Trip-hop"
    )
    // Keep the model's indexed vocabulary above stable; this shorter list is for manual tag editing.
    val commonGenres = listOf(
        "Pop", "Rock", "Hip-Hop", "R&B", "Rap", "Electronic", "Dance", "House",
        "Techno", "Country", "Jazz", "Blues", "Classical", "Reggae", "Latin",
        "Afrobeats", "Gospel", "Folk", "Indie", "Alternative", "Metal", "Punk",
        "Soul", "Funk", "Disco", "Soundtrack"
    )

    // CLAP2's 36 scene-vibe labels provide evidence for genre suggestions, not genre logits.
    private val moodGenres = mapOf(
        "rainy_night_drive" to listOf("Synth-pop", "R&B", "Ambient", "Trip-hop"),
        "3_am_overthinking" to listOf("Indie", "R&B", "Dream Pop", "Trip-hop"),
        "midnight_city_neon" to listOf("Electronic", "House", "Synth-pop", "Techno"),
        "afterhours_lounge" to listOf("Jazz", "House", "Funk", "Electronic"),
        "highway_cruise" to listOf("Rock", "Pop", "Indie", "Electronic"),
        "windows_down_sunset" to listOf("Pop", "Hip-Hop", "Indie", "Soul"),
        "main_character_walk" to listOf("Pop", "Hip-Hop", "Indie", "Rock"),
        "villain_arc" to listOf("Metal", "Electronic", "Soundtrack", "Alternative"),
        "gym_beast_mode" to listOf("Hip-Hop", "Rock", "Electronic", "Metal"),
        "pre_game_hype" to listOf("Dance", "Hip-Hop", "Electronic", "Pop"),
        "unstoppable" to listOf("Rock", "Hip-Hop", "Soundtrack", "Pop"),
        "boss_mode" to listOf("Hip-Hop", "R&B", "Electronic", "Soul"),
        "sunday_morning_coffee" to listOf("Folk", "Soul", "Indie", "Jazz"),
        "golden_hour" to listOf("Dream Pop", "Indie", "Electronic", "Pop"),
        "cloud_nine" to listOf("Dream Pop", "Ambient", "Electronic", "Shoegaze"),
        "lo_fi_chill" to listOf("Hip-Hop", "Trip-hop", "Jazz", "Electronic"),
        "cozy_rainy_window" to listOf("Classical", "Indie", "Ambient", "Folk"),
        "beach_and_poolside" to listOf("Reggae", "Dance", "House", "Electronic"),
        "deep_focus" to listOf("Ambient", "Electronic", "Classical", "Soundtrack"),
        "code_and_grind" to listOf("Synth-pop", "Techno", "Electronic", "Trip-hop"),
        "pure_instrumental" to listOf("Classical", "Folk", "Jazz", "Soundtrack"),
        "classical_and_piano" to listOf("Classical", "Soundtrack", "Jazz"),
        "ambient_drift" to listOf("Ambient", "Soundtrack", "Electronic", "Shoegaze"),
        "sleep_and_wind_down" to listOf("Ambient", "Classical", "Soundtrack"),
        "heartbreak_ballad" to listOf("R&B", "Soul", "Pop", "Indie"),
        "nostalgic_throwback" to listOf("Pop", "Rock", "R&B", "Soul"),
        "sad_and_rainy" to listOf("Indie", "R&B", "Soul", "Alternative"),
        "euphoric_rush" to listOf("Dance", "Electronic", "Pop", "House"),
        "bittersweet" to listOf("Indie", "Pop", "Alternative", "Dream Pop"),
        "dark_and_broody" to listOf("Alternative", "Punk", "R&B", "Trip-hop"),
        "late_night_randb" to listOf("R&B", "Soul", "Jazz", "Funk"),
        "afro_and_amapiano_groove" to listOf("Dance", "House", "Electronic", "Funk"),
        "club_and_festival" to listOf("Dance", "House", "Techno", "Electronic"),
        "feel_good_singalong" to listOf("Pop", "Rock", "Dance", "Soul"),
        "acoustic_unplugged" to listOf("Folk", "Indie", "Country", "Soul"),
        "heavy_and_aggressive" to listOf("Metal", "Hard Rock", "Electronic", "Alternative")
    )

    // Read-only aliases for profiles created before the 36-vibe migration.
    private val legacyMoodGenres = mapOf(
        "intense" to listOf("Metal", "Hard Rock", "Electronic"),
        "workout" to listOf("Metal", "Hip-Hop", "Rock"),
        "instrumental" to listOf("Ambient", "Classical", "Soundtrack"),
        "chill" to listOf("Ambient", "Dream Pop", "Indie"),
        "party" to listOf("Dance", "Pop", "Electronic"),
        "sleep" to listOf("Ambient", "Classical", "Soundtrack"),
        "focus" to listOf("Ambient", "Electronic", "Classical"),
        "sad" to listOf("Indie", "R&B", "Soul"),
        "confident" to listOf("Hip-Hop", "Pop", "Rock")
    )

    private val lyricSignals = listOf(
        "Metal" to listOf("scream", "rage", "chaos", "blood", "fight", "demons", "darkness", "war", "break the chains"),
        "Hip-Hop" to listOf("bars", "flow", "rhymes", "crew", "streets", "hustle", "mic", "beats", "money", "crown"),
        "R&B" to listOf("baby", "touch", "tonight", "desire", "slow dance", "body", "love me", "heart"),
        "Country" to listOf("truck", "whiskey", "small town", "dirt road", "mama", "county", "boots", "blue jeans"),
        "Rock" to listOf("guitar", "fire", "run away", "break free", "scream", "rebel", "highway", "alive"),
        "Pop" to listOf("dance", "tonight", "forever", "party", "lights", "summer", "beautiful", "tonight"),
        "Gospel" to listOf("hallelujah", "jesus", "lord", "heaven", "prayer", "faith", "grace", "amen"),
        "Reggae" to listOf("irie", "rasta", "babylon", "one love", "jah", "island", "freedom"),
        "Jazz" to listOf("midnight", "blue", "smoke", "moonlight", "satin", "swing", "improvisation"),
        "Folk" to listOf("river", "mountain", "home", "old man", "mother", "story", "harvest", "wander"),
        "Soul" to listOf("heartache", "soul", "love", "lonely", "tears", "hold me", "miss you"),
        "Punk" to listOf("system", "revolt", "authority", "anarchy", "riot", "no future", "fight back"),
        "Dance" to listOf("move your body", "dance floor", "hands up", "tonight", "beat", "party"),
        "Ambient" to listOf("silence", "breathe", "floating", "weightless", "stillness", "stars")
    )

    fun suggest(profile: ClapMoodProfile?, lyrics: String): List<SoundprintGenreSuggestion> {
        val scores = linkedMapOf<String, Float>()
        val evidence = linkedMapOf<String, MutableSet<String>>()
        // CLAP2 emits ranked scene-vibe similarities, not genre logits.
        // Mood is evidence for genre suggestions, never a fabricated direct genre prediction.
        profile?.scores?.forEach { (mood, score) ->
            (moodGenres[mood] ?: legacyMoodGenres[mood]).orEmpty().forEachIndexed { index, genre ->
                val cosineSimilarity = ((score * 2f) - 1f).coerceIn(0f, 1f)
                val weight = cosineSimilarity * (1f / (1f + index * .30f))
                scores[genre] = (scores[genre] ?: 0f) + weight * .30f
                evidence.getOrPut(genre) { linkedSetOf() }.add("CLAP2 mood")
            }
        }
        val normalizedLyrics = lyrics.lowercase()
        if (normalizedLyrics.isNotBlank()) {
            lyricSignals.forEach { (genre, terms) ->
                val hits = terms.count { term ->
                    Regex("(?<![\\p{L}\\p{N}])" + Regex.escape(term) + "(?![\\p{L}\\p{N}])")
                        .containsMatchIn(normalizedLyrics)
                }
                if (hits > 0) {
                    scores[genre] = (scores[genre] ?: 0f) + (hits.coerceAtMost(4) * .16f)
                    evidence.getOrPut(genre) { linkedSetOf() }.add("Lyric themes")
                }
            }
        }
        return scores.entries
            .filter { it.value >= .17f }
            .sortedByDescending { it.value }
            .distinctBy { it.key.lowercase() }
            .take(5)
            .map { (genre, score) ->
                SoundprintGenreSuggestion(genre, score, evidence[genre].orEmpty().joinToString(" + "))
            }
    }
}
