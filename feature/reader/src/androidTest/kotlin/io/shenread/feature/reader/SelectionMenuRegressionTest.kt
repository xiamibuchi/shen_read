package io.shenread.feature.reader

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import io.shenread.core.designsystem.component.AnchoredPanel
import io.shenread.core.designsystem.component.MoreMenu
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class SelectionMenuRegressionTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun commonPopoverTracksBothAxesOfItsEnclosingWindow() {
        var anchor by mutableStateOf(IntRect(50, 300, 60, 310))
        compose.setContent {
            MaterialTheme {
                AnchoredPanel(anchor, {}, focusable = false) {
                    Box(Modifier.width(240.dp).height(64.dp)) {
                        MoreMenu(
                            true,
                            {},
                            modifier = Modifier.align(Alignment.BottomEnd),
                            focusable = false,
                            trigger = { Box(Modifier.size(48.dp).testTag("moving-popover-trigger")) },
                        ) {
                            DropdownMenuItem(text = { Text("嵌套操作") }, onClick = {})
                        }
                    }
                }
            }
        }
        compose.waitForIdle()
        val original = compose.onNodeWithTag("more-menu-panel").fetchSemanticsNode().positionOnScreen
        compose.runOnIdle { anchor = IntRect(300, 600, 310, 610) }
        compose.waitUntil(5_000) {
            val current = compose.onNodeWithTag("more-menu-panel").fetchSemanticsNode().positionOnScreen
            // Horizontal travel can be shortened by left-edge clamping of the wide submenu.
            current.x - original.x > 10 && kotlin.math.abs(current.y - original.y - 300) < 3
        }
    }

    @Test fun expandedActionsStayInsideSafeEdgesForNativeAndTextSelection() {
        var anchor by mutableStateOf(android.graphics.Rect(0, 200, 100, 250))
        var native by mutableStateOf(false)
        var height = 0
        var width = 0
        var density = 1f
        compose.setContent {
            density = LocalDensity.current.density
            height = LocalView.current.rootView.height
            width = LocalView.current.rootView.width
            MaterialTheme {
                ReaderSelectionMenu(anchor, {}, {}, {}, {}, {}, {}, {}, edit = {}, nativeSelection = native)
            }
        }
        fun bounds(tag: String): Rect {
            val node = compose.onNodeWithTag(tag).fetchSemanticsNode()
            return Rect(node.positionOnScreen, Size(node.size.width.toFloat(), node.size.height.toFloat()))
        }
        listOf(false, true).forEach { isNative ->
            listOf(200, height - 150).forEach { y ->
                compose.runOnIdle {
                    native = isNative
                    anchor = android.graphics.Rect(0, y, 100, y + 50)
                }
                compose.onNodeWithTag("reader-selection-more").performClick()
                compose.onNodeWithText("修改").assertIsDisplayed()
                compose.onNodeWithText("分享").assertIsDisplayed()
                val toolbar = bounds("reader-selection-menu")
                val panel = bounds("reader-selection-more-panel")
                assertTrue(toolbar.left >= 16 * density - 1)
                assertTrue(toolbar.right <= width - 16 * density + 1)
                assertTrue(panel.top >= toolbar.bottom || panel.bottom <= toolbar.top)
                assertTrue(panel.bottom <= height - 16 * density + 1)
                compose.onNodeWithTag("reader-selection-more").performClick()
                compose.onNodeWithTag("reader-selection-more-panel").assertDoesNotExist()
            }
        }
    }

    @Test fun dictionarySharesToolbarSurfaceAndMoreClosesIt() {
        var lookup by mutableStateOf(false)
        compose.setContent {
            MaterialTheme {
                ReaderSelectionMenu(
                    android.graphics.Rect(100, 500, 240, 550), {}, {}, {}, {}, { lookup = !lookup }, {}, {},
                    nativeSelection = true,
                    closeLookup = { lookup = false },
                    lookupContent = if (lookup) {
                        { host -> host { Text("词典内容") } }
                    } else {
                        null
                    },
                )
            }
        }
        compose.onNodeWithTag("reader-selection-more").performClick()
        compose.onNodeWithTag("reader-selection-more-panel").assertExists()
        compose.onNodeWithTag("reader-selection-more").performClick()
        compose.onNodeWithTag("reader-selection-more-panel").assertDoesNotExist()
        compose.onNodeWithText("查词").performClick()
        compose.onNodeWithText("词典内容").assertIsDisplayed()
        compose.onNodeWithText("复制").assertIsDisplayed()
        val toolbar = compose.onNodeWithTag("reader-selection-menu").fetchSemanticsNode()
        val dictionary = compose.onNodeWithText("词典内容").fetchSemanticsNode()
        assertTrue(dictionary.positionOnScreen.y >= toolbar.positionOnScreen.y + toolbar.size.height)
        compose.onNodeWithTag("reader-selection-more").performClick()
        compose.onNodeWithText("词典内容").assertDoesNotExist()
        compose.onNodeWithText("分享").assertIsDisplayed()
    }

    @Test fun narrowToolbarOpensItsTrailingActionsFromMore() {
        var lookup by mutableStateOf(false)
        compose.setContent {
            val window = LocalWindowInfo.current
            val width = with(LocalDensity.current) { 290.dp.roundToPx() }
            val narrowWindow = remember(window, width) {
                object : androidx.compose.ui.platform.WindowInfo by window {
                    override val containerSize get() = IntSize(width, window.containerSize.height)
                }
            }
            CompositionLocalProvider(LocalWindowInfo provides narrowWindow) {
                MaterialTheme {
                    ReaderSelectionMenu(
                        android.graphics.Rect(100, 500, 220, 550), {}, {}, {}, {}, { lookup = true }, {}, {},
                        edit = {},
                        markLabel = "编辑标注",
                        lookupContent = if (lookup) {
                            { host -> host { Text("词典内容") } }
                        } else {
                            null
                        },
                    )
                }
            }
        }
        val copy = compose.onNodeWithText("复制").assertIsDisplayed().getUnclippedBoundsInRoot()
        val more = compose.onNodeWithTag("reader-selection-more").assertIsDisplayed()
        assertEquals(copy.top, more.getUnclippedBoundsInRoot().top)
        compose.onNodeWithText("编辑标注").assertDoesNotExist()
        compose.onNodeWithText("查词").assertDoesNotExist()
        more.performClick()
        compose.onNodeWithText("编辑标注").assertIsDisplayed()
        compose.onNodeWithText("修改").assertIsDisplayed()
        compose.onNodeWithText("分享").assertIsDisplayed()
        compose.onNodeWithText("查词").assertIsDisplayed().performClick()
        compose.onNodeWithTag("reader-selection-more-panel").assertDoesNotExist()
        compose.onNodeWithText("词典内容").assertIsDisplayed()
    }

    @Test fun lookupStatesKeepWholePanelStableAndClosingRestoresBase() {
        var lookup by mutableStateOf(false)
        var phase by mutableIntStateOf(0)
        var anchor by mutableStateOf(android.graphics.Rect(100, 200, 240, 250))
        var height = 0
        val entry = io.shenread.core.data.dictionary.DictionaryEntry(
            "汉汉",
            "阅读",
            listOf("yuè dú"),
            List(80) { "释义 $it" },
        )
        compose.setContent {
            height = LocalView.current.rootView.height
            MaterialTheme {
                ReaderSelectionMenu(
                    anchor, {}, {}, {}, {}, { lookup = !lookup }, {}, {},
                    nativeSelection = true,
                    closeLookup = { lookup = false },
                    lookupContent = if (lookup) {
                        { host ->
                            host {
                                DictionaryPopoverContent(
                                    "阅读",
                                    when (phase) {
                                        0 -> null
                                        1 -> emptyList()
                                        else -> listOf(entry)
                                    },
                                    phase == 3,
                                    DictionaryPanelHeight,
                                    {},
                                    {},
                                    {},
                                )
                            }
                        }
                    } else {
                        null
                    },
                )
            }
        }
        fun toolbarPosition() = compose.onNodeWithTag("reader-selection-menu").fetchSemanticsNode().positionOnScreen
        listOf(200, height / 2, height - 250).forEach { y ->
            compose.runOnIdle { anchor = android.graphics.Rect(100, y, 240, y + 50) }
            val before = toolbarPosition()
            compose.onNodeWithText("查词").performClick()
            val panelSize = compose.onNodeWithTag("dictionary-popover").fetchSemanticsNode().size
            val expandedPosition = toolbarPosition()
            val toolbar = compose.onNodeWithTag("reader-selection-menu").fetchSemanticsNode()
            val dictionary = compose.onNodeWithTag("dictionary-popover").fetchSemanticsNode()
            assertTrue(dictionary.positionOnScreen.y >= toolbar.positionOnScreen.y + toolbar.size.height)
            for (resultPhase in 0..3) {
                compose.runOnIdle { phase = resultPhase }
                assertEquals(expandedPosition, toolbarPosition())
                assertEquals(panelSize, compose.onNodeWithTag("dictionary-popover").fetchSemanticsNode().size)
                compose.onNodeWithText("文内搜索").assertIsDisplayed()
            }
            compose.onNodeWithText("查词").performClick()
            compose.onNodeWithTag("dictionary-popover").assertDoesNotExist()
            assertEquals(before, toolbarPosition())
        }
    }

    @Test fun failedAnnotationSaveKeepsExcerptAndThoughtForRetry() {
        var success = false
        var result: String? = null
        var closed by mutableStateOf(false)
        compose.setContent {
            MaterialTheme {
                if (!closed) {
                    HighlightEditor("保留的原文摘录", save = { note, done ->
                        result = note
                        done(success)
                    }, dismiss = {
                        closed =
                            true
                    })
                }
            }
        }
        compose.onNodeWithText("写下想法（可选）").performTextInput("我的阅读想法")
        compose.onNodeWithText("保存标注").performClick()
        compose.onNodeWithText("标注未保存，内容已保留，请重试").assertExists()
        compose.onNodeWithText("保留的原文摘录").assertExists()
        compose.onNodeWithText("我的阅读想法").assertExists()
        assertEquals("我的阅读想法", result)
        assertFalse(closed)
        success = true
        compose.onNodeWithText("保存标注").performClick()
        compose.runOnIdle { assertTrue(closed) }
    }
}
