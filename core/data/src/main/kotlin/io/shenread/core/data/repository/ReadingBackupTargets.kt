package io.shenread.core.data.repository

import io.shenread.core.model.book.BookId

/** References move together; compatibility still checks content identity and every recorded anchor. */
internal fun BookReadingArchive.retarget(target: BookId): BookReadingArchive {
    if (book.bookUrl == target.value) return this
    return copy(
        book = book.copy(bookUrl = target.value, sourceBookUrl = book.sourceBookUrl.ifBlank { book.bookUrl }),
        chapters = chapters.map { it.copy(bookUrl = target.value) },
        bookmarks = bookmarks.map { it.copy(bookUrl = target.value) },
        highlights = highlights.map { it.copy(bookUrl = target.value) },
        position = position?.copy(bookUrl = target.value),
        overrides = overrides.map { it.copy(bookId = target.value) },
    )
}
