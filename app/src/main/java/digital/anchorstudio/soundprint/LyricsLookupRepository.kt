package digital.anchorstudio.soundprint

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale
import kotlin.math.abs

private val lyricsQualityTagRegex = Regex(
    """\s*(?:\((?:official\s+(?:music\s+)?video|official\s+audio|lyrics?|audio|hd|4k|1080p|720p|\d{3,4}p|\d{2,3}\s*k(?:bps)?|\d{3,4}\s*kbps)[^)]*\)|\[(?:official\s+(?:music\s+)?video|official\s+audio|lyrics?|audio|hd|4k|1080p|720p|\d{3,4}p|\d{2,3}\s*k(?:bps)?|\d{3,4}\s*kbps)[^\]]*\])""",
    RegexOption.IGNORE_CASE
)
private val lyricsFeatureTagRegex = Regex(
    """\s*(?:\((?:feat(?:uring)?\.?|ft\.?|with)\s+[^)]*\)|\[(?:feat(?:uring)?\.?|ft\.?|with)\s+[^\]]*\])""",
    RegexOption.IGNORE_CASE
)

internal fun cleanLyricsTrackText(value: String): String = value.trim()
    .replace(Regex("""\.(mp3|m4a|aac|flac|wav|ogg|opus|wma|aiff?)$""", RegexOption.IGNORE_CASE), "")
    .replace(lyricsQualityTagRegex, " ")
    .replace(Regex("""\s+"""), " ")
    .trim()

internal fun cleanLyricsArtist(value: String): String = cleanLyricsTrackText(value)
    .replace(Regex("""\s*\((?:feat(?:uring)?\.?|ft\.?|with)\s+[^)]+\)\s*$""", RegexOption.IGNORE_CASE), "")
    .trim()

internal val timedLyricRow = Regex("""\[(\d{1,3}):([0-5]\d)(?:[.:](\d{1,3}))?]""")

data class LyricsMatchEvidence(val label: String, val result: String, val points: Int)
internal data class LyricsMatchAssessment(val score: Int, val maximumScore: Int, val evidence: List<LyricsMatchEvidence>)
private fun normalizeLyricsMatchText(value: String): String = cleanLyricsTrackText(value)
    .lowercase(Locale.ROOT)
    .replace(Regex("""[^\p{L}\p{N}]+"""), " ")
    .trim().replace(Regex("""\s+"""), " ")
private val lyricsRecordingQualifierRegex = Regex(
    """(?:\(|\[)\s*(live|remix(?:ed)?|acoustic|instrumental|karaoke|demo|remaster(?:ed)?|radio edit|extended|alternate version|sped up|slowed)\s*(?:\)|\])$|\s[-–—]\s*(live|remix(?:ed)?|acoustic|instrumental|karaoke|demo|remaster(?:ed)?|radio edit|extended|alternate version|sped up|slowed)\s*$""",
    RegexOption.IGNORE_CASE
)
private fun lyricsRecordingQualifiers(value: String): Set<String> =
    lyricsRecordingQualifierRegex.findAll(value).mapNotNull {
        (it.groupValues[1].ifBlank { it.groupValues[2] }).lowercase(Locale.ROOT).takeIf { tag -> tag.isNotBlank() }
    }.toSet()

