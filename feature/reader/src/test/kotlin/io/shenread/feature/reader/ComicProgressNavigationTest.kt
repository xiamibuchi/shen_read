package io.shenread.feature.reader

import io.shenread.core.model.book.*
import io.shenread.core.model.comic.ComicPagePart
import io.shenread.core.model.settings.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class ComicProgressNavigationTest {
    private val bookId = BookId("comic")
    private val settings = ReaderSettings(
        comicDirection = ComicReadingDirection.RIGHT_TO_LEFT,
        comicSpreadMode = ComicSpreadMode.SPLIT,
    )

    @Test fun localPercentageSeeksToTheSameHalfAndUsesTheLoadedPageIdentity() = runTest {
        val result = comicFractionLocator(localPage(0), emptyList(), settings, .25) { localPage(it) }
        assertEquals(0, result?.chapterIndex)
        assertEquals("page-0", result?.pageId)
        assertEquals(ComicPagePart.LEFT, result?.viewport?.comicPart)
        val firstHalf = comicFractionLocator(localPage(0), emptyList(), settings, .125) { localPage(it) }
        assertEquals(ComicPagePart.RIGHT, firstHalf?.viewport?.comicPart)
    }

    @Test fun onlinePercentageSkipsVolumeHeadersAndUsesImagePageCoordinates() = runTest {
        val chapters = listOf(
            BookChapter(bookId, 0, "卷标题", isVolume = true),
            BookChapter(bookId, 1, "第一话"),
            BookChapter(bookId, 2, "第二话"),
        )
        val result = comicFractionLocator(onlinePage(1), chapters, settings, .625) { onlinePage(it) }
        assertEquals(2, result?.chapterIndex)
        assertEquals(0L, result?.offset)
        assertEquals(ComicPagePart.LEFT, result?.viewport?.comicPart)
        assertEquals("source", result?.sourceKey)
    }

    @Test fun seekingExactlyToAChapterEndKeepsItsLastPage() = runTest {
        val chapters = listOf(BookChapter(bookId, 1, "一"), BookChapter(bookId, 2, "二"))
        val result = comicFractionLocator(onlinePage(1), chapters, settings, .5) { onlinePage(it) }
        assertEquals(1, result?.chapterIndex)
        assertEquals(3L, result?.offset)
        assertEquals(ComicPagePart.LEFT, result?.viewport?.comicPart)
    }

    @Test fun failedImageLoadsDoNotProduceANewReadingPosition() = runTest {
        var failures = 0
        val result = resolveFractionPosition(
            localPage(0),
            emptyList(),
            settings,
            .5,
            load = { error("图片加载失败") },
            fallback = { error("漫画不应访问文字索引") },
            failure = { failures++ },
        )
        assertNull(result)
        assertEquals(1, failures)
    }

    @Test fun cancellingAJumpPropagatesWithoutReportingALoadFailure() = runTest {
        var failures = 0
        var cancelled = false
        try {
            resolveFractionPosition(
                localPage(0),
                emptyList(),
                settings,
                .5,
                load = { throw CancellationException("cancelled") },
                fallback = { null },
                failure = { failures++ },
            )
        } catch (_: CancellationException) {
            cancelled = true
        }
        assertTrue(cancelled)
        assertEquals(0, failures)
    }

    private fun localPage(index: Int) = ChapterContent(
        BookChapter(bookId, index, "第 $index 页"),
        "",
        isLocal = true,
        body = ChapterBody.Images(listOf("page-$index"), LocalPage("page-$index", index, 4, "revision")),
    )

    private fun onlinePage(index: Int) = ChapterContent(
        BookChapter(bookId, index, "第 $index 话"),
        "",
        body = ChapterBody.Images(List(4) { "page-$it" }),
        sourceKey = "source",
    )
}
