package io.shenread.core.domain.usecase

import io.shenread.core.contracts.repository.ChapterRepository
import io.shenread.core.model.book.BookId
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import javax.inject.Inject

/**
 * 章节列表同步。
 *
 * 阅读器打开一本书时需要保证目录可用，否则「下一章」无从谈起。
 * 策略：**先读缓存，缓存为空才联网**，避免每次打开书都打一遍站点。
 */
class SyncChaptersUseCase @Inject constructor(private val chapterRepository: ChapterRepository) {

    suspend operator fun invoke(bookId: BookId, force: Boolean = false): Int {
        if (!force) {
            val cached = chapterRepository.observeChapters(bookId).first()
            if (cached.isNotEmpty()) return cached.size
        }
        return chapterRepository.syncChapters(bookId)
    }
}
