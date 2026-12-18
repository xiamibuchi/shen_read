package io.shenread.feature.explore

import io.shenread.core.model.book.BookType
import io.shenread.core.model.source.BookSource

internal class ExploreSourceFilters(sources: List<BookSource>) {
    private val entries = sources.map { source ->
        Entry(
            source,
            BookType.fromSource(source.type),
            source.group.orEmpty().split(',', '，', ';', '；', '\n')
                .map(String::trim).filter(String::isNotEmpty).toSet().ifEmpty { setOf("") },
        )
    }

    val types = entries.map { it.type }.distinct().sorted().takeIf { it.size > 1 }.orEmpty()
    val groups = entries.flatMap { it.groups }.groupingBy { it }.eachCount().filterValues { it < entries.size }
        .keys.sorted()

    fun matching(query: String, type: BookType?, group: String?): List<BookSource> = entries.filter { entry ->
        (type == null || entry.type == type) && (group == null || group in entry.groups) &&
            entry.source.name.contains(query, ignoreCase = true)
    }.map { it.source }

    private data class Entry(val source: BookSource, val type: BookType, val groups: Set<String>)
}
