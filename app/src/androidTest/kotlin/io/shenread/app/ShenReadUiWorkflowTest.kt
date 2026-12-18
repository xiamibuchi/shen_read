@file:Suppress("MagicNumber", "LongMethod")

package io.shenread.app

import android.graphics.Bitmap
import android.net.Uri
import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.unit.dp
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import io.shenread.core.data.repository.ScopedReaderSettingsRepository
import io.shenread.core.model.book.BookId
import io.shenread.core.model.settings.ReaderBackgroundPresets
import io.shenread.core.model.settings.ReaderSettings
import io.shenread.feature.reader.page.PaginatedTextView
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.io.File

/** Real importer, persisted history, selection, popup and Android insets, on each device width. */
@HiltAndroidTest
class ShenReadUiWorkflowTest {
    @get:Rule(order = 0)
    val hilt = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val compose = createEmptyComposeRule()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()

    @Before fun wakeDevice() = wakeReaderTestDevice()

    @Test fun settingsCategoriesKeepNavigationAndActionsReachable() {
        hilt.inject()
        initializeTestWorkManager(instrumentation.targetContext)
        ActivityScenario.launch(MainActivity::class.java).use {
            compose.waitUntil(20_000) {
                compose.onAllNodesWithTag("root-tab-2").fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
            }
            compose.onNodeWithTag("root-tab-2").performClick()
            compose.onNodeWithTag("settings-section-READING").assertExists()
            compose.onNodeWithText("HTML 实体解码").assertDoesNotExist()
            screenshot("14-settings-home")
            listOf("READING", "ALOUD", "SOURCES", "DOWNLOADS", "STORAGE", "BACKUP", "SYNC").forEach { section ->
                compose.onNodeWithTag("settings-section-" + section).performScrollTo().performClick()
                compose.onNodeWithTag("root-tab-2").assertDoesNotExist()
                compose.onNodeWithContentDescription("返回设置").performClick()
                compose.onNodeWithTag("root-tab-2").assertExists()
            }
        }
    }

