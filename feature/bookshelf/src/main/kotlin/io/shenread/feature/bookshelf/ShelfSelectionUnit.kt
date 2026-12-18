package io.shenread.feature.bookshelf

import io.shenread.core.model.book.BookId

/** Selection operates on the displayed entries; a folder is one entry containing its books. */
internal data class ShelfSelectionUnit(val id: BookId, val books: Set<BookId>, val folder: Long? = null)

internal fun shelfSelectionUnit(entry: ShelfEntry): ShelfSelectionUnit = ShelfSelectionUnit(
    entry.id,
    entry.book?.let { setOf(it.id) } ?: entry.members.map { it.id }.toSet(),
    entry.group?.id,
)

internal data class ShelfRangeAdditions(val books: Set<BookId>, val folders: Set<Long>)

internal fun ShelfSelectionUnit.isSelected(books: Set<BookId>, folders: Set<Long>): Boolean =
    this.books.any { it in books } || (this.books.isEmpty() && folder in folders)

/** Member iteration follows each folder's displayed order; empty folders occupy one position. */
internal fun shelfSelectionRange(
    entries: List<ShelfSelectionUnit>,
    selected: Set<BookId>,
    folders: Set<Long> = emptySet(),
): ShelfRangeAdditions {
    var first = -1
    var last = -1
    forEachRangePoint(entries) { position, id, folder ->
        val chosen = if (id != null) id in selected else folder in folders
        if (chosen) {
            if (first < 0) first = position
            last = position
        }
    }
    if (first < 0 || first == last) return ShelfRangeAdditions(emptySet(), emptySet())
    val books = linkedSetOf<BookId>()
    val groups = linkedSetOf<Long>()
    forEachRangePoint(entries) { position, id, folder ->
        if (position in first..last) {
            if (id != null && id !in selected) books += id
            if (folder != null && folder !in folders) groups += folder
        }
    }
    return ShelfRangeAdditions(books, groups)
}

/** Traverse twice without allocating a flattened copy or a point object for every book. */
private inline fun forEachRangePoint(entries: List<ShelfSelectionUnit>, visit: (Int, BookId?, Long?) -> Unit) {
    var index = 0
    entries.forEach { entry ->
        if (entry.books.isEmpty()) {
            visit(index++, null, entry.folder)
        } else {
            entry.books.forEach { visit(index++, it, null) }
        }
    }
}
