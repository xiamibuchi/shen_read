package io.shenread.feature.bookshelf

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class ShelfSelectionControlsTest {
    @get:Rule val compose = createComposeRule()

    @Test fun inverseAndRangePrecedeSelectAllAndRefreshCanBeCancelled() {
        var inverse = 0
        var range = 0
        var all = 0
        var cancelled = 0
        compose.setContent {
            MaterialTheme {
                Column(Modifier.width(320.dp)) {
                    ShelfSelectionButtons({ inverse++ }, { range++ }, { all++ })
                    ShelfRefreshStatus("正在检查 1/3", { cancelled++ })
                }
            }
        }
        val invertBounds = compose.onNodeWithText("反选").fetchSemanticsNode().boundsInRoot
        val rangeBounds = compose.onNodeWithText("区间").fetchSemanticsNode().boundsInRoot
        val allBounds = compose.onNodeWithText("全选").fetchSemanticsNode().boundsInRoot
        assertTrue(invertBounds.right <= rangeBounds.left)
        assertTrue(rangeBounds.right <= allBounds.left)
        compose.onNodeWithText("反选").performClick()
        compose.onNodeWithText("区间").performClick()
        compose.onNodeWithText("全选").performClick()
        compose.onNodeWithText("取消更新").performClick()
        assertEquals(listOf(1, 1, 1, 1), listOf(inverse, range, all, cancelled))
    }
}
