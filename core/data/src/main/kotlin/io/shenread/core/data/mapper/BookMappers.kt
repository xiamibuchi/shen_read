package io.shenread.core.data.mapper

import io.shenread.core.database.entity.BookEntity
import io.shenread.core.model.book.Book
import io.shenread.core.model.book.BookId
import io.shenread.core.model.book.BookSummary

/**
 * Entity → Domain 映射。
 *
 * 刻意保持为纯函数（无 Android 依赖），这样可以在 JVM 单测里直接验证，
 * 不需要 Robolectric。
 */
internal fun BookEntity.toBook(): Book = Book(
    type = io.shenread.core.model.book.BookType.fromSource(type),
    id = BookId(bookUrl),
    sourceBookUrl = sourceBookUrl.ifBlank { bookUrl },
    name = name,
    author = author,
    origin = origin,
    coverUrl = coverUrl,
    customCoverUrl = customCoverUrl,
    intro = intro,
    groupId = groupId,
    totalChapterCount = totalChapterCount,
    lastReadChapterTitle = lastReadChapterTitle,
    lastReadAt = lastReadAt,
    updatedAt = updatedAt,
)

internal fun BookEntity.toBookSummary(): BookSummary = BookSummary(
    groupId = groupId,
    origin = origin,
    updatedAt = updatedAt,
    type = io.shenread.core.model.book.BookType.fromSource(type),
    id = BookId(bookUrl),
    name = name,
    author = author,
    coverUrl = coverUrl,
    customCoverUrl = customCoverUrl,
    lastReadChapterTitle = lastReadChapterTitle,
)

internal fun Book.toEntity(): BookEntity = BookEntity(
    type = type.sourceValue,
    bookUrl = id.value,
    sourceBookUrl = sourceBookUrl,
    name = name,
    author = author,
    origin = origin,
    coverUrl = coverUrl,
    customCoverUrl = customCoverUrl,
    intro = intro,
    groupId = groupId,
    totalChapterCount = totalChapterCount,
    lastReadChapterTitle = lastReadChapterTitle,
    lastReadAt = lastReadAt,
    updatedAt = updatedAt,
)