private fun lyricsTokenSimilarity(left: String, right: String): Double {
    val a = left.split(" ").filter { it.isNotBlank() }.toSet()
    val b = right.split(" ").filter { it.isNotBlank() }.toSet()
    if (a.isEmpty() || b.isEmpty()) return 0.0
    return a.intersect(b).size.toDouble() / a.union(b).size.toDouble()
}
internal fun assessLyricsCandidate(candidate: LyricsLookupCandidate, title: String, artist: String, album: String = "", durationMs: Long = 0L): LyricsMatchAssessment {
    val ft = normalizeLyricsMatchText(candidate.title); val wt = normalizeLyricsMatchText(title)
    val fa = normalizeLyricsMatchText(candidate.artist); val wa = normalizeLyricsMatchText(artist)
    val fb = normalizeLyricsMatchText(candidate.album); val wb = normalizeLyricsMatchText(album)
    val candidateArtistKnown = fa.isNotBlank() && fa != "unknown artist"
    val candidateAlbumKnown = fb.isNotBlank() && fb != "unknown"
    val evidence = mutableListOf<LyricsMatchEvidence>(); var score = 0
    if (wt.isNotBlank()) {
        val qualifierMismatch = lyricsRecordingQualifiers(candidate.title) != lyricsRecordingQualifiers(title)
        val p = when {
            ft == wt -> 5
            qualifierMismatch -> 0
            ft.isNotBlank() && lyricsTokenSimilarity(ft, wt) >= .60 -> 3
            else -> 0
        }
        score += p
        evidence += LyricsMatchEvidence("Title", when {
            p == 5 -> "Exact match"
            p == 3 -> "Similar wording"
            qualifierMismatch -> "Different version"
            ft.isBlank() -> "Missing"
            else -> "Different"
        }, p)
    }
    if (wa.isNotBlank() && wa != "unknown artist") {
        val p = when {
            !candidateArtistKnown -> 0
            fa == wa -> 5
            lyricsTokenSimilarity(fa, wa) >= .60 -> 3
            else -> 0
        }
        score += p
        evidence += LyricsMatchEvidence("Artist", when (p) {
            5 -> "Exact match"
            3 -> "Similar"
            else -> if (!candidateArtistKnown) "Not supplied" else "Different artist"
        }, p)
    }
    if (wb.isNotBlank()) {
        val p = if (candidateAlbumKnown && fb == wb) 1 else 0
        score += p
        evidence += LyricsMatchEvidence("Album", if (p > 0) "Match" else if (!candidateAlbumKnown) "Not supplied" else "Different", p)
    }
    if (durationMs > 0L) {
        if (candidate.durationSeconds > 0.0) {
            val delta = abs(candidate.durationSeconds - durationMs / 1000.0)
            val p = when { delta <= 3.0 -> 2; delta <= 8.0 -> 1; else -> 0 }
            score += p
            evidence += LyricsMatchEvidence("Duration", when {
                delta <= 3.0 -> "Within 3 seconds"
                delta <= 8.0 -> "Within 8 seconds"
                else -> "More than 8 seconds apart"
            }, p)
        } else {
            evidence += LyricsMatchEvidence("Duration", "Not supplied", 0)
        }
    }
    val hasLyrics = !candidate.syncedLyrics.isNullOrBlank() || !candidate.plainLyrics.isNullOrBlank() || candidate.instrumental
    val lp = if (hasLyrics) 1 else 0; score += lp
    val availability = when {
        candidate.instrumental -> "Instrumental record"
        candidate.syncedLyrics?.let { timedLyricRow.containsMatchIn(it) } == true -> "Synced lyrics attached"
        !candidate.plainLyrics.isNullOrBlank() -> "Plain lyrics attached"
        else -> "Synced lyrics unconfirmed"
    }
    evidence += LyricsMatchEvidence("Lyrics", availability, lp)
    // The denominator only includes comparisons the provider actually supplied.
    // Missing catalogue metadata is neutral: it must not silently lower confidence.
    val maximum = (if (wt.isNotBlank() && ft.isNotBlank()) 5 else 0) +
        (if (wa.isNotBlank() && wa != "unknown artist" && candidateArtistKnown) 5 else 0) +
        (if (wb.isNotBlank() && candidateAlbumKnown) 1 else 0) +
        (if (durationMs > 0L && candidate.durationSeconds > 0.0) 2 else 0) + 1
    return LyricsMatchAssessment(score, maximum, evidence)
}
internal fun scoreLyricsCandidate(candidate: LyricsLookupCandidate, title: String, artist: String, album: String = "", durationMs: Long = 0L): Int =
    assessLyricsCandidate(candidate, title, artist, album, durationMs).score
private fun normalizeSelectedRecordingIdentity(value: String): String =
    cleanLyricsTrackText(value).lowercase(Locale.ROOT)
        .replace(Regex("""[^\p{L}\p{N}]+"""), " ")
        .trim().replace(Regex("""\s+"""), " ")

internal fun lyricsSearchIdentityCompatible(result: LyricsLookupResult, title: String, artist: String): Boolean {
    val assessment = assessLyricsCandidate(
        LyricsLookupCandidate(
            title = result.matchedTitle,
            artist = result.matchedArtist,
            album = result.matchedAlbum,
            durationSeconds = result.durationSeconds,
            syncedLyrics = result.lyrics.takeIf { result.synced },
            plainLyrics = result.lyrics.takeIf { !result.synced && it.isNotBlank() },
            instrumental = result.instrumental
        ),
        title,
        artist
    )
    val titleEvidence = assessment.evidence.firstOrNull { it.label == "Title" }
    val artistEvidence = assessment.evidence.firstOrNull { it.label == "Artist" }
    return (titleEvidence?.points ?: 0) >= 3 &&
        (artist.isBlank() || (artistEvidence?.points ?: 0) >= 3)
}

