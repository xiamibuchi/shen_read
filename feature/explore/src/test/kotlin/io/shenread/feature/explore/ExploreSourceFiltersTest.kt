package io.shenread.feature.explore

import io.shenread.core.model.book.BookType
import io.shenread.core.model.source.BookSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ExploreSourceFiltersTest {
    private val text = BookSource("text", "Novel", group = "精选；常用，精选")
    private val comic = BookSource("comic", "Comic", type = BookType.IMAGE.sourceValue, group = "精选")
    private val ungrouped = BookSource("ungrouped", "Other", group = " ； ")

    @Test
    fun combinesNameTypeAndGroupWithUntaggedSourcesKeptSeparate() {
        val filters = ExploreSourceFilters(listOf(text, comic, ungrouped))

        assertEquals(listOf(BookType.TEXT, BookType.IMAGE), filters.types)
        assertEquals(listOf("", "常用", "精选"), filters.groups)
        assertEquals(listOf(comic), filters.matching("COM", BookType.IMAGE, "精选"))
        assertTrue(filters.matching("COM", BookType.IMAGE, "常用").isEmpty())
        assertEquals(listOf(ungrouped), filters.matching("", null, ""))
        assertEquals(listOf(text, comic, ungrouped), filters.matching("", null, null))
    }

    @Test
    fun omitsTypesAndGroupsThatCannotNarrowTheCurrentSources() {
        val filters = ExploreSourceFilters(listOf(text, text.copy(url = "new", group = "精选,常用")))

        assertTrue(filters.types.isEmpty())
        assertTrue(filters.groups.isEmpty())
        assertTrue(ExploreSourceFilters(listOf(text)).groups.isEmpty())
    }
}
