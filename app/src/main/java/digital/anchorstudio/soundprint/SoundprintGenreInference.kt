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

    // The curated CLAP2 mood and moment prompts provide evidence for genre suggestions.
    private val moodGenres = mapOf(
        "work_out" to listOf("Hip-Hop", "Rock", "Electronic", "Metal"),
        "feel_good" to listOf("Pop", "Soul", "Funk", "Disco"),
        "energize" to listOf("Dance", "Electronic", "House", "Techno"),
        "romantic" to listOf("Pop", "R&B", "Soul", "Latin", "Indie"),
        "focus" to listOf("Ambient", "Electronic", "Classical", "Hip-Hop"),
        "sleep" to listOf("Ambient", "Classical", "Soundtrack"),
        "peaceful" to listOf("Ambient", "Classical", "Folk", "Soundtrack"),
        "sad_melancholy" to listOf("Indie", "R&B", "Soul", "Blues", "Trip-hop"),
        "hype" to listOf("Hip-Hop", "Rock", "Soundtrack", "Alternative", "Hard Rock"),
        "morning_run" to listOf("Pop", "Rock", "Dance", "Electronic"),
        "after_work" to listOf("R&B", "Soul", "Indie", "Hip-Hop"),
        "rainy_night_drive" to listOf("Synth-pop", "R&B", "Ambient", "Trip-hop"),
        "night_walking" to listOf("Alternative", "R&B", "Trip-hop", "Electronic"),
        "road_trip" to listOf("Rock", "Pop", "Indie", "Electronic"),
        "studying" to listOf("Ambient", "Classical", "Electronic", "Jazz"),
        "winding_down" to listOf("R&B", "Soul", "Indie", "Folk", "Ambient")
    )

    // Read-only aliases for older generic mood labels.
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
                evidence.getOrPut(genre) { linkedSetOf() }.add("Mood analysis")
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
