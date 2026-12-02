package digital.anchorstudio.soundprint

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale
import kotlin.math.abs

data class LyricsLookupResult(
    val lyrics: String,
    val source: String,
    val synced: Boolean,
    val matchedTitle: String,
    val matchedArtist: String,
    val matchedAlbum: String,
    val releaseYear: Int = 0,
    val durationSeconds: Double = 0.0,
    val instrumental: Boolean = false,
    val hasWordSync: Boolean = false,
    val lyricsFile: String? = null
)

data class LyricsLookupCandidate(
    val title: String,
    val artist: String,
    val album: String,
    val durationSeconds: Double,
    val syncedLyrics: String?,
    val plainLyrics: String?,
    val provider: String = "LRCLIB",
    val releaseYear: Int = 0,
    val instrumental: Boolean = false,
    val hasWordSync: Boolean = false,
    val lyricsFile: String? = null
)

/**
 * LRCLIB client. Network access stays outside Compose; callers should invoke this
 * from Dispatchers.IO. Synced LRC is preferred, with plain lyrics as a fallback.
 */
class LyricsLookupRepository(
    private val baseUrl: String = "https://lrclib.net/api"
) {
    fun search(
        title: String,
        artist: String,
        album: String = "",
        durationMs: Long = 0L
    ): LyricsLookupResult? {
        require(title.isNotBlank()) { "A song title is required to search for lyrics." }

        val params = buildList {
            add("track_name" to title)
            if (artist.isNotBlank()) add("artist_name" to artist)
            if (album.isNotBlank()) add("album_name" to album)
            if (durationMs > 0L) add("duration" to (durationMs / 1000L).toString())
        }
        val exactUrl = baseUrl.trimEnd('/') + "/get?" + params.joinToString("&") {
            encode(it.first) + "=" + encode(it.second)
        }

        // The exact endpoint is best when the local metadata is accurate.
        val exact = if (artist.isNotBlank()) {
            try {
                JSONObject(request(exactUrl)).let(::parseTrack)
                    ?.takeIf { it.lyrics.isNotBlank() || it.instrumental }
            } catch (failure: IllegalStateException) {
                // A genuine miss falls through to search; throttling and server errors do not.
                if (failure.message?.contains("No exact lyrics match") == true) null else throw failure
            }
        } else null
        if (exact != null) return exact

        // LRCLIB asks clients to serialize requests and leave a short gap between them.
        // Search endpoint provides alternatives when tags differ from LRCLIB metadata.
        Thread.sleep(250L)
        val query = encode(if (artist.isBlank()) title else "$title $artist")
        val results = requestJsonArray(baseUrl.trimEnd('/') + "/search?q=$query")
        val candidates = mutableListOf<Pair<Int, LyricsLookupResult>>()
        for (i in 0 until results.length()) {
            val item = results.optJSONObject(i) ?: continue
            val parsed = parseTrack(item) ?: continue
            if (parsed.lyrics.isBlank() && !parsed.instrumental) continue
            val score = score(item, title, artist, album, durationMs)
            candidates += score to parsed
        }
        return candidates.maxByOrNull { it.first }?.second
    }

    fun discover(query: String): List<LyricsLookupCandidate> {
        if (query.isBlank()) return emptyList()
        val variants = linkedSetOf(query.trim(), "${query.trim()} soundtrack")
        val found = linkedMapOf<String, LyricsLookupCandidate>()
        variants.forEachIndexed { index, variant ->
            if (index > 0) Thread.sleep(250L)
            runCatching {
                val results = requestJsonArray(baseUrl.trimEnd('/') + "/search?q=" + encode(variant))
                for (i in 0 until results.length()) {
                    val item = results.optJSONObject(i) ?: continue
                    val title = item.optString("trackName").trim()
                    val artist = item.optString("artistName").trim()
                    if (title.isBlank() || artist.isBlank()) continue
                    val candidate = LyricsLookupCandidate(
                        title = title,
                        artist = artist,
                        album = item.optString("albumName"),
                        durationSeconds = item.optDouble("duration", 0.0).coerceAtLeast(0.0),
                        syncedLyrics = parseLyricsFileWordSync(item.optString("lyricsfile"))
                            ?: item.optString("syncedLyrics").takeIf { it.isNotBlank() },
                        plainLyrics = item.optString("plainLyrics").takeIf { it.isNotBlank() },
                        releaseYear = 0,
                        instrumental = item.optBoolean("instrumental", false),
                        hasWordSync = item.optBoolean("hasWordSync", false),
                        lyricsFile = item.optString("lyricsfile").takeIf { it.isNotBlank() }
                    )
                    val key = normalize(title) + "|" + normalize(artist) + "|" + normalize(candidate.album)
                    found.putIfAbsent(key, candidate)
                }
            }
            runCatching {
                val body = request("https://api.lyrics.ovh/suggest/" + encode(variant))
                val data = runCatching { JSONArray(body) }.getOrNull()
                    ?: JSONObject(body).optJSONArray("data")
                    ?: JSONArray()
                for (i in 0 until data.length()) {
                    val item = data.optJSONObject(i) ?: continue
                    val title = item.optString("title").trim()
                    val artist = item.optJSONObject("artist")?.optString("name").orEmpty().trim()
                    if (title.isBlank() || artist.isBlank()) continue
                    val albumInfo = item.optJSONObject("album")
                    val album = albumInfo?.optString("title").orEmpty()
                    val candidate = LyricsLookupCandidate(
                        title = title,
                        artist = artist,
                        album = album,
                        durationSeconds = item.optDouble("duration", 0.0).coerceAtLeast(0.0),
                        syncedLyrics = null,
                        plainLyrics = null,
                        provider = "Music catalog",
                        releaseYear = extractReleaseYear(item.optString("release_date").ifBlank { item.optString("releaseDate").ifBlank { albumInfo?.optString("release_date").orEmpty() } })
                    )
                    val key = normalize(title) + "|" + normalize(artist) + "|" + normalize(album)
                    found.putIfAbsent(key, candidate)
                }
            }
        }
        return found.values.sortedWith(
            compareByDescending<LyricsLookupCandidate> { it.syncedLyrics != null }
                .thenByDescending { it.plainLyrics != null }
        ).take(10)
    }

    fun fetchWordTimedLyrics(
        title: String,
        artist: String,
        album: String = "",
        durationMs: Long = 0L
    ): String? {
        val params = buildList {
            add("s" to title)
            add("a" to artist)
            if (album.isNotBlank() && album != "Unknown") add("al" to album)
            if (durationMs > 0L) add("d" to (durationMs / 1000L).toString())
        }.joinToString("&") { encode(it.first) + "=" + encode(it.second) }

        fun providerTime(value: String): Double? {
            val clean = value.trim().removeSuffix("s")
            val parts = clean.split(":")
            val seconds = when (parts.size) {
                3 -> (parts[0].toDoubleOrNull() ?: return null) * 3600.0 +
                    (parts[1].toDoubleOrNull() ?: return null) * 60.0 + (parts[2].toDoubleOrNull() ?: return null)
                2 -> (parts[0].toDoubleOrNull() ?: return null) * 60.0 + (parts[1].toDoubleOrNull() ?: return null)
                else -> clean.toDoubleOrNull() ?: return null
            }
            return seconds.takeIf { it >= 0.0 }
        }
        fun stamp(seconds: Double): String {
            val cs = (seconds * 100.0).toLong().coerceAtLeast(0L)
            // Locale.ROOT keeps ASCII digits; the lyrics parser only understands 0-9 in LRC timestamps.
            return "[%02d:%02d.%02d]".format(Locale.ROOT, cs / 6000L, (cs % 6000L) / 100L, cs % 100L)
        }
        fun cleanText(value: String): String = value
            .replace(Regex("<[^>]+>"), "")
            .replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
            .replace("&quot;", "\"").replace("&apos;", "'")
            .replace("&#39;", "'").replace("&#x27;", "'")
            .trim()

        runCatching {
            val payload = JSONObject(request("https://api.betterlyrics.org/ttml/getLyrics?$params"))
            val ttml = payload.optString("lyrics").ifBlank { payload.optString("ttml") }
            if (ttml.isNotBlank()) {
                val paragraphRegex = Regex("""(?is)<p\b[^>]*\bbegin\s*=\s*["']([^"']+)["'][^>]*>(.*?)</p>""")
                val spanRegex = Regex("""(?is)<span\b[^>]*\bbegin\s*=\s*["']([^"']+)["'][^>]*>(.*?)</span>""")
                val rows = paragraphRegex.findAll(ttml).mapNotNull { paragraph ->
                    val lineTime = providerTime(paragraph.groupValues[1]) ?: return@mapNotNull null
                    val body = paragraph.groupValues[2]
                    val spans = spanRegex.findAll(body).toList()
                    if (spans.isEmpty()) return@mapNotNull null
                    val words = mutableListOf<Pair<Double, String>>()
                    var cursor = 0
                    spans.forEach { span ->
                        val gap = cleanText(body.substring(cursor, span.range.first))
                        if (gap.isNotEmpty() && words.isNotEmpty()) {
                            val last = words.removeAt(words.lastIndex)
                            words += last.first to (last.second + gap)
                        }
                        val wordTime = providerTime(span.groupValues[1])
                        val wordText = cleanText(span.groupValues[2])
                        if (wordTime != null && wordText.isNotEmpty()) words += wordTime to wordText
                        cursor = span.range.last + 1
                    }
                    if (words.isEmpty()) null
                    else stamp(lineTime) + words.joinToString("") { (time, word) -> stamp(time).removePrefix("[").removeSuffix("]") .let { "<$it>$word" } }
                }.toList()
                if (rows.isNotEmpty()) return rows.joinToString("\n")
            }
        }

        runCatching {
            val payload = JSONObject(request("https://api.betterlyrics.org/qq/getLyrics?$params"))
            val xml = payload.optString("lyrics")
            val content = Regex("""(?is)<Lyric_1[^>]*LyricContent=["'](.*?)["']""").find(xml)?.groupValues?.get(1)
                ?.replace("&quot;", "\"")?.replace("&amp;", "&")?.replace("&lt;", "<")?.replace("&gt;", ">")
                ?: return@runCatching null
            val rows = content.lineSequence().mapNotNull { raw ->
                val header = Regex("""^\[(\d+),(\d+)]""").find(raw) ?: return@mapNotNull null
                val lineStart = (header.groupValues[1].toLongOrNull() ?: 0L) / 1000.0
                val rest = raw.substring(header.range.last + 1)
                val wordRegex = Regex("""\((\d+),(\d+)\)""")
                val matches = wordRegex.findAll(rest).toList()
                if (matches.isEmpty()) return@mapNotNull null
                val words = matches.mapIndexedNotNull { index, match ->
                    val end = matches.getOrNull(index + 1)?.range?.first ?: rest.length
                    val text = rest.substring(match.range.last + 1, end)
                    val time = (match.groupValues[1].toLongOrNull() ?: 0L) / 1000.0
                    text.takeIf { it.isNotEmpty() }?.let { time to it }
                }
                stamp(lineStart) + words.joinToString("") { (time, word) ->
                    stamp(time).removePrefix("[").removeSuffix("]").let { "<$it>$word" }
                }
            }.toList()
            if (rows.isNotEmpty()) return rows.joinToString("\n")
        }
        return null
    }

    private fun score(
        item: JSONObject,
        title: String,
        artist: String,
        album: String,
        durationMs: Long
    ): Int {
        val foundTitle = normalize(item.optString("trackName"))
        val foundArtist = normalize(item.optString("artistName"))
        val foundAlbum = normalize(item.optString("albumName"))
        var score = 0
        if (foundTitle == normalize(title)) score += 100
        else if (foundTitle.contains(normalize(title)) || normalize(title).contains(foundTitle)) score += 45
        if (artist.isNotBlank()) {
            if (foundArtist == normalize(artist)) score += 100
            else if (foundArtist.contains(normalize(artist)) || normalize(artist).contains(foundArtist)) score += 45
        }
        if (album.isNotBlank() && foundAlbum == normalize(album)) score += 35
        val foundDuration = item.optDouble("duration", -1.0)
        if (durationMs > 0L && foundDuration >= 0.0) {
            val difference = abs(foundDuration - durationMs / 1000.0)
            score += when {
                difference <= 2.0 -> 30
                difference <= 5.0 -> 20
                difference <= 12.0 -> 8
                else -> -20
            }
        }
        if (item.optString("syncedLyrics").isNotBlank()) score += 10
        if (item.optString("plainLyrics").isNotBlank()) score += 2
        return score
    }

    private fun parseTrack(item: JSONObject): LyricsLookupResult? {
        val synced = item.optString("syncedLyrics").takeIf { it.isNotBlank() }
        val wordTimed = parseLyricsFileWordSync(item.optString("lyricsfile"))
        val plain = item.optString("plainLyrics").takeIf { it.isNotBlank() }
        val instrumental = item.optBoolean("instrumental", false)
        val text = wordTimed ?: synced ?: plain ?: ""
        if (text.isBlank() && !instrumental) return null
        val artist = item.optString("artistName").ifBlank { "Unknown artist" }
        val title = item.optString("trackName").ifBlank { "Unknown track" }
        val album = item.optString("albumName")
        return LyricsLookupResult(
            lyrics = text,
            source = "LRCLIB · $artist",
            synced = synced != null || wordTimed != null,
            matchedTitle = title,
            matchedArtist = artist,
            matchedAlbum = album,
            releaseYear = 0,
            durationSeconds = item.optDouble("duration", 0.0).coerceAtLeast(0.0),
            instrumental = instrumental,
            hasWordSync = item.optBoolean("hasWordSync", false),
            lyricsFile = item.optString("lyricsfile").takeIf { it.isNotBlank() }
        )
    }

    /**
     * LRCLIB's Lyricsfile YAML is the only LRCLIB field that carries word-level
     * timestamps. Convert its lines[].words into the inline LRC word tags already
     * understood by Soundprint's karaoke renderer.
     */
    private fun parseLyricsFileWordSync(raw: String): String? {
        if (raw.isBlank()) return null
        data class Word(val text: String, var startMs: Long? = null)
        data class Line(val text: String, var startMs: Long? = null, val words: MutableList<Word> = mutableListOf())

        fun scalar(value: String): String {
            val clean = value.trim()
            return when {
                clean.startsWith("\"") && clean.endsWith("\"") && clean.length >= 2 ->
                    clean.substring(1, clean.length - 1).replace("\\\"", "\"").replace("\\n", "\n").replace("\\\\", "\\")
                clean.startsWith("'") && clean.endsWith("'") && clean.length >= 2 ->
                    clean.substring(1, clean.length - 1).replace("''", "'")
                else -> clean.substringBefore(" #").trim()
            }
        }
        fun timestamp(ms: Long): String {
            val centiseconds = ms.coerceAtLeast(0L) / 10L
            return "[%02d:%02d.%02d]".format(Locale.ROOT, centiseconds / 6000L, (centiseconds % 6000L) / 100L, centiseconds % 100L)
        }

        val lines = mutableListOf<Line>()
        var currentLine: Line? = null
        var currentWord: Word? = null
        var insideLines = false
        var insideWords = false
        raw.lineSequence().forEach { source ->
            val indent = source.takeWhile { it == ' ' }.length
            val value = source.trim()
            when {
                indent == 0 && value == "lines:" -> { insideLines = true; insideWords = false }
                indent == 0 && value.startsWith("plain:") -> { insideLines = false; insideWords = false }
                insideLines && indent == 2 && value.startsWith("- text:") -> {
                    currentLine = Line(scalar(value.substringAfter("text:"))).also(lines::add)
                    currentWord = null
                    insideWords = false
                }
                insideLines && indent == 4 && value == "words:" -> { insideWords = true; currentWord = null }
                insideLines && indent == 4 && value.startsWith("start_ms:") && !insideWords -> {
                    currentLine?.startMs = value.substringAfter("start_ms:").trim().toLongOrNull()
                }
                insideLines && indent == 6 && value.startsWith("- text:") && insideWords -> {
                    currentWord = Word(scalar(value.substringAfter("text:"))).also { currentLine?.words?.add(it) }
                }
                insideLines && indent == 8 && value.startsWith("start_ms:") && insideWords -> {
                    currentWord?.startMs = value.substringAfter("start_ms:").trim().toLongOrNull()
                }
                insideLines && indent <= 2 && value.startsWith("- ") -> insideWords = false
            }
        }

        val timedLines = lines.mapNotNull { line ->
            val timedWords = line.words.filter { it.text.isNotEmpty() && it.startMs != null }
            val lineStart = line.startMs ?: timedWords.firstOrNull()?.startMs ?: return@mapNotNull null
            if (timedWords.isEmpty()) {
                timestamp(lineStart) + line.text
            } else {
                timestamp(lineStart) + timedWords.joinToString("") { word ->
                    val time = timestamp(word.startMs ?: lineStart).removePrefix("[").removeSuffix("]")
                    "<" + time + ">" + word.text
                }
            }
        }
        return timedLines.takeIf { it.isNotEmpty() }?.joinToString("\n")
    }

    private fun requestJsonArray(url: String): JSONArray {
        val body = request(url)
        return JSONArray(body)
    }

    private fun request(url: String, retryCount: Int = 0): String {
        val connection = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 10_000
            readTimeout = 12_000
            requestMethod = "GET"
            setRequestProperty("Accept", "application/json")
            setRequestProperty("User-Agent", "Soundprint Android Music Player/1.0 (https://github.com/EarthQuac/soundprint)")
        }
        try {
            val status = connection.responseCode
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            val body = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (status !in 200..299) {
                if ((status == 429 || status == 503) && retryCount == 0) {
                    val retryAfterSeconds = connection.getHeaderField("Retry-After")?.trim()?.toLongOrNull()
                    if (retryAfterSeconds != null && retryAfterSeconds > 0L) {
                        connection.disconnect()
                        Thread.sleep(retryAfterSeconds * 1_000L)
                        return request(url, retryCount + 1)
                    }
                }
                throw IllegalStateException(
                    when (status) {
                        404 -> "No exact lyrics match was found."
                        429 -> "LRCLIB rate limit reached. Wait before trying again."
                        503 -> "LRCLIB is temporarily overloaded. Try again shortly."
                        in 500..599 -> "LRCLIB is temporarily unavailable. Try again later."
                        else -> "Lyrics lookup failed (HTTP $status)."
                    }
                )
            }
            return body
        } finally {
            connection.disconnect()
        }
    }

    private fun extractReleaseYear(value: String): Int = Regex("""(19|20)\d{2}""").find(value)?.value?.toIntOrNull() ?: 0

    private fun normalize(value: String): String = value
        .lowercase(Locale.ROOT)
        .replace(Regex("\\([^)]*\\)|\\[[^]]*\\]"), " ")
        .replace(Regex("[^\\p{L}\\p{N}]+"), " ")
        .trim()
        .replace(Regex("\\s+"), " ")

    private fun encode(value: String): String = URLEncoder.encode(value, "UTF-8")
}
