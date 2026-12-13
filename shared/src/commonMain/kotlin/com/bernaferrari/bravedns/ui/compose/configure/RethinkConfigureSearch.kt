/* Copyright 2026 RethinkDNS and its authors */
package com.bernaferrari.bravedns.ui.compose.configure

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString

/** Browse (appearance + sections) unless search is open with a non-blank query. */
fun rethinkConfigureShowsBrowse(searchOpen: Boolean, query: String): Boolean =
    !searchOpen || query.normalizeConfigureQuery().isBlank()

fun rethinkConfigureOnSearchOpenChange(
    open: Boolean,
    onSearchOpenChange: (Boolean) -> Unit,
    onQueryChange: (String) -> Unit,
) {
    if (!open) onQueryChange("")
    onSearchOpenChange(open)
}

fun rethinkConfigureFilterResults(
    searchEntries: List<RethinkConfigureSearchEntry>,
    query: String,
    limit: Int = Int.MAX_VALUE,
): List<RethinkConfigureSearchEntry> {
    val normalized = query.normalizeConfigureQuery()
    if (normalized.isBlank()) return emptyList()
    return searchEntries
        .mapNotNull { entry -> entry.rank(normalized)?.let { it to entry } }
        .sortedWith(compareBy({ it.first }, { it.second.entry.title }))
        .map { it.second }
        .distinctBy(::rethinkConfigureSearchDedupKey)
        .take(limit)
}

/** Collapse host + deep-index duplicates that share a visible title and path. */
fun rethinkConfigureSearchDedupKey(entry: RethinkConfigureSearchEntry): String =
    "${entry.entry.title}\u0000${entry.path}".normalizeConfigureQuery()

private val spaces = Regex("""\s+""")

fun String.normalizeConfigureQuery(): String = lowercase().trim().replace(spaces, " ")

fun RethinkConfigureSearchEntry.matchesQuery(query: String): Boolean = rank(query.normalizeConfigureQuery()) != null

/** A setting named DNS must come before every child whose breadcrumb happens to contain DNS. */
private fun RethinkConfigureSearchEntry.rank(needle: String): Int? {
    if (needle.isBlank()) return null
    val title = entry.title.normalizeConfigureQuery()
    if (title == needle) return 0
    if (title.startsWith(needle)) return 1
    if (needle in title) return 2
    val terms = needle.split(' ')
    if (terms.all { it in title }) return 3
    val detail = (entry.subtitle.orEmpty() + " " + entry.keywords.joinToString(" ")).normalizeConfigureQuery()
    if (needle in detail) return 4
    val all = "$title $detail ${path.normalizeConfigureQuery()}"
    return if (terms.all { it in all }) 5 else null
}

/** Path, plus subtitle or a keyword when that is the only visible place the query matched. */
fun rethinkConfigureSearchSupporting(entry: RethinkConfigureSearchEntry, query: String): String {
    val needle = query.normalizeConfigureQuery()
    val path = entry.path
    if (needle.isEmpty()) return path
    val title = entry.entry.title
    val subtitle = entry.entry.subtitle.orEmpty()
    if (title.normalizeConfigureQuery().contains(needle) || path.normalizeConfigureQuery().contains(needle)) {
        return path
    }
    if (subtitle.isNotBlank() && subtitle.normalizeConfigureQuery().contains(needle)) {
        return "$path · $subtitle"
    }
    val keyword = entry.entry.keywords.firstOrNull { it.normalizeConfigureQuery().contains(needle) }
    if (keyword != null) return "$path · $keyword"
    val visible = "$title $path".lowercase()
    val missing = needle.split(' ').filterNot { it in visible }
    val hints = (listOf(subtitle) + entry.entry.keywords).filter { hint ->
        missing.any { hint.contains(it, ignoreCase = true) }
    }
    return (listOf(path) + hints.distinct()).joinToString(" · ")
}

fun highlightConfigureQuery(text: String, query: String, matchStyle: SpanStyle): AnnotatedString {
    val ranges = configureQueryHighlightRanges(text, query)
    if (ranges.isEmpty()) return AnnotatedString(text)
    return buildAnnotatedString {
        append(text)
        ranges.forEach { range ->
            addStyle(matchStyle, range.first, range.last + 1)
        }
    }
}

/** Same spans as [matchesQuery]: every case-insensitive substring occurrence of the query. */
fun configureQueryHighlightRanges(text: String, query: String): List<IntRange> {
    val needle = query.normalizeConfigureQuery()
    if (text.isEmpty() || needle.isEmpty()) return emptyList()
    if (' ' in needle && !text.contains(needle, ignoreCase = true)) {
        return needle.split(' ').distinct().flatMap { configureQueryHighlightRanges(text, it) }.sortedBy { it.first }
    }
    val ranges = mutableListOf<IntRange>()
    var start = 0
    while (start <= text.length - needle.length) {
        val index = text.indexOf(needle, startIndex = start, ignoreCase = true)
        if (index < 0) break
        ranges += index until (index + needle.length)
        start = index + needle.length
    }
    return ranges
}