internal fun matchesSelectedLyricsRecording(candidate: LyricsLookupCandidate, result: LyricsLookupResult): Boolean {
    // Preserve meaningful recording qualifiers such as Live, Remix, Acoustic and Remastered.
    // Identity requires full normalized equality, not the looser token-overlap ranking score.
    if (normalizeSelectedRecordingIdentity(result.matchedTitle) != normalizeSelectedRecordingIdentity(candidate.title)) return false
    if (normalizeSelectedRecordingIdentity(result.matchedArtist) != normalizeSelectedRecordingIdentity(candidate.artist)) return false
    if (candidate.album.isNotBlank() && result.matchedAlbum.isNotBlank() &&
        normalizeSelectedRecordingIdentity(result.matchedAlbum) != normalizeSelectedRecordingIdentity(candidate.album)) return false
    if (candidate.durationSeconds > 0.0 && result.durationSeconds > 0.0 &&
        abs(candidate.durationSeconds - result.durationSeconds) > 8.0) return false
    return true
}

internal fun normalizedLyricsMatchScore(score: Int, maximumScore: Int): Double =
    if (maximumScore > 0) score.toDouble() / maximumScore.toDouble() else 0.0

internal fun lyricsMatchConfidence(
    score: Int,
    margin: Int,
    hasRunnerUp: Boolean,
    hasIdentityMismatch: Boolean = false,
    maximumScore: Int = 14
): String {
    // margin is the difference between normalized scores scaled to 10,000.
    val ratio = normalizedLyricsMatchScore(score, maximumScore)
    return when {
        hasIdentityMismatch -> "Uncertain"
        hasRunnerUp && margin < 400 -> "Ambiguous"
        ratio >= 0.85 && (!hasRunnerUp || margin >= 750) -> "Strong"
        ratio >= 0.60 && (!hasRunnerUp || margin >= 400) -> "Good"
        else -> "Uncertain"
    }
}

internal data class LyricsWordTimedResult(val lyrics: String, val source: String)

/** Retry only when the provider's requested wait is short enough for an interactive lookup. */
internal fun lyricsRetryDelayMillis(retryAfterSeconds: Long?): Long? =
    retryAfterSeconds?.takeIf { it in 1L..2L }?.times(1_000L)

private inline fun <T> lyricsProviderAttempt(block: () -> T): T? = try {
    block()
} catch (interrupted: InterruptedException) {
    Thread.currentThread().interrupt()
    throw interrupted
} catch (_: Exception) {
    null
}

private const val MAX_LYRICS_RESPONSE_CHARS = 1_000_000

private fun readBoundedLyricsResponse(stream: java.io.InputStream?): String {
    if (stream == null) return ""
    return stream.bufferedReader().use { reader ->
        val result = StringBuilder()
        val buffer = CharArray(8_192)
        while (true) {
            val count = reader.read(buffer)
            if (count < 0) break
            if (result.length + count > MAX_LYRICS_RESPONSE_CHARS) {
                throw IllegalStateException("The lyrics provider returned an unusually large response.")
            }
            result.append(buffer, 0, count)
        }
        result.toString()
    }
}

private fun parseSoundprintProviderTime(value: String): Double? {
    val clean = value.trim().removeSuffix("s")
    val parts = clean.split(":")
    val seconds = when (parts.size) {
        3 -> (parts[0].toDoubleOrNull() ?: return null) * 3600.0 +
            (parts[1].toDoubleOrNull() ?: return null) * 60.0 +
            (parts[2].toDoubleOrNull() ?: return null)
        2 -> (parts[0].toDoubleOrNull() ?: return null) * 60.0 +
            (parts[1].toDoubleOrNull() ?: return null)
        else -> clean.toDoubleOrNull() ?: return null
    }
    return seconds.takeIf { it >= 0.0 }
}

private fun parseSecureLyricsXml(value: String): org.w3c.dom.Document? = runCatching {
    val factory = javax.xml.parsers.DocumentBuilderFactory.newInstance()
    factory.isNamespaceAware = true
    factory.isXIncludeAware = false
    factory.isExpandEntityReferences = false
    factory.setFeature(javax.xml.XMLConstants.FEATURE_SECURE_PROCESSING, true)
    factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
    factory.setFeature("http://xml.org/sax/features/external-general-entities", false)
    factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false)
    runCatching { factory.setAttribute("http://javax.xml.XMLConstants/property/accessExternalDTD", "") }
    runCatching { factory.setAttribute("http://javax.xml.XMLConstants/property/accessExternalSchema", "") }
    factory.newDocumentBuilder().parse(org.xml.sax.InputSource(java.io.StringReader(value)))
}.getOrNull()

