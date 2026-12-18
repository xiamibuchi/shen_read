package io.shenread.core.contracts.repository

import io.shenread.core.model.book.EpubLocation
import io.shenread.core.model.book.ReadingLocator

/** Initial LAN sample: read real publications and explicitly hand off a checked position. */
interface WebReadingRepository {
    suspend fun pageImage(id: String, page: Int, revision: String): WebPageImage = error("当前服务不支持图书页面")
    suspend fun books(): List<WebBook>
    suspend fun read(id: String, chapter: Int?, offset: Long?): WebChapter
    suspend fun handoff(id: String, request: WebHandoff): ReadingLocator
}

data class WebBook(val id: String, val name: String, val author: String, val origin: String)
data class WebTocEntry(val index: Int, val title: String)
data class WebTextSpan(val start: Int, val end: Int, val location: EpubLocation)
data class WebChapter(
    val book: WebBook,
    val format: String,
    val chapters: List<WebTocEntry>,
    val index: Int,
    val text: String,
    val revision: String,
    val windowStart: Long,
    val chapterLength: Long,
    val resumeOffset: Long,
    val basePosition: ReadingLocator?,
    val spans: List<WebTextSpan> = emptyList(),
    val html: String? = null,
    val layoutNotice: String? = null,
    /** Original current-revision href for the isolated, on-demand browser adapter. */
    val epubHref: String? = null,
    val pageCount: Int = 0,
)
data class WebPageImage(val bytes: ByteArray, val mediaType: String)
data class WebHandoff(val chapter: Int, val offset: Long, val revision: String, val basePosition: ReadingLocator?)
