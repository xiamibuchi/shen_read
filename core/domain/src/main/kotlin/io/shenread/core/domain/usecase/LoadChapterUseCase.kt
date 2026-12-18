package io.shenread.core.domain.usecase

import io.shenread.core.contracts.repository.BookRepository
import io.shenread.core.contracts.repository.ChapterRepository
import io.shenread.core.contracts.repository.PrivacyRepository
import io.shenread.core.model.book.BookChapter
import io.shenread.core.model.book.BookId
import io.shenread.core.model.book.ChapterContent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import javax.inject.Inject

/**
 * 章节加载用例。
 *
 * 单章加载返回 [Result] 而不是抛异常：阅读器需要在「本章失败」时停留在当前页
 * 并提示重试，而不是整页崩掉。
 *
 * **替换规则在这里应用**（而不是写缓存时）：用户在读书过程中改了规则要立刻生效，
 * 缓存里存的应该是站点原文。
 */
class LoadChapterUseCase @Inject constructor(
    private val chapterRepository: ChapterRepository,
    private val bookRepository: BookRepository,
    private val applyReplaceRules: ApplyReplaceRulesUseCase,
    private val privacy: PrivacyRepository? = null,
) {

    suspend operator fun invoke(bookId: BookId, chapterIndex: Int, offset: Long = 0): Result<ChapterContent> =
        runCatching {
            if (privacy?.observeBookPrivate(bookId)?.first() == true && privacy.unlocked.value.not()) {
                error("私密内容已锁定")
            }
            if (offset == 0L) {
                chapterRepository.getContent(bookId, chapterIndex)
            } else {
                chapterRepository.getContentWindow(bookId, chapterIndex, offset)
            }
        }.onFailure { if (it is CancellationException) throw it }.mapCatching { content ->
            requireNotNull(content) { "第 ${chapterIndex + 1} 章暂无正文" }
            if (content.body !is io.shenread.core.model.book.ChapterBody.Text) return@mapCatching content
            // File-backed books always expose their own text, including chapter titles.
            if (content.isLocal) return@mapCatching content.copy(applyReplacements = false)
            val book = bookRepository.getBook(bookId)
            val sourceUrl = book?.origin
            if (sourceUrl?.startsWith("loc_book") == true) return@mapCatching content.copy(applyReplacements = false)

            val title =
                applyReplaceRules(content.chapter.title, sourceUrl, ApplyReplaceRulesUseCase.Target.Title, book?.name)
            require(
                !content.applyReplacements || content.chapterLength <= content.originalText.length ||
                    !applyReplaceRules.hasContentRules(sourceUrl, book?.name),
            ) {
                "本章过长，整章替换规则无法在分块模式下保真执行；请在替换规则中关闭本书规则后重试"
            }
            val mapped = if (content.applyReplacements) {
                applyReplaceRules.withMapping(content.text, sourceUrl, book?.name)
            } else {
                content.text to io.shenread.core.model.book.TextOffsetMap()
            }

            content.copy(
                chapter = content.chapter.copy(title = title),
                text = mapped.first,
                offsetMap = mapped.second,
                body = io.shenread.core.model.book.ChapterBody.Text(mapped.first),
            )
        }.onFailure { if (it is CancellationException) throw it }

    /** 章节目录作为冷流暴露，由 ViewModel 决定订阅时机与取消策略。 */
    fun observeChapters(bookId: BookId): Flow<List<BookChapter>> = chapterRepository.observeChapters(bookId)
}
