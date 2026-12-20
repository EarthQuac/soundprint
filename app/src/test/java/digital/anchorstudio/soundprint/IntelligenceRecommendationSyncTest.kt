package digital.anchorstudio.soundprint

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class IntelligenceRecommendationSyncTest {
    private val library = listOf(
        RecommendationLibraryTrack("a", "Night  Drive", "The Artist", 200_000L),
        RecommendationLibraryTrack("b", "Night Drive", "Other Artist", 200_000L),
        RecommendationLibraryTrack("c", "Sunrise", "The Artist", 180_000L)
    )

    @Test
    fun matchesTracksByTitleArtistAndDurationIgnoringCaseAndSpacing() {
        val references = listOf(
            CloudRecommendationTrack("night drive", "the artist", 201_000L),
            CloudRecommendationTrack("Sunrise", "The Artist", 180_000L),
            CloudRecommendationTrack("Missing", "Nobody", 1_000L)
        )
        assertEquals(listOf("a", "c"), matchRecommendationTracks(references, library))
    }

    @Test
    fun rejectsSameNamedSongWithVeryDifferentDuration() {
        val references = listOf(CloudRecommendationTrack("Sunrise", "The Artist", 300_000L))
        assertTrue(matchRecommendationTracks(references, library).isEmpty())
    }

    @Test
    fun doesNotReturnTheSameLocalTrackTwice() {
        val references = listOf(
            CloudRecommendationTrack("Sunrise", "The Artist", 180_000L),
            CloudRecommendationTrack("sunrise", "the artist", 180_500L)
        )
        assertEquals(listOf("c"), matchRecommendationTracks(references, library))
    }
}
