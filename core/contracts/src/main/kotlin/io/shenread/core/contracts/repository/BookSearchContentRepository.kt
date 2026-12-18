package io.shenread.core.contracts.repository

import io.shenread.core.model.book.BookId
import io.shenread.core.model.book.BookSearchSnapshot
import io.shenread.core.model.book.ChapterContent
import kotlinx.coroutines.flow.Flow

/** Read-only search input. Implementations must never fetch missing network chapters. */
interface BookSearchContentRepository {
    suspend fun snapshot(bookId: BookId): BookSearchSnapshot
    fun read(snapshot: BookSearchSnapshot, chapterIndex: Int, offset: Long = 0): Flow<ChapterContent>
    suspend fun isCurrent(snapshot: BookSearchSnapshot): Boolean
}
