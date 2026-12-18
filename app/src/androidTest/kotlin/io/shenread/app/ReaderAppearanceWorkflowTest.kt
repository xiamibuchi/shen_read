@file:Suppress("MagicNumber")

package io.shenread.app

import android.app.Activity
import android.net.Uri
import android.text.Layout
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.components.SingletonComponent
import io.shenread.core.data.repository.ReaderAppearanceAssets
import io.shenread.core.data.repository.ReaderSettingsRepository
import io.shenread.core.data.repository.ScopedReaderSettingsRepository
import io.shenread.core.datastore.AppearanceSettingsStore
import io.shenread.core.model.book.*
import io.shenread.core.model.settings.*
import io.shenread.feature.reader.page.PaginatedTextView
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs

@EntryPoint
@InstallIn(SingletonComponent::class)
interface ReaderAppearanceWorkflowDependencies {
    fun settings(): ReaderSettingsRepository
    fun assets(): ReaderAppearanceAssets
}

/** The real Hilt graph, editable settings sheet, Android text raster and Readium WebView. */
@HiltAndroidTest
class ReaderAppearanceWorkflowTest {
    @get:Rule(order = 0)
    val hilt = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val compose = createEmptyComposeRule()

    @Before fun wakeDevice() = wakeReaderTestDevice()

    @Test fun appThemeAndDarkModeRemainSelectedAfterRecreation() = runBlocking<Unit> {
        hilt.inject()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        initializeTestWorkManager(context)
        val store = AppearanceSettingsStore(context)
        val original = store.settings.first()
        try {
            store.setDarkMode(AppDarkMode.LIGHT)
            store.setTheme(AppTheme.GREEN)
            ActivityScenario.launch(MainActivity::class.java).use { activity ->
                compose.onNodeWithTag("root-tab-2").performClick()
                compose.onNodeWithTag("settings-section-APPEARANCE").performClick()
                compose.onNodeWithText("墨绿").assertIsSelected()
                screenshot("app-appearance-light")
                compose.onNodeWithText("海蓝").performScrollTo().performClick()
                compose.onNodeWithText("深色").performScrollTo().performClick()
                compose.waitUntil(10_000) {
                    runBlocking { store.settings.first() == AppAppearance(AppTheme.BLUE, AppDarkMode.DARK) }
                }
                activity.recreate()
                compose.onNodeWithText("深色").performScrollTo().assertIsSelected()
                compose.onNodeWithText("海蓝").assertIsSelected()
                screenshot("app-appearance-dark")
            }
        } finally {
            store.setTheme(original.theme)
            store.setDarkMode(original.darkMode)
        }
    }

    @Test fun readingScopeSwitchesWithoutWritingAndOnlyEditsTheSelectedBook() = runBlocking<Unit> {
        val (deps, appearance) = dependencies()
        val scoped = appearance.settings() as ScopedReaderSettingsRepository
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val original = scoped.settings.first()
        val title = "范围卡验收" + System.currentTimeMillis()
        val source = File(context.cacheDir, "$title.txt").apply {
            writeText("第一章 设置范围\n" + "天刚亮，渡口还很安静。\n".repeat(160))
        }
        val book = deps.positions().commit(deps.positions().prepare(Uri.fromFile(source).toString()).token, null).bookId
        try {
            scoped.update(original.copy(textSizeSp = 18f, useDefaultTextSize = false))
            ActivityScenario.launch(MainActivity::class.java).use { activity ->
                openBook(book)
                waitTextView(activity) { it.pageCount > 1 }
                activity.onActivity { host ->
                    descendants(host.window.decorView).filterIsInstance<PaginatedTextView>().first().seekToFraction(.4f)
                }
                val anchor = currentAnchor(activity)
                showReaderMenu("book-reader-text")
                compose.onNodeWithText("外观").performClick()
                val globalScope = compose.onNodeWithText("全局默认").assertIsSelected()
                val bookScope = compose.onNodeWithText("本书", substring = false)
                val sheet = compose.onNodeWithTag("reader-appearance-sheet")
                val typographyBounds = sheet.fetchSemanticsNode().boundsInRoot
                compose.onNodeWithText("影响跟随全局的图书").assertIsDisplayed()
                screenshot("reader-scope-global")
                bookScope.performClick().assertIsSelected()
                compose.onNodeWithText("跟随全局，可单独调整").assertIsDisplayed()
                assertEquals(typographyBounds, sheet.fetchSemanticsNode().boundsInRoot)
                assertFalse(scoped.isOverridden(book).first())
                screenshot("reader-scope-book")
                compose.onNodeWithTag("reader-font-larger").performClick()
                compose.waitUntil(10_000) { runBlocking { scoped.observe(book).first().textSizeSp == 19f } }
                assertEquals(18f, scoped.settings.first().textSizeSp)
                val reset = compose.onNodeWithText("同步到全局").assertIsDisplayed()
                assertEquals(typographyBounds, sheet.fetchSemanticsNode().boundsInRoot)
                screenshot("reader-scope-override")
                compose.onNodeWithText("显示").performClick()
                val displayBounds = sheet.fetchSemanticsNode().boundsInRoot
                globalScope.performClick().assertIsSelected()
                assertEquals(displayBounds, sheet.fetchSemanticsNode().boundsInRoot)
                bookScope.performClick().assertIsSelected()
                assertEquals(displayBounds, sheet.fetchSemanticsNode().boundsInRoot)
                verifySettingsSurviveResize(activity, anchor)
                reset.performClick()
                compose.waitUntil(10_000) { runBlocking { !scoped.isOverridden(book).first() } }
                assertEquals(18f, scoped.observe(book).first().textSizeSp)
            }
        } finally {
            scoped.followGlobal(book)
            deps.books().remove(book)
            scoped.update(original)
            source.delete()
        }
    }

