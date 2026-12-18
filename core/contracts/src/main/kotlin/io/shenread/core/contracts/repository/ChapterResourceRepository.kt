package io.shenread.core.contracts.repository

import io.shenread.core.model.book.BookId
import io.shenread.core.model.book.ChapterBody

/** A chapter is offline-ready only after its resources, not just their URLs, have been saved. */
interface ChapterResourceRepository {
    suspend fun cache(bookId: BookId, body: ChapterBody)
}
