package io.shenread.feature.bookshelf

import io.shenread.core.model.book.BookId

internal data class ShelfTransferDrop(
    val books: List<ShelfEntry>,
    val sourceGroup: Long,
    val target: ShelfEntry?,
    val order: List<String>,
    val visibleRootIds: Set<BookId>? = null,
)

/** Folders remain entries, never become children of another folder. */
internal fun shelfDragPayload(entries: List<ShelfEntry>, source: ShelfEntry, selection: Set<BookId>): List<ShelfEntry> =
    if (source.book == null || source.id !in selection) {
        listOf(source)
    } else {
        entries.filter { it.book != null && it.id in selection }
    }

internal fun projectShelfTransfer(
    root: List<ShelfEntry>,
    payload: List<ShelfEntry>,
    sourceGroup: Long,
): List<ShelfEntry> {
    val ids = payload.map { it.id }.toSet()
    val base = root.mapNotNull { entry ->
        if (entry.id in ids) return@mapNotNull null
        if (entry.group?.id != sourceGroup) return@mapNotNull entry
        val remaining = entry.members.filterNot { it.id in ids }
        if (remaining.isEmpty()) null else entry.copy(members = remaining)
    }
    val books = payload.map { it.copy(book = it.book!!.copy(groupId = 0)) }
    return (base.filter { it.pinned } + books.filter { it.pinned }) +
        (base.filterNot { it.pinned } + books.filterNot { it.pinned })
}

/** Move a stable block of selected, unpinned books without crossing the pinned section. */
internal fun moveShelfBlock(
    entries: List<ShelfEntry>,
    ids: Set<BookId>,
    target: BookId,
    after: Boolean? = null,
): List<ShelfEntry> {
    val destination = entries.indexOfFirst { it.id == target }
    if (destination < 0 || entries[destination].pinned || target in ids) return entries
    val moving = entries.filter { it.id in ids && !it.pinned }
    if (moving.isEmpty()) return entries
    val forward = entries.indexOfFirst { it.id in ids && !it.pinned } < destination
    val rest = entries.filterNot { it in moving }.toMutableList()
    val index = rest.indexOfFirst { it.id == target } + if (after ?: forward) 1 else 0
    rest.addAll(index, moving)
    return rest
}

internal fun shelfDropPublished(entries: List<ShelfEntry>, drop: ShelfTransferDrop): Boolean {
    val ids = drop.books.map { it.id }.toSet()
    val group = drop.target?.group
    return when {
        group != null -> entries.any { it.group?.id == group.id && it.members.map { book -> book.id }.containsAll(ids) }

        drop.target?.book != null -> entries.any { entry ->
            entry.group != null && entry.members.map { it.id }.containsAll(ids + drop.target.id)
        }

        else -> entries.mapNotNull { it.book?.id }.containsAll(drop.visibleRootIds ?: ids)
    }
}
