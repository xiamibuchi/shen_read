package io.shenread.core.designsystem.component

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.shenread.core.designsystem.theme.ShenReadTheme
import io.shenread.core.designsystem.window.ShenWindowSizeProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class FilterMenuTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun singleGroupUpdatesTheTriggerAndClosesThePopup() {
        var selected by mutableIntStateOf(0)
        compose.setContent {
            ShenReadTheme {
                FilterMenu(listOf(FilterGroup("书源状态", listOf("全部", "已启用"), selected) { selected = it }))
            }
        }

        compose.onNodeWithText("筛选", useUnmergedTree = true).assertDoesNotExist()
        trigger().performClick()
        compose.onNodeWithTag("filter-popup").assertExists()
        compose.onNodeWithText("全部").assertIsSelected()
        compose.onNodeWithText("已启用").performClick()
        compose.onNodeWithTag("filter-popup").assertDoesNotExist()
        trigger().assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "已启用 1 组筛选"))
        trigger().performClick()
        compose.onNodeWithText("已启用").assertIsSelected()
    }

    @Test
    fun compactMultiGroupAllowsConsecutiveChangesAndClearsWithoutClosing() {
        var status by mutableIntStateOf(0)
        var type by mutableIntStateOf(0)
        compose.setContent {
            ShenReadTheme {
                Box(Modifier.width(320.dp)) {
                    ShenWindowSizeProvider {
                        FilterMenu(
                            groups = listOf(
                                FilterGroup("状态", listOf("全部状态", "未读"), status) { status = it },
                                FilterGroup("类型", listOf("全部类型", "文字"), type) { type = it },
                            ),
                            onClear = {
                                status = 0
                                type = 0
                            },
                        )
                    }
                }
            }
        }

        trigger().performClick()
        compose.onNodeWithTag("filter-sheet").assertExists()
        compose.onNodeWithText("未读").performScrollTo().performClick().assertIsSelected()
        compose.onNodeWithText("文字").performScrollTo().performClick().assertIsSelected()
        compose.onNodeWithText("清除筛选").performClick()
        compose.onNodeWithText("全部状态").performScrollTo().assertIsSelected()
        compose.onNodeWithText("全部类型").performScrollTo().assertIsSelected()
        compose.onNodeWithContentDescription("关闭筛选").performClick()
        compose.onNodeWithTag("filter-sheet").assertDoesNotExist()
        trigger().assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "未筛选"))
    }

    @Test
    fun openMultiGroupKeepsSelectionWhenTheWindowWidens() {
        var width by mutableStateOf(320.dp)
        var status by mutableIntStateOf(0)
        compose.setContent {
            ShenReadTheme {
                Box(Modifier.requiredSize(width, 600.dp)) {
                    ShenWindowSizeProvider {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            FilterMenu(
                                listOf(
                                    FilterGroup("状态", listOf("全部状态", "未读"), status) { status = it },
                                    FilterGroup("类型", listOf("全部类型"), 0) {},
                                ),
                            )
                        }
                    }
                }
            }
        }

        trigger().performClick()
        compose.onNodeWithTag("filter-sheet").assertExists()
        compose.onNodeWithText("未读").performClick()
        compose.runOnIdle { width = 900.dp }
        compose.onNodeWithTag("filter-popup").assertExists()
        compose.onNodeWithText("未读").assertIsSelected()
    }

    @Test
    fun shortOptionsShareARowAndLongOptionsGetTheirOwnRow() {
        val longLabel = "一个很长的书源分组名称，需要独占整行显示"
        compose.setContent {
            ShenReadTheme {
                FilterMenu(
                    listOf(FilterGroup("分组", listOf("全部", "常用", longLabel, "漫画", "音频"), 0) {}),
                )
            }
        }

        trigger().performClick()
        val first = compose.onNodeWithText("全部").getUnclippedBoundsInRoot()
        val second = compose.onNodeWithText("常用").getUnclippedBoundsInRoot()
        val fullRow = compose.onNodeWithText(longLabel).getUnclippedBoundsInRoot()
        val fourth = compose.onNodeWithText("漫画").getUnclippedBoundsInRoot()
        val fifth = compose.onNodeWithText("音频").getUnclippedBoundsInRoot()
        assertEquals(first.top, second.top)
        assertTrue(second.left >= first.right)
        assertTrue(fullRow.top >= first.bottom)
        assertEquals(second.right, fullRow.right)
        assertTrue(fourth.top >= fullRow.bottom)
        assertEquals(fourth.top, fifth.top)
    }

    @Test
    fun largeTextMovesOptionsToSeparateRows() {
        compose.setContent {
            ShenReadTheme {
                val typography = MaterialTheme.typography
                MaterialTheme(typography = typography.copy(bodyMedium = typography.bodyMedium.copy(fontSize = 32.sp))) {
                    FilterMenu(listOf(FilterGroup("状态", listOf("全部状态", "正在阅读"), 0) {}))
                }
            }
        }

        trigger().performClick()
        val first = compose.onNodeWithText("全部状态").getUnclippedBoundsInRoot()
        val second = compose.onNodeWithText("正在阅读").getUnclippedBoundsInRoot()
        assertEquals(first.left, second.left)
        assertTrue(second.top >= first.bottom)
    }

    private fun trigger() = compose.onNodeWithContentDescription("筛选")
}
