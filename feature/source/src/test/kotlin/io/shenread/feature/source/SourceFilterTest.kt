package io.shenread.feature.source

import io.shenread.core.contracts.repository.BookSourceState
import io.shenread.core.model.source.BookSource
import org.junit.Assert.assertEquals
import org.junit.Test

class SourceFilterTest {
    private val sources = listOf(
        BookSourceState(BookSource("https://a", "A", rawJson = """{"bookSourceGroup":"收藏"}"""), true),
        BookSourceState(BookSource("https://b", "B", loginUrl = "/login"), false),
    )

    @Test fun queryStatusGroupAndOrderingCombine() {
        assertEquals(listOf(sources[0]), filterSources(sources, "收藏", "已启用", false))
        assertEquals(emptyList<BookSourceState>(), filterSources(sources, "收藏", "已停用", false))
        assertEquals(listOf(sources[1]), filterSources(sources, "HTTPS://B", "需登录", false))
        assertEquals(sources.reversed(), filterSources(sources, "", "全部", true))
    }

    @Test fun groupFiltersMatchWholeNamesAndCanCombineWithCheckResults() {
        val items = listOf(
            BookSourceState(BookSource("a", "A", group = "收藏,小说"), true),
            BookSourceState(BookSource("b", "B", group = "收藏夹"), true),
            BookSourceState(BookSource("c", "C"), true),
        )
        assertEquals(listOf(items[0]), filterSourceList(items, "", SourceListOptions(group = "收藏")))
        assertEquals(listOf(items[2]), filterSourceList(items, "", SourceListOptions(group = UNGROUPED_SOURCES)))
        assertEquals(
            listOf(items[1]),
            filterSourceList(
                items,
                "",
                SourceListOptions(filter = "检查失败"),
                mapOf("a" to true, "b" to false),
            ),
        )
        assertEquals(
            listOf(items[2]),
            filterSourceList(
                items,
                "",
                SourceListOptions(filter = "未检查"),
                mapOf("a" to true, "b" to false),
            ),
        )
    }

    @Test fun metadataSortingAndDiscoverySwitchAreIndependentOfSearchEnabled() {
        val items = listOf(
            BookSourceState(BookSource("a", "A", weight = 1, customOrder = 2, enabledExplore = false), true),
            BookSourceState(BookSource("b", "B", weight = 9, customOrder = 1), false),
        )
        assertEquals(items.reversed(), filterSourceList(items, "", SourceListOptions(sort = SourceSort.WEIGHT)))
        assertEquals(items.reversed(), filterSourceList(items, "", SourceListOptions(sort = SourceSort.MANUAL)))
        assertEquals(listOf(items[0]), filterSourceList(items, "", SourceListOptions(filter = "发现已停用")))
        assertEquals(listOf(items[1]), filterSourceList(items, "", SourceListOptions(filter = "发现已启用")))
    }
}
