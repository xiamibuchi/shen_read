package io.shenread.core.model.source

import io.shenread.core.model.book.Book
import io.shenread.core.model.book.BookId

/** Carries source identity even before a search result has been added to the shelf. */
data class BookImageRequest(
    val url: String,
    val sourceUrl: String? = null,
    val bookId: BookId? = null,
    val isCover: Boolean = true,
)

data class PreparedBookImage(
    val request: BookImageRequest,
    val source: BookSource?,
    val book: Book?,
    val url: String,
    val headers: Map<String, String>,
    val cacheKey: String,
    val method: String = "GET",
    val body: String? = null,
    val dnsIp: String? = null,
    val followRedirects: Boolean? = null,
)
