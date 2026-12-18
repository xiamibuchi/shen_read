package io.shenread.core.domain.usecase

import io.shenread.core.contracts.repository.BookRepository
import io.shenread.core.contracts.source.SourceParser
import io.shenread.core.model.book.*
import io.shenread.core.model.book.BookId
import io.shenread.core.model.source.SearchHit
import javax.inject.Inject

/**
 * 换源：把书的 `origin` 指向新书源，并作废旧章节缓存。
 *
 * 两步都必须做：
 * 1. 更新 `origin` —— 之后取目录/正文靠它找 `BookSource` 的规则
 * 2. 清空章节与正文缓存 —— 旧章节属于旧站点，留着会显示上一个站的内容
 *
 * 书籍 Id 保持不变；sourceBookUrl 保存新源详情地址。
 * 更新地址和清空缓存由 Repository 在同一事务中完成。
 */
class ChangeBookSourceUseCase @Inject constructor(
    private val bookRepository: BookRepository,
    private val sources: io.shenread.core.contracts.repository.BookSourceRepository,
    private val parser: SourceParser,
) {

    suspend operator fun invoke(
        currentBookId: BookId,
        hit: SearchHit,
        options: SourceMigrationOptions = SourceMigrationOptions(),
    ): BookId {
        val book = bookRepository.getBook(currentBookId) ?: return currentBookId
        check(!book.isLocal) { "本地资源不支持书源替换" }
        val source = checkNotNull(sources.getSource(hit.sourceUrl)) { "目标书源已不存在" }
        check(source.enabled) { "目标书源已禁用" }
        check((hit.result.type?.sourceValue ?: source.type) == book.type.sourceValue) { "只能切换到同类型条目" }
        val target = book.copy(
            sourceBookUrl = hit.result.bookUrl,
            name = hit.result.name,
            author = hit.result.author.ifBlank { book.author },
            origin = hit.sourceUrl,
            coverUrl = hit.result.coverUrl ?: book.coverUrl,
            updatedAt = System.currentTimeMillis(),
        )
        val tocUrl = parser.tocPageUrl(source, target.sourceBookUrl) ?: target.sourceBookUrl
        val toc = parser.toc(source, tocUrl, target).ifEmpty {
            if (book.type ==
                BookType.FILE
            ) {
                listOf(io.shenread.core.model.source.TocChapter(target.name, tocUrl))
            } else {
                emptyList()
            }
        }
        check(toc.any { !it.isVolume }) { "目标来源没有可用章节，原来源已保留" }
        val directory = toc.mapIndexed { index, item ->
            BookChapter(book.id, index, item.title, item.isVolume, item.url, item.isVip, item.isPay, item.updateTime)
        }
        if (book.type in setOf(BookType.AUDIO, BookType.VIDEO, BookType.FILE)) {
            val chapter = ChapterTitleMatch.candidates(directory, book.lastReadChapterTitle).singleOrNull()
                ?: directory.first { !it.isVolume }
            val body = parser.contentWithContext(source, requireNotNull(chapter.url), target, chapter).body
            check(
                when (book.type) {
                    BookType.AUDIO -> body is ChapterBody.Media && !body.video && body.url.isNotBlank()
                    BookType.VIDEO -> body is ChapterBody.Media && body.video && body.url.isNotBlank()
                    BookType.FILE -> body is ChapterBody.File && body.url.isNotBlank()
                    else -> false
                },
            ) { "目标来源未能取得对应资源，原来源已保留" }
        }
        check(sources.getSource(source.url) == source) { "目标书源规则已变化，请重新选择" }

        val migrated = target.copy(totalChapterCount = directory.size)
        if (options == SourceMigrationOptions()) {
            bookRepository.changeSource(migrated, book, directory)
        } else {
            bookRepository.changeSource(migrated, book, directory, options)
        }

        return currentBookId
    }
}
