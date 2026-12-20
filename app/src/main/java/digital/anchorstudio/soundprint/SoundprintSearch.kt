package digital.anchorstudio.soundprint

import java.util.Locale

/**
 * Shared Soundprint search semantics.
 *
 * Punctuation and repeated whitespace are normalized into word tokens. Every token must
 * occur in at least one searchable field, regardless of whether it is a common leading
 * word ("the", "a", "an") or appears at the beginning of a title.
 */
internal fun soundprintSearchTokens(query: String): List<String> =
    Regex("[\\p{L}\\p{N}]+")
        .findAll(query.lowercase(Locale.ROOT))
        .map { it.value }
        .distinct()
        .toList()

internal fun soundprintSearchMatches(query: String, vararg fields: String?): Boolean {
    val tokens = soundprintSearchTokens(query)
    if (tokens.isEmpty()) return true
    val haystack = fields.filterNotNull().joinToString(" ").lowercase(Locale.ROOT)
    return tokens.all { token -> haystack.contains(token) }
}
