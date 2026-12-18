package io.shenread.core.domain.usecase

import io.shenread.core.contracts.repository.BookRepository
import io.shenread.core.model.book.BookSummary
import io.shenread.core.model.book.BookshelfSort
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import javax.inject.Inject

/**
 * 书架列表用例。
 *
 * 为什么排序放在 UseCase 而不是 Repository：
 * - 「最近阅读优先」是产品规则，不是数据访问细节
 * - Repository 只负责原样取数，排序策略改了不影响数据层
 *
 * 约定（Konsist 检查）：UseCase 只有一个 public `operator fun invoke`。
 */
class ObserveBookshelfUseCase @Inject constructor(private val bookRepository: BookRepository) {
    operator fun invoke(
        groupId: Long = 0,
        sort: Flow<BookshelfSort> = flowOf(BookshelfSort.RECENT_READ),
        readingHistory: Boolean = false,
    ): Flow<List<BookSummary>> = combine(
        if (readingHistory) bookRepository.observeReadingRecords() else bookRepository.observeBookshelf(groupId),
        sort.distinctUntilChanged(),
    ) {
            books,
            order,
        ->
        val sorted = when (order) {
            BookshelfSort.RECENT_READ -> books.sortedByDescending { maxOf(it.lastReadAt ?: 0L, it.addedAt) }

            BookshelfSort.RECENT_UPDATE -> books.sortedByDescending { it.updatedAt }

            BookshelfSort.NAME -> books.sortedWith(
                compareBy({ it.name.lowercase() }, { it.author }),
            )

            BookshelfSort.AUTHOR -> books.sortedWith(compareBy({ it.author.lowercase() }, { it.name }))

            BookshelfSort.MANUAL -> books
        }
        sorted.sortedByDescending { it.pinned }
    }
}
