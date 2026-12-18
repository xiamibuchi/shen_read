package io.shenread.feature.bookshelf

import io.shenread.core.model.book.BookId
import io.shenread.core.model.book.BookSummary

/** Replace only visible slots; hidden books and the pinned boundary retain their positions. */
internal fun mergeVisibleBookOrder(all: List<BookSummary>, visible: List<BookId>): List<BookId> {
    val byId = all.associateBy { it.id }
    val unique = visible.distinct().filter { it in byId }
    val selected = unique.toSet()
    val pinned = unique.filter { byId.getValue(it).pinned }.iterator()
    val normal = unique.filterNot { byId.getValue(it).pinned }.iterator()
    return all.map { book ->
        if (book.id !in selected) {
            book.id
        } else if (book.pinned) {
            pinned.next()
        } else {
            normal.next()
        }
    }
}