internal fun parseBetterLyricsTtml(ttml: String): String? {
    if (ttml.isBlank()) return null
    val document = parseSecureLyricsXml(ttml) ?: return null
    val paragraphs = document.getElementsByTagNameNS("*", "p").let { nodes ->
        if (nodes.length > 0) nodes else document.getElementsByTagName("p")
    }
    fun stamp(seconds: Double): String {
        val centiseconds = (seconds * 100.0).toLong().coerceAtLeast(0L)
        return "[%02d:%02d.%02d]".format(
            Locale.ROOT, centiseconds / 6000L, (centiseconds % 6000L) / 100L, centiseconds % 100L
        )
    }
    data class TimedWord(val time: Double, var text: String)
    val rows = mutableListOf<String>()
    for (paragraphIndex in 0 until paragraphs.length) {
        val paragraph = paragraphs.item(paragraphIndex) as? org.w3c.dom.Element ?: continue
        val lineStart = parseSoundprintProviderTime(paragraph.getAttribute("begin")) ?: continue
        val words = mutableListOf<TimedWord>()
        fun collect(element: org.w3c.dom.Element) {
            val children = element.childNodes
            for (childIndex in 0 until children.length) {
                val child = children.item(childIndex)
                when (child.nodeType) {
                    org.w3c.dom.Node.TEXT_NODE, org.w3c.dom.Node.CDATA_SECTION_NODE -> {
                        val whitespace = child.nodeValue.orEmpty()
                        if (words.isNotEmpty() && whitespace.isNotEmpty()) {
                            // Pretty-printed TTML inserts indentation text nodes between spans.
                            if (whitespace.isBlank()) {
                                if (words.last().text.lastOrNull()?.isWhitespace() != true) words.last().text += " "
                            } else {
                                words.last().text += whitespace
                            }
                        }
                    }
                    org.w3c.dom.Node.ELEMENT_NODE -> {
                        val nested = child as? org.w3c.dom.Element ?: continue
                        if (nested.localName == "span" || nested.tagName.substringAfter(':') == "span") {
                            val wordTime = parseSoundprintProviderTime(nested.getAttribute("begin"))
                            if (wordTime != null) {
                                val text = nested.textContent.orEmpty()
                                if (text.isNotEmpty()) words += TimedWord(wordTime, text)
                            } else {
                                collect(nested)
                            }
                        }
                    }
                }
            }
        }
        collect(paragraph)
        if (words.isNotEmpty()) {
            rows += stamp(lineStart) + words.joinToString("") { word ->
                "<" + stamp(word.time).removePrefix("[").removeSuffix("]") + ">" + word.text
            }
        }
    }
    return rows.takeIf { it.isNotEmpty() }?.joinToString("\n")
}

