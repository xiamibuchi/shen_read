package io.shenread.core.data.repository

import io.shenread.core.common.di.IoDispatcher
import io.shenread.core.contracts.repository.BookSourceRepository
import io.shenread.core.contracts.repository.ChapterRepository
import io.shenread.core.contracts.source.SourceParser
import io.shenread.core.data.mapper.ChapterBodyCache
import io.shenread.core.data.mapper.buildChapterContent
import io.shenread.core.data.mapper.contentCacheKey
import io.shenread.core.data.mapper.toBook
import io.shenread.core.data.mapper.toChapter
import io.shenread.core.data.mapper.toEntity
import io.shenread.core.data.repository.ManagedLocalBookRepository
import io.shenread.core.database.dao.BookDao
import io.shenread.core.database.dao.ChapterDao
import io.shenread.core.database.entity.BookEntity
import io.shenread.core.database.entity.ChapterContentEntity
import io.shenread.core.model.book.BookChapter
import io.shenread.core.model.book.BookId
import io.shenread.core.model.book.ChapterBody
import io.shenread.core.model.book.ChapterContent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 章节读取：缓存优先。
 *
 * 未缓存时从书源加载；失败返回 null，不写入演示数据。
 * 接口不变，所以阅读器代码届时零改动。
 */
@Singleton
class OfflineFirstChapterRepository @Inject constructor(
    private val chapterDao: ChapterDao,
    private val bookDao: BookDao,
    private val bookSourceRepository: BookSourceRepository,
    private val sourceParser: SourceParser,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
    private val localBooks: ManagedLocalBookRepository,
    private val pageBooks: ManagedLocalPublicationRepository,
    private val chapterSources: ChapterSourceRepository? = null,
    private val changes: io.shenread.core.database.BookChanges,
) : ChapterRepository {

    override fun observeChapters(bookId: BookId): Flow<List<BookChapter>> = changes
        .observe(bookId.value, io.shenread.core.database.BookChangeTopic.CHAPTERS)
        .map { chapterDao.getChapters(bookId.value) }
        .distinctUntilChanged().map { entities -> entities.map { it.toChapter() } }.flowOn(ioDispatcher)

    override suspend fun getContent(bookId: BookId, chapterIndex: Int): ChapterContent? =
        readContent(bookId, chapterIndex)

    override suspend fun getContentForDownload(bookId: BookId, chapterIndex: Int): ChapterContent? =
        readContent(bookId, chapterIndex, preserveNetworkFailure = true)

    private suspend fun readContent(
        bookId: BookId,
        chapterIndex: Int,
        preserveNetworkFailure: Boolean = false,
    ): ChapterContent? = withContext(ioDispatcher) {
        val origin = bookDao.getByUrl(bookId.value)?.origin
        if (chapterSources != null && origin != null && !origin.startsWith("loc_book") &&
            bookDao.getByUrl(bookId.value)?.type == io.shenread.core.model.book.BookType.TEXT.sourceValue
        ) {
            return@withContext chapterSources.read(bookId, chapterIndex)
        }
        check(
            origin !in
                setOf(ManagedLocalPublicationRepository.EPUB_ORIGIN, ManagedLocalPublicationRepository.MOBI_ORIGIN),
        ) {
            "请在图文阅读器中阅读此书，暂不支持纯文本正文操作"
        }
        if (origin in setOf(
                ManagedLocalPublicationRepository.ORIGIN,
                ManagedLocalPublicationRepository.CBR_ORIGIN,
                ManagedLocalPublicationRepository.RAR_ORIGIN,
                ManagedLocalPublicationRepository.SEVEN_ZIP_ORIGIN,
                ManagedLocalPublicationRepository.PDF_ORIGIN,
                ManagedLocalPublicationRepository.AZW4_ORIGIN,
                ManagedLocalPublicationRepository.MEDIA_ORIGIN,
            )
        ) {
            val chapter = chapterDao.getChapter(bookId.value, chapterIndex)?.toChapter() ?: return@withContext null
            // Preserve actionable local-file errors; LoadChapterUseCase presents them as Result failures.
            pageBooks.content(bookId, chapter)
        } else {
            getCachedOrSourceContent(bookId, chapterIndex, preserveNetworkFailure)
        }
    }

    private suspend fun getCachedOrSourceContent(
        bookId: BookId,
        chapterIndex: Int,
        preserveNetworkFailure: Boolean = false,
    ): ChapterContent? = try {
        withContext(ioDispatcher) {
            var chapter = chapterDao.getChapter(bookId.value, chapterIndex)?.toChapter()
                ?: return@withContext null
            val book = bookDao.getByUrl(bookId.value) ?: return@withContext null

            if (book.origin.startsWith("loc_book")) {
                return@withContext localBooks.content(bookId, chapterIndex, 0)
                    ?: chapterDao.getContent(contentCacheKey(bookId, chapterIndex))?.let {
                        ChapterContent(chapter, it.content, isLocal = true, applyReplacements = false)
                    }
            }

            val cacheKey = contentCacheKey(bookId, chapterIndex)
            // 缓存是「净化前」写入的老数据时，里面有 <p>/&nbsp; 这类残留，
            // 直接给阅读器会满屏标签。检测到就当作没缓存，重新抓一遍（自愈）。
            val cached = chapterDao.getContent(cacheKey)?.content?.let(ChapterBodyCache::decode)
                ?.takeUnless {
                    it is ChapterBody.Text &&
                        (looksUnformatted(it.text) || it.text.contains(LEGACY_DEMO_MARKER))
                }
            // 只缓存有效正文，失败由上层显示错误。
            val text = cached
                ?: (
                    loadFromSource(book, chapter).let { parsed ->
                        chapter = updateSourceTitle(book, chapter, parsed.title)
                        parsed.body
                    }?.takeIf {
                        it !is ChapterBody.Text || it.text.isNotBlank()
                    } ?: return@withContext null
                    ).also { loaded ->
                    val accepted = chapterDao.cacheIfSourceCurrent(
                        ChapterContentEntity(
                            cacheKey = cacheKey,
                            bookUrl = bookId.value,
                            chapterIndex = chapterIndex,
                            content = ChapterBodyCache.encode(loaded),
                            cachedAt = System.currentTimeMillis(),
                        ),
                        book.origin,
                        book.sourceBookUrl.ifBlank { book.bookUrl },
                        book.type,
                    )
                    if (!accepted) return@withContext null
                }
            if (text is ChapterBody.Text) {
                buildChapterContent(chapter, text.text).copy(
                    sourceKey = io.shenread.core.model.book.ReadingSource.key(
                        book.origin,
                        book.sourceBookUrl.ifBlank { book.bookUrl },
                    ),
                )
            } else {
                ChapterContent(
                    chapter,
                    "",
                    body = text,
                    applyReplacements = false,
                    sourceKey = io.shenread.core.model.book.ReadingSource.key(
                        book.origin,
                        book.sourceBookUrl.ifBlank { book.bookUrl },
                    ),
                )
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: io.shenread.core.contracts.source.TransientNetworkException) {
        if (preserveNetworkFailure) throw e
        null
    } catch (_: Exception) {
        // 正文读取失败不应该让阅读器崩溃，交由上层展示错误态
        null
    }

    override suspend fun cacheChapters(bookId: BookId, chapters: List<BookChapter>) {
        withContext(ioDispatcher) {
            chapterDao.upsertChapters(chapters.map { it.toEntity() })
        }
    }

    override suspend fun getContentWindow(bookId: BookId, chapterIndex: Int, offset: Long): ChapterContent? =
        if (bookDao.getByUrl(bookId.value)?.let {
                it.origin.startsWith("loc_book") &&
                    it.origin !in
                    setOf(
                        ManagedLocalPublicationRepository.ORIGIN,
                        ManagedLocalPublicationRepository.CBR_ORIGIN,
                        ManagedLocalPublicationRepository.RAR_ORIGIN,
                        ManagedLocalPublicationRepository.SEVEN_ZIP_ORIGIN,
                        ManagedLocalPublicationRepository.EPUB_ORIGIN,
                        ManagedLocalPublicationRepository.MOBI_ORIGIN,
                        ManagedLocalPublicationRepository.PDF_ORIGIN,
                        ManagedLocalPublicationRepository.AZW4_ORIGIN,
                    )
            } ==
            true
        ) {
            localBooks.content(bookId, chapterIndex, offset) ?: getContent(bookId, chapterIndex)
        } else {
            getContent(bookId, chapterIndex)
        }

    override suspend fun cacheContent(bookId: BookId, chapterIndex: Int, text: String) {
        withContext(ioDispatcher) {
            chapterDao.upsertContent(
                ChapterContentEntity(
                    cacheKey = contentCacheKey(bookId, chapterIndex),
                    bookUrl = bookId.value,
                    chapterIndex = chapterIndex,
                    content = text,
                    cachedAt = System.currentTimeMillis(),
                ),
            )
        }
    }

    override suspend fun clearChapters(bookId: BookId) {
        withContext(ioDispatcher) {
            if (bookDao.getByUrl(bookId.value)?.origin?.startsWith("loc_book") == true) return@withContext
            chapterDao.clearContents(bookId.value)
            chapterDao.deleteChapters(bookId.value)
        }
    }

    override suspend fun clearCachedContent(bookId: BookId) = withContext(ioDispatcher) {
        if (bookDao.getByUrl(bookId.value)?.origin?.startsWith("loc_book") != true) {
            chapterDao.clearContents(bookId.value)
        }
    }

    override suspend fun invalidateContent(bookId: BookId, chapterIndex: Int) = withContext(ioDispatcher) {
        if (bookDao.getByUrl(bookId.value)?.origin?.startsWith("loc_book") != true) {
            chapterDao.clearChapterContent(bookId.value, chapterIndex)
        }
    }

    override suspend fun syncChapters(bookId: BookId): Int = withContext(ioDispatcher) {
        val book = bookDao.getByUrl(bookId.value) ?: return@withContext 0
        if (book.origin.startsWith("loc_book")) return@withContext book.totalChapterCount
        val source = bookSourceRepository.getReadingSource(book.origin) ?: return@withContext 0
        val onlineBook = book.toBook()
        val bookUrl = onlineBook.sourceBookUrl
        // 目录可能在独立页面：先套 ruleBookInfo.tocUrl，拿不到就退回详情页
        val tocPage = if (io.shenread.core.data.source.SourceItemType.isDirectMedia(bookUrl, onlineBook.type)) {
            bookUrl
        } else {
            sourceParser.tocPageUrl(source, bookUrl) ?: bookUrl
        }
        val toc = sourceParser.toc(source, tocPage, onlineBook).ifEmpty {
            if (onlineBook.type == io.shenread.core.model.book.BookType.FILE) {
                listOf(io.shenread.core.model.source.TocChapter(book.name, tocPage))
            } else {
                emptyList()
            }
        }
        if (toc.isEmpty()) return@withContext 0

        // 章节 URL 必须一起入库：取正文时靠它定位，丢了就只能显示占位内容
        val chapters = toc.mapIndexed { index, item ->
            BookChapter(
                bookId = bookId,
                index = index,
                title = item.title,
                url = item.url,
                isVolume = item.isVolume,
                isVip = item.isVip,
                isPay = item.isPay,
                updateTime = item.updateTime,
            )
        }
        chapterDao.syncIfSourceCurrent(
            bookId.value,
            book.origin,
            book.sourceBookUrl.ifBlank { book.bookUrl },
            chapters.map { it.toEntity() },
        )
    }

    /**
     * 从书源取正文。
     *
     * 链路：`Book.origin`（书源 URL）→ 书源表 → `SourceParser` → 规则引擎 → 站点。
     * 返回 null 表示「拿不到」（未配置书源、章节无 URL、网络失败），
     * 由调用方决定降级策略 —— 不能在这里抛异常，否则整章打不开。
     */
    private suspend fun updateSourceTitle(book: BookEntity, chapter: BookChapter, title: String?): BookChapter {
        if (title == null) return chapter
        val updated = chapterDao.updateTitleIfSourceCurrent(
            book.bookUrl,
            chapter.index,
            chapter.url,
            book.origin,
            book.sourceBookUrl.ifBlank { book.bookUrl },
            title,
        )
        return if (updated > 0) chapter.copy(title = title) else chapter
    }

    private suspend fun loadFromSource(
        book: BookEntity,
        chapter: BookChapter,
    ): io.shenread.core.contracts.source.ParsedSourceContent {
        val source = bookSourceRepository.getReadingSource(book.origin)
            ?: return io.shenread.core.contracts.source.ParsedSourceContent(null)
        val chapterUrl = chapter.url ?: return io.shenread.core.contracts.source.ParsedSourceContent(null)
        return sourceParser.contentWithContext(source, chapterUrl, book.toBook(), chapter)
    }

    private companion object {
        /**
         * 「净化前」的正文残留特征。
         *
         * 只认几种明确的标签/实体，不做通用 HTML 解析：
         * 误判的代价只是多抓一次正文，漏判的代价是用户看到满屏 `<p>`。
         */
        val UNFORMATTED_MARKERS = listOf("<p>", "</p>", "<br", "<div", "&nbsp;", "&emsp;", "&ensp;")

        const val LEGACY_DEMO_MARKER = "这是用于验证分页与翻页效果的占位正文第"
    }

    /**
     * 判断缓存正文是否带着「净化前」的 HTML 残留。
     *
     * 只认几种明确的标签/实体特征，不做通用解析：
     * 误判的代价只是多抓一次，漏判的代价是用户看到满屏 `<p>`。
     */
    private fun looksUnformatted(text: String): Boolean = UNFORMATTED_MARKERS.any { text.contains(it) }
}
