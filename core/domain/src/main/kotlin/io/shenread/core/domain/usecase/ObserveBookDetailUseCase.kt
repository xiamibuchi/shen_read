package io.shenread.core.domain.usecase

import io.shenread.core.contracts.repository.BookRepository
import io.shenread.core.contracts.repository.PrivacyRepository
import io.shenread.core.model.book.Book
import io.shenread.core.model.book.BookId
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import javax.inject.Inject

class ObserveBookDetailUseCase @Inject constructor(
    private val bookRepository: BookRepository,
    private val privacy: PrivacyRepository? = null,
) {
    operator fun invoke(bookId: BookId): Flow<Book?> = combine(
        bookRepository.observeBook(bookId),
        privacy?.observeBookPrivate(bookId) ?: flowOf(false),
        privacy?.unlocked ?: flowOf(true),
    ) { book, private, unlocked -> if (private && !unlocked) null else book }
}
