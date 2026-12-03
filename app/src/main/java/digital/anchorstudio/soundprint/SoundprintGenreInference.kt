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

    // These are the eight labels emitted by the CLAP2 checkpoint. Do not
    // consume retired or hypothetical mood names as if the model predicted them.
    private val moodGenres = mapOf(
        "workout" to listOf("Electronic", "Hip-Hop", "Rock", "Metal"),
        "chill" to listOf("Ambient", "R&B", "Indie", "Trip-hop"),
        "sleep" to listOf("Ambient", "Classical", "Soundtrack"),
        "instrumental" to listOf("Ambient", "Classical", "Soundtrack", "Jazz"),
        "intense" to listOf("Metal", "Hard Rock", "Electronic", "Alternative"),
        "confident" to listOf("Hip-Hop", "Rock", "R&B"),
        "focus" to listOf("Classical", "Ambient", "Soundtrack"),
        "sad" to listOf("Indie", "R&B", "Alternative", "Soul")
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
        // CLAP2 emits eight audio-mood embeddings, not genre logits.
        // Mood is evidence for genre suggestions, never a fabricated direct genre prediction.
        profile?.scores?.forEach { (mood, score) ->
            moodGenres[mood].orEmpty().forEachIndexed { index, genre ->
                val weight = score.coerceIn(0f, 1f) * (1f / (1f + index * .30f))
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
