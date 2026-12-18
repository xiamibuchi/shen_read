package io.shenread.core.domain.usecase

import io.shenread.core.contracts.repository.BookRepository
import io.shenread.core.model.book.BookId
import javax.inject.Inject

/**
 * 更新阅读进度。
 *
 * 单独抽成 UseCase 而不是让 ViewModel 直接调 Repository：
 * 后续需要在此处追加「记录阅读时长」「触发跨设备同步入队」时，
 * 只需改这一处，不动任何 UI 代码。
 */
class UpdateReadingProgressUseCase @Inject constructor(private val bookRepository: BookRepository) {
    suspend operator fun invoke(bookId: BookId, chapterTitle: String?, readAt: Long) {
        bookRepository.updateProgress(bookId, chapterTitle, readAt)
    }
}
