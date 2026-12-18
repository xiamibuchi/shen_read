package io.shenread.core.model.book

import org.junit.Assert.assertEquals
import org.junit.Test

class BookCoverFallbackTest {
    @Test fun titleTakesPrecedenceOverOriginalFileName() {
        assertEquals("剑来", BookCoverFallback.resolve(" 剑来 ", "随机文件.epub").title)
    }

    @Test fun blankTitleUsesOriginalFileNameWithoutDirectories() {
        assertEquals("原文件.pdf", BookCoverFallback.resolve(" \n", "D:\\书籍\\原文件.pdf").title)
        assertEquals("原文件.txt", BookCoverFallback.resolve("", "/storage/books/原文件.txt").title)
    }

    @Test fun noMetadataStillHasVisibleTitle() {
        assertEquals("未命名书籍", BookCoverFallback.resolve("", " ").title)
    }

    @Test fun localFormatIsIndependentOfRenamedTitle() {
        mapOf(
            "loc_book" to "TXT",
            "loc_book:epub" to "EPUB",
            "loc_book:pdf" to "PDF",
            "loc_book:mobi" to "MOBI",
            "loc_book:cbz" to "CBZ",
            "loc_book:cbr" to "CBR",
            "loc_book:rar" to "RAR",
            "loc_book:7z" to "7Z",
        ).forEach { (origin, expected) ->
            assertEquals(expected, BookCoverFallback.resolve("改名后的书", origin = origin).format)
        }
    }

    @Test fun fileExtensionIsCaseInsensitiveAndOriginTakesPrecedence() {
        assertEquals("EPUB", BookCoverFallback.resolve("书", "原文件.ePuB").format)
        assertEquals("PDF", BookCoverFallback.resolve("书", "原文件.txt", "loc_book:pdf").format)
    }

    @Test fun onlineBooksUseTheirContentType() {
        mapOf(
            BookType.TEXT to "小说",
            BookType.AUDIO to "听书",
            BookType.IMAGE to "漫画",
            BookType.VIDEO to "视频",
            BookType.FILE to "文档",
        ).forEach { (type, expected) ->
            assertEquals(expected, BookCoverFallback.resolve("书", type = type).format)
        }
    }
}
