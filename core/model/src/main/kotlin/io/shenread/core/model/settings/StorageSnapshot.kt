package io.shenread.core.model.settings

import io.shenread.core.model.book.BookId

enum class StorageKind { CHAPTERS, IMAGES, MEDIA, TEMPORARY }

data class BookStorage(val id: BookId, val name: String, val bytes: Long, val chapters: Int)

data class StorageSnapshot(
    val chapterBytes: Long = 0,
    val imageBytes: Long = 0,
    val mediaBytes: Long = 0,
    val temporaryBytes: Long = 0,
    val localAssetBytes: Long = 0,
    val books: List<BookStorage> = emptyList(),
) {
    val cacheBytes: Long get() = chapterBytes + imageBytes + mediaBytes + temporaryBytes
}
