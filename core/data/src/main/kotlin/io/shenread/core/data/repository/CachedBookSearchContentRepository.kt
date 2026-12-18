package io.shenread.core.data.repository

import androidx.room.withTransaction
import io.shenread.core.common.di.IoDispatcher
import io.shenread.core.contracts.repository.BookSearchContentRepository
import io.shenread.core.data.mapper.ChapterBodyCache
import io.shenread.core.data.mapper.buildChapterContent
import io.shenread.core.data.mapper.contentCacheKey
import io.shenread.core.data.mapper.toChapter
import io.shenread.core.database.ShenReadDatabase
import io.shenread.core.model.book.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton

/** Deliberately has no parser/network dependency. Reading missing cache can never fetch a chapter. */
@Singleton
class CachedBookSearchContentRepository @Inject constructor(
    private val database: ShenReadDatabase,
    private val local: ManagedLocalBookRepository,
    @IoDispatcher private val io: CoroutineDispatcher,
    private val chapterSources: ChapterSourceRepository? = null,
) : BookSearchContentRepository {
    override suspend fun snapshot(bookId: BookId): BookSearchSnapshot = withContext(io) {
        database.withTransaction {
            val book = requireNotNull(database.bookDao().getByUrl(bookId.value)) { "图书已不存在" }
            require(book.type == BookType.TEXT.sourceValue && book.origin !in PUBLICATION_ORIGINS) {
                "此格式请使用对应阅读器的搜索功能"
            }
            val chapters = database.chapterDao().getChapters(bookId.value)
                .map { it.toChapter() }.filterNot { it.isVolume }
            val isLocal = book.origin.startsWith("loc_book")
            val metadata = if (isLocal) emptyList() else database.chapterDao().searchCacheMetadata(bookId.value)
            val source = if (isLocal) {
                null
            } else {
                ReadingSource.key(book.origin, book.sourceBookUrl.ifBlank { book.bookUrl })
            }
            val revision = if (isLocal) {
                localRevision(bookId)
            } else {
                digest(
                    source,
                    chapters.joinToString { "${it.index}:${it.url}:${it.title}" },
                    metadata.toString(),
                    database.chapterSourceDao().all(bookId.value).sortedBy { it.chapterIndex }
                        .joinToString {
                            it.chapterIndex.toString() + ":" + it.token + ":" + it.active + ":" + it.pending
                        },
                )
            }
            BookSearchSnapshot(
                bookId,
                revision,
                source,
                chapters,
                if (isLocal) chapters.map { it.index }.toSet() else metadata.map { it.chapterIndex }.toSet(),
                isLocal,
            )
        }
    }

    override fun read(snapshot: BookSearchSnapshot, chapterIndex: Int, offset: Long): Flow<ChapterContent> = flow {
        val chapter = requireNotNull(snapshot.chapters.find { it.index == chapterIndex }) { "章节目录已变化" }
        require(chapterIndex in snapshot.availableChapters) { "本章尚未缓存，请先下载" }
        val book = requireNotNull(database.bookDao().getByUrl(snapshot.bookId.value)) { "图书已不存在" }
        if (snapshot.isLocal) {
            require(book.origin.startsWith("loc_book") && localRevision(snapshot.bookId) == snapshot.revision) {
                "图书内容已变化，请重新搜索"
            }
            emitAll(readLocal(snapshot, chapterIndex, offset))
        } else {
            val key = ReadingSource.key(book.origin, book.sourceBookUrl.ifBlank { book.bookUrl })
            require(key == snapshot.sourceKey) { "书源已变化，请重新搜索" }
            val cacheKey = contentCacheKey(snapshot.bookId, chapterIndex)
            val bytes = database.chapterDao().contentByteLength(cacheKey)
            require(bytes != null && bytes <= MAX_CACHE_BYTES) { "本章未缓存或缓存过大，请先检查正文" }
            val cache = requireNotNull(database.chapterDao().getContent(cacheKey)) { "本章缓存已清理，请重新搜索" }
            val body = ChapterBodyCache.decode(cache.content) as? ChapterBody.Text
            require(body != null && INVALID_TEXT.none { body.text.contains(it) }) {
                "本章缓存不是可阅读的文字，请先重新下载正文"
            }
            val effective = chapterSources?.cached(snapshot.bookId, chapterIndex)
            emit(effective ?: buildChapterContent(chapter, body.text).copy(sourceKey = key))
        }
    }.flowOn(io)

    private fun readLocal(snapshot: BookSearchSnapshot, index: Int, offset: Long) = flow {
        var position = offset.coerceAtLeast(0)
        var first = true
        do {
            currentCoroutineContext().ensureActive()
            val content = requireNotNull(local.content(snapshot.bookId, index, position)) { "正文不可读取" }
            require(first || content.windowOffset == position) { "正文窗口已变化，请重新搜索" }
            emit(content)
            val next = content.windowOffset + content.originalText.length
            require(next > position || content.chapterLength == 0L) { "正文窗口无效" }
            position = next
            first = false
        } while (position < content.chapterLength)
    }

    override suspend fun isCurrent(snapshot: BookSearchSnapshot): Boolean = try {
        val current = this.snapshot(snapshot.bookId)
        current.revision == snapshot.revision && current.sourceKey == snapshot.sourceKey
    } catch (error: CancellationException) {
        throw error
    } catch (_: IllegalArgumentException) {
        false
    }

    private suspend fun localRevision(book: BookId): String {
        val doc = requireNotNull(database.localDocumentDao().get(book.value)) { "请先打开本地书完成导入" }
        return digest(doc.revision, doc.indexName)
    }
    private fun digest(vararg fields: String?) = MessageDigest.getInstance("SHA-256")
        .digest(fields.joinToString { "${it?.length}:$it" }.toByteArray()).joinToString("") { "%02x".format(it) }

    private companion object {
        const val MAX_CACHE_BYTES = 8 * 1024 * 1024L
        val PUBLICATION_ORIGINS = setOf(
            "loc_book:epub",
            "loc_book:mobi",
            "loc_book:pdf",
            "loc_book:azw4",
            "loc_book:cbz",
            "loc_book:cbr",
            "loc_book:rar",
            "loc_book:7z",
        )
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
