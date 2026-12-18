package io.shenread.core.contracts.repository

import io.shenread.core.model.book.BookChapter
import io.shenread.core.model.book.BookId
import io.shenread.core.model.book.ChapterContent
import kotlinx.coroutines.flow.Flow

/**
 * 章节数据入口。
 *
 * 正文的来源是可替换的：
 * - 本地 txt/epub：直接读文件
 * - 网络书源：走书源解析引擎（P1 阶段接入）
 *
 * 阅读器只依赖本接口，因此引擎接入不会改动任何 UI 代码。
 */
interface ChapterRepository {

    fun observeChapters(bookId: BookId): Flow<List<BookChapter>>

    /** 取正文；未缓存时由实现决定是否触发拉取。 */
    suspend fun getContent(bookId: BookId, chapterIndex: Int): ChapterContent?

    /** Downloading preserves transient network failures for bounded retries; normal reading may return null. */
    suspend fun getContentForDownload(bookId: BookId, chapterIndex: Int): ChapterContent? =
        getContent(bookId, chapterIndex)

    suspend fun getContentWindow(bookId: BookId, chapterIndex: Int, offset: Long): ChapterContent? =
        getContent(bookId, chapterIndex)

    suspend fun cacheChapters(bookId: BookId, chapters: List<BookChapter>)

    /**
     * 从书源拉取目录并缓存。
     *
     * 返回缓存的章节数；拿不到书源返回 0（不抛异常 —— 目录缺失时阅读器
     * 应显示「暂无目录」而不是崩溃）。
     */
    suspend fun syncChapters(bookId: BookId): Int

    /** 直接写入某章正文（本地书导入用，跳过来源）。 */
    suspend fun cacheContent(bookId: BookId, chapterIndex: Int, text: String)

    /**
     * 清空该书的章节与正文缓存。
     *
     * 换源后必须调用：旧章节属于旧书源，留着会让阅读器显示上一个站的内容。
     */
    suspend fun clearChapters(bookId: BookId)

    suspend fun clearCachedContent(bookId: BookId) = Unit

    suspend fun invalidateContent(bookId: BookId, chapterIndex: Int) = Unit
}
