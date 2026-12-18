package io.shenread.core.contracts.repository

import io.shenread.core.model.book.BookId
import io.shenread.core.model.book.ReadingLocator
import io.shenread.core.model.book.TxtImportResult
import io.shenread.core.model.book.TxtPreview

interface LocalBookRepository {
    /** Checks the managed original without changing reading data. */
    suspend fun isOriginalAvailable(bookId: BookId): Boolean = true

    suspend fun prepare(uri: String, progress: (String) -> Unit = {}): TxtPreview
    suspend fun prepareEncoding(bookId: BookId): TxtPreview
    suspend fun prepareReplacement(bookId: BookId, uri: String): TxtPreview
    suspend fun rebuildToc(bookId: BookId, rule: String)
    suspend fun previewToc(bookId: BookId, rule: String): List<String>
    suspend fun setReplacementsEnabled(bookId: BookId, enabled: Boolean)
    suspend fun textRange(bookId: BookId, revision: String, start: Long, end: Long): String
    suspend fun export(bookId: BookId, uri: String)
    suspend fun preview(token: String, charset: String?): TxtPreview
    suspend fun commit(token: String, charset: String?, progress: (String) -> Unit = {}): TxtImportResult
    suspend fun discard(token: String)
    suspend fun position(bookId: BookId): ReadingLocator?

    /** Claim progress ownership for this book. Existing accepted positions remain available. */
    fun openPositionSession(bookId: BookId): ReadingPositionSession

    /** Legacy writes are accepted only until a reader claims ownership with openPositionSession. */
    suspend fun savePosition(bookId: BookId, locator: ReadingLocator)
    fun recordPosition(bookId: BookId, locator: ReadingLocator)
    suspend fun resolve(bookId: BookId, locator: ReadingLocator): ReadingLocator?
    suspend fun length(bookId: BookId): Long? = null
    suspend fun locateFraction(bookId: BookId, fraction: Double): ReadingLocator? = null
    suspend fun resolveAll(bookId: BookId, locators: List<ReadingLocator>): List<ReadingLocator?> =
        locators.map { resolve(bookId, it) }
}
