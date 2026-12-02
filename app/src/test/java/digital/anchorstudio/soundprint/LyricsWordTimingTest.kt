package digital.anchorstudio.soundprint

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

class LyricsWordTimingTest {
    @Test
    fun parsesBetterLyricsTtmlAndPreservesSpacesBetweenTimedWords() {
        val ttml = """
            <tt xmlns="http://www.w3.org/ns/ttml"><body><div>
              <p begin="00:00:01.000"><span begin="00:00:01.100">I love </span>
              <span begin="00:00:01.500">it &amp; hate it</span></p>
            </div></body></tt>
        """.trimIndent()

        val lrc = parseBetterLyricsTtml(ttml)
        assertNotNull(lrc)
        val parsed = parseSoundprintLrc(lrc!!)
        assertEquals(1_000L, parsed.single().timeMs)
        assertEquals("I love it & hate it", parsed.single().text)
        assertEquals(listOf("I love ", "it & hate it"), parsed.single().words.map { it.text })
    }

    @Test
    fun malformedOrUntimedTtmlDoesNotProduceKaraokeLyrics() {
        assertEquals(null, parseBetterLyricsTtml("<not-xml"))
        assertEquals(null, parseBetterLyricsTtml("<tt><body><p>Plain text only</p></body></tt>"))
    }

    @Test
    fun parsesQrcWordTimingAsEnhancedLrc() {
        val qrc = """<QrcInfos><Lyric_1 LyricContent="[1000,2000](1000,500)I love (1500,500)it"/></QrcInfos>"""
        val lrc = parseBetterLyricsQrc(qrc)
        assertNotNull(lrc)
        val parsed = parseSoundprintLrc(lrc!!)
        assertEquals(1_000L, parsed.single().timeMs)
        assertEquals("I love it", parsed.single().text)
        assertEquals(listOf(1_000L, 1_500L), parsed.single().words.map { it.timeMs })
    }
}
