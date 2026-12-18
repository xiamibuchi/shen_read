package io.shenread.core.data.repository

import androidx.room.withTransaction
import io.shenread.core.common.di.IoDispatcher
import io.shenread.core.contracts.repository.BookSourceRepository
import io.shenread.core.contracts.source.SourceParser
import io.shenread.core.data.mapper.*
import io.shenread.core.database.ShenReadDatabase
import io.shenread.core.database.entity.ChapterContentEntity
import io.shenread.core.database.entity.ChapterSourceOverrideEntity
import io.shenread.core.model.book.*
import io.shenread.core.model.source.SearchHit
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.security.MessageDigest
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/** Confirmed per-chapter sources share the normal cache, guarded by an independent generation. */
@Singleton
class ChapterSourceRepository @Inject constructor(
    private val database: ShenReadDatabase,
    private val sources: BookSourceRepository,
    private val parser: SourceParser,
    @IoDispatcher private val io: CoroutineDispatcher,
) {
    fun observe(id: BookId) = database.chapterSourceDao().observe(id.value).map { rows -> rows.map { it.toModel() } }

    suspend fun directory(id: BookId, index: Int, hit: SearchHit): ChapterSourceDirectory = withContext(io) {
        val book = requireNotNull(database.bookDao().getByUrl(id.value)) { "图书已不存在" }
        require(!book.origin.startsWith("loc_book") && book.type == BookType.TEXT.sourceValue) { "仅在线文字书支持本章换源" }
        val chapter = requireNotNull(database.chapterDao().getChapter(id.value, index)) { "章节已不存在" }
        val source = requireNotNull(sources.getSource(hit.sourceUrl)) { "目标书源已不存在" }
        require(source.enabled && source.type == BookType.TEXT.sourceValue) { "目标书源未启用或不是文字书源" }
        val current = database.chapterSourceDao().get(id.value, index)
        val tocUrl = parser.tocPageUrl(source, hit.result.bookUrl) ?: hit.result.bookUrl
        val chapters = parser.toc(
            source,
            tocUrl,
            book.toBook().copy(origin = source.url, sourceBookUrl = hit.result.bookUrl),
        )
        require(chapters.isNotEmpty()) { "目标书源没有可用目录" }
        val original = ChapterSourceOverride(
            id.value, index, chapter.url, chapter.title, book.origin, book.sourceBookUrl.ifBlank { book.bookUrl },
            hit.sourceUrl, hit.result.bookUrl, "", "", current?.token.orEmpty(),
        )
        ChapterSourceDirectory(original, chapters, fingerprint(source.toString()))
    }

    suspend fun preview(directory: ChapterSourceDirectory, targetIndex: Int): ChapterSourcePreview = withContext(io) {
        val target = requireNotNull(directory.chapters.getOrNull(targetIndex)) { "请选择目标章节" }
        val source = requireNotNull(sources.getSource(directory.original.targetOrigin)) { "目标书源已不存在" }
        require(source.enabled && fingerprint(source.toString()) == directory.sourceFingerprint) { "目标书源已变化，请重新选择" }
        require(!target.isVolume) { "卷标题没有正文，请选择章节" }
        val book = requireNotNull(database.bookDao().getByUrl(directory.original.bookId)) { "图书已不存在" }
            .toBook().copy(origin = source.url, sourceBookUrl = directory.original.targetBookUrl)
        val chapter = BookChapter(
            book.id,
            targetIndex,
            target.title,
            url = target.url,
            isVip = target.isVip,
            isPay = target.isPay,
            updateTime = target.updateTime,
        )
        val body = parser.contentWithContext(source, target.url, book, chapter).body as? ChapterBody.Text
            ?: error("目标章节不是可阅读文字")
        require(body.text.isNotBlank() && body.text.length <= MAX_CHAPTER) { "目标正文为空或超过 4 Mi 字符限制" }
        ChapterSourcePreview(directory, targetIndex, body.text)
    }

    suspend fun commit(preview: ChapterSourcePreview) = withContext(io) {
        val candidate = preview.directory
        val original = candidate.original
        val target = requireNotNull(candidate.chapters.getOrNull(preview.targetIndex))
        require(preview.body.isNotBlank() && preview.body.length <= MAX_CHAPTER) { "预览正文无效" }
        database.withTransaction {
            val source = requireNotNull(sources.getSource(original.targetOrigin)) { "目标书源已不存在" }
            require(source.enabled && fingerprint(source.toString()) == candidate.sourceFingerprint) {
                "目标书源已变化，请重新预览"
            }
            checkCurrent(original)
            val row = original.copy(targetChapterUrl = target.url, targetTitle = target.title, token = freshToken())
            database.chapterSourceDao().put(row.toEntity())
            database.chapterDao().upsertContent(
                ChapterContentEntity(
                    contentCacheKey(BookId(row.bookId), row.chapterIndex),
                    row.bookId,
                    row.chapterIndex,
                    ChapterBodyCache.encode(ChapterBody.Text(preview.body)),
                    System.currentTimeMillis(),
                ),
            )
        }
    }

    suspend fun clear(id: BookId, index: Int, expectedToken: String? = null) = withContext(io) {
        database.withTransaction {
            val current = database.chapterSourceDao().get(id.value, index)
            check(expectedToken == null || current != null) { "本章来源已变化，请重新确认" }
            if (current == null) return@withTransaction
            check(expectedToken == null || current.token == expectedToken) { "本章来源已变化，请重新确认" }
            database.chapterSourceDao().put(current.copy(active = false, pending = false, token = freshToken()))
            database.chapterDao().clearChapterContent(id.value, index)
        }
    }

    /** Fetch first, then replace the override and cache together. A failed default source keeps the old body. */
    suspend fun restoreDefault(id: BookId, index: Int, expectedToken: String) = withContext(io) {
        val row = requireNotNull(database.chapterSourceDao().get(id.value, index)) { "本章来源已变化，请重新确认" }
        check(row.token == expectedToken) { "本章来源已变化，请重新确认" }
        val book = requireNotNull(database.bookDao().getByUrl(id.value)) { "图书已不存在" }
        val chapter = requireNotNull(database.chapterDao().getChapter(id.value, index)) { "章节已不存在" }
        val source = requireNotNull(sources.getSource(book.origin)) { "默认书源已删除，请选择其他书源" }
        require(source.enabled && source.type == BookType.TEXT.sourceValue) { "默认书源未启用或不是文字书源" }
        val snapshot = row.toModel().copy(
            baseOrigin = book.origin,
            baseBookUrl = book.sourceBookUrl.ifBlank {
                book.bookUrl
            },
            logicalUrl = chapter.url,
            logicalTitle = chapter.title,
        )
        val rules = fingerprint(source.toString())
        val body = parser.contentWithContext(
            source,
            requireNotNull(chapter.url) { "默认章节地址已不存在" },
            book.toBook(),
            chapter.toChapter(),
        ).body as? ChapterBody.Text
            ?: error("默认章节不是可阅读文字")
        require(body.text.isNotBlank() && body.text.length <= MAX_CHAPTER) { "默认正文为空或过大" }
        database.withTransaction {
            val latest = requireNotNull(sources.getSource(book.origin)) { "默认书源已删除，请选择其他书源" }
            check(latest.enabled && fingerprint(latest.toString()) == rules) { "默认书源已变化，请重新确认" }
            checkCurrent(snapshot)
            database.chapterSourceDao().put(row.copy(active = false, pending = false, token = freshToken()))
            database.chapterDao().upsertContent(
                ChapterContentEntity(
                    contentCacheKey(id, index),
                    id.value,
                    index,
                    ChapterBodyCache.encode(body),
                    System.currentTimeMillis(),
                ),
            )
        }
    }

    suspend fun backup(id: BookId): List<ChapterSourceOverride> = withContext(io) {
        database.chapterSourceDao().all(id.value).map { it.toModel() }
    }

    suspend fun restore(id: BookId, records: List<ChapterSourceOverride>) = withContext(io) {
        require(
            records.size <= MAX_RECORDS && records.map {
                it.chapterIndex
            }.distinct().size == records.size,
        ) { "章节来源备份无效" }
        database.withTransaction {
            val book = requireNotNull(database.bookDao().getByUrl(id.value)) { "请先恢复图书" }
            for (value in records) {
                require(
                    value.chapterIndex >= 0 && value.targetOrigin.length <= MAX_URL &&
                        value.targetChapterUrl.length <= MAX_URL,
                )
                val chapter = database.chapterDao().getChapter(id.value, value.chapterIndex)
                val matches =
                    book.origin == value.baseOrigin && book.sourceBookUrl.ifBlank {
                        book.bookUrl
                    } == value.baseBookUrl &&
                        chapter?.url == value.logicalUrl && chapter?.title == value.logicalTitle
                database.chapterSourceDao().put(
                    value.copy(
                        bookId = id.value,
                        pending = value.pending || !matches,
                        token = freshToken(),
                    ).toEntity(),
                )
                database.chapterDao().clearChapterContent(id.value, value.chapterIndex)
            }
        }
    }

    internal suspend fun cached(id: BookId, index: Int): ChapterContent? = database.withTransaction {
        val book = database.bookDao().getByUrl(id.value) ?: return@withTransaction null
        val chapter = database.chapterDao().getChapter(id.value, index)?.toChapter() ?: return@withTransaction null
        val row = database.chapterSourceDao().get(id.value, index)
        val bytes = database.chapterDao().contentByteLength(contentCacheKey(id, index)) ?: return@withTransaction null
        require(bytes <= MAX_CHAPTER * BYTES_PER_CHAR) { "本章缓存过大，请重新下载" }
        val cached = database.chapterDao().getContent(contentCacheKey(id, index)) ?: return@withTransaction null
        val body = ChapterBodyCache.decode(cached.content) as? ChapterBody.Text ?: return@withTransaction null
        if (INVALID_TEXT.any { body.text.contains(it) }) return@withTransaction null
        content(chapter, body.text, book.origin, book.sourceBookUrl.ifBlank { book.bookUrl }, row?.token.orEmpty())
    }

    internal suspend fun read(id: BookId, index: Int): ChapterContent? = withContext(io) {
        cached(id, index)?.let { return@withContext it }
        val book = database.bookDao().getByUrl(id.value) ?: return@withContext null
        var chapter = database.chapterDao().getChapter(id.value, index)?.toChapter() ?: return@withContext null
        val row = database.chapterSourceDao().get(id.value, index)
        val active = row?.takeIf { it.active && !it.pending }
        val origin = active?.targetOrigin ?: book.origin
        val source = requireNotNull(sources.getSource(origin)) { "本章书源已删除，可恢复默认来源" }
        require(source.enabled) { "本章书源已禁用，可恢复默认来源" }
        val url = active?.targetChapterUrl ?: chapter.url ?: return@withContext null
        val scriptBook = book.toBook().copy(
            origin = origin,
            sourceBookUrl =
                active?.targetBookUrl ?: book.sourceBookUrl.ifBlank { book.bookUrl },
        )
        val scriptChapter = if (active == null) chapter else chapter.copy(title = active.targetTitle, url = url)
        val parsed = parser.contentWithContext(source, url, scriptBook, scriptChapter)
        val body = parsed.body as? ChapterBody.Text ?: return@withContext null
        require(body.text.isNotBlank() && body.text.length <= MAX_CHAPTER) { "章节正文为空或过大" }
        val sourceBookUrl = book.sourceBookUrl.ifBlank { book.bookUrl }
        val accepted = database.withTransaction {
            val stored = database.chapterDao().cacheIfChapterSourceCurrent(
                ChapterContentEntity(
                    contentCacheKey(id, index),
                    id.value,
                    index,
                    ChapterBodyCache.encode(body),
                    System.currentTimeMillis(),
                ),
                book.origin,
                sourceBookUrl,
                chapter.url,
                row?.token.orEmpty(),
            )
            val extractedTitle = parsed.title?.takeIf { it.isNotBlank() }
            if (stored && row == null && extractedTitle != null) {
                database.chapterDao().updateTitleIfSourceCurrent(
                    id.value,
                    index,
                    chapter.url,
                    book.origin,
                    sourceBookUrl,
                    extractedTitle,
                )
                chapter = chapter.copy(title = extractedTitle)
            }
            stored
        }
        if (accepted) content(chapter, body.text, book.origin, sourceBookUrl, row?.token.orEmpty()) else null
    }

    private suspend fun checkCurrent(value: ChapterSourceOverride) {
        val book = requireNotNull(database.bookDao().getByUrl(value.bookId)) { "图书已不存在" }
        val chapter = requireNotNull(database.chapterDao().getChapter(value.bookId, value.chapterIndex)) { "目录已变化" }
        val token = database.chapterSourceDao().get(value.bookId, value.chapterIndex)?.token.orEmpty()
        check(
            book.origin == value.baseOrigin && book.sourceBookUrl.ifBlank { book.bookUrl } == value.baseBookUrl &&
                chapter.url == value.logicalUrl && chapter.title == value.logicalTitle && token == value.token,
        ) {
            "正文或来源已变化，请重新预览"
        }
    }

    private fun content(
        chapter: BookChapter,
        text: String,
        origin: String,
        bookUrl: String,
        token: String,
    ): ChapterContent {
        val content = buildChapterContent(chapter, text)
        return content.copy(
            sourceKey = ReadingSource.key(origin, bookUrl),
            revision = if (token.isEmpty()) content.revision else fingerprint(content.revision + token),
        )
    }

    private fun freshToken() = UUID.randomUUID().toString()
    private fun fingerprint(value: String) = MessageDigest.getInstance("SHA-256").digest(value.toByteArray())
        .joinToString("") { "%02x".format(it) }

    private companion object {
        const val MAX_CHAPTER = 4 * 1024 * 1024
        const val MAX_RECORDS = 100_000
        const val MAX_URL = 8192
        const val BYTES_PER_CHAR = 4L
        val INVALID_TEXT = listOf(
            "<p>",
            "</p>",
            "<br",
            "<div",
            "&nbsp;",
            "&emsp;",
            "&ensp;",
            "这是用于验证分页与翻页效果的占位正文第",
        )
    }
}

internal fun ChapterSourceOverrideEntity.toModel() = ChapterSourceOverride(
    bookId, chapterIndex, logicalUrl, logicalTitle, baseOrigin, baseBookUrl, targetOrigin,
    targetBookUrl, targetChapterUrl, targetTitle, token, active, pending,
)

internal fun ChapterSourceOverride.toEntity() = ChapterSourceOverrideEntity(
    bookId, chapterIndex, logicalUrl, logicalTitle, baseOrigin, baseBookUrl, targetOrigin,
    targetBookUrl, targetChapterUrl, targetTitle, token, active, pending,
)
