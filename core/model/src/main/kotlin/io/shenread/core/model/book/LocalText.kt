package io.shenread.core.model.book

/** Text offsets are UTF-16 units; fixed pages use [pageId] and normalized [viewport]. */
data class ReadingLocator(
    val revision: String,
    val offset: Long,
    val chapterIndex: Int,
    val resource: String = "txt",
    val endOffset: Long? = null,
    val quote: String = "",
    val before: String = "",
    val after: String = "",
    val offsetInChapter: Long? = null,
    val endQuote: String = "",
    val endBefore: String = "",
    val endAfter: String = "",
    val pageId: String? = null,
    val viewport: PageViewport? = null,
    val epub: EpubLocation? = null,
    val chapterTitle: String? = null,
    val chapterUrl: String? = null,
    val sourceKey: String? = null,
)

data class LocalChapterIndex(val title: String, val byteStart: Long, val byteEnd: Long, val start: Long, val end: Long)

data class TextBlockIndex(val byteStart: Long, val byteEnd: Long, val start: Long, val end: Long)

data class TxtPreview(
    val token: String,
    val fileName: String,
    val charset: String,
    val text: String,
    val warning: String? = null,
    val bookId: BookId? = null,
    val isBackup: Boolean = false,
    val charsetOverride: String? = null,
)

data class TxtImportResult(val bookId: BookId, val name: String, val chapterCount: Int, val charset: String)

object TextEncodings {
    val choices: List<String> = listOf("自动", "UTF-8", "GBK", "GB18030", "Big5", "UTF-16LE", "UTF-16BE")
}
