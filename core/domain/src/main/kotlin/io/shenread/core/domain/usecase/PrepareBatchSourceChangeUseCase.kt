package io.shenread.core.domain.usecase

import io.shenread.core.contracts.repository.BookRepository
import io.shenread.core.model.book.*
import kotlinx.coroutines.flow.first
import javax.inject.Inject

class PrepareBatchSourceChangeUseCase @Inject constructor(
    private val books: BookRepository,
    private val findAlternatives: FindAlternativeSourcesUseCase,
) {
    suspend operator fun invoke(ids: Set<BookId>? = null, pendingOnly: Boolean = false): BatchSourcePreview {
        val records = books.observeReadingRecords().first()
            .filter {
                !it.isLocal &&
                    (!pendingOnly || it.origin == IMPORTED_LIST_ORIGIN) &&
                    (ids == null || it.id in ids)
            }
        val items = records.map { book ->
            runCatching { findAlternatives(books.getBook(book.id) ?: return@map BatchSourcePreviewItem(book)) }
                .fold(
                    onSuccess = { hits ->
                        BatchSourcePreviewItem(
                            book,
                            hits.map(::BatchSourceCandidate),
                            status = if (hits.isEmpty()) BatchSourceStatus.NOT_FOUND else BatchSourceStatus.MATCHED,
                        )
                    },
                    onFailure = { BatchSourcePreviewItem(book, status = BatchSourceStatus.FAILED) },
                )
        }
        return BatchSourcePreview(items, pendingOnly = pendingOnly)
    }

    private companion object {
        const val IMPORTED_LIST_ORIGIN = "imported-list"
    }
}
