package io.shenread.core.data.repository

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import io.shenread.core.common.di.IoDispatcher
import io.shenread.core.contracts.repository.BookRepository
import io.shenread.core.contracts.repository.ChapterRepository
import io.shenread.core.contracts.repository.LocalPublicationRepository
import io.shenread.core.contracts.repository.PrivacyRepository
import io.shenread.core.contracts.repository.WebBook
import io.shenread.core.contracts.repository.WebChapter
import io.shenread.core.contracts.repository.WebHandoff
import io.shenread.core.contracts.repository.WebPageImage
import io.shenread.core.contracts.repository.WebReadingRepository
import io.shenread.core.contracts.repository.WebTextSpan
import io.shenread.core.contracts.repository.WebTocEntry
import io.shenread.core.data.sync.ProgressSyncJournal
import io.shenread.core.epub.EpubEngines
import io.shenread.core.epub.EpubSpeechBooks
import io.shenread.core.model.book.Book
import io.shenread.core.model.book.BookId
import io.shenread.core.model.book.ChapterBody
import io.shenread.core.model.book.ChapterContent
import io.shenread.core.model.book.ReadingLocator
import io.shenread.core.model.book.ReadingSource
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.IOException
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton

/** No reader ownership is claimed by browsing. Handoff is an explicit, version-checked action. */
@Singleton
class DeviceWebReadingRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val books: BookRepository,
    private val chapters: ChapterRepository,
    private val publications: LocalPublicationRepository,
    private val positions: ManagedLocalBookRepository,
    @IoDispatcher private val io: CoroutineDispatcher,
    private val chapterSources: ChapterSourceRepository,
    private val privacy: PrivacyRepository? = null,
    private val pageBooks: ManagedLocalPublicationRepository,
    private val progressJournal: ProgressSyncJournal,
) : WebReadingRepository {
    private val epubLock = Mutex()
    private val pageImageLock = Mutex()

    override suspend fun books(): List<WebBook> = withContext(io) {
        books.observeBookshelf().first()
            .filter { webReadable(it.origin, it.type) }.take(MAX_BOOKS)
            .map { WebBook(it.id.value, it.name, it.author, it.origin) }
    }

    override suspend fun read(id: String, chapter: Int?, offset: Long?): WebChapter = withContext(io) {
        val book = readableBook(id)
        val base =
            positions.position(book.id) ?: if (chapter == null && offset == null) resumeIfUnread(book.id) else null
        val format = book.webFixedFormat()
        if (format != null) {
            val index =
                chapter ?: base?.takeIf { pageBooks.matchesPageRevision(book.id, it.revision) }?.chapterIndex ?: 0
            val page = requireNotNull(fixedContent(book.id, index).body.fixedWebPage())
            WebChapter(
                book.web(), format, emptyList(), page.index, "", page.revision, 0, 0, 0, base,
                pageCount = page.count,
            )
        } else if (book.origin == "loc_book:epub") {
            readEpub(book, chapter, offset, base)
        } else {
            withTimeout(READ_TIMEOUT_MS) { readText(book, chapter, offset, base) }
        }
    }

    override suspend fun pageImage(id: String, page: Int, revision: String): WebPageImage = withContext(io) {
        pageImageLock.withLock {
            val book = readableBook(id)
            require(book.webFixedFormat() != null && pageBooks.matchesPageRevision(book.id, revision)) {
                "页面版本已变化，请重新打开图书"
            }
            val body = fixedContent(book.id, page).body
            require(body.fixedWebPage()?.revision == revision) { "页面版本已变化，请重新打开图书" }
            val image = body.toWebPageImage()
            readableBook(id)
            require(pageBooks.matchesPageRevision(book.id, revision)) { "页面版本已变化，请重新打开图书" }
            image
        }
    }

    private suspend fun fixedContent(id: BookId, index: Int): ChapterContent =
        requireNotNull(chapters.getContent(id, index)) { "页码超出范围或页面已丢失" }

    private suspend fun readableBook(id: String): Book {
        val book = requireNotNull(books.getBook(BookId(id))) { "图书已不存在" }
        require(privacy?.observeBookPrivate(book.id)?.first() != true || privacy.unlocked.value) { "私密内容已锁定" }
        require(webReadable(book.origin, book.type)) {
            "此格式暂不支持网页阅读，可在手机中阅读或传送原件"
        }
        return book
    }

    private suspend fun readText(book: Book, chapter: Int?, offset: Long?, base: ReadingLocator?): WebChapter {
        var list = chapters.observeChapters(book.id).first().filterNot { it.isVolume }
        if (list.isEmpty() && !book.isLocal) {
            chapters.syncChapters(book.id)
            list = chapters.observeChapters(book.id).first().filterNot { it.isVolume }
        }
        val saved = base?.takeIf {
            book.isLocal ||
                it.sourceKey == ReadingSource.key(book.origin, book.sourceBookUrl)
        }
        val index = chapter ?: saved?.chapterIndex?.takeIf { at -> list.any { it.index == at } }
            ?: list.firstOrNull()?.index ?: error("图书没有目录")
        require(list.any { it.index == index }) { "已到章节边界" }
        val resume = offset ?: if (chapter == null) saved?.offsetInChapter ?: 0 else 0
        val content = requireNotNull(chapters.getContentWindow(book.id, index, resume)) { "正文暂时无法读取" }
        require(content.body is ChapterBody.Text) { "此章节不是文字正文，请在手机中打开" }
        return WebChapter(
            book.web(),
            if (book.isLocal) "txt" else "network-text",
            list.map { WebTocEntry(it.index, it.title) },
            index,
            content.originalText, webRevision(content, book.isLocal), content.windowOffset, content.chapterLength,
            resume.coerceIn(content.windowOffset, content.windowOffset + content.originalText.length), base,
        )
    }

    private suspend fun readEpub(book: Book, chapter: Int?, offset: Long?, base: ReadingLocator?): WebChapter =
        epubLock.withLock {
            val epub = requireNotNull(publications.epub(book.id)) { "EPUB 原件暂时无法读取" }
            EpubEngines.create(
                context,
            ).open(epub.path, prepareReading = false, revision = epub.revision).use { session ->
                require(session.reflowable) { "固定版式 EPUB 暂不支持网页阅读" }
                val order = session.metadata.readingOrder
                val savedIndex = base?.epub?.href?.substringBefore('#')?.let { href ->
                    order.indexOfFirst { it.href.substringBefore('#') == href }.takeIf { it >= 0 }
                }
                val index = chapter ?: savedIndex ?: 0
                require(index in order.indices) { "已到章节边界" }
                requireNotNull(EpubSpeechBooks.acquire(epub.path, epub.revision)).use { lease ->
                    val content = lease.chapter(index)
                    val saved = base?.epub
                    val resume =
                        offset ?: if (chapter == null && saved != null) content.offsetOf(saved).toLong() else 0L
                    WebChapter(
                        book.web(), "epub",
                        order.mapIndexed { i, location ->
                            WebTocEntry(i, location.title ?: "第 ${i + 1} 节")
                        },
                        index, content.text, epub.revision, 0, content.text.length.toLong(),
                        resume.coerceIn(0, content.text.length.toLong()), base,
                        content.spans.map { WebTextSpan(it.start, it.end, it.location) },
                        null,
                        "网页按需加载当前章的受检图文、样式与字体；原书脚本和外部网站资源不运行。",
                        order[index].href.substringBefore('#'),
                    )
                }
            }
        }

    override suspend fun handoff(id: String, request: WebHandoff): ReadingLocator = handoffAtomic(id, request)

    internal suspend fun handoffAtomic(
        id: String,
        request: WebHandoff,
        publish: Boolean = true,
        onCommitted: suspend (ReadingLocator) -> Unit = {},
    ): ReadingLocator = withContext(io) {
        val prepared = preparePosition(id, request)
        positions.acceptWebHandoff(
            BookId(id),
            request.basePosition,
            prepared.locator,
            prepared.validate,
            { onCommitted(prepared.locator) },
            publish = publish,
        )
        prepared.locator
    }

    internal suspend fun locate(id: String, request: WebHandoff): ReadingLocator = preparePosition(id, request).locator

    internal suspend fun resumeIfUnread(id: BookId): ReadingLocator? {
        if (positions.position(id) != null) return null
        val journal = progressJournal.state(id) ?: return null
        val event = WebProgressProtocol.openingCandidate(journal) ?: return null
        return try {
            val book = readableBook(id.value)
            val validate: suspend () -> Unit = if (book.isLocal) {
                preparePeerValidation(id.value, event.locator)
            } else {
                progressJournal.requireCompatible(id, event.locator)
                suspend { progressJournal.requireCompatible(id, event.locator) }
            }
            positions.acceptWebHandoff(id, null, event.locator, validate, {
                val fresh = progressJournal.checked(id, journal, journal.positionHeadIds)
                progressJournal.accept(id, fresh, event)
            }, publish = false)
            event.locator
        } catch (_: IllegalArgumentException) {
            null
        } catch (_: IllegalStateException) {
            null
        } catch (_: IOException) {
            null
        }
    }

    internal suspend fun prepareBrowserChoice(
        id: String,
        request: WebHandoff,
        chosen: ReadingLocator,
    ): suspend () -> Unit {
        val prepared = preparePosition(id, request)
        val actual = prepared.locator
        require(
            actual.revision == chosen.revision && actual.sourceKey == chosen.sourceKey &&
                actual.chapterIndex == chosen.chapterIndex && actual.offset == chosen.offset &&
                actual.offsetInChapter == chosen.offsetInChapter && actual.epub?.href == chosen.epub?.href &&
                actual.epub?.highlight == chosen.epub?.highlight,
        ) { "正文或来源已变化，此历史位置不能直接采用" }
        return prepared.validate
    }

    internal suspend fun validatePeerLocator(id: String, locator: ReadingLocator) {
        preparePeerValidation(id, locator).invoke()
    }

    /** Expensive EPUB parsing is outside Room; the returned record/revision fence acquires no renderer lock. */
    internal suspend fun preparePeerValidation(id: String, locator: ReadingLocator): suspend () -> Unit {
        require(locator.offset >= 0 && locator.chapterIndex >= 0 && locator.sourceKey == null) { "阅读位置无效或来源不匹配" }
        val book = requireNotNull(books.getBook(BookId(id))) { "图书已不存在" }
        if (book.webFixedFormat() != null) {
            readableBook(id)
            val validate = pageBooks.prepareFixedPosition(book.id, locator)
            return {
                readableBook(id)
                validate()
            }
        }
        if (book.origin == "loc_book:epub") {
            val epub = requireNotNull(publications.epub(book.id)) { "EPUB 原件无法读取" }
            require(epub.revision == locator.revision) { "正文版本已变化" }
            val location = requireNotNull(locator.epub) { "EPUB 阅读位置缺少原件坐标" }
            epubLock.withLock {
                val engine = EpubEngines.create(context)
                engine.open(epub.path, prepareReading = false, revision = epub.revision).use { session ->
                    require(
                        session.reflowable && session.metadata.readingOrder.any {
                            it.href.substringBefore('#') == location.href.substringBefore('#')
                        },
                    ) { "EPUB 阅读位置不属于可重排正文" }
                }
            }
            require((location.progression ?: 0.0) in 0.0..1.0 && (location.totalProgression ?: 0.0) in 0.0..1.0) {
                "EPUB 阅读位置超出正文范围"
            }
        } else {
            val resolved = requireNotNull(positions.resolve(book.id, locator)) { "阅读位置无法对应本机正文" }
            val sameChapter = resolved.chapterIndex == locator.chapterIndex
            val sameOffset = resolved.offsetInChapter == locator.offsetInChapter
            require(
                resolved.revision == locator.revision && resolved.offset == locator.offset &&
                    sameChapter && sameOffset,
            ) {
                "阅读位置超出本机正文范围"
            }
        }
        return {
            val fresh = requireNotNull(books.getBook(book.id)) { "图书已不存在" }
            require(fresh.origin == book.origin && fresh.sourceBookUrl == book.sourceBookUrl) { "图书来源已变化" }
            if (locator.epub != null) {
                require(publications.epub(book.id)?.revision == locator.revision) { "正文版本已变化" }
            } else {
                val resolved = requireNotNull(positions.resolve(book.id, locator)) { "本机正文已变化" }
                require(
                    resolved.revision == locator.revision && resolved.offset == locator.offset &&
                        resolved.chapterIndex == locator.chapterIndex &&
                        resolved.offsetInChapter == locator.offsetInChapter,
                ) {
                    "正文版本或坐标已变化"
                }
            }
        }
    }

    private data class PreparedPosition(val locator: ReadingLocator, val validate: suspend () -> Unit)

    private suspend fun preparePosition(id: String, request: WebHandoff): PreparedPosition {
        require(request.offset >= 0 && request.chapter >= 0) { "阅读位置无效" }
        val book = readableBook(id)
        if (book.webFixedFormat() != null) {
            require(request.offset == 0L) { "页面位置无效" }
            val page = requireNotNull(fixedContent(book.id, request.chapter).body.fixedWebPage())
            require(page.revision == request.revision) { "正文版本已变化，请重新打开图书" }
            return PreparedPosition(page.webLocator()) {
                readableBook(id)
                require(pageBooks.matchesPageRevision(book.id, page.revision)) { "正文版本已变化" }
            }
        }
        val content = read(id, request.chapter, request.offset)
        require(content.revision == request.revision) { "正文版本已变化，请重新打开图书" }
        require(request.offset in content.windowStart..content.windowStart + content.text.length) { "位置超出正文范围" }
        val localOffset = (request.offset - content.windowStart).toInt()
        val quote = content.text.substring(localOffset, minOf(content.text.length, localOffset + QUOTE_CHARS))
        val title = content.chapters.first { it.index == content.index }.title
        val locator = if (content.format in TEXT_FORMATS) {
            val raw = requireNotNull(chapters.getContentWindow(BookId(id), content.index, request.offset))
            require(webRevision(raw, content.format == "txt") == request.revision) { "正文版本已变化，请重新打开图书" }
            ReadingLocator(
                raw.revision,
                raw.canonicalStart + request.offset,
                content.index,
                offsetInChapter = request.offset,
                quote = quote,
                chapterTitle = title,
                chapterUrl = raw.chapter.url,
                sourceKey = raw.sourceKey,
            )
        } else {
            val span = content.spans.lastOrNull { it.start <= localOffset } ?: error("本节没有可靠的文字锚点")
            val at = localOffset.coerceIn(span.start, span.end)
            val end = minOf(span.end, at + QUOTE_CHARS)
            val location = span.location.copy(
                highlight = content.text.substring(at, end),
                before = content.text.substring(maxOf(span.start, at - CONTEXT_CHARS), at),
                after = content.text.substring(end, minOf(span.end, end + CONTEXT_CHARS)),
                textOffset = at - span.start,
            )
            ReadingLocator(
                content.revision,
                request.offset,
                content.index,
                resource = "epub-v1",
                epub = location,
                quote = quote,
                chapterTitle = title,
            )
        }
        return PreparedPosition(locator) {
            if (content.format == "network-text") {
                val cached = requireNotNull(chapterSources.cached(BookId(id), content.index)) { "正文缓存已变化，请重新打开" }
                require(webRevision(cached, false) == request.revision) { "正文或来源已变化，请重新打开图书" }
            } else if (content.format == "txt") {
                require(positions.resolve(BookId(id), locator)?.revision == locator.revision) { "正文版本已变化" }
            } else {
                require(publications.epub(BookId(id))?.revision == locator.revision) { "正文版本已变化" }
            }
        }
    }

    private fun Book.web() = WebBook(id.value, name, author, origin)
    private fun webRevision(content: ChapterContent, local: Boolean): String = if (local) {
        content.revision
    } else {
        val identity = listOf(content.revision, content.sourceKey, content.chapter.url).joinToString("\u0000")
        MessageDigest.getInstance("SHA-256").digest(
            identity.toByteArray(Charsets.UTF_8),
        ).joinToString("") { "%02x".format(it) }
    }
    private companion object {
        const val MAX_BOOKS = 200
        const val QUOTE_CHARS = 64
        const val CONTEXT_CHARS = 32
        const val READ_TIMEOUT_MS = 25_000L
        val TEXT_FORMATS = setOf("txt", "network-text")
    }
}
