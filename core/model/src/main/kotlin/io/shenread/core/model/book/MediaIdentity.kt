package io.shenread.core.model.book

/** A source entry is stable across signed stream URLs, but never across source changes. */
data class MediaIdentity(val sourceKey: String, val entry: String) {
    val key: String get() = ReadingSource.key(sourceKey, entry)

    fun locator(chapter: BookChapter, positionMs: Long): ReadingLocator = ReadingLocator(
        revision = "media-v1",
        offset = positionMs.coerceAtLeast(0),
        chapterIndex = chapter.index,
        resource = "media",
        chapterTitle = chapter.title,
        chapterUrl = entry,
        sourceKey = sourceKey,
    )

    fun accepts(locator: ReadingLocator?): Boolean = locator != null && locator.resource == "media" &&
        locator.sourceKey == sourceKey && locator.chapterUrl == entry

    companion object {
        fun of(book: Book, chapter: BookChapter): MediaIdentity =
            MediaIdentity(ReadingSource.key(book.origin, book.sourceBookUrl), requireNotNull(chapter.url))

        fun article(source: String, article: String, url: String): MediaIdentity =
            MediaIdentity(ReadingSource.key(source, article), url)

        fun download(book: Book, entry: String, quality: Int): String =
            "asset-v2:" + ReadingSource.key(ReadingSource.key(book.origin, book.sourceBookUrl), "$quality:$entry")
    }
}
