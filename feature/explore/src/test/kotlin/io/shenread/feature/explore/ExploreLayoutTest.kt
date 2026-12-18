package io.shenread.feature.explore

import io.shenread.core.model.source.ExploreKind
import io.shenread.core.model.source.ExploreStyle
import org.junit.Assert.*
import org.junit.Test

class ExploreLayoutTest {
    @Test fun widthsSupportTwoThreeOrFourColumnsAndWrapToKeepLabelReadable() {
        val width = 288
        val gap = 6
        for (count in 2..4) {
            val style = ExploreStyle(flexBasisPercent = 1f / count)
            val kind = ExploreKind("分类", "/books", style = style)
            val requested = exploreItemWidth(kind, 90, 48, width, gap)
            assertEquals(
                listOf((0 until count).toList()),
                exploreRows(
                    List(count) {
                        requested
                    },
                    List(count) { style },
                    width,
                    gap,
                ),
            )
        }
        val style = ExploreStyle(flexBasisPercent = .25f)
        val wide = exploreItemWidth(ExploreKind("Fantasy", "/books", style = style), 112, 92, width, gap)
        assertEquals(listOf(listOf(0, 1, 2), listOf(3)), exploreRows(List(4) { wide }, List(4) { style }, width, gap))
    }

    @Test fun defaultHeadingsAndTextFieldsUseFullWidth() {
        assertEquals(288, exploreItemWidth(ExploreKind("榜单"), 64, 48, 288, 6))
        assertEquals(288, exploreItemWidth(ExploreKind("搜索", type = "text"), 64, 48, 288, 6))
        assertEquals(64, exploreItemWidth(ExploreKind("热门", "/books"), 64, 48, 288, 6))
    }

    @Test fun fourQuarterWidthCategoriesFitOnPhoneAndTablet() {
        listOf(288, 736).forEach { width ->
            val child = (width + 8) / 4 - 8
            val styles = List(4) { ExploreStyle(flexBasisPercent = .25f, flexGrow = 1f) }
            val rows = exploreRows(List(4) { child }, styles, width, 8)
            assertEquals(listOf(listOf(0, 1, 2, 3)), rows)
            assertEquals(width, exploreRowWidths(rows.single(), List(4) { child }, styles, width, 8).sum() + 24)
        }
    }

    @Test fun headingStartsANewRowAndGrowingButtonsShareTheRemainingSpace() {
        val styles = listOf(ExploreStyle(), ExploreStyle(wrapBefore = true), ExploreStyle(flexGrow = 1f))
        assertEquals(listOf(listOf(0), listOf(1, 2)), exploreRows(listOf(50, 50, 50), styles, 288, 8))
        assertEquals(listOf(50, 230), exploreRowWidths(listOf(1, 2), listOf(50, 50, 50), styles, 288, 8))
    }
}
