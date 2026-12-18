package io.shenread.core.data.localbook

import com.google.gson.Gson
import io.shenread.core.model.book.PageViewport
import io.shenread.core.model.book.ReadingLocator
import io.shenread.core.model.comic.ComicPagePart
import org.junit.Assert.*
import org.junit.Test

class ComicLocatorPersistenceTest {
    @Test fun savedPositionAndBookmarkKeepAnExplicitHalfAtTheSeam() {
        val gson = Gson()
        listOf("images", "page-v1").forEach { resource ->
            listOf(ComicPagePart.LEFT, ComicPagePart.RIGHT).forEach { part ->
                val anchor = ReadingLocator(
                    "revision",
                    4,
                    4,
                    resource = resource,
                    viewport = PageViewport(.5f, .7f, 2f, comicPart = part),
                )
                assertEquals(anchor, gson.fromJson(gson.toJson(anchor), ReadingLocator::class.java))
            }
        }
    }

    @Test fun oldLocatorsKeepTheirCoordinatesWithoutInventingAHalf() {
        val json = """{"revision":"old","offset":2,"chapterIndex":2,"viewport":{"x":0.75,"y":0.5,"zoom":1}}"""
        val anchor = Gson().fromJson(json, ReadingLocator::class.java)
        assertEquals(.75f, requireNotNull(anchor.viewport).x, 0f)
        assertNull(anchor.viewport?.comicPart)
    }
}
