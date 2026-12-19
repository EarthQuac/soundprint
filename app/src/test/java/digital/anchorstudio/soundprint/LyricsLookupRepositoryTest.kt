package digital.anchorstudio.soundprint

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LyricsLookupRepositoryTest {
    @Test
    fun cleansAudioFileNamesAndOfficialAudioSuffixesBeforeSearching() {
        assertEquals("Daylight", cleanLyricsTrackText("Daylight.mp3"))
        assertEquals("Daylight", cleanLyricsTrackText("Daylight (Official Audio)"))
        assertEquals("David Kushner", cleanLyricsArtist("David Kushner (feat. Someone)"))
    }

    @Test
    fun exactTitleAndArtistOutrankLooseOrWrongArtistSuggestions() {
        val exact = LyricsLookupCandidate(
            title = "The Search",
            artist = "NF",
            album = "The Search",
            durationSeconds = 247.0,
            syncedLyrics = "[00:01.00]line",
            plainLyrics = null
        )
        val wrongArtist = exact.copy(artist = "Another Artist")
        val similarTitle = exact.copy(title = "Search", artist = "NF")
        assertTrue(
            scoreLyricsCandidate(exact, "The Search", "NF", "The Search", 247_000L) >
                scoreLyricsCandidate(wrongArtist, "The Search", "NF", "The Search", 247_000L)
        )
        assertTrue(
            scoreLyricsCandidate(exact, "The Search", "NF", "The Search", 247_000L) >
                scoreLyricsCandidate(similarTitle, "The Search", "NF", "The Search", 247_000L)
        )
    }

    @Test
    fun retryAfterWaitIsBoundedForInteractiveLookups() {
        assertEquals(1_000L, lyricsRetryDelayMillis(1L))
        assertEquals(2_000L, lyricsRetryDelayMillis(2L))
        assertEquals(null, lyricsRetryDelayMillis(3L))
        assertEquals(null, lyricsRetryDelayMillis(Long.MAX_VALUE))
        assertEquals(null, lyricsRetryDelayMillis(null))
    }

    @Test
    fun durationAndAlbumMetadataImproveCandidateRanking() {
        val exactRecording = LyricsLookupCandidate(
            title = "Daylight", artist = "David Kushner", album = "The Dichotomy",
            durationSeconds = 212.0, syncedLyrics = null, plainLyrics = "lyrics"
        )
        val wrongRecording = exactRecording.copy(album = "Other album", durationSeconds = 260.0)
        assertTrue(
            scoreLyricsCandidate(exactRecording, "Daylight", "David Kushner", "The Dichotomy", 212_000L) >
                scoreLyricsCandidate(wrongRecording, "Daylight", "David Kushner", "The Dichotomy", 212_000L)
        )
    }
    @Test
    fun matchAssessmentIsTheSingleSourceForScoreAndVisibleEvidence() {
        val candidate = LyricsLookupCandidate(
            title = "Midnight City", artist = "M83", album = "Hurry Up, We're Dreaming",
            durationSeconds = 244.0, syncedLyrics = "[00:01.00]line", plainLyrics = null
        )
        val assessment = assessLyricsCandidate(
            candidate, "Midnight City", "M83", "Hurry Up, We're Dreaming", 244_000L
        )
        assertEquals(14, assessment.score)
        assertEquals(14, assessment.maximumScore)
        assertEquals(assessment.score, scoreLyricsCandidate(candidate, "Midnight City", "M83", "Hurry Up, We're Dreaming", 244_000L))
        assertEquals(
            listOf("Exact match", "Exact match", "Match", "Within 3 seconds", "Synced lyrics attached"),
            assessment.evidence.map { it.result }
        )
    }

    @Test
    fun shortSubstringTitlesDoNotBecomeFalseSimilarMatches() {
        val candidate = LyricsLookupCandidate(
            title = "Loverboy", artist = "A-Wall", album = "",
            durationSeconds = 0.0, syncedLyrics = null, plainLyrics = null
        )
        val assessment = assessLyricsCandidate(candidate, "Love", "A-Wall")
        assertEquals(0, assessment.evidence.first { it.label == "Title" }.points)
        assertEquals("Different", assessment.evidence.first { it.label == "Title" }.result)
    }

    @Test
    fun wrongArtistIsExplicitAndCannotReceiveArtistSimilarityPoints() {
        val candidate = LyricsLookupCandidate(
            title = "The Search", artist = "Another Artist", album = "",
            durationSeconds = 0.0, syncedLyrics = null, plainLyrics = null
        )
        val assessment = assessLyricsCandidate(candidate, "The Search", "NF")
        val artistEvidence = assessment.evidence.first { it.label == "Artist" }
        assertEquals(0, artistEvidence.points)
        assertEquals("Different artist", artistEvidence.result)
    }

    @Test
    fun confidenceAccountsForCloseRunnerUpInsteadOfCallingItStrong() {
        assertEquals("Ambiguous", lyricsMatchConfidence(13, 700, true))
        assertEquals("Strong", lyricsMatchConfidence(13, 800, true))
        assertEquals("Good", lyricsMatchConfidence(9, 500, true))
        assertEquals("Uncertain", lyricsMatchConfidence(6, 800, true))
        assertEquals("Strong", lyricsMatchConfidence(13, Int.MAX_VALUE, false))
        assertEquals("Uncertain", lyricsMatchConfidence(13, 8_000, true, hasIdentityMismatch = true))
        assertEquals("Strong", lyricsMatchConfidence(6, Int.MAX_VALUE, false, maximumScore = 6))
    }

    @Test
    fun missingComparisonMetadataDoesNotPretendToBeAZeroSecondMatch() {
        val candidate = LyricsLookupCandidate(
            title = "Daylight", artist = "David Kushner", album = "",
            durationSeconds = 0.0, syncedLyrics = null, plainLyrics = null
        )
        val assessment = assessLyricsCandidate(candidate, "Daylight", "David Kushner", "The Dichotomy", 212_000L)
        assertEquals("Not supplied", assessment.evidence.first { it.label == "Album" }.result)
        assertEquals("Not supplied", assessment.evidence.first { it.label == "Duration" }.result)
        assertEquals(11, assessment.maximumScore)
        assertEquals(10, assessment.score)
    }

    @Test
    fun selectedCatalogueFallbackRejectsDifferentRecordings() {
        val selected = LyricsLookupCandidate(
            title = "Daylight", artist = "David Kushner", album = "The Dichotomy",
            durationSeconds = 212.0, syncedLyrics = null, plainLyrics = null,
            provider = "Music catalog", providerTrackId = "deezer:123"
        )
        val exact = LyricsLookupResult(
            lyrics = "lyrics", source = "LRCLIB", synced = false,
            matchedTitle = "Daylight", matchedArtist = "David Kushner",
            matchedAlbum = "The Dichotomy", durationSeconds = 216.0
        )
        assertTrue(matchesSelectedLyricsRecording(selected, exact))
        assertTrue(!matchesSelectedLyricsRecording(selected, exact.copy(matchedArtist = "Another Artist")))
        assertTrue(!matchesSelectedLyricsRecording(selected, exact.copy(matchedAlbum = "Other Album")))
        assertTrue(!matchesSelectedLyricsRecording(selected, exact.copy(durationSeconds = 240.0)))
        assertTrue(!matchesSelectedLyricsRecording(selected, exact.copy(matchedTitle = "Daylight (Live)")))
    }

    @Test
    fun liveAndRemixQualifiersRemainPartOfTheRecordingIdentity() {
        val studio = LyricsLookupCandidate(
            title = "Daylight", artist = "David Kushner", album = "The Dichotomy",
            durationSeconds = 212.0, syncedLyrics = "[00:01.00]line", plainLyrics = null
        )
        val liveAssessment = assessLyricsCandidate(studio.copy(title = "Daylight (Live)"), "Daylight", "David Kushner")
        assertTrue(liveAssessment.score < assessLyricsCandidate(studio, "Daylight", "David Kushner").score)
        assertEquals("Different version", liveAssessment.evidence.first { it.label == "Title" }.result)
        assertEquals("Uncertain", lyricsMatchConfidence(
            liveAssessment.score, Int.MAX_VALUE, false,
            hasIdentityMismatch = true, maximumScore = liveAssessment.maximumScore
        ))
        assertTrue(
            !matchesSelectedLyricsRecording(
                studio,
                LyricsLookupResult(
                    lyrics = "live lyrics", source = "LRCLIB", synced = false,
                    matchedTitle = "Daylight (Live)", matchedArtist = "David Kushner",
                    matchedAlbum = "The Dichotomy", durationSeconds = 212.0
                )
            )
        )
        assertTrue(
            matchesSelectedLyricsRecording(
                studio,
                LyricsLookupResult(
                    lyrics = "lyrics", source = "LRCLIB", synced = false,
                    matchedTitle = "Daylight (Official Audio)", matchedArtist = "David Kushner",
                    matchedAlbum = "The Dichotomy", durationSeconds = 212.0
                )
            )
        )
    }

    @Test
    fun unknownProviderArtistAndAlbumAreNotCountedAsMismatches() {
        val candidate = LyricsLookupCandidate(
            title = "Daylight", artist = "Unknown artist", album = "Unknown",
            durationSeconds = 0.0, syncedLyrics = null, plainLyrics = null
        )
        val assessment = assessLyricsCandidate(
            candidate, "Daylight", "David Kushner", "The Dichotomy", 212_000L
        )
        assertEquals("Not supplied", assessment.evidence.first { it.label == "Artist" }.result)
        assertEquals("Not supplied", assessment.evidence.first { it.label == "Album" }.result)
        assertEquals("Not supplied", assessment.evidence.first { it.label == "Duration" }.result)
        assertEquals(6, assessment.maximumScore)
        assertEquals(5, assessment.score)
    }

    @Test
    fun searchFallbackCannotTradeWrongArtistForAlbumOrDurationPoints() {
        val wrongArtist = LyricsLookupResult(
            lyrics = "lyrics", source = "LRCLIB", synced = false,
            matchedTitle = "Daylight", matchedArtist = "Another Artist",
            matchedAlbum = "The Dichotomy", durationSeconds = 212.0
        )
        assertTrue(!lyricsSearchIdentityCompatible(wrongArtist, "Daylight", "David Kushner"))
        assertTrue(lyricsSearchIdentityCompatible(wrongArtist, "Daylight", ""))
        assertTrue(!lyricsSearchIdentityCompatible(
            wrongArtist.copy(matchedTitle = "Daylight (Live)", matchedArtist = "David Kushner"),
            "Daylight", "David Kushner"
        ))
        assertTrue(lyricsSearchIdentityCompatible(
            wrongArtist.copy(matchedArtist = "David Kushner"),
            "Daylight", "David Kushner"
        ))
    }

    @Test
    fun normalizedScoreRanksCandidatesFairlyWhenProvidersOmitMetadata() {
        assertTrue(normalizedLyricsMatchScore(10, 11) > normalizedLyricsMatchScore(12, 14))
        assertTrue(normalizedLyricsMatchScore(12, 14) > normalizedLyricsMatchScore(10, 14))
    }

}
