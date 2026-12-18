package io.shenread.core.data.mapper

import io.shenread.core.database.entity.BookChapterEntity
import io.shenread.core.model.book.BookChapter
import io.shenread.core.model.book.BookId
import io.shenread.core.model.book.ChapterContent

internal fun BookChapterEntity.toChapter(): BookChapter = BookChapter(
    bookId = BookId(bookUrl),
    index = chapterIndex,
    title = title,
    isVolume = isVolume,
    url = url,
    isVip = isVip,
    isPay = isPay,
    updateTime = updateTime,
)

internal fun BookChapter.toEntity(): BookChapterEntity = BookChapterEntity(
    bookUrl = bookId.value,
    chapterIndex = index,
    title = title,
    isVolume = isVolume,
    url = url,
    isVip = isVip,
    isPay = isPay,
    updateTime = updateTime,
)

/** 正文缓存的业务键：与旧库一样用 bookUrl + index 定位，避免自增 id 漂移。 */
internal fun contentCacheKey(bookId: BookId, chapterIndex: Int): String = "${bookId.value}#$chapterIndex"

internal fun buildChapterContent(chapter: BookChapter, text: String): ChapterContent = ChapterContent(
    chapter = chapter,
    text = text,
    hasImage = text.contains("<img", ignoreCase = true) || text.contains("!["),
    revision = java.security.MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") {
        "%02x".format(it)
    },
)
