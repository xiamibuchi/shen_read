package io.shenread.feature.reader

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import io.shenread.core.model.settings.ReaderSettings
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test

class ReaderChromeLayoutTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Before fun wakeDevice() {
        val automation = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().uiAutomation
        listOf("input keyevent KEYCODE_WAKEUP", "wm dismiss-keyguard").forEach {
            android.os.ParcelFileDescriptor.AutoCloseInputStream(automation.executeShellCommand(it)).use { stream ->
                stream.readBytes()
            }
        }
    }

    @Test fun quickActionsFitNarrowScreensAndNightToggleKeepsMenuOpen() {
        val chrome = ReaderChromeState().apply { visible = true }
        var night by mutableStateOf(false)
        var landscape by mutableStateOf(false)
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(
                    LocalReaderChrome provides chrome,
                    LocalReaderOrientation provides ReaderOrientation(landscape) { landscape = !landscape },
                ) {
                    ReaderMoreContent { ReaderBookMenu(null, {}, {}, {}, {}) }
                    ReaderChrome(
                        "测试书", "32%", {}, {}, {}, {}, {}, {}, onAudio = {},
                        onToggleDayNight = { night = !night }, isNight = night,
                    )
                }
            }
        }
        val actions = listOf("目录", "夜间", "听书", "外观", "更多")
        val bounds = actions.map { label ->
            compose.onNodeWithText(label).assertIsDisplayed().assertWidthIsAtLeast(48.dp)
                .fetchSemanticsNode().boundsInRoot
        }
        bounds.zipWithNext().forEach { (a, b) -> assertTrue(a.right <= b.left + 1f) }
        compose.onNodeWithTag("reader-day-night").performClick()
        compose.onNodeWithText("日间").assertIsDisplayed()
        compose.runOnIdle {
            assertTrue(chrome.visible)
            assertTrue(night)
        }
        compose.onNodeWithTag("reader-day-night").performClick()
        compose.onNodeWithText("夜间").assertIsDisplayed()
        compose.onNodeWithTag("reader-orientation").assertDoesNotExist()
        compose.onNodeWithText("更多").performClick()
        compose.onNodeWithTag("reader-orientation").performClick()
        compose.onNodeWithText("竖屏").assertIsDisplayed()
        compose.runOnIdle {
            assertTrue(landscape)
            assertTrue(chrome.visible)
        }
    }

    @Test fun quietAndExpandedBarsUseTheSamePageCoordinatesAndKeepInkInNightMode() {
        val chrome = ReaderChromeState()
        // Distinct ends reveal both solid-theme fallbacks and separately scaled/cropped wallpapers.
        val top = Color(0xffe9dfc8)
        val bottom = Color(0xff524b3d)
        val paper = object : Painter() {
            override val intrinsicSize = Size.Unspecified
            override fun DrawScope.onDraw() {
                drawRect(top)
                drawRect(bottom, topLeft = Offset(0f, size.height / 2), size = Size(size.width, size.height / 2))
            }
        }
        compose.setContent {
            MaterialTheme {
                Box(Modifier.fillMaxSize().drawBehind { with(paper) { draw(size) } }) {
                    CompositionLocalProvider(LocalReaderChrome provides chrome) {
                        Box(
                            Modifier.fillMaxSize().drawBehind {
                                drawRect(
                                    Color.Magenta,
                                    topLeft = Offset(0f, 36.dp.toPx()),
                                    size = Size(size.width, (size.height - 132.dp.toPx()).coerceAtLeast(0f)),
                                )
                            },
                        )
                        ReaderMoreContent { ReaderBookMenu(null, {}, {}, {}, {}, onExport = {}) }
                        ReaderChrome("测试背景", "32%", {
                        }, {}, {}, {}, {}, {}, headerColor = Color.White, background = paper)
                    }
                }
            }
        }
        fun verifyBars() {
            val bitmap = compose.onRoot().captureToImage().toPixelMap()
            assertEquals(top.toArgb(), bitmap[2, 2].toArgb())
            // 留出导航栏，仍在纸张和展开菜单的底部范围内取样。
            val sampleY = bitmap.height - compose.density.run { 70.dp.roundToPx() }
            assertEquals(bottom.toArgb(), bitmap[2, sampleY].toArgb())
        }
        verifyBars()
        compose.onNodeWithText("32%").assertIsDisplayed()
        val overlapY = compose.density.run { 40.dp.roundToPx() }
        assertEquals(Color.Magenta.toArgb(), compose.onRoot().captureToImage().toPixelMap()[2, overlapY].toArgb())
        compose.runOnIdle { chrome.visible = true }
        verifyBars()
        assertEquals(top.toArgb(), compose.onRoot().captureToImage().toPixelMap()[2, overlapY].toArgb())
        compose.onNodeWithText("更多").performClick()
        compose.onNodeWithText("导出").assertIsDisplayed()
        verifyBars()
        compose.onNodeWithTag("reader-menu-dismiss").performClick()
        verifyBars()
    }

    @Test fun moreMenuDoesNotDuplicateTheDirectoryAction() {
        compose.setContent {
            io.shenread.core.designsystem.theme.ShenReadTheme(darkTheme = false) {
                ReaderBookMenu(null, {}, {}, {}, {}, onExport = {}, onBackup = {}, onEditChapter = {})
            }
        }
        compose.onNodeWithText("目录").assertDoesNotExist()
        compose.onNodeWithText("书籍信息").assertIsDisplayed()
        compose.onNodeWithText("书签").assertDoesNotExist()
        compose.onNodeWithText("书内搜索").assertDoesNotExist()
        listOf("导出", "备份", "编辑").forEach { compose.onNodeWithText(it).assertIsDisplayed() }
        val instrumentation = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation()
        androidx.test.platform.app.InstrumentationRegistry.getArguments().getString(
            "readerMoreScreenshot",
        )?.let { name ->
            val bitmap = compose.onNodeWithTag("reader-more-menu").captureToImage().asAndroidBitmap()
            instrumentation.targetContext.filesDir.resolve(name).outputStream().use {
                bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
            }
        }
    }

    @Test fun immersiveLabelsAndTwoLineMenuDoNotReplaceThePageWithSystemChrome() {
        val chrome = ReaderChromeState()
        compose.setContent {
            MaterialTheme {
                ReaderSystemBars(android.graphics.Color.BLACK)
                CompositionLocalProvider(LocalReaderChrome provides chrome) {
                    ReaderChrome("测试书", "32%", {}, {}, {}, {}, {}, {}, chapter = "第三章")
                }
            }
        }
        compose.onNodeWithTag("reader-page-header").assertIsDisplayed()
        compose.onNodeWithText("测试书").assertIsDisplayed()
        compose.onNodeWithText("第三章").assertIsDisplayed()
        compose.onNodeWithTag("reader-top-menu").assertDoesNotExist()
        compose.runOnIdle { chrome.visible = true }
        compose.onNodeWithTag("reader-page-header").assertDoesNotExist()
        compose.onNodeWithTag("reader-top-menu-content").assertHeightIsEqualTo(58.dp)
        compose.onNodeWithText("测试书").assertIsDisplayed()
        compose.onNodeWithText("第三章").assertIsDisplayed()
    }

    @Test fun directoryIsAFullHeightLeftDrawerWithoutATitleAndListSwipesNeverMoveIt() {
        var visible by mutableStateOf(true)
        var firstIndex = { 0 }
        compose.setContent {
            MaterialTheme {
                if (visible) {
                    ReaderTocDrawer({ visible = false }) {
                        val list = rememberLazyListState()
                        SideEffect { firstIndex = { list.firstVisibleItemIndex } }
                        LazyColumn(
                            Modifier.fillMaxWidth().weight(1f).testTag("test-toc-list"),
                            state = list,
                            overscrollEffect = null,
                        ) {
                            items(200) { Text("章节 $it", Modifier.fillMaxWidth().height(48.dp)) }
                        }
                    }
                }
            }
        }
        val panel = compose.onNodeWithTag("reader-toc-panel")
        val before = panel.fetchSemanticsNode().boundsInRoot
        val window = compose.activity.window.decorView
        val density = compose.activity.resources.displayMetrics.density
        assertEquals(0f, before.left, 1f)
        assertEquals(0f, before.top, 1f)
        assertEquals(window.height.toFloat(), before.height, 1f)
        assertEquals(readerDrawerWidth((window.width / density).dp).value * density, before.width, 1f)
        compose.onNodeWithText("目录").assertDoesNotExist()
        compose.onNodeWithText("章节 0").assertIsDisplayed()
        repeat(3) {
            compose.onNodeWithTag("test-toc-list").performTouchInput { swipeUp() }
            compose.waitForIdle()
            assertEquals(before, panel.fetchSemanticsNode().boundsInRoot)
        }
        compose.runOnIdle { assertTrue(firstIndex() > 0) }
        compose.onNodeWithTag("reader-toc-overlay").performTouchInput {
            click(androidx.compose.ui.geometry.Offset(width - 8f, centerY))
        }
        panel.assertDoesNotExist()
    }

    @Test fun directoryCanSwipeClosedReopenAndCloseWithBackWithoutDuplicateDismissals() {
        var visible by mutableStateOf(true)
        var dismissals = 0
        var hasFocus = { false }
        compose.setContent {
            MaterialTheme {
                if (visible) {
                    ReaderTocDrawer({
                        dismissals++
                        visible = false
                    }) {
                        val view = androidx.compose.ui.platform.LocalView.current
                        val dialogWindow = generateSequence(view.parent) { it.parent }
                            .filterIsInstance<androidx.compose.ui.window.DialogWindowProvider>().firstOrNull()?.window
                        SideEffect { hasFocus = { dialogWindow?.decorView?.hasWindowFocus() ?: view.hasWindowFocus() } }
                        Text("第一章")
                    }
                }
            }
        }
        compose.onNodeWithTag("reader-toc-panel").performTouchInput { swipeLeft() }
        compose.onNodeWithTag("reader-toc-panel").assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(1, dismissals)
            visible = true
        }
        compose.onNodeWithText("第一章").assertIsDisplayed()
        compose.waitUntil(5_000) {
            var focused = false
            compose.runOnIdle { focused = hasFocus() }
            focused
        }
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation()
            .sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
        compose.waitUntil(5_000) {
            compose.onAllNodesWithTag("reader-toc-panel").fetchSemanticsNodes().isEmpty()
        }
        compose.runOnIdle { assertEquals(2, dismissals) }
    }

    @Test fun fontWeightHasThreeNamedChoicesAndPreservesOtherAppearanceValues() {
        var settings by mutableStateOf(ReaderSettings(textSizeSp = 24f))
        compose.setContent {
            MaterialTheme {
                Column { io.shenread.core.ui.component.ReadingSettingsForm(settings, { settings = it }) }
            }
        }
        compose.onNodeWithText("字重").performClick()
        compose.onNodeWithText("细").performClick()
        compose.runOnIdle { assertEquals(300, settings.fontWeight) }
        compose.onNodeWithText("字重").performClick()
        compose.onNodeWithText("标准").performClick()
        compose.runOnIdle { assertEquals(400, settings.fontWeight) }
        compose.onNodeWithText("字重").performClick()
        compose.onNodeWithText("粗").performClick()
        compose.runOnIdle {
            assertEquals(700, settings.fontWeight)
            assertEquals(24f, settings.textSizeSp)
        }
        compose.onNodeWithText("500").assertDoesNotExist()
        compose.onNodeWithText("600").assertDoesNotExist()
    }
}
