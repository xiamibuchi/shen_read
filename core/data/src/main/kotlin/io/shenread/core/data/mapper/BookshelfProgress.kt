package io.shenread.core.data.mapper

import com.google.gson.JsonParser
import io.shenread.core.database.dao.BookshelfRow

/** Never reuse a remote chapter index after source changes; local positions require a matching revision. */
internal fun BookshelfRow.savedReadingIndex(): Int? {
    val json = readingLocatorJson?.takeIf { it.length <= MAX_LOCATOR_LENGTH } ?: return null
    val revision = localRevision?.takeIf { it.isNotEmpty() } ?: return null
    val resource = when (book.origin) {
        "loc_book:pdf", "loc_book:azw4" -> "pdf-page-v1"
        "loc_book:cbz", "loc_book:cbr", "loc_book:rar", "loc_book:7z" -> "page-v1"
        "loc_book:epub", "loc_book:mobi" -> "epub-v1"
        "loc_book" -> "txt"
        else -> return null
    }
    return runCatching {
        val value = JsonParser.parseString(json).asJsonObject
        if (value.get("revision")?.asString != revision || value.get("resource")?.asString != resource) {
            null
        } else {
            value.get("chapterIndex")?.asJsonPrimitive?.takeIf { it.isNumber }
                ?.asBigDecimal?.intValueExact()?.takeIf { it in 0 until book.totalChapterCount }
        }
    }.getOrNull()
}

private const val MAX_LOCATOR_LENGTH = 65_536
