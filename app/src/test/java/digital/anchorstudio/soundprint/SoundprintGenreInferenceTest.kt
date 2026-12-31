package digital.anchorstudio.soundprint

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SoundprintGenreInferenceTest {
    private fun profile(scores: Map<String, Float>) = ClapMoodProfile(
        trackId = "track",
        sourceSize = 1L,
        sourceModifiedAt = 1L,
        modelVersion = CLAP_PROFILE_VERSION,
        analyzedAt = 1L,
        scores = scores
    )

    @Test fun combinesClapMoodAndLyricThemes() {
        val suggestions = SoundprintGenreInference.suggest(
            profile(mapOf("intense" to 1f)),
            "I scream through the darkness, demons in my head, ready for war."
        )

        assertEquals("Metal", suggestions.first().genre)
        assertTrue(suggestions.first().evidence.contains("Mood analysis"))
        assertTrue(suggestions.first().evidence.contains("Lyric themes"))
    }

    @Test fun onlyCheckpointMoodLabelsContributeAudioEvidence() {
        val suggestions = SoundprintGenreInference.suggest(
            profile(mapOf("genre:Metal" to 1f, "intense" to .9f, "unrecognized" to 1f)),
            ""
        )

        assertEquals("Metal", suggestions.first().genre)
        assertTrue(suggestions.first().evidence.contains("Mood analysis"))
        assertFalse(suggestions.first().evidence.contains("Audio model"))
    }

    @Test fun instrumentalMoodMapsToInstrumentalFriendlyGenres() {
        val suggestions = SoundprintGenreInference.suggest(profile(mapOf("instrumental" to 1f)), "")

        assertEquals("Ambient", suggestions.first().genre)
        assertTrue(suggestions.any { it.genre == "Classical" })
        assertTrue(suggestions.any { it.genre == "Soundtrack" })
    }

    @Test fun everyCheckpointMoodHasGenreEvidence() {
        SoundprintMood.entries.forEach { mood ->
            val suggestions = SoundprintGenreInference.suggest(profile(mapOf(mood.id to 1f)), "")
            assertTrue("No genre mapping for ${mood.id}", suggestions.isNotEmpty())
        }
    }

    @Test fun hypeMoodSuggestsRapRockAndCinematicGenres() {
        val suggestions = SoundprintGenreInference.suggest(profile(mapOf("hype" to 1f)), "")
        assertEquals("Hip-Hop", suggestions.first().genre)
        assertTrue(suggestions.any { it.genre == "Rock" })
        assertTrue(suggestions.any { it.genre == "Soundtrack" })
    }

    @Test fun workOutAndEnergizePromptsProduceDifferentGenreEvidence() {
        val workout = SoundprintGenreInference.suggest(profile(mapOf("work_out" to 1f)), "")
        val energize = SoundprintGenreInference.suggest(profile(mapOf("energize" to 1f)), "")
        assertEquals("Hip-Hop", workout.first().genre)
        assertEquals("Dance", energize.first().genre)
    }

    @Test fun lyricsCanSuggestGenreBeforeClapProfileExists() {
        val suggestions = SoundprintGenreInference.suggest(
            null,
            "Hallelujah, Lord, your grace and faith will carry me home."
        )

        assertTrue(suggestions.any { it.genre == "Gospel" })
    }

    @Test fun weakOrUnknownMoodEvidenceDoesNotInventAGenre() {
        assertTrue(SoundprintGenreInference.suggest(profile(mapOf("workout" to .1f)), "").isEmpty())
        assertTrue(SoundprintGenreInference.suggest(profile(mapOf("unknown" to 1f)), "").isEmpty())
    }

    @Test fun noEvidenceDoesNotInventAGenre() {
        assertTrue(SoundprintGenreInference.suggest(null, "").isEmpty())
    }
}