    private fun verifySettingsSurviveResize(activity: ActivityScenario<MainActivity>, anchor: Int) {
        if (InstrumentationRegistry.getArguments().getString("appearanceResize") != "true") return
        val close = "关闭阅读设置"
        val portrait = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        val landscape = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        val original = AtomicReference(portrait)
        activity.onActivity {
            original.set(it.requestedOrientation)
            it.requestedOrientation = landscape
        }
        try {
            compose.waitUntil(15_000) {
                compose.onAllNodesWithContentDescription(close).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithText("显示").assertIsSelected()
            compose.onNodeWithText("本书", substring = false).assertIsSelected()
            waitTextView(activity) { it.pageOfOffset(anchor) == it.currentPage }
            screenshot("reader-settings-wide")
            val sidebar = compose.onNodeWithTag("reader-appearance-sheet").fetchSemanticsNode().boundsInRoot
            compose.onNodeWithText("阅读背景").performScrollTo().performClick()
            val background = compose.onNodeWithTag("reader-background-settings").assertIsDisplayed()
                .fetchSemanticsNode().boundsInRoot
            assertTrue(background.left >= sidebar.left && background.right <= sidebar.right)
            dismissSheet()
            activity.onActivity { it.requestedOrientation = portrait }
            compose.waitUntil(15_000) {
                compose.onAllNodesWithContentDescription(close).fetchSemanticsNodes().isEmpty()
            }
            compose.onNodeWithText("显示").assertIsSelected()
            compose.onNodeWithText("本书", substring = false).assertIsSelected()
            waitTextView(activity) { it.pageOfOffset(anchor) == it.currentPage }
        } finally {
            activity.onActivity { it.requestedOrientation = original.get() }
        }
    }

    @Test fun globalAppearanceDefaultsAndPercentageMarginsKeepTheTextAnchor() = runBlocking<Unit> {
        val (deps, appearance) = dependencies()
        val scoped = appearance.settings() as ScopedReaderSettingsRepository
        val original = scoped.settings.first()
        val group = deps.groups().selectedGroup.first()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val title = "全局外观验收" + System.currentTimeMillis()
        val source = File(context.cacheDir, "$title.txt").apply {
            writeText(
                "第一章 外观验收\n" + (1..600).joinToString("\n") {
                    "第 $it 段：字体和字号改变时，左右留白始终按屏幕宽度计算，阅读位置保留。"
                },
            )
        }
        var book: BookId? = null
        try {
            scoped.update(ReaderSettings(background = ReaderBackgroundPresets.parchment))
            deps.groups().selectGroup(0)
            ActivityScenario.launch(MainActivity::class.java).use { activity ->
                val id = importTxt(deps, source, title).also { book = it }
                openBook(id)
                waitTextView(activity) { it.pageCount > 4 }
                activity.onActivity { host ->
                    descendants(host.window.decorView).filterIsInstance<PaginatedTextView>()
                        .first().seekToFraction(.4f)
                }
                val anchor = currentAnchor(activity)
                showReaderMenu("book-reader-text")
                compose.onNodeWithText("外观").performClick()
                compose.onNodeWithText("全局默认").assertIsSelected()
                compose.onNodeWithText("显示").performClick()
                val quickId = compose.onNodeWithTag("reader-appearance-sheet").fetchSemanticsNode().id
                val quickBounds = compose.onNodeWithTag("reader-appearance-sheet").fetchSemanticsNode().boundsInRoot
                compose.onNodeWithText("切换字体 ›").assertDoesNotExist()
                compose.onNodeWithText("方案 ›").assertDoesNotExist()
                compose.onNodeWithTag("reader-brightness-system").performClick()
                compose.waitUntil(10_000) { runBlocking { !scoped.settings.first().followSystemBrightness } }
                assertEquals(
                    quickBounds,
                    compose.onNodeWithTag("reader-appearance-sheet").fetchSemanticsNode().boundsInRoot,
                )
                screenshot("01-quick")
                compose.onNodeWithText("排版").performClick()
                screenshot("02-typography")
                compose.onNodeWithText("使用图书内置样式").assertDoesNotExist()
                compose.onNodeWithText("设置方案").assertDoesNotExist()
                compose.onNodeWithText("字体", substring = false).performScrollTo().performClick()
                compose.onNodeWithText("等宽字体").performClick()
                compose.onNodeWithText("间距与边距").performScrollTo().performClick()
                compose.onNodeWithTag("spacing-左右边距").performSemanticsAction(SemanticsActions.SetProgress) { it(6f) }
                compose.onNodeWithText("每侧 6%").assertExists()
                screenshot("03-spacing")
                dismissSheet()
                assertEquals(quickId, compose.onNodeWithTag("reader-appearance-sheet").fetchSemanticsNode().id)
                compose.onNodeWithText("排版").assertIsSelected()
                closeSettings()
                showReaderMenu("book-reader-text")
                compose.onNodeWithText("更多").performClick()
                compose.onNodeWithText("正文工具").performClick()
                compose.onNodeWithText("文本编码").assertIsDisplayed()
                dismissSheet()
                waitTextView(activity) { it.style.horizontalMarginDp > 0 && it.pageOfOffset(anchor) == it.currentPage }
                var margin = 0f
                activity.onActivity { owner ->
                    val view = descendants(owner.window.decorView).filterIsInstance<PaginatedTextView>().first()
                    margin = view.style.horizontalMarginDp
                    assertEquals(portraitMarginPx(owner) / owner.resources.displayMetrics.density, margin, .5f)
                }
                showReaderMenu("book-reader-text")
                compose.onNodeWithText("外观").performClick()
                compose.onNodeWithText("全局默认").assertIsSelected()
                compose.onNodeWithText("A+").performClick()
                compose.waitUntil(10_000) { runBlocking { !scoped.settings.first().useDefaultTextSize } }
                val size = scoped.settings.first().textSizeSp
                closeSettings()
                waitTextView(activity) { it.style.textSizeSp == size }
                activity.onActivity { owner ->
                    val view = descendants(owner.window.decorView).filterIsInstance<PaginatedTextView>().first()
                    assertEquals(margin, view.style.horizontalMarginDp, .001f)
                }
                showReaderMenu("book-reader-text")
                compose.onNodeWithText("外观").performClick()
                compose.onNodeWithText("全局默认").assertIsSelected()
                compose.onNodeWithText("显示").performClick()
                compose.onNodeWithText("恢复默认设置").assertDoesNotExist()
                compose.onNodeWithText("恢复默认").assertIsDisplayed().performClick()
                compose.waitUntil(10_000) {
                    runBlocking {
                        scoped.settings.first() ==
                            ReaderSettings(background = ReaderBackgroundPresets.white)
                    }
                }
                screenshot("05-restore-defaults")
                closeSettings()
                compose.onNodeWithTag("reader-time-battery").assertIsDisplayed()
                showReaderMenu("book-reader-text")
                compose.onNodeWithText("目录").performClick()
                compose.onNodeWithContentDescription("排序").performClick()
                compose.onNodeWithText("正序").assertIsSelected()
                compose.onNodeWithText("倒序").performClick()
                compose.onNodeWithContentDescription("排序").performClick()
                compose.onNodeWithText("倒序").assertIsSelected()
                screenshot("04-directory-order")
                compose.onNodeWithText("正序").performClick()
            }
        } finally {
            deps.imports().cancel()
            book?.let { deps.books().remove(it) }
            scoped.update(original)
            deps.groups().selectGroup(group)
            source.delete()
        }
    }

    @Test fun epubUsesTheGlobalTextureAndNightThemeWithoutBookSpecificOverrides() = runBlocking {
        val (deps, appearance) = dependencies()
        val scoped = appearance.settings() as ScopedReaderSettingsRepository
        val original = scoped.settings.first()
        val group = deps.groups().selectedGroup.first()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val title = "全局EPUB验收" + System.currentTimeMillis()
        val source = epubFixture(File(context.cacheDir, "$title.epub"), title)
        var book: BookId? = null
        try {
            scoped.update(
                ReaderSettings(textSizeSp = 22f, useDefaultTextSize = false, background = ReaderBackgroundPresets.xuan),
            )
            deps.groups().selectGroup(0)
            val id = deps.publications().commit(
                deps.publications().prepare(Uri.fromFile(source).toString()),
                null,
            ).bookId.also {
                book =
                    it
            }
            scoped.updateBook(id, ReaderSettings(textSizeSp = 31f))
            ActivityScenario.launch(MainActivity::class.java).use { activity ->
                openBook(id)
                waitDocument(activity, "ch1.xhtml", PAPER_SCRIPT)
                val viewport = compose.onNodeWithTag("epub-reader-viewport").fetchSemanticsNode().boundsInRoot
                activity.onActivity { owner ->
                    val paper = descendants(owner.window.decorView).first {
                        it.javaClass.simpleName ==
                            "EpubPageTurnHost"
                    }
                    assertEquals(viewport.width, paper.width.toFloat(), 1f)
                    assertEquals(viewport.height, paper.height.toFloat(), 1f)
                    assertTrue(paper.paddingTop >= 24 * owner.resources.displayMetrics.density)
                    assertTrue(paper.paddingBottom >= 28 * owner.resources.displayMetrics.density)
                }
                screenshot("07-epub-themed-immersive")
                showReaderMenu("epub-reader-viewport")
                screenshot("08-epub-themed-bars")
                compose.onNodeWithText("外观").performClick()
                compose.onNodeWithTag("publisher-styles").assertDoesNotExist()
                compose.onNodeWithText("行距").assertIsDisplayed()
                compose.onNodeWithText("间距与边距").assertIsDisplayed()
                screenshot("06-epub-quick")
                compose.onNodeWithText("显示").performClick()
                compose.onNodeWithText("更多 ›").performClick()
                compose.onNodeWithTag("background-solids").assertIsDisplayed()
                compose.onNodeWithTag("background-textures").assertIsDisplayed()
                screenshot("05-backgrounds")
                compose.onNodeWithText("宣纸").assertExists()
                compose.onNodeWithText("羊皮纸").assertExists()
                compose.onNodeWithText("纹理强度").assertDoesNotExist()
                compose.onNodeWithText("夜间").performClick()
                dismissSheet()
                closeSettings()
                waitDocument(activity, "ch1.xhtml", NIGHT_SCRIPT)
                assertEquals(22f, scoped.observe(id).first().textSizeSp, 0f)
            }
        } finally {
            book?.let {
                scoped.followGlobal(it)
                deps.books().remove(it)
            }
            scoped.update(original)
            deps.groups().selectGroup(group)
            source.delete()
        }
    }

    @Test fun continuousEpubKeepsItsRendererWhenTheFullPageBackgroundChanges() = runBlocking {
        val (deps, appearance) = dependencies()
        val scoped = appearance.settings() as ScopedReaderSettingsRepository
        val original = scoped.settings.first()
        val group = deps.groups().selectedGroup.first()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val title = "连续背景验收" + System.currentTimeMillis()
        val source = epubFixture(File(context.cacheDir, "$title.epub"), title)
        var book: BookId? = null
        try {
            val settings = ReaderSettings(
                textSizeSp = 22f,
                useDefaultTextSize = false,
                pageTurnEffect = ReaderPageTurnEffect.SCROLL,
                background = ReaderBackgroundPresets.xuan,
            )
            scoped.update(settings)
            deps.groups().selectGroup(0)
            val id = deps.publications().commit(
                deps.publications().prepare(Uri.fromFile(source).toString()),
                null,
            ).bookId.also {
                book =
                    it
            }
            ActivityScenario.launch(MainActivity::class.java).use { activity ->
                openBook(id)
                waitDocument(activity, "ch1.xhtml", PAPER_SCRIPT)
                compose.waitUntil(30_000) {
                    compose.onAllNodesWithTag(
                        "epub-continuous-ready",
                    ).fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
                }
                var web: WebView? = null
                activity.onActivity { owner ->
                    web = descendants(owner.window.decorView).filterIsInstance<WebView>()
                        .first { it.isShown && it.url?.contains("ch1.xhtml") == true }
                }
                val before = deps.positions().position(id)?.epub
                scoped.update(
                    settings.copy(
                        background = ReaderBackgroundPresets.parchment,
                        showChapterName = false,
                        showTimeBattery = true,
                        eyeComfort = true,
                    ),
                )
                waitDocument(
                    activity,
                    "ch1.xhtml",
                    """
                    getComputedStyle(document.documentElement).backgroundColor === 'rgba(0, 0, 0, 0)' &&
                    getComputedStyle(document.querySelector('p')).color === 'rgb(58, 50, 38)'
                    """.trimIndent(),
                )
                activity.onActivity { owner -> assertTrue(descendants(owner.window.decorView).any { it === web }) }
                assertEquals(before, deps.positions().position(id)?.epub)
                compose.onNodeWithTag("reader-time-battery").assertIsDisplayed()
                compose.onNodeWithTag("reader-eye-comfort").assertExists()
                screenshot("09-continuous-full-paper")
            }
        } finally {
            book?.let { deps.books().remove(it) }
            scoped.update(original)
            deps.groups().selectGroup(group)
            source.delete()
        }
    }

    @Test fun readingDisplayChoicesAndMoreScreenTimeKeepTheTextLayoutAndPosition() = runBlocking {
        val (deps, appearance) = dependencies()
        val scoped = appearance.settings() as ScopedReaderSettingsRepository
        val original = scoped.settings.first()
        val group = deps.groups().selectedGroup.first()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val originalSystemTimeout = android.provider.Settings.System.getLong(
            context.contentResolver,
            android.provider.Settings.System.SCREEN_OFF_TIMEOUT,
        )
        val title = "显示设置验收" + System.currentTimeMillis()
        val source = File(context.cacheDir, "$title.txt").apply {
            writeText("第一章 显示设置\n" + (1..300).joinToString("\n") { "第 $it 段：显示开关与亮屏选项只改变交互和装饰，保留当前文字布局和阅读位置。" })
        }
        var book: BookId? = null
        try {
            scoped.update(ReaderSettings(background = ReaderBackgroundPresets.parchment, showTimeBattery = false))
            deps.groups().selectGroup(0)
            ActivityScenario.launch(MainActivity::class.java).use { activity ->
                val id = importTxt(deps, source, title).also { book = it }
                openBook(id)
                waitTextView(activity) { it.pageCount > 4 }
                var layout: Any? = null
                val layoutField = PaginatedTextView::class.java.getDeclaredField("layout").apply { isAccessible = true }
                activity.onActivity { owner ->
                    val view = descendants(owner.window.decorView).filterIsInstance<PaginatedTextView>().first()
                    view.seekToFraction(.35f)
                    layout = layoutField.get(view)
                }
                val anchor = currentAnchor(activity)
                compose.onNodeWithTag("reader-time-battery").assertDoesNotExist()
                openTextSettings()
                compose.onNodeWithText("显示").performClick()
                listOf("显示章节名", "显示时间电量", "护眼模式").forEach {
                    compose.onNodeWithText(it).performScrollTo().performClick()
                }
                compose.onNodeWithText("屏幕关闭时间").performScrollTo().performClick()
                compose.onNodeWithText("5 分钟").performClick()
                compose.waitUntil(10_000) {
                    runBlocking {
                        scoped.settings.first().screenTimeout ==
                            ReaderScreenTimeout.FIVE_MINUTES
                    }
                }
                screenshot("10-display-settings")
                closeSettings()
                compose.onNodeWithText("第一章 显示设置").assertDoesNotExist()
                compose.onNodeWithTag("reader-time-battery").assertIsDisplayed()
                compose.onNodeWithTag("reader-eye-comfort").assertExists()
                activity.onActivity { owner ->
                    val view = descendants(owner.window.decorView).filterIsInstance<PaginatedTextView>().first()
                    assertSame(layout, layoutField.get(view))
                    assertEquals(view.pageOfOffset(anchor), view.currentPage)
                    assertTrue(
                        owner.window.attributes.flags and android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON !=
                            0,
                    )
                }
                screenshot("11-clock-battery-footer")
                showReaderMenu("book-reader-text")
                compose.onNodeWithTag("reader-orientation").assertDoesNotExist()
                compose.onNodeWithText("更多").performClick()
                compose.onNodeWithTag("reader-orientation").assertIsDisplayed()
                compose.onNodeWithTag("reader-screen-timeout-open").performClick()
                compose.onNodeWithTag("reader-screen-timeout").assertIsDisplayed()
                screenshot("12-more-screen-time")
                compose.onNodeWithText("保持常亮").performClick()
                compose.waitUntil(10_000) {
                    runBlocking {
                        scoped.settings.first().screenTimeout ==
                            ReaderScreenTimeout.ALWAYS
                    }
                }
                assertEquals(
                    originalSystemTimeout,
                    android.provider.Settings.System.getLong(
                        context.contentResolver,
                        android.provider.Settings.System.SCREEN_OFF_TIMEOUT,
                    ),
                )
            }
        } finally {
            deps.imports().cancel()
            book?.let { deps.books().remove(it) }
            scoped.update(original)
            deps.groups().selectGroup(group)
            source.delete()
        }
    }

    @Test fun brightnessAppliesToReadingAndSubpagesAndRestoresTheWindowOnExit() = runBlocking {
        val (deps, appearance) = dependencies()
        val scoped = appearance.settings() as ScopedReaderSettingsRepository
        val original = scoped.settings.first()
        val group = deps.groups().selectedGroup.first()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val resolver = context.contentResolver
        val systemBrightness = android.provider.Settings.System.getInt(
            resolver,
            android.provider.Settings.System.SCREEN_BRIGHTNESS,
        )
        val systemMode = android.provider.Settings.System.getInt(
            resolver,
            android.provider.Settings.System.SCREEN_BRIGHTNESS_MODE,
        )
        val title = "阅读亮度验收" + System.currentTimeMillis()
        val source = File(context.cacheDir, "$title.txt").apply {
            writeText("第一章 亮度\n" + "调节阅读亮度，退出时恢复系统，正文和阅读位置保持。\n".repeat(300))
        }
        var book: BookId? = null
        try {
            scoped.update(ReaderSettings())
            deps.groups().selectGroup(0)
            ActivityScenario.launch(MainActivity::class.java).use { activity ->
                var initialBrightness = -1f
                activity.onActivity { initialBrightness = it.window.attributes.screenBrightness }
                val id = importTxt(deps, source, title).also { book = it }
                openBook(id)
                waitTextView(activity) { it.pageCount > 1 }
                showReaderMenu("book-reader-text")
                compose.onNodeWithText("外观").performClick()
                compose.onNodeWithText("显示").performClick()
                compose.onNodeWithTag("reader-brightness-system").assertIsOn()
                compose.onNodeWithTag("reader-brightness").performSemanticsAction(SemanticsActions.SetProgress) {
                    it(.32f)
                }
                compose.waitUntil(10_000) { runBlocking { !scoped.settings.first().followSystemBrightness } }
                fun assertBrightness(value: Float) = activity.onActivity { host ->
                    assertEquals(value, host.window.attributes.screenBrightness, .001f)
                    val dialogs = android.view.inspector.WindowInspector.getGlobalWindowViews()
                        .filter { it.isShown && it !== host.window.decorView }
                    assertTrue(dialogs.isNotEmpty())
                    dialogs.forEach { root ->
                        assertEquals(
                            value,
                            (root.layoutParams as android.view.WindowManager.LayoutParams).screenBrightness,
                            .001f,
                        )
                    }
                }
                compose.waitForIdle()
                assertBrightness(.32f)
                screenshot("13-reading-brightness")
                compose.onNodeWithText("阅读背景").performClick()
                compose.onNodeWithTag("reader-background-settings").assertExists()
                assertBrightness(.32f)
                dismissSheet()
                compose.onNodeWithTag("reader-brightness-system").performClick()
                compose.waitUntil(10_000) { runBlocking { scoped.settings.first().followSystemBrightness } }
                compose.waitForIdle()
                assertBrightness(-1f)
                compose.onNodeWithTag("reader-brightness").performSemanticsAction(SemanticsActions.SetProgress) {
                    it(.42f)
                }
                compose.waitUntil(10_000) { runBlocking { scoped.settings.first().brightness == .42f } }
                closeSettings()
                showReaderMenu("book-reader-text")
                compose.onNodeWithContentDescription("返回书架").performClick()
                compose.waitUntil(15_000) {
                    compose.onAllNodesWithTag("shelf-book:" + id.value)
                        .fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
                }
                activity.onActivity { assertEquals(initialBrightness, it.window.attributes.screenBrightness, 0f) }
                assertEquals(
                    systemBrightness,
                    android.provider.Settings.System.getInt(
                        resolver,
                        android.provider.Settings.System.SCREEN_BRIGHTNESS,
                    ),
                )
                assertEquals(
                    systemMode,
                    android.provider.Settings.System.getInt(
                        resolver,
                        android.provider.Settings.System.SCREEN_BRIGHTNESS_MODE,
                    ),
                )
            }
        } finally {
            deps.imports().cancel()
            book?.let { deps.books().remove(it) }
            scoped.update(original)
            deps.groups().selectGroup(group)
            source.delete()
        }
    }

    @Test fun epubTypographyAndMarginsApplyOnLaterPagesDoubleColumnsAndContinuousViewport() = runBlocking {
        val (deps, appearance) = dependencies()
        val scoped = appearance.settings() as ScopedReaderSettingsRepository
        val original = scoped.settings.first()
        val group = deps.groups().selectedGroup.first()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val title = "EPUB边距验收" + System.currentTimeMillis()
        val source = epubFixture(File(context.cacheDir, "$title.epub"), title)
        var book: BookId? = null
        try {
            val settings = ReaderSettings(
                textSizeSp = 22f,
                useDefaultTextSize = false,
                columnMode = ReaderColumnMode.SINGLE,
                verticalMarginEm = 0f,
            )
            scoped.update(settings)
            deps.groups().selectGroup(0)
            val id = deps.publications().commit(
                deps.publications().prepare(Uri.fromFile(source).toString()),
                null,
            ).bookId.also {
                book =
                    it
            }
            ActivityScenario.launch(MainActivity::class.java).use { activity ->
                openBook(id)
                waitDocument(activity, "ch1.xhtml", PAPER_SCRIPT)
                var top = 0
                var bottom = 0
                fun checkPaper(delta: Float) = activity.onActivity { owner ->
                    val paper = descendants(owner.window.decorView).first {
                        it.javaClass.simpleName ==
                            "EpubPageTurnHost"
                    }
                    val px = android.util.TypedValue.applyDimension(
                        android.util.TypedValue.COMPLEX_UNIT_SP,
                        delta,
                        owner.resources.displayMetrics,
                    )
                    assertEquals(top + px, paper.paddingTop.toFloat(), 1f)
                    assertEquals(bottom + px, paper.paddingBottom.toFloat(), 1f)
                    val web = descendants(paper).filterIsInstance<WebView>().first { it.isShown }
                    val paperPosition = IntArray(2)
                    val webPosition = IntArray(2)
                    paper.getLocationOnScreen(paperPosition)
                    web.getLocationOnScreen(webPosition)
                    assertTrue(webPosition[1] >= paperPosition[1] + paper.paddingTop)
                }
                activity.onActivity { owner ->
                    val paper = descendants(owner.window.decorView).first {
                        it.javaClass.simpleName ==
                            "EpubPageTurnHost"
                    }
                    top = paper.paddingTop
                    bottom = paper.paddingBottom
                }
                val spaced = settings.copy(
                    verticalMarginEm = 2f,
                    horizontalMarginPercent = 6f,
                    lineSpacingMultiplier = 2f,
                    letterSpacingEm = .2f,
                    paragraphSpacingEm = 2f,
                    fontWeight = 700,
                )
                scoped.update(spaced)
                val typography = """
                    (()=>{const s=getComputedStyle(document.querySelector('p'));
                    return s.fontWeight==='700' && Math.abs(parseFloat(s.letterSpacing)-4.4)<.1 &&
                    Math.abs(parseFloat(s.lineHeight)-44)<.1 && Math.abs(parseFloat(s.marginBottom)-44)<.1 &&
                    Math.abs(parseFloat(s.textIndent)-44)<.1 && getComputedStyle(document.body).paddingTop==='0px';})()
                """.trimIndent()
                waitDocument(activity, "ch1.xhtml", typography)
                checkPaper(44f)
                waitEpubPaper(activity)
                screenshot("14-epub-vertical-margin")
                fun checkHorizontalPercent() = activity.onActivity { owner ->
                    val paper = descendants(owner.window.decorView).first {
                        it.javaClass.simpleName ==
                            "EpubPageTurnHost"
                    }
                    val expected = portraitMarginPx(owner)
                    assertEquals(expected, paper.paddingLeft.toFloat(), 1f)
                    assertEquals(expected, paper.paddingRight.toFloat(), 1f)
                }
                checkHorizontalPercent()
                scoped.update(spaced.copy(textSizeSp = 28f))
                waitDocument(activity, "ch1.xhtml", "getComputedStyle(document.querySelector('p')).fontSize === '28px'")
                waitEpubPaper(activity)
                checkHorizontalPercent()
                checkPaper(56f)
                scoped.update(spaced)
                waitDocument(activity, "ch1.xhtml", typography)
                waitEpubPaper(activity)
                compose.onNodeWithTag("epub-reader-viewport").performTouchInput {
                    click(androidx.compose.ui.geometry.Offset(width * .9f, height * .5f))
                }
                compose.waitUntil(15_000) {
                    runBlocking {
                        (deps.positions().position(id)?.epub?.progression ?: 0.0) >
                            0.0
                    }
                }
                checkPaper(44f)
                scoped.update(spaced.copy(columnMode = ReaderColumnMode.DOUBLE))
                activity.onActivity {
                    it.requestedOrientation =
                        android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
                }
                compose.waitUntil(15_000) {
                    var landscape = false
                    activity.onActivity {
                        landscape =
                            it.resources.configuration.orientation ==
                            android.content.res.Configuration.ORIENTATION_LANDSCAPE
                    }
                    landscape
                }
                waitDocument(activity, "ch1.xhtml", typography)
                waitEpubPaper(activity)
                checkPaper(44f)
                checkHorizontalPercent()
                activity.onActivity { owner ->
                    val paper = descendants(owner.window.decorView).first {
                        it.javaClass.simpleName ==
                            "EpubPageTurnHost"
                    }
                    assertEquals(
                        2,
                        paper.javaClass.getDeclaredField("layoutColumns").apply {
                            isAccessible = true
                        }.getInt(paper),
                    )
                }
                screenshot("15-epub-columns-margin")
                activity.onActivity {
                    it.requestedOrientation =
                        android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                }
                compose.waitUntil(15_000) {
                    var portrait = false
                    activity.onActivity {
                        portrait =
                            it.resources.configuration.orientation ==
                            android.content.res.Configuration.ORIENTATION_PORTRAIT
                    }
                    portrait
                }
                waitEpubPaper(activity)
                scoped.update(spaced.copy(pageTurnEffect = ReaderPageTurnEffect.SCROLL))
                compose.waitUntil(30_000) {
                    compose.onAllNodesWithTag(
                        "epub-continuous-ready",
                    ).fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
                }
                waitDocument(activity, "ch1.xhtml", typography)
                val viewport = compose.onNodeWithTag("epub-reader-viewport").fetchSemanticsNode().boundsInRoot
                val continuous = compose.onNodeWithTag("epub-continuous-ready").fetchSemanticsNode().boundsInRoot
                activity.onActivity { owner ->
                    val px = android.util.TypedValue.applyDimension(
                        android.util.TypedValue.COMPLEX_UNIT_SP,
                        44f,
                        owner.resources.displayMetrics,
                    )
                    assertEquals(top + px, continuous.top - viewport.top, 1f)
                    assertEquals(bottom + px, viewport.bottom - continuous.bottom, 1f)
                    assertEquals(portraitMarginPx(owner), continuous.left - viewport.left, 1f)
                    assertEquals(portraitMarginPx(owner), viewport.right - continuous.right, 1f)
                }
                screenshot("16-epub-continuous-margin")
            }
        } finally {
            book?.let { deps.books().remove(it) }
            scoped.update(original)
            deps.groups().selectGroup(group)
            source.delete()
        }
    }

    /** Percent margins use the portrait width, so rotating the window leaves them unchanged. */
    private fun portraitMarginPx(owner: Activity): Float =
        minOf(owner.window.decorView.width, owner.window.decorView.height) * .06f

    private fun waitEpubPaper(activity: ActivityScenario<MainActivity>) {
        compose.waitUntil(15_000) {
            var ready = false
            activity.onActivity { owner ->
                val paper = descendants(owner.window.decorView).firstOrNull {
                    it.javaClass.simpleName ==
                        "EpubPageTurnHost"
                }
                ready =
                    paper?.javaClass?.getDeclaredField("layoutReady")?.apply {
                        isAccessible = true
                    }?.getBoolean(paper) ==
                    true
            }
            ready
        }
    }

    private fun screenshot(name: String) {
        val instrument = InstrumentationRegistry.getInstrumentation()
        if (InstrumentationRegistry.getArguments().getString("appearanceScreenshots") != "true") return
        android.os.SystemClock.sleep(250)
        instrument.uiAutomation.takeScreenshot()?.let { bitmap ->
            val file = File(instrument.targetContext.filesDir, "appearance-ui/$name.png")
            file.parentFile?.mkdirs()
            file.outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
            bitmap.recycle()
        }
    }

    private fun dependencies(): Pair<BookSearchWorkflowDependencies, ReaderAppearanceWorkflowDependencies> {
        hilt.inject()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        initializeTestWorkManager(context)
        return EntryPointAccessors.fromApplication(context, BookSearchWorkflowDependencies::class.java) to
            EntryPointAccessors.fromApplication(context, ReaderAppearanceWorkflowDependencies::class.java)
    }

    private suspend fun importTxt(deps: BookSearchWorkflowDependencies, file: File, title: String): BookId {
        deps.imports().start(Uri.fromFile(file).toString())
        compose.waitUntil(30_000) { runBlocking { deps.books().observeBookshelf().first().any { it.name == title } } }
        return deps.books().observeBookshelf().first().first { it.name == title }.id
    }

    private fun openBook(id: BookId) {
        val tag = "shelf-book:" + id.value
        compose.waitUntil(20_000) {
            compose.onAllNodesWithTag(tag).fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
        }
        compose.onNodeWithTag(tag).performClick()
    }

    private fun showReaderMenu(tag: String) {
        repeat(8) {
            if (compose.onAllNodesWithText(
                    "外观",
                ).fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
            ) {
                return
            }
            compose.onNodeWithTag(tag).performTouchInput {
                click(androidx.compose.ui.geometry.Offset(width * .42f, height * .4f))
            }
            android.os.SystemClock.sleep(500)
        }
        waitText("外观")
    }

    private fun openTextSettings() {
        compose.onNodeWithTag("book-reader-text").performTouchInput { click(center) }
        waitText("外观")
        compose.onNodeWithText("外观").performClick()
        compose.onNodeWithTag("reader-appearance-sheet").assertExists()
    }

    private fun dismissSheet() {
        compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.Dismiss)).onLast()
            .performSemanticsAction(SemanticsActions.Dismiss) { it() }
        compose.waitForIdle()
    }

    private fun closeSettings() {
        dismissSheet()
        compose.waitUntil(15_000) {
            compose.onAllNodesWithTag(
                "reader-appearance-sheet",
            ).fetchSemanticsNodes(atLeastOneRootRequired = false).isEmpty()
        }
    }

    private fun waitText(text: String) = compose.waitUntil(20_000) {
        compose.onAllNodesWithText(text).fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
    }

    private fun waitTextView(activity: ActivityScenario<MainActivity>, predicate: (PaginatedTextView) -> Boolean) {
        compose.waitUntil(30_000) {
            var ready = false
            activity.onActivity { host ->
                ready = descendants(host.window.decorView).filterIsInstance<PaginatedTextView>()
                    .any { it.isShown && it.pageCount > 0 && predicate(it) }
            }
            ready
        }
    }

    private fun waitDocument(activity: ActivityScenario<MainActivity>, resource: String, script: String) {
        val matched = AtomicBoolean(false)
        val diagnostic = AtomicReference("无可见 WebView")
        try {
            compose.waitUntil(30_000) {
                activity.onActivity { host ->
                    descendants(host.window.decorView).filterIsInstance<WebView>()
                        .firstOrNull { it.isShown && it.url?.contains(resource) == true }?.let { view ->
                            view.evaluateJavascript(script) { matched.set(it == "true") }
                            view.evaluateJavascript(DIAGNOSTIC_SCRIPT) { diagnostic.set(it) }
                        }
                }
                matched.get()
            }
        } catch (error: ComposeTimeoutException) {
            throw AssertionError("EPUB $resource 未满足实际呈现断言：" + diagnostic.get(), error)
        }
    }

    private fun descendants(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) for (index in 0 until view.childCount) yieldAll(descendants(view.getChildAt(index)))
    }

    private fun usesActualMonospacePaint(view: PaginatedTextView): Boolean {
        // Inspect the retained Android layout paint, rather than accepting a settings/fontId-only assertion.
        val field = PaginatedTextView::class.java.getDeclaredField("layout").apply { isAccessible = true }
        val layout = field.get(view) as? Layout ?: return false
        return abs(layout.paint.measureText("iiii") - layout.paint.measureText("WWWW")) < .5f
    }

    private fun currentAnchor(activity: ActivityScenario<MainActivity>): Int {
        var anchor = 0
        activity.onActivity { host ->
            anchor = descendants(host.window.decorView).filterIsInstance<PaginatedTextView>()
                .first { it.isShown }.currentReadingOffset()
        }
        return anchor
    }

    private companion object {
        val DIAGNOSTIC_SCRIPT = """
            (() => {
              const s = getComputedStyle(document.querySelector('p') || document.body);
              const paint = document.createElement('canvas').getContext('2d');
              paint.font = s.fontWeight + ' 32px ' + s.fontFamily;
              const probe = window.__shenreadAppearanceTextureProbe;
              return JSON.stringify({url:location.href, colour:s.color, weight:s.fontWeight,
                align:s.textAlign, family:s.fontFamily,
                fonts:Array.from(document.fonts).map(f=>({family:f.family,status:f.status})),
                image:getComputedStyle(document.documentElement).backgroundImage,
                probe:probe && {src:probe.src,width:probe.naturalWidth,complete:probe.complete},
                narrow:paint.measureText('iiii').width,wide:paint.measureText('WWWW').width,
                css:document.getElementById('shenread-reader-appearance')?.textContent});
            })()
        """.trimIndent()
        val PAPER_SCRIPT = """
            (() => {
              const p = document.querySelector('p');
              if (!p) return false;
              const style = getComputedStyle(p);
              return getComputedStyle(document.documentElement).backgroundColor === 'rgba(0, 0, 0, 0)'
                && getComputedStyle(document.documentElement).backgroundImage === 'none'
                && style.fontSize === '22px' && style.color === 'rgb(51, 51, 51)' && !!window.__shenReaderTheme;

            })()
        """.trimIndent()
        val NIGHT_SCRIPT = """
            (() => {
              const p = document.querySelector('p');
              if (!p) return false;
              const clear = [document.documentElement, document.body].every(
                element => getComputedStyle(element).backgroundImage === 'none');
              return clear && getComputedStyle(p).color === 'rgb(176, 176, 176)';
            })()
        """.trimIndent()
    }
}

internal fun wakeReaderTestDevice() {
    val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
    listOf("input keyevent KEYCODE_WAKEUP", "wm dismiss-keyguard").forEach { command ->
        android.os.ParcelFileDescriptor.AutoCloseInputStream(automation.executeShellCommand(command)).use {
            it.readBytes()
        }
    }
}
