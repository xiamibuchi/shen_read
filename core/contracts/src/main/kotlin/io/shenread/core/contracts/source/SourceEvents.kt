package io.shenread.core.contracts.source

import io.shenread.core.model.book.Book
import io.shenread.core.model.book.BookId

interface SourceEvents {
    suspend fun dispatch(bookId: BookId, event: String, chapterIndex: Int? = null, result: String? = null): Boolean
    fun enqueue(bookId: BookId, event: String, chapterIndex: Int? = null, result: String? = null)
    fun enqueueSnapshot(book: Book, event: String)
    fun enqueueSource(sourceUrl: String, event: String)
    suspend fun hasCustomButton(bookId: BookId): Boolean
}