    @Test fun epubAndContinuousReadingKeepMenusOutsideTheViewport() = runBlocking {
        hilt.inject()
        val context = instrumentation.targetContext
        initializeTestWorkManager(context)
        val deps = EntryPointAccessors.fromApplication(context, BookSearchWorkflowDependencies::class.java)
        val appearance = EntryPointAccessors.fromApplication(context, ReaderAppearanceWorkflowDependencies::class.java)
        val settings = appearance.settings() as ScopedReaderSettingsRepository
        val original = settings.settings.first()
        val group = deps.groups().selectedGroup.first()
        val title = "沉浸EPUB验收" + System.currentTimeMillis()
        val source = epubFixture(File(context.cacheDir, "$title.epub"), title)
        var id: BookId? = null
        try {
            settings.update(ReaderSettings(background = ReaderBackgroundPresets.white))
            deps.groups().selectGroup(0)
            val book = deps.publications().commit(
                deps.publications().prepare(Uri.fromFile(source).toString()),
                null,
            ).bookId
            id = book
            ActivityScenario.launch(MainActivity::class.java).use { activity ->
                activity.onActivity { it.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
                val card = compose.onNodeWithTag("shelf-book:" + book.value)
                compose.waitUntil(20_000) {
                    compose.onAllNodesWithTag(
                        "shelf-book:" + book.value,
                    ).fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
                }
                card.performScrollTo().performClick()
                compose.waitUntil(30_000) { hasWebText(activity) }
                compose.onNode(hasText(title) and hasAnyAncestor(hasTestTag("reader-page-header"))).assertIsDisplayed()
                compose.waitUntil(10_000) { !statusVisible(activity) }
                val viewport = compose.onNodeWithTag("epub-reader-viewport")
                val before = viewport.fetchSemanticsNode().boundsInRoot
                viewport.performTouchInput { click(center) }
                waitText("外观")
                compose.waitUntil(10_000) { statusVisible(activity) }
                assertEquals(before, viewport.fetchSemanticsNode().boundsInRoot)
                verifyQuickActions(settings, book, "epub-reader-viewport")
                verifyOrientation(activity, "epub-reader-viewport")
                screenshot("11-epub-menu")
                compose.onNodeWithTag("reader-top-menu-content").assertHeightIsEqualTo(58.dp)
                compose.onNodeWithText("目录").performClick()
                val directory = compose.onNodeWithTag("reader-toc-panel")
                val bounds = directory.fetchSemanticsNode().boundsInRoot
                assertEquals(0f, bounds.left, 1f)
                assertEquals(0f, bounds.top, 1f)
                assertEquals(before.height, bounds.height, 1f)
                assertTrue(bounds.width < before.width)
                compose.onNodeWithTag("reader-navigation-tab-0").assertIsSelected()
                compose.onNodeWithText("EPUB 目录").assertDoesNotExist()
                repeat(3) {
                    compose.onNodeWithTag("reader-toc-list").performTouchInput { swipeUp() }
                    assertEquals(bounds, directory.fetchSemanticsNode().boundsInRoot)
                }
                screenshot("15-left-directory-drawer")
                compose.onNodeWithTag("reader-toc-overlay").performTouchInput {
                    click(androidx.compose.ui.geometry.Offset(width - 8f, centerY))
                }
                compose.waitUntil(10_000) {
                    compose.onAllNodesWithTag(
                        "reader-toc-panel",
                    ).fetchSemanticsNodes(atLeastOneRootRequired = false).isEmpty()
                }
                assertEquals(before, viewport.fetchSemanticsNode().boundsInRoot)
                viewport.performTouchInput { click(center) }
                waitText("外观")
                compose.onNodeWithTag("book-search-open").performClick()
                val search = compose.onNodeWithTag("book-search-screen").fetchSemanticsNode().boundsInRoot
                assertEquals(before.width, search.width, 1f)
                assertEquals(before.height, search.height, 1f)
                compose.onNodeWithTag("book-search-query").performClick().performTextInput("目标")
                compose.waitForIdle()
                assertEquals(before, viewport.fetchSemanticsNode().boundsInRoot)
                screenshot("16-full-screen-search")
                compose.onNodeWithText("关闭").performClick()
                assertEquals(before, viewport.fetchSemanticsNode().boundsInRoot)
                viewport.performTouchInput { click(center) }
                waitText("外观")
                compose.onNodeWithText("外观").performClick()
                compose.onNodeWithTag("reader-appearance-sheet").assertExists()
                screenshot("12-epub-appearance")
                InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
                settings.update(
                    original.copy(pageTurnEffect = io.shenread.core.model.settings.ReaderPageTurnEffect.SCROLL),
                )
                compose.waitUntil(30_000) {
                    compose.onAllNodesWithTag(
                        "epub-scroll-resource-0",
                    ).fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
                }
                compose.waitUntil(30_000) { hasWebText(activity) }
                android.os.SystemClock.sleep(500)
                viewport.performTouchInput { click(center) }
                waitText("外观")
                screenshot("13-epub-continuous-menu")
            }
        } finally {
            id?.let {
                settings.followGlobal(it)
                deps.books().remove(it)
            }
            settings.update(original)
            deps.groups().selectGroup(group)
            source.delete()
        }
    }

    @Test fun shelfAndImmersiveReaderRetainTheirStateAcrossOverlays() = runBlocking {
        hilt.inject()
        val context = instrumentation.targetContext
        initializeTestWorkManager(context)
        val deps = EntryPointAccessors.fromApplication(context, BookSearchWorkflowDependencies::class.java)
        val appearance = EntryPointAccessors.fromApplication(context, ReaderAppearanceWorkflowDependencies::class.java)
        val settings = appearance.settings() as ScopedReaderSettingsRepository
        val original = settings.settings.first()
        val group = deps.groups().selectedGroup.first()
        val title = "神羊界面验收" + System.currentTimeMillis()
        val source = File(context.cacheDir, "$title.txt").apply {
            writeText(
                "第一章 河岸来信\n" + (1..160).joinToString("\n") {
                    "天刚亮，渡口就醒了。第 $it 段，河面升起薄雾，沿着石阶慢慢散开。他在这里等一封迟来的信，远处有人推开窗，把一盏灯收回屋里。"
                },
            )
        }
        var id: BookId? = null
        try {
            settings.update(ReaderSettings(background = ReaderBackgroundPresets.yellow))
            deps.groups().selectGroup(0)
            ActivityScenario.launch(MainActivity::class.java).use { activity ->
                activity.onActivity { it.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
                deps.imports().start(Uri.fromFile(source).toString())
                waitText("确认")
                compose.onNodeWithText("确认", useUnmergedTree = true).performClick()
                compose.waitUntil(30_000) {
                    runBlocking { deps.books().observeBookshelf().first().any { it.name == title } }
                }
                val book = deps.books().observeBookshelf().first().first { it.name == title }.id
                id = book
                val card = compose.onNodeWithTag("shelf-book:" + book.value)
                compose.waitUntil(20_000) {
                    compose.onAllNodesWithTag(
                        "shelf-books",
                    ).fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
                }
                compose.waitUntil(20_000) {
                    runCatching {
                        compose.onNodeWithTag("shelf-books").performScrollToNode(hasTestTag("shelf-book:" + book.value))
                    }.isSuccess
                }
                screenshot("01-shelf")
                compose.onNodeWithContentDescription("筛选").performClick()
                waitText("阅读状态与来源")
                screenshot("02-filter")
                compose.onNodeWithText("未读").performClick()
                compose.onNodeWithText("全部状态").performClick()
                compose.onNodeWithContentDescription("关闭筛选").performClick()
                card.performTouchInput { longClick(center) }
                waitText("已选 1 本")
                compose.onNodeWithTag("root-tab-1").assertIsNotEnabled()
                screenshot("03-selection")
                compose.onNodeWithText("取消").performClick()
                compose.onNodeWithContentDescription("管理$title").performClick()
                waitText("图书详情")
                screenshot("04-book-menu")
                instrumentation.uiAutomation.performGlobalAction(
                    android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK,
                )
                card.performClick()
                compose.waitUntil(30_000) { hasTextView(activity) }
                compose.onNodeWithTag("reader-menu").assertDoesNotExist()
                compose.onNode(hasText(title) and hasAnyAncestor(hasTestTag("reader-page-header"))).assertIsDisplayed()
                val before = textBounds(activity)
                screenshot("05-immersive-hidden-status")
                compose.onNodeWithTag("book-reader-text").performTouchInput { click(center) }
                waitText("外观")
                assertArrayEquals(before, textBounds(activity))
                verifyQuickActions(settings, book, "book-reader-text")
                verifyOrientation(activity, "book-reader-text")
                assertArrayEquals(before, textBounds(activity))
                screenshot("06-reader-menu")
                compose.onNodeWithTag("reader-top-menu-content").assertHeightIsEqualTo(58.dp)
                compose.onNodeWithText("目录").performClick()
                val drawer = compose.onNodeWithTag("reader-toc-panel").fetchSemanticsNode().boundsInRoot
                assertEquals(0f, drawer.left, 1f)
                assertEquals(0f, drawer.top, 1f)
                activity.onActivity { assertEquals(it.window.decorView.height.toFloat(), drawer.height, 1f) }
                compose.onNodeWithTag("reader-navigation-tab-0").assertIsSelected()
                compose.onNode(hasText("第一章 河岸来信") and hasClickAction()).performClick()
                compose.onNodeWithTag("reader-toc-panel").assertDoesNotExist()
                compose.onNodeWithTag("book-reader-text").performTouchInput { click(center) }
                waitText("外观")
                compose.onNodeWithText("外观").performClick()
                compose.onNodeWithTag("reader-appearance-sheet").assertExists()
                screenshot("07-appearance")
                compose.onNodeWithTag("reader-show-status-bar").assertDoesNotExist()
                InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
                compose.waitForIdle()
                compose.onNodeWithTag("reader-appearance-sheet").assertDoesNotExist()
                compose.waitUntil(10_000) { !statusVisible(activity) }
                longPressText(activity)
                waitText("复制")
                compose.onNodeWithTag("reader-menu").assertDoesNotExist()
                screenshot("09-selection-text")
                compose.onNodeWithText("复制").performClick()
                compose.waitUntil(10_000) {
                    compose.onAllNodesWithText("复制").fetchSemanticsNodes(atLeastOneRootRequired = false).isEmpty()
                }
                compose.onNodeWithTag("book-reader-text").performTouchInput { click(center) }
                waitText("外观")
                compose.onNodeWithContentDescription("返回书架").performClick()
                waitText("历史")
                compose.onNodeWithText("历史").performClick()
                compose.waitUntil(10_000) {
                    compose.onAllNodesWithTag(
                        "shelf-book:" + book.value,
                    ).fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
                }
                screenshot("10-history")
            }
        } finally {
            deps.imports().cancel()
            id?.let {
                settings.followGlobal(it)
                deps.books().remove(it)
            }
            settings.update(original)
            deps.groups().selectGroup(group)
            source.delete()
        }
    }

    private fun verifyQuickActions(settings: ScopedReaderSettingsRepository, book: BookId, viewport: String) {
        val day = runBlocking { settings.observe(book).first() }
        compose.onNodeWithTag("reader-day-night").performClick()
        compose.waitUntil(10_000) { runBlocking { settings.observe(book).first().nightMode } }
        waitText("日间")
        compose.onNodeWithText("目录").assertIsDisplayed()
        screenshot("17-night-" + viewport)
        compose.onNodeWithTag("reader-day-night").performClick()
        compose.waitUntil(10_000) { runBlocking { settings.observe(book).first() == day } }
        waitText("夜间")
        compose.onNodeWithText("目录").performClick()
        compose.onNodeWithTag("reader-navigation-tab-1").performClick().assertIsSelected()
        compose.onNodeWithText("暂无书签").assertIsDisplayed()
        compose.onNodeWithTag("reader-current-bookmark").performClick()
        waitText("删除当前页书签")
        screenshot("19-bookmarks-" + viewport)
        compose.waitForIdle()
        instrumentation.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
        compose.waitUntil(10_000) {
            compose.onAllNodesWithTag("reader-toc-panel").fetchSemanticsNodes(atLeastOneRootRequired = false).isEmpty()
        }
        compose.onNodeWithTag(viewport).performTouchInput { click(center) }
        waitText("目录")
        compose.onNodeWithText("目录").performClick()
        compose.onNodeWithTag("reader-navigation-tab-1").performClick()
        waitText("删除当前页书签")
        compose.onNodeWithTag("reader-current-bookmark").performClick()
        waitText("暂无书签")
        screenshot("20-bookmarks-empty-" + viewport)
        compose.waitForIdle()
        instrumentation.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
        compose.waitUntil(10_000) {
            compose.onAllNodesWithTag("reader-toc-panel").fetchSemanticsNodes(atLeastOneRootRequired = false).isEmpty()
        }
        compose.onNodeWithTag(viewport).performTouchInput { click(center) }
        waitText("更多")
        compose.onNodeWithText("更多").performClick()
        waitText("书籍信息")
        listOf("导出", "备份", "编辑").forEach { compose.onNodeWithText(it).assertIsDisplayed() }
        compose.onNodeWithText("书内搜索").assertDoesNotExist()
        screenshot("21-more-" + viewport)
        compose.onNodeWithText("目录").assertIsDisplayed()
        compose.onNodeWithText("更多").performClick()
        compose.waitUntil(10_000) {
            compose.onAllNodesWithTag("reader-more-menu").fetchSemanticsNodes(atLeastOneRootRequired = false).isEmpty()
        }
        compose.onNodeWithText("外观").assertIsDisplayed()
        compose.onNodeWithText("更多").performClick()
        compose.onNodeWithText("编辑").performClick()
        waitText("保存并继续阅读")
        compose.onNodeWithTag("correction-undo").assertIsDisplayed()
        compose.onNodeWithText("取消").performClick()
        compose.waitUntil(10_000) {
            compose.onAllNodesWithText("保存并继续阅读").fetchSemanticsNodes(atLeastOneRootRequired = false).isEmpty()
        }
        compose.onNodeWithTag(viewport).performTouchInput { click(center) }
        waitText("更多")
        compose.onNodeWithText("更多").performClick()
        compose.onNodeWithText("导出").performClick()
        compose.waitUntil(10_000) {
            compose.onAllNodesWithTag(
                "book-export-corrected",
            ).fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
        }
        compose.onNodeWithText("关闭").assertDoesNotExist()
        val sheet = compose.onNodeWithTag("edge-sheet-surface").fetchSemanticsNode().boundsInRoot
        var windowWidth = 0
        instrumentation.runOnMainSync {
            windowWidth = instrumentation.targetContext.resources.displayMetrics.widthPixels
        }
        assertEquals(0f, sheet.left, 1f)
        assertEquals(windowWidth.toFloat(), sheet.width, 1f)
        screenshot("22-export-submenu-" + viewport)
        compose.waitForIdle()
        instrumentation.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
        compose.waitUntil(10_000) {
            compose.onAllNodesWithTag(
                "edge-sheet-surface",
            ).fetchSemanticsNodes(atLeastOneRootRequired = false).isEmpty()
        }
        compose.onNodeWithTag(viewport).performTouchInput { click(center) }
        waitText("外观")
    }

    private fun ensureOrientationAction(viewport: String) {
        if (!compose.onNodeWithTag("reader-menu").isDisplayed()) {
            compose.onNodeWithTag(viewport).performTouchInput {
                click(center)
            }
        }
        waitText("更多")
        if (!compose.onNodeWithTag("reader-orientation").isDisplayed()) compose.onNodeWithText("更多").performClick()
        compose.waitUntil(10_000) { compose.onNodeWithTag("reader-orientation").isDisplayed() }
    }

    private fun verifyOrientation(activity: ActivityScenario<MainActivity>, viewport: String) {
        ensureOrientationAction(viewport)
        compose.onNodeWithText("横屏").assertIsDisplayed()
        compose.onNodeWithTag("reader-orientation").performClick()
        compose.waitUntil(30_000) {
            var landscape = false
            activity.onActivity {
                landscape =
                    it.resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
            }
            landscape
        }
        compose.waitUntil(30_000) {
            if (viewport ==
                "book-reader-text"
            ) {
                hasTextView(activity)
            } else {
                hasWebText(activity)
            }
        }
        compose.waitForIdle()
        compose.waitUntil(30_000) { compose.onNodeWithTag(viewport).isDisplayed() }
        ensureOrientationAction(viewport)
        compose.onNodeWithText("竖屏").assertIsDisplayed()
        screenshot("18-landscape-" + viewport)
        compose.onNodeWithTag("reader-orientation").performClick()
        compose.waitUntil(30_000) {
            var portrait = false
            activity.onActivity {
                portrait =
                    it.resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_PORTRAIT
            }
            portrait
        }
        compose.waitUntil(30_000) {
            if (viewport ==
                "book-reader-text"
            ) {
                hasTextView(activity)
            } else {
                hasWebText(activity)
            }
        }
        compose.waitForIdle()
        compose.waitUntil(30_000) { compose.onNodeWithTag(viewport).isDisplayed() }
        ensureOrientationAction(viewport)
        compose.onNodeWithText("横屏").assertIsDisplayed()
    }

    private fun waitText(value: String) = compose.waitUntil(30_000) {
        compose.onAllNodesWithText(value).fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
    }
    private fun hasTextView(activity: ActivityScenario<MainActivity>): Boolean {
        var result = false
        activity.onActivity { host ->
            result =
                descendants(host.window.decorView).filterIsInstance<PaginatedTextView>().any { it.pageCount > 0 }
        }
        return result
    }
    private fun hasWebText(activity: ActivityScenario<MainActivity>): Boolean {
        val loaded = java.util.concurrent.atomic.AtomicBoolean(false)
        activity.onActivity { host ->
            descendants(host.window.decorView).filterIsInstance<android.webkit.WebView>().filter {
                it.isShown
            }.forEach {
                it.evaluateJavascript("document.body && document.body.innerText.length > 20") { result ->
                    loaded.set(result == "true")
                }
            }
        }
        instrumentation.waitForIdleSync()
        return loaded.get()
    }
    private fun textBounds(activity: ActivityScenario<MainActivity>): IntArray {
        var bounds = intArrayOf()
        activity.onActivity { host ->
            val view = descendants(host.window.decorView).filterIsInstance<PaginatedTextView>().first()
            val location = IntArray(2).also(view::getLocationInWindow)
            bounds = intArrayOf(location[0], location[1], view.width, view.height)
        }
        return bounds
    }
    private fun statusVisible(activity: ActivityScenario<MainActivity>): Boolean {
        var shown = false
        activity.onActivity {
            val insets = ViewCompat.getRootWindowInsets(it.window.decorView)
            shown = insets?.isVisible(WindowInsetsCompat.Type.statusBars()) == true
        }
        return shown
    }
    private fun screenshot(name: String) {
        compose.waitForIdle()
        instrumentation.waitForIdleSync()
        android.os.SystemClock.sleep(300)
        instrumentation.uiAutomation.takeScreenshot()?.let { bitmap ->
            val output = File(instrumentation.targetContext.filesDir, "shenread-ui/$name.png")
            output.parentFile?.mkdirs()
            output.outputStream().use {
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
            }
            bitmap.recycle()
        }
    }
    private fun longPressText(activity: ActivityScenario<MainActivity>) {
        var x = 0f
        var y = 0f
        activity.onActivity { host ->
            val view = descendants(host.window.decorView).filterIsInstance<PaginatedTextView>().first()
            val location = IntArray(2).also(view::getLocationOnScreen)
            x = location[0] + view.width * .45f
            y = location[1] + view.height * .4f
        }
        val down = android.os.SystemClock.uptimeMillis()
        fun send(action: Int) {
            val event = android.view.MotionEvent.obtain(down, android.os.SystemClock.uptimeMillis(), action, x, y, 0)
            instrumentation.sendPointerSync(event)
            event.recycle()
        }
        send(android.view.MotionEvent.ACTION_DOWN)
        android.os.SystemClock.sleep(700)
        send(android.view.MotionEvent.ACTION_UP)
    }
    private fun descendants(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) for (index in 0 until view.childCount) yieldAll(descendants(view.getChildAt(index)))
    }
}
