package io.shenread.core.model.book

/** Import and location contracts owned by the app, independent of any reading engine. */
sealed interface LocalPublicationPreview {
    val token: String
    data class Media(
        override val token: String,
        val fileName: String,
        val title: String,
        val author: String,
        val video: Boolean,
        val durationMs: Long,
    ) : LocalPublicationPreview
    data class Pdf(override val token: String, val fileName: String, val pageCount: Int, val format: String = "pdf") :
        LocalPublicationPreview
    data class Epub(
        override val token: String,
        val fileName: String,
        val title: String,
        val author: String,
        val resourceCount: Int,
        val format: String = "epub",
    ) : LocalPublicationPreview
    data class Text(val value: TxtPreview) : LocalPublicationPreview {
        override val token: String get() = value.token
    }
    data class Pages(
        override val token: String,
        val fileName: String,
        val pageCount: Int,
        val firstPages: List<String>,
    ) : LocalPublicationPreview
}

data class LocalPublicationResult(val bookId: BookId, val name: String, val count: Int, val unit: String)

/** Stable archive entry identity; cache paths and display pixels are not persisted. */
data class LocalPage(
    val id: String,
    val index: Int,
    val count: Int,
    val revision: String,
    val format: LocalPageFormat = LocalPageFormat.IMAGE,
)

enum class LocalPageFormat(val resource: String) { IMAGE("page-v1"), PDF("pdf-page-v1") }

/** Normalized content centre and zoom relative to fit, portable across display sizes. */
data class PageViewport(
    val x: Float = 0.5f,
    val y: Float = 0.5f,
    val zoom: Float = 1f,
    val comicPart: io.shenread.core.model.comic.ComicPagePart? = null,
)

/** App-owned EPUB coordinates. No engine JSON or rendered page numbers are persisted. */
data class EpubLocation(
    val href: String,
    val mediaType: String = "application/xhtml+xml",
    val title: String? = null,
    val fragments: List<String> = emptyList(),
    val progression: Double? = null,
    val totalProgression: Double? = null,
    val position: Int? = null,
    val cssSelector: String? = null,
    val before: String? = null,
    val highlight: String? = null,
    val after: String? = null,
    /** UTF-16 offset in normalized DOM block text, independent of the visible page. */
    val textOffset: Int? = null,
)

data class EpubTocEntry(val title: String, val location: EpubLocation?, val children: List<EpubTocEntry> = emptyList())
data class EpubMetadata(
    val title: String,
    val author: String,
    val readingOrder: List<EpubLocation>,
    val tableOfContents: List<EpubTocEntry>,
)
data class LocalEpub(
    val path: String,
    val revision: String,
    val format: String = "epub",
    val originalExtension: String = "epub",
)
