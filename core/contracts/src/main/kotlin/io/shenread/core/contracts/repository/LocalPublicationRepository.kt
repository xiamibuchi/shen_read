package io.shenread.core.contracts.repository

import io.shenread.core.model.book.BookId
import io.shenread.core.model.book.LocalPublicationPreview
import io.shenread.core.model.book.LocalPublicationResult

interface LocalPublicationRepository {
    /** Checks the managed original without decoding or changing reading data. */
    suspend fun isOriginalAvailable(bookId: BookId): Boolean = true

    /** Metadata from the checked staged bytes, not a second read of the document provider. */
    suspend fun inspectImport(preview: LocalPublicationPreview): io.shenread.core.model.book.Book? = null
    suspend fun canReplace(preview: LocalPublicationPreview, bookId: BookId): Boolean = false
    suspend fun selectReplacement(
        preview: LocalPublicationPreview,
        bookId: BookId,
        expected: io.shenread.core.model.book.Book? = null,
    ): LocalPublicationPreview = error("此格式暂不支持替换原件")
    suspend fun commitIntake(
        preview: LocalPublicationPreview,
        encoding: String?,
        from: io.shenread.core.model.book.Book?,
        options: io.shenread.core.model.book.BookCarryOptions,
        progress: (String) -> Unit = {},
    ): LocalPublicationResult {
        require(from == null && options == io.shenread.core.model.book.BookCarryOptions()) { "此实现不支持携带字段" }
        return commit(preview, encoding, progress)
    }
    suspend fun details(bookId: BookId): io.shenread.core.model.book.PublicationDetails? = null
    suspend fun epub(bookId: io.shenread.core.model.book.BookId): io.shenread.core.model.book.LocalEpub? = null
    suspend fun prepare(uri: String, progress: (String) -> Unit = {}): LocalPublicationPreview
    suspend fun preview(preview: LocalPublicationPreview, encoding: String?): LocalPublicationPreview
    suspend fun commit(
        preview: LocalPublicationPreview,
        encoding: String?,
        progress: (String) -> Unit = {},
    ): LocalPublicationResult
    suspend fun discard(preview: LocalPublicationPreview)
    suspend fun exportOriginal(bookId: BookId, destination: String)
}
