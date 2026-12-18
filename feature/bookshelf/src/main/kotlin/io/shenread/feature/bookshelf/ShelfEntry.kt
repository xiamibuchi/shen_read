package io.shenread.feature.bookshelf

import io.shenread.core.model.book.BookGroup
import io.shenread.core.model.book.BookId
import io.shenread.core.model.book.BookSummary

internal data class ShelfEntry(
    val book: BookSummary? = null,
    val group: BookGroup? = null,
    val members: List<BookSummary> = emptyList(),
    val pinned: Boolean = book?.pinned ?: false,
) {
    val id: BookId get() = book?.id ?: BookId("shelf-folder:${group!!.id}")
    val activity: Long get() = book?.let { maxOf(it.lastReadAt ?: 0, it.addedAt) }
        ?: members.maxOfOrNull { maxOf(it.lastReadAt ?: 0, it.addedAt) } ?: 0L
}

internal fun orderShelfEntries(entries: List<ShelfEntry>, order: List<String>, time: Long): List<ShelfEntry> {
    val positions = order.withIndex().associate { it.value to it.index }
    return entries.sortedWith(
        compareByDescending<ShelfEntry> { it.pinned }
            .thenByDescending { if (it.activity > time || it.id.value !in positions) it.activity else 0L }
            .thenBy { positions[it.id.value] ?: Int.MAX_VALUE },
    )
}

internal fun orderShelfBooks(books: List<BookSummary>, order: List<String>, time: Long): List<BookSummary> =
    orderShelfEntries(books.map { ShelfEntry(book = it) }, order, time).mapNotNull { it.book }

internal fun shelfEntries(books: List<BookSummary>, groups: List<BookGroup>, pins: List<String>): List<ShelfEntry> {
    val members = books.groupBy { it.groupId }
    val groupIds = groups.map { it.id }.toSet()
    return books.filter { it.groupId !in groupIds }.map { ShelfEntry(book = it) } + groups.map {
        ShelfEntry(group = it, members = members[it.id].orEmpty(), pinned = it.id.toString() in pins)
    }
}

/** Keep filtered-out entries and pinned entries in their existing slots. */
internal fun mergeShelfEntryOrder(all: List<ShelfEntry>, visible: List<String>): List<String> {
    val movable = all.filterNot { it.pinned }.map { it.id.value }.toSet()
    val reordered = visible.distinct().filter { it in movable }
    val slots = reordered.toSet()
    val next = reordered.iterator()
    return all.map { if (it.id.value in slots) next.next() else it.id.value }
}