internal fun parseBetterLyricsQrc(xml: String): String? {
    if (xml.isBlank()) return null
    val document = parseSecureLyricsXml(xml) ?: return null
    val lyricNodes = document.getElementsByTagNameNS("*", "Lyric_1").let { nodes ->
        if (nodes.length > 0) nodes else document.getElementsByTagName("Lyric_1")
    }
    val body = (lyricNodes.item(0) as? org.w3c.dom.Element)?.getAttribute("LyricContent")
        ?.takeIf { it.isNotBlank() } ?: return null
    fun stamp(ms: Long): String {
        val centiseconds = ms.coerceAtLeast(0L) / 10L
        return "[%02d:%02d.%02d]".format(
            Locale.ROOT, centiseconds / 6000L, (centiseconds % 6000L) / 100L, centiseconds % 100L
        )
    }
    val rows = body.lineSequence().mapNotNull { raw ->
        val header = Regex("""^\[(\d+),(\d+)]""").find(raw) ?: return@mapNotNull null
        val lineStart = header.groupValues[1].toLongOrNull() ?: return@mapNotNull null
        val rest = raw.substring(header.range.last + 1)
        val tokens = Regex("""\((\d+),(\d+)\)""").findAll(rest).toList()
        if (tokens.isEmpty()) return@mapNotNull null
        val words = tokens.mapIndexedNotNull { index, token ->
            val end = tokens.getOrNull(index + 1)?.range?.first ?: rest.length
            val text = rest.substring(token.range.last + 1, end)
            val time = token.groupValues[1].toLongOrNull() ?: return@mapIndexedNotNull null
            text.takeIf { it.isNotEmpty() }?.let { time to it }
        }
        stamp(lineStart) + words.joinToString("") { (time, text) ->
            "<" + stamp(time).removePrefix("[").removeSuffix("]") + ">" + text
        }
    }.toList()
    return rows.takeIf { it.isNotEmpty() }?.joinToString("\n")
}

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
    val lyricsFile: String? = null,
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
    val lyricsFile: String? = null,
    val providerTrackId: String? = null,
    val matchScore: Int = 0,
    val matchMaximumScore: Int = 14,
    val matchConfidence: String = "Uncertain",
    val matchEvidence: List<LyricsMatchEvidence> = emptyList()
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
    ): LyricsLookupResult? = SoundprintTelemetry.record("lyrics.lookup") {
        searchInternal(title, artist, album, durationMs)
    }

    private fun searchInternal(
        title: String,
        artist: String,
        album: String = "",
        durationMs: Long = 0L
    ): LyricsLookupResult? {
        val cleanTitle = cleanLyricsTrackText(title)
        val cleanArtist = cleanLyricsArtist(artist)
        require(cleanTitle.isNotBlank()) { "A song title is required to search for lyrics." }

        val exactParams = buildList {
            add("track_name" to cleanTitle)
            if (cleanArtist.isNotBlank()) add("artist_name" to cleanArtist)
            if (album.isNotBlank()) add("album_name" to album)
            if (durationMs > 0L) add("duration" to (durationMs / 1000L).toString())
        }
        val exactUrl = baseUrl.trimEnd('/') + "/get?" + exactParams.joinToString("&") {
            encode(it.first) + "=" + encode(it.second)
        }

        if (cleanArtist.isNotBlank()) {
            try {
                val exact = JSONObject(request(exactUrl)).let(::parseTrack)
                    ?.takeIf { it.lyrics.isNotBlank() || it.instrumental }
                    ?.takeIf {
                        matchesSelectedLyricsRecording(
                            LyricsLookupCandidate(
                                title = cleanTitle,
                                artist = cleanArtist,
                                album = album,
                                durationSeconds = durationMs / 1000.0,
                                syncedLyrics = null,
                                plainLyrics = null
                            ),
                            it
                        )
                    }
                if (exact != null) return exact
            } catch (interrupted: InterruptedException) {
                Thread.currentThread().interrupt()
                throw interrupted
            } catch (failure: Exception) {
                // A strict exact miss or provider/network/JSON failure falls through to
                // ranked search and Lyrics.ovh. Do not swallow thread cancellation.
            }
        }

        val primaryArtist = cleanArtist.split(Regex("""\s+(?:feat(?:uring)?|ft\.?|with)\s+|\s*[&,/]\s*""", RegexOption.IGNORE_CASE))
            .firstOrNull()?.trim().orEmpty()
        val searchTitle = cleanTitle
            .replace(lyricsFeatureTagRegex, " ")
            .replace(Regex("""\s+"""), " ").trim()
        val variants = mutableListOf<List<Pair<String, String>>>()
        if (cleanArtist.isNotBlank()) {
            variants += listOf("track_name" to cleanTitle, "artist_name" to cleanArtist)
            variants += listOf("q" to "$cleanTitle $cleanArtist")
            if (searchTitle != cleanTitle && primaryArtist.isNotBlank()) {
                variants += listOf("track_name" to searchTitle, "artist_name" to primaryArtist)
            }
            if (primaryArtist.isNotBlank()) variants += listOf("q" to "$primaryArtist $searchTitle")
        }
        variants += listOf("track_name" to searchTitle)
        variants += listOf("q" to searchTitle)
        val uniqueVariants = variants.distinctBy { params ->
            params.joinToString("&") { encode(it.first) + "=" + encode(it.second) }
        }

        val candidates = mutableListOf<Pair<Int, LyricsLookupResult>>()
        var lastSearchFailure: Throwable? = null
        for ((index, params) in uniqueVariants.withIndex()) {
            if (index > 0) Thread.sleep(250L)
            val url = baseUrl.trimEnd('/') + "/search?" + params.joinToString("&") {
                encode(it.first) + "=" + encode(it.second)
            }
            try {
                val results = requestJsonArray(url)
                for (i in 0 until results.length()) {
                    val item = results.optJSONObject(i) ?: continue
                    val parsed = parseTrack(item) ?: continue
                    if (parsed.lyrics.isBlank() && !parsed.instrumental) continue
                    candidates += score(item, cleanTitle, cleanArtist, album, durationMs) to parsed
                }
                val exactHit = candidates
                    .filter { (_, result) ->
                        normalize(result.matchedTitle) == normalize(cleanTitle) &&
                            (cleanArtist.isBlank() || normalize(result.matchedArtist) == normalize(cleanArtist))
                    }
                    .maxByOrNull { it.first }
                if (exactHit != null) return exactHit.second
            } catch (interrupted: InterruptedException) {
                Thread.currentThread().interrupt()
                throw interrupted
            } catch (failure: Exception) {
                // IOException, malformed JSON and provider HTTP errors must not prevent
                // the Lyrics.ovh fallback from being attempted.
                lastSearchFailure = failure
                if (failure.message?.contains("rate limit", true) == true) break
            }
        }

        // Never let a high duration/album score compensate for a different artist
        // or a different recording title.
        val best = candidates
            .filter { (_, result) -> lyricsSearchIdentityCompatible(result, cleanTitle, cleanArtist) }
            .maxByOrNull { it.first }
        if (best != null && best.first >= 7) return best.second

        // LRCLIB does not cover every recording. Try Lyrics.ovh's direct endpoint
        // with cleaned tags and a primary-artist fallback before reporting a miss.
        val artistVariants = listOf(cleanArtist, primaryArtist).filter { it.isNotBlank() }.distinct()
        val titleVariants = listOf(cleanTitle, searchTitle).filter { it.isNotBlank() }.distinct()
        for (artistName in artistVariants) {
            for (trackName in titleVariants) {
                val plain = fetchLyricsOvh(trackName, artistName)
                if (!plain.isNullOrBlank()) {
                    return LyricsLookupResult(
                        lyrics = plain,
                        source = "Lyrics.ovh",
                        synced = false,
                        matchedTitle = cleanTitle,
                        matchedArtist = cleanArtist.ifBlank { artistName },
                        matchedAlbum = album,
                        durationSeconds = durationMs / 1000.0
                    )
                }
            }
        }
        lastSearchFailure?.let { failure ->
            if (failure.message?.contains("rate limit", true) == true) throw failure
        }
        return null
    }

    fun discover(
        query: String,
        title: String = "",
        artist: String = "",
        album: String = "",
        durationMs: Long = 0L
    ): List<LyricsLookupCandidate> = SoundprintTelemetry.record("lyrics.lookup") {
        discoverInternal(query, title, artist, album, durationMs)
    }

    private fun discoverInternal(
        query: String,
        title: String = "",
        artist: String = "",
        album: String = "",
        durationMs: Long = 0L
    ): List<LyricsLookupCandidate> {
        val cleanQuery = query.trim()
            .replace(Regex("""\.(mp3|m4a|aac|flac|wav|ogg|opus|wma|aiff?)$""", RegexOption.IGNORE_CASE), "")
            .replace(lyricsQualityTagRegex, " ")
            .replace(Regex("""\s*[-–—|]\s*(?:youtube|official video).*$""", RegexOption.IGNORE_CASE), " ")
            .replace("(", " ").replace(")", " ").replace("[", " ").replace("]", " ")
            .replace(Regex("""\s+"""), " ")
            .trim()
        if (cleanQuery.isBlank()) return emptyList()

        // The panel's default query is "Song title - Artist". Preserve those
        // metadata fields for ranking instead of treating the combined string as
        // an opaque title when the caller did not pass explicit tags.
        val splitQuery = Regex("""\s+[-–—|]\s+""").find(cleanQuery)
        val queryTitle = title.trim().ifBlank { splitQuery?.let { cleanQuery.substring(0, it.range.first).trim() } ?: cleanQuery }
        val queryArtist = artist.trim().ifBlank {
            splitQuery?.let { cleanQuery.substring(it.range.last + 1).trim() }.orEmpty()
        }
        val primaryArtist = queryArtist.split(Regex("""\s+(?:feat(?:uring)?|ft\.?|with)\s+|\s*[&,/]\s*""", RegexOption.IGNORE_CASE))
            .firstOrNull()?.trim().orEmpty()
        val variants = linkedSetOf(cleanQuery)
        if (queryTitle.isNotBlank() && queryArtist.isNotBlank()) {
            variants += "$queryTitle $queryArtist"
            if (primaryArtist.isNotBlank()) variants += "$primaryArtist $queryTitle"
        }
        if (queryTitle.isNotBlank()) variants += "$queryTitle soundtrack"
        if (Regex("""spider[ -]?verse|spider-man""", RegexOption.IGNORE_CASE).containsMatchIn(cleanQuery)) {
            variants += "Spider-Man Into the Spider-Verse soundtrack"
        }

        val found = linkedMapOf<String, LyricsLookupCandidate>()
        var successfulRequests = 0
        var lastFailure: Throwable? = null
        variants.forEachIndexed { index, variant ->
            if (index > 0) Thread.sleep(250L)
            runCatching {
                val results = requestJsonArray(baseUrl.trimEnd('/') + "/search?q=" + encode(variant))
                successfulRequests++
                for (i in 0 until results.length()) {
                    val item = results.optJSONObject(i) ?: continue
                    val trackTitle = item.optString("trackName").trim()
                    val trackArtist = item.optString("artistName").trim()
                    if (trackTitle.isBlank() || trackArtist.isBlank()) continue
                    val lyricsFile = item.optString("lyricsfile").takeIf { it.isNotBlank() }
                    val wordTimed = lyricsFile?.let(::parseLyricsFileWordSync)
                    val candidate = LyricsLookupCandidate(
                        title = trackTitle,
                        artist = trackArtist,
                        album = item.optString("albumName"),
                        durationSeconds = item.optDouble("duration", 0.0).coerceAtLeast(0.0),
                        syncedLyrics = wordTimed ?: item.optString("syncedLyrics").takeIf { it.isNotBlank() },
                        plainLyrics = item.optString("plainLyrics").takeIf { it.isNotBlank() },
                        provider = "LRCLIB",
                        instrumental = item.optBoolean("instrumental", false),
                        hasWordSync = item.optBoolean("hasWordSync", false) || wordTimed != null,
                        lyricsFile = lyricsFile,
                        providerTrackId = item.optString("id").takeIf { it.isNotBlank() && it != "null" }
                    )
                    val key = normalizeSelectedRecordingIdentity(trackTitle) + "|" + normalizeSelectedRecordingIdentity(trackArtist) + "|" + normalizeSelectedRecordingIdentity(candidate.album)
                    val previous = found[key]
                    if (previous == null || (previous.syncedLyrics == null && candidate.syncedLyrics != null) ||
                        (previous.plainLyrics == null && candidate.plainLyrics != null)) {
                        found[key] = candidate
                    }
                }
            }.onFailure {
                if (it is InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw it
                }
                lastFailure = it
            }

            runCatching {
                val body = request("https://api.lyrics.ovh/suggest/" + encode(variant))
                successfulRequests++
                val data = runCatching { JSONArray(body) }.getOrNull()
                    ?: JSONObject(body).optJSONArray("data")
                    ?: JSONArray()
                for (i in 0 until data.length()) {
                    val item = data.optJSONObject(i) ?: continue
                    val trackTitle = item.optString("title").trim()
                    val trackArtist = item.optJSONObject("artist")?.optString("name").orEmpty().trim()
                    if (trackTitle.isBlank() || trackArtist.isBlank()) continue
                    val albumInfo = item.optJSONObject("album")
                    val trackAlbum = albumInfo?.optString("title").orEmpty()
                    val candidate = LyricsLookupCandidate(
                        title = trackTitle,
                        artist = trackArtist,
                        album = trackAlbum,
                        durationSeconds = item.optDouble("duration", 0.0).coerceAtLeast(0.0),
                        syncedLyrics = null,
                        plainLyrics = null,
                        provider = "Music catalog",
                        providerTrackId = item.optString("id").takeIf { it.isNotBlank() && it != "null" },
                        releaseYear = extractReleaseYear(
                            item.optString("release_date").ifBlank {
                                item.optString("releaseDate").ifBlank { albumInfo?.optString("release_date").orEmpty() }
                            }
                        )
                    )
                    val key = normalizeSelectedRecordingIdentity(trackTitle) + "|" + normalizeSelectedRecordingIdentity(trackArtist) + "|" + normalizeSelectedRecordingIdentity(trackAlbum)
                    found.putIfAbsent(key, candidate)
                }
            }.onFailure {
                if (it is InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw it
                }
                lastFailure = it
            }
        }

        if (successfulRequests == 0 && found.isEmpty()) {
            throw IllegalStateException(lastFailure?.message ?: "Couldn't search for lyrics. Check your connection.")
        }
        return rankCandidates(found.values, queryTitle, queryArtist, album, durationMs)
    }

    internal fun rankCandidates(
        candidates: Collection<LyricsLookupCandidate>,
        queryTitle: String,
        queryArtist: String,
        album: String,
        durationMs: Long
    ): List<LyricsLookupCandidate> {
        val ranked = candidates.map { candidate ->
            candidate to assessLyricsCandidate(candidate, queryTitle, queryArtist, album, durationMs)
        }.sortedWith(
            compareByDescending<Pair<LyricsLookupCandidate, LyricsMatchAssessment>> {
                normalizedLyricsMatchScore(it.second.score, it.second.maximumScore)
            }.thenByDescending { it.second.score }
                .thenByDescending { it.first.syncedLyrics != null }
                .thenByDescending { it.first.plainLyrics != null }
        )
        return ranked.take(4).mapIndexed { index, (candidate, assessment) ->
            val nextAssessment = ranked.getOrNull(index + 1)?.second
            val margin = if (nextAssessment != null) {
                ((normalizedLyricsMatchScore(assessment.score, assessment.maximumScore) -
                    normalizedLyricsMatchScore(nextAssessment.score, nextAssessment.maximumScore)) * 10_000.0).toInt()
            } else Int.MAX_VALUE
            candidate.copy(matchScore = assessment.score, matchMaximumScore = assessment.maximumScore,
                matchConfidence = lyricsMatchConfidence(
                    assessment.score, margin, nextAssessment != null,
                    assessment.evidence.any { it.result == "Different" || it.result == "Different artist" || it.result == "Different version" },
                    assessment.maximumScore
                ),
                matchEvidence = assessment.evidence)
        }
    }

    /**
     * Last-resort search scoped to the selected catalogue metadata. Reject a
     * different recording rather than silently replacing the user's selection.
     */
    fun searchSelectedCandidateFallback(candidate: LyricsLookupCandidate): LyricsLookupResult? {
        val result = search(
            candidate.title, candidate.artist, candidate.album,
            if (candidate.durationSeconds > 0.0) (candidate.durationSeconds * 1000.0).toLong() else 0L
        ) ?: return null
        return result.takeIf { matchesSelectedLyricsRecording(candidate, it) }
    }

    /** Fetch the exact selected catalogue row; never launch another discovery search. */
    fun fetchSelectedCandidate(candidate: LyricsLookupCandidate): LyricsLookupResult? {
        if (candidate.instrumental) return LyricsLookupResult("", candidate.provider, false, candidate.title, candidate.artist, candidate.album,
            candidate.releaseYear, candidate.durationSeconds, instrumental = true)
        if (!candidate.providerTrackId.isNullOrBlank() && candidate.provider == "LRCLIB") {
            lyricsProviderAttempt {
                parseTrack(JSONObject(request(baseUrl.trimEnd('/') + "/get/" + encode(candidate.providerTrackId))))
            }?.takeIf { matchesSelectedLyricsRecording(candidate, it) }?.let { return it }
        }
        val plain = fetchLyricsOvh(candidate.title, candidate.artist)
        if (!plain.isNullOrBlank()) return LyricsLookupResult(plain, "Lyrics.ovh · selected catalogue match", false,
            candidate.title, candidate.artist, candidate.album, candidate.releaseYear, candidate.durationSeconds)
        return null
    }

    internal fun fetchWordTimedLyrics(
        title: String,
        artist: String,
        album: String = "",
        durationMs: Long = 0L
    ): LyricsWordTimedResult? {
        val params = buildList {
            add("s" to title)
            add("a" to artist)
            if (album.isNotBlank() && album != "Unknown") add("al" to album)
            if (durationMs > 0L) add("d" to (durationMs / 1000L).toString())
        }.joinToString("&") { encode(it.first) + "=" + encode(it.second) }

        // Better Lyrics exposes line- and word-level TTML first. Keep its text
        // nodes between timed spans so words never collapse together in karaoke.
        lyricsProviderAttempt {
            val payload = JSONObject(request("https://api.betterlyrics.org/ttml/getLyrics?$params"))
            val ttml = payload.optString("lyrics").ifBlank { payload.optString("ttml") }
            parseBetterLyricsTtml(ttml)
        }?.let { return LyricsWordTimedResult(it, "Better Lyrics") }

        // QQ's QRC endpoint is the fallback when TTML is unavailable or malformed.
        lyricsProviderAttempt {
            val payload = JSONObject(request("https://api.betterlyrics.org/qq/getLyrics?$params"))
            parseBetterLyricsQrc(payload.optString("lyrics"))
        }?.let { return LyricsWordTimedResult(it, "Better Lyrics · QQ") }

        return null
    }

    private fun score(
        item: JSONObject,
        title: String,
        artist: String,
        album: String,
        durationMs: Long
    ): Int = assessLyricsCandidate(
        LyricsLookupCandidate(
            title = item.optString("trackName"),
            artist = item.optString("artistName"),
            album = item.optString("albumName"),
            durationSeconds = item.optDouble("duration", 0.0).coerceAtLeast(0.0),
            syncedLyrics = item.optString("syncedLyrics").takeIf { it.isNotBlank() },
            plainLyrics = item.optString("plainLyrics").takeIf { it.isNotBlank() },
            instrumental = item.optBoolean("instrumental", false)
        ),
        title, artist, album, durationMs
    ).score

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
            hasWordSync = item.optBoolean("hasWordSync", false) || wordTimed != null,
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
                insideLines && indent == 4 && value.startsWith("start_ms:") -> {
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

    private fun fetchLyricsOvh(title: String, artist: String): String? {
        val artistPath = encode(artist).replace("+", "%20")
        val titlePath = encode(title).replace("+", "%20")
        return lyricsProviderAttempt {
            val payload = JSONObject(request("https://api.lyrics.ovh/v1/$artistPath/$titlePath"))
            payload.optString("lyrics").trim().takeIf { it.length > 20 }
        }
    }

    private fun requestJsonArray(url: String): JSONArray {
        val body = request(url)
        return JSONArray(body)
    }

    private fun request(url: String, retryCount: Int = 0): String {
        OnlineAccess.requireAdult()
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
            val body = readBoundedLyricsResponse(stream)
            if (status !in 200..299) {
                if ((status == 429 || status == 503) && retryCount == 0) {
                    val retryDelayMs = lyricsRetryDelayMillis(
                        connection.getHeaderField("Retry-After")?.trim()?.toLongOrNull()
                    )
                    if (retryDelayMs != null) {
                        connection.disconnect()
                        Thread.sleep(retryDelayMs)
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

    private fun normalize(value: String): String = normalizeLyricsMatchText(value)

    private fun encode(value: String): String = URLEncoder.encode(value, "UTF-8")
}
