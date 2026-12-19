package digital.anchorstudio.soundprint

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SoundprintLyricsParserTest {
    @Test
    fun parsesOrdinaryTimestampedLinesAndIgnoresLrcMetadata() {
        val lines = parseSoundprintLrc(
            "[ar:Artist]\r\n[ti:Song]\r\n[00:01.25]First lyric line\r\n[00:03.5]Second lyric line"
        )
        assertEquals(2, lines.size)
        assertEquals(1_250L, lines[0].timeMs)
        assertEquals("First lyric line", lines[0].text)
        assertEquals(3_500L, lines[1].timeMs)
        assertEquals("Second lyric line", lines[1].text)
    }

    @Test
    fun supportsMultipleLineTimestampsAndStableChronologicalOrder() {
        val lines = parseSoundprintLrc("[00:04.00][00:02.00]Repeated line\n[01:03.125]Later line")
        assertEquals(listOf(2_000L, 4_000L, 63_125L), lines.map { it.timeMs })
        assertEquals(listOf("Repeated line", "Repeated line", "Later line"), lines.map { it.text })
    }

    @Test
    fun appliesSignedDocumentOffsetToLineAndWordTimestamps() {
        val lines = parseSoundprintLrc("[offset:+1500]\n[00:01.00]<00:01.10>Hello <00:01.50>world")
        assertEquals(2_500L, lines.single().timeMs)
        assertEquals(listOf(2_600L, 3_000L), lines.single().words.map { it.timeMs })
        assertEquals("Hello world", lines.single().text)
    }

    @Test
    fun clampsNegativeOffsetAndAcceptsMillisecondPrecisionAndLongMinuteFields() {
        val lines = parseSoundprintLrc("[offset:-2000]\n[123:04.125]Long song\n[00:01.250]Early line")
        assertEquals(listOf(0L, 7_382_125L), lines.map { it.timeMs })
        assertEquals("Early line", lines.first().text)
    }

    @Test
    fun preservesSpacesBetweenWordTimedSegments() {
        val lines = parseSoundprintLrc("[00:10.00]<00:10.00>I love <00:10.50>it and <00:11.00>hate it")
        assertEquals("I love it and hate it", lines.single().text)
        assertEquals(listOf("I love ", "it and ", "hate it"), lines.single().words.map { it.text })
    }

    @Test
    fun lyricsImportRejectsOversizedDocuments() {
        assertEquals("lyrics", readBoundedSoundprintLyrics(java.io.StringReader("lyrics"), maxChars = 6))
        try {
            readBoundedSoundprintLyrics(java.io.StringReader("too long"), maxChars = 4)
            throw AssertionError("Expected oversized lyrics to be rejected")
        } catch (expected: IllegalArgumentException) {
            assertTrue(expected.message.orEmpty().contains("too large"))
        }
    }

    @Test
    fun ignoresInvalidSecondsAndDoesNotMistakePlainTextForSyncedLyrics() {
        assertTrue(parseSoundprintLrc("[00:75.00]Invalid timestamp").isEmpty())
        assertTrue(parseSoundprintLrc("I love it and I hate it at the same time").isEmpty())
    }

    @Test
    fun syncAnchorNormalizationRejectsBackwardsAndOutOfRangePoints() {
        val lines = parseSoundprintLrc("[00:01.00]First\n[00:03.00]Second\n[00:05.00]Third")
        val normalized = normalizeSoundprintLyricAnchors(
            listOf(
                SoundprintLyricAnchor(5_000L, 3_000L),
                SoundprintLyricAnchor(3_000L, 4_000L),
                SoundprintLyricAnchor(1_000L, 2_000L),
                SoundprintLyricAnchor(3_000L, 4_500L),
                SoundprintLyricAnchor(9_000L, 6_000L),
                SoundprintLyricAnchor(4_000L, 12_000L)
            ),
            lines,
            durationMs = 10_000L
        )
        assertEquals(
            listOf(SoundprintLyricAnchor(1_000L, 2_000L), SoundprintLyricAnchor(3_000L, 4_000L)),
            normalized
        )
    }

    @Test
    fun findsLastLineAtOrBeforePlaybackPosition() {
        val times = longArrayOf(1_000L, 3_000L, 3_000L, 8_000L)
        assertEquals(-1, soundprintLastLineAtOrBefore(times, 0L))
        assertEquals(0, soundprintLastLineAtOrBefore(times, 1_000L))
        assertEquals(0, soundprintLastLineAtOrBefore(times, 2_999L))
        assertEquals(2, soundprintLastLineAtOrBefore(times, 3_000L))
        assertEquals(3, soundprintLastLineAtOrBefore(times, 60_000L))
        assertEquals(-1, soundprintLastLineAtOrBefore(longArrayOf(), 5_000L))
    }

    @Test
    fun regroupsWordPerRowLyricsIntoPhrases() {
        val words = "Hello darkness my old friend I've come to talk with you again".split(" ")
        val lrc = words.mapIndexed { index, word ->
            val total = 1_000 + index * 300
            "[00:%02d.%02d]%s".format(total / 1_000, (total % 1_000) / 10, word)
        }.joinToString("\n")
        val lines = parseSoundprintLrc(lrc)
        assertEquals(2, lines.size)
        assertEquals("Hello darkness my old friend I've come to", lines[0].text)
        assertEquals("talk with you again", lines[1].text)
        assertEquals(1_000L, lines[0].timeMs)
    }

    @Test
    fun leavesOrdinaryLinePerLyricSourcesUntouched() {
        val lrc = (0 until 8).joinToString("\n") { "[00:%02d.00]This is ordinary lyric line %d".format(it * 4, it) }
        assertEquals(8, parseSoundprintLrc(lrc).size)
    }
}
