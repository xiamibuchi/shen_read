package io.shenread.core.domain.usecase

import io.shenread.core.model.book.BookId
import io.shenread.core.model.source.SearchHit
import javax.inject.Inject
import javax.inject.Singleton

/** Keeps a bounded snapshot of the search group used to open a book. */
@Singleton
class SearchSourceCandidates @Inject constructor() {
    private val byBook = LinkedHashMap<BookId, List<SearchHit>>(16, .75f, true)

    @Synchronized
    fun get(book: BookId): List<SearchHit>? = byBook[book]

    @Synchronized
    fun put(book: BookId, hits: List<SearchHit>) {
        byBook[book] = hits.toList()
        if (byBook.size > MAX_BOOKS) byBook.remove(byBook.keys.first())
    }

    private companion object {
        const val MAX_BOOKS = 32
    }
}
