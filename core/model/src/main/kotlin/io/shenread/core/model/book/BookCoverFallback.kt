package io.shenread.core.model.book

import java.util.Locale

/** 无封面时仍能通过书名和格式辨认图书；不把本地存储 ID 当作文件名。 */
data class BookCoverFallback(val title: String, val format: String) {
    companion object {
        fun resolve(
            name: String,
            fileName: String? = null,
            origin: String? = null,
            type: BookType = BookType.TEXT,
        ): BookCoverFallback {
            val file = fileName.orEmpty().substringAfterLast('/').substringAfterLast(WindowsSeparator).trim()
            val title = name.trim().ifBlank { file }.ifBlank { "未命名书籍" }
            val localFormat = when (origin?.lowercase(Locale.ROOT)) {
                "loc_book" -> "TXT"
                "loc_book:epub" -> "EPUB"
                "loc_book:pdf" -> "PDF"
                "loc_book:azw4" -> "AZW4"
                "loc_book:mobi" -> "MOBI"
                "loc_book:cbz" -> "CBZ"
                "loc_book:cbr" -> "CBR"
                "loc_book:rar" -> "RAR"
                "loc_book:7z" -> "7Z"
                else -> null
            }
            val extension = (file.ifBlank { title }).substringAfterLast('.', "").uppercase(Locale.ROOT)
            val format = localFormat ?: extension.takeIf { it in FileFormats } ?: when (type) {
                BookType.TEXT -> "小说"
                BookType.AUDIO -> "听书"
                BookType.IMAGE -> "漫画"
                BookType.FILE -> "文档"
                BookType.VIDEO -> "视频"
            }
            return BookCoverFallback(title, format)
        }

        private val FileFormats =
            setOf("TXT", "EPUB", "PDF", "MOBI", "AZW", "AZW3", "CBZ", "CBR", "ZIP", "RAR", "7Z", "CB7", "UMD")
        private val WindowsSeparator = 92.toChar()
    }
}
