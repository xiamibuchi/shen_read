@file:Suppress("MagicNumber")

package io.shenread.app

import android.graphics.Rect
import android.net.Uri
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import io.shenread.core.data.repository.ScopedReaderSettingsRepository
import io.shenread.core.model.book.BookId
import io.shenread.core.model.settings.ReaderPageTurnEffect
import io.shenread.core.model.settings.ReaderSettings
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.UUID

@HiltAndroidTest
class ContinuousReadingWorkflowTest {
    @get:Rule(order = 0)
    val hilt = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val compose = createEmptyComposeRule()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private var injected = false

    @SpecialDeviceTest
    @Test fun txtModePerformance() = profileReaderMode("txt")

    @SpecialDeviceTest
    @Test fun epubModePerformance() = profileReaderMode("epub")

    @SpecialDeviceTest
    @Test fun epubResourceEnduranceExperiment() = experimentEpubEndurance()

    @SpecialDeviceTest
    @Test fun epubPagedExperienceExperiment() = experimentEpubPagedExperience()

    @Test fun epubScrollSurvivesDesktopIconReentry() = verifyDesktopReaderReentry("epub", ReaderPageTurnEffect.SCROLL)

    @Test fun epubPagedSurvivesDesktopIconReentry() = verifyDesktopReaderReentry("epub", ReaderPageTurnEffect.COVER)

    @Test fun txtReaderSurvivesDesktopIconReentry() = verifyDesktopReaderReentry("txt", ReaderPageTurnEffect.COVER)

    @Test fun launcherStartedReaderSurvivesDesktopIconReentry() =
        verifyDesktopReaderReentry("epub", ReaderPageTurnEffect.SCROLL, componentLaunch = false)

    @SpecialDeviceTest
    @Test fun fixedEpubModePerformance() = profileReaderMode("fixed")

    @SpecialDeviceTest
    @Test fun pdfModePerformance() = profileReaderMode("pdf")

    @SpecialDeviceTest
    @Test fun comicModePerformance() = profileReaderMode("cbz")

    @SpecialDeviceTest
    @Test fun idleResourcePerformance() = profileIdleResources()

    @SpecialDeviceTest
    @Test fun largeEpubPerformance() = profileLargeEpub()

    @Test fun epubImageLongPressOpensNativeViewerWithoutChangingReadingPosition() = verifyEpubImages()

    @Test fun comicImageViewerDoesNotChangePageOrViewport() = verifyComicImages()

    @Test fun chunkedEpubSearchRestoresOriginalCoordinatesInEveryPageMode() = verifyChunkedEpubModes()

    @Test fun epubSearchAnchorSurvivesReflowAndYieldsToUserNavigation() = verifyEpubSearchAnchorReflow()

    @Test fun chunkedEpubCrossPartSearchKeepsCompleteQuoteAndShowsTheStartingParagraph() = verifyCrossPartEpubSearch()

    @Test fun chunkedEpubSearchAtTailHandsRealDragsToNextBlockAndChapter() = verifyChunkTailDragging()

    @Test fun chunkedEpubChapterTailScrollsIntoNextChapter() = verifyChunkedEpubChapterTail()

    @SpecialDeviceTest
    @Test fun largePdfUiPerformance() = profileLargePdfUi()

    @Test fun txtContinuousSearchCrossesChaptersAndReturnsExactly() = continuousSearch("txt", "章节目标10。", 9)

    @Test fun epubContinuousSearchCrossesResourcesAndReturnsExactly() = continuousSearch("epub", "第 2 节，第 80 段。", 1)

    @Test fun epubFlowBookmarkSelectionCorrectionAndUndo() = verifyFlowBusinessIntegration()

    @Test fun epubFlowRapidReversalAndBackgroundRestoration() = verifyFlowBackgroundRestoration()

    @Test fun epubScrollsAfterDirectoryJump() = workflow("epub", long = true) { deps, id, _, activity ->
        ready("epub")
        showContinuousChrome(activity)
        compose.onNodeWithText("目录").performClick()
        compose.onNode(hasText("第二节锚点") and hasClickAction()).performScrollTo().performClick()
        ready("epub")
        waitChapter(deps, id, 1)
        val before = deps.positions().position(id)?.epub?.totalProgression ?: 0.0
        realEpubSwipe()
        compose.waitUntil(15_000) {
            runBlocking { (deps.positions().position(id)?.epub?.totalProgression ?: 0.0) > before }
        }
    }

    @Test fun directoryOrderTogglesInPlaceAndReturnsToTheStartOfEachOrder() = workflow(
        "txt",
        createFixture = { file, _ ->
            file.bufferedWriter(Charsets.UTF_8).use { writer ->
                for (chapter in 1..36) {
                    writer.appendLine("第${chapter}章 连续阅读")
                    repeat(24) { writer.appendLine("本章正文段落。".repeat(8)) }
                }
            }
        },
    ) { _, _, _, activity ->
        ready("text")
        showContinuousChrome(activity)
        compose.onNodeWithText("目录").performClick()
        val order = compose.onNodeWithTag("reader-directory-order")
        val directory = hasAnyAncestor(hasTestTag("reader-toc-list"))
        val first = compose.onNode(hasText("第1章 连续阅读") and directory)
        val last = compose.onNode(hasText("第36章 连续阅读") and directory)
        first.assertIsDisplayed().assertIsSelected()
        order.assertTextContains("正序").performClick().assertTextContains("倒序")
        last.assertIsDisplayed().assertIsNotSelected()
        order.performClick().assertTextContains("正序")
        first.assertIsDisplayed().assertIsSelected()
    }

    @Test fun directoryProgressIsImmediatelyVisibleAndCanBeDragged() = workflow("txt", long = true) {
            deps,
            id,
            _,
            activity,
        ->
        ready("text")
        showContinuousChrome(activity)
        compose.onNodeWithText("目录").performClick()
        compose.onNodeWithText("跳转进度").assertDoesNotExist()
        compose.onNodeWithTag("reader-directory-progress").assertIsDisplayed().performTouchInput {
            swipe(centerLeft.copy(x = width * .08f), centerRight.copy(x = width * .72f))
        }
        compose.waitUntil(15_000) {
            runBlocking { (deps.positions().position(id)?.chapterIndex ?: 0) > 0 }
        }
        compose.onNodeWithTag("reader-toc-panel").assertDoesNotExist()
    }

    @Test fun txtScrollsAfterDirectoryJump() = workflow(
        "txt",
        createFixture = { file, _ ->
            file.bufferedWriter(Charsets.UTF_8).use { writer ->
                for (chapter in 1..12) {
                    writer.appendLine("第${chapter}章 连续阅读")
                    repeat(if (chapter == 10) 1_000 else 40) {
                        writer.appendLine("本章正文段落，验证目录跳转后可以继续滑动。".repeat(8))
                    }
                }
            }
        },
    ) { deps, id, _, activity ->
        ready("text")
        for (chapter in listOf(10, 3, 12)) {
            val chapterIndex = chapter - 1
            val title = "第${chapter}章 连续阅读"
            val start = requireNotNull(deps.chapters().getContentWindow(id, chapterIndex, 0)).canonicalStart
            showContinuousChrome(activity)
            compose.onNodeWithText("目录").performClick()
            compose.onNodeWithTag("reader-directory-search").performTextReplacement(title)
            val chapterRow = hasText(title) and hasClickAction() and hasAnyAncestor(hasTestTag("reader-toc-list"))
            compose.onNode(chapterRow).performSemanticsAction(SemanticsActions.OnClick)
            assertEquals(0, compose.onAllNodesWithTag("reader-toc-list").fetchSemanticsNodes().size)
            val target = hasTestTag("text-scroll-block:$chapterIndex:0")
            val viewport = hasTestTag("text-continuous-ready") or hasTestTag("text-continuous-loading")
            compose.waitUntil(15_000) { compose.onAllNodes(target).fetchSemanticsNodes().isNotEmpty() }
            compose.onNode(viewport).performTouchInput { swipeUp(durationMillis = 600) }
            compose.waitUntil(15_000) {
                runBlocking {
                    deps.positions().position(id)?.let { it.chapterIndex == chapterIndex && it.offset > start } == true
                }
            }
        }
    }

    private fun continuousSearch(format: String, query: String, chapter: Int) = workflow(format, long = true) {
            deps,
            id,
            _,
            activity,
        ->
        val kind = if (format == "txt") "text" else "epub"
        ready(kind)
        if (format == "epub") {
            realEpubSwipe()
        } else {
            compose.onNodeWithTag(kind + "-continuous-ready").performTouchInput { swipeUp(durationMillis = 600) }
        }
        compose.waitForIdle()
        android.os.SystemClock.sleep(500)
        compose.waitUntil(15_000) {
            runBlocking {
                deps.positions().position(id)?.let { it.offset > 0 || (it.epub?.progression ?: 0.0) > 0 } == true
            }
        }
        showContinuousChrome(activity)
        compose.onNodeWithTag("book-search-open").performClick()
        compose.waitForIdle()
        android.os.SystemClock.sleep(300)
        val saved = requireNotNull(deps.positions().position(id))
        compose.onNodeWithTag("book-search-query").performTextReplacement(query)
        compose.onNodeWithTag("book-search-query").performImeAction()
        awaitSingleBookSearchResult()
        val match = SemanticsMatcher("search result") { node ->
            node.config.getOrElse(androidx.compose.ui.semantics.SemanticsProperties.TestTag) { "" }
                .startsWith("book-search-hit:")
        }
        compose.onAllNodes(match)[0].performClick()
        compose.waitUntil(20_000) { compose.onAllNodesWithTag("book-search-query").fetchSemanticsNodes().isEmpty() }
        ready(kind)
        compose.waitUntil(20_000) { runBlocking { deps.positions().position(id)?.chapterIndex == chapter } }
        showContinuousChrome(activity)
        compose.onNodeWithTag("book-search-return").performClick()
        ready(kind)
        try {
            compose.waitUntil(20_000) {
                runBlocking {
                    deps.positions().position(id)?.let { actual ->
                        actual.chapterIndex == saved.chapterIndex && actual.offset == saved.offset &&
                            actual.epub?.href == saved.epub?.href &&
                            actual.epub?.cssSelector == saved.epub?.cssSelector &&
                            actual.epub?.highlight == saved.epub?.highlight
                    } == true
                }
            }
        } catch (failure: Throwable) {
            throw AssertionError(
                "搜索返回位置不符，原位置=" + saved +
                    "；实际位置=" + deps.positions().position(id),
                failure,
            )
        }
        onReaderMain { it.recreate() }
        ready(kind)
        val restored = requireNotNull(deps.positions().position(id))
        assertEquals(saved.chapterIndex, restored.chapterIndex)
        assertEquals(saved.offset, restored.offset)
        assertEquals(saved.epub?.cssSelector, restored.epub?.cssSelector)
        assertEquals(saved.epub?.highlight, restored.epub?.highlight)
    }

    @Test fun txtContinuousFontChangeAndRotationPreserveExactCharacter() = workflow("txt", long = true) {
            deps,
            id,
            settings,
            activity,
        ->
        ready("text")
        compose.onNodeWithTag("text-continuous-ready").performTouchInput { swipeUp(durationMillis = 600) }
        compose.waitUntil(15_000) { runBlocking { (deps.positions().position(id)?.offset ?: 0) > 0 } }
        val saved = deps.positions().position(id)!!
        settings.update(ReaderSettings(textSizeSp = 32f, pageTurnEffect = ReaderPageTurnEffect.SCROLL))
        ready("text")
        activity.onActivity { it.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }
        ready("text")
        activity.onActivity { it.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT }
        ready("text")
        assertEquals(saved.offset, deps.positions().position(id)!!.offset)
        activity.recreate()
        ready("text")
        assertEquals(saved.offset, deps.positions().position(id)!!.offset)
    }

    @Test fun txtContinuousInteractionAndPaintKeepPreparedBlocksAndScrollPosition() = workflow("txt", long = true) {
            deps,
            id,
            settings,
            activity,
        ->
        ready("text")
        compose.onNodeWithTag("text-continuous-ready").performTouchInput { swipeUp(durationMillis = 600) }
        compose.waitUntil(15_000) { runBlocking { (deps.positions().position(id)?.offset ?: 0) > 0 } }
        compose.waitForIdle()
        android.os.SystemClock.sleep(300)
        val saved = requireNotNull(deps.positions().position(id))
        val layouts = mutableMapOf<View, Any>()
        activity.onActivity { host ->
            continuousBlocks(host.window.decorView).forEach { view ->
                field(view, "layout")?.let { layouts[view] = it }
            }
        }
        assertTrue(layouts.isNotEmpty())
        val changed = ReaderSettings(
            pageTurnEffect = ReaderPageTurnEffect.SCROLL,
            pageTurnDurationMs = 500,
            columnMode = io.shenread.core.model.settings.ReaderColumnMode.DOUBLE,
            background = io.shenread.core.model.settings.ReaderBackgroundPresets.green,
        )
        settings.update(changed)
        compose.waitUntil(15_000) {
            var applied = false
            activity.onActivity {
                applied = layouts.keys.all { view ->
                    (field(view, "style") as? io.shenread.feature.reader.page.ReaderStyle)?.textColorArgb ==
                        io.shenread.core.model.settings.ReaderBackgroundPresets.green.textArgb
                }
            }
            applied
        }
        activity.onActivity { layouts.forEach { (view, layout) -> assertSame(layout, field(view, "layout")) } }
        assertEquals(saved.offset, deps.positions().position(id)!!.offset)
        assertEquals(saved.chapterIndex, deps.positions().position(id)!!.chapterIndex)
    }

    @Test fun txtMenuShowsStatusBarWithoutReflowingThePaper() = workflow("txt", long = true) {
            _,
            id,
            settings,
            activity,
        ->
        ready("text")
        settings.update(
            ReaderSettings(
                pageTurnEffect = ReaderPageTurnEffect.COVER,
                columnMode = io.shenread.core.model.settings.ReaderColumnMode.SINGLE,
            ),
        )
        compose.waitUntil(15_000) { readerPaperIsFullscreen(activity, "PaginatedTextView") }
        lateinit var paper: View
        var layout: Any? = null
        compose.waitUntil(15_000) {
            var prepared = false
            activity.onActivity { host ->
                fun find(view: View): View? {
                    if (view.javaClass.simpleName == "PaginatedTextView") return view
                    if (view is ViewGroup) {
                        for (at in 0 until view.childCount) {
                            find(view.getChildAt(at))?.let {
                                return it
                            }
                        }
                    }
                    return null
                }
                paper = requireNotNull(find(host.window.decorView))
                layout = field(paper, "layout")
                prepared = layout != null && field(paper, "isPaginating") == false
            }
            prepared
        }
        assertTrue(paper.paddingLeft > 0 && paper.paddingBottom > 0)
        compose.onNodeWithTag("book-reader-text").performTouchInput { click(center) }
        compose.onNodeWithTag("reader-menu").assertExists()
        compose.waitUntil(10_000) { readerPaperIsFullscreen(activity, "PaginatedTextView", statusBarVisible = true) }
        activity.onActivity { host ->
            assertEquals(host.window.decorView.height, paper.height)
            assertSame(layout, field(paper, "layout"))
        }
        compose.onNodeWithTag("reader-menu-dismiss").performClick()
        compose.waitUntil(10_000) { readerPaperIsFullscreen(activity, "PaginatedTextView") }
        activity.onActivity { assertSame(layout, field(paper, "layout")) }
        onReaderMain { it.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }
        compose.waitUntil(20_000) {
            var wide = false
            activity.onActivity { wide = it.window.decorView.width > it.window.decorView.height }
            wide && readerPaperIsFullscreen(activity, "PaginatedTextView")
        }
        onReaderMain { it.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT }
        compose.waitUntil(20_000) {
            var narrow = false
            activity.onActivity { narrow = it.window.decorView.height > it.window.decorView.width }
            narrow && readerPaperIsFullscreen(activity, "PaginatedTextView")
        }
        compose.onNodeWithTag("book-reader-text").performTouchInput { click(center) }
        compose.onNodeWithContentDescription("返回书架").performClick()
        compose.waitUntil(10_000) {
            var restored = false
            activity.onActivity { host ->
                restored = androidx.core.view.ViewCompat.getRootWindowInsets(host.window.decorView)
                    ?.isVisible(androidx.core.view.WindowInsetsCompat.Type.statusBars()) == true
            }
            restored
        }
    }

    @Test fun epubContinuousInteractionRetainsDomAndPaintRetainsMeasuredGeometry() = workflow("epub", long = true) {
            deps,
            id,
            settings,
            activity,
        ->
        ready("epub")
        realEpubSwipe()
        compose.waitUntil(15_000) {
            runBlocking { (deps.positions().position(id)?.epub?.progression ?: 0.0) > 0 }
        }
        compose.waitForIdle()
        android.os.SystemClock.sleep(400)
        val saved = requireNotNull(deps.positions().position(id))
        lateinit var resource: androidx.fragment.app.Fragment
        lateinit var web: WebView
        var layout: Any? = null
        var nativeTop = 0
        activity.onActivity { host ->
            resource = scrollFragments(host.supportFragmentManager).first { fragment ->
                fragment.view?.getGlobalVisibleRect(Rect()) == true && field(fragment, "ready") == true
            }
            web = readerWorkflowWebViews(requireNotNull(resource.view)).first()
            nativeTop = web.scrollY
            layout = field(resource, "layoutConfiguration")
        }
        assertEquals(
            "true",
            scrollScript(
                activity,
                web,
                "(function(){var s=document.getElementById('shenread-reader-appearance');" +
                    "if(!s)return false;s.textContent+='/*retain-continuous-cache*/';return true;})()",
            ),
        )
        val interaction = ReaderSettings(
            pageTurnEffect = ReaderPageTurnEffect.SCROLL,
            pageTurnDurationMs = 500,
            columnMode = io.shenread.core.model.settings.ReaderColumnMode.DOUBLE,
        )
        settings.update(interaction)
        compose.waitForIdle()
        android.os.SystemClock.sleep(500)
        ready("epub")
        assertEquals(
            "true",
            scrollScript(
                activity,
                web,
                "document.getElementById('shenread-reader-appearance').textContent.includes('retain-continuous-cache')",
            ),
        )
        activity.onActivity { assertSame(layout, field(resource, "layoutConfiguration")) }
        settings.update(interaction.copy(background = io.shenread.core.model.settings.ReaderBackgroundPresets.green))
        compose.waitUntil(15_000) {
            // Paper is painted by the native full-screen reader; HTML deliberately stays transparent.
            val screenshot = requireNotNull(instrumentation.uiAutomation.takeScreenshot())
            try {
                screenshot.getPixel(screenshot.width - 12, screenshot.height / 2) ==
                    android.graphics.Color.rgb(220, 232, 210)
            } finally {
                screenshot.recycle()
            }
        }
        ready("epub")
        activity.onActivity {
            assertSame(layout, field(resource, "layoutConfiguration"))
            assertSame(web, readerWorkflowWebViews(requireNotNull(resource.view)).first())
            assertEquals("背景变更不能滚动正文", nativeTop, web.scrollY)
        }
        val painted = requireNotNull(deps.positions().position(id)!!.epub)
        val old = requireNotNull(saved.epub)
        assertEquals(old.copy(progression = painted.progression, totalProgression = painted.totalProgression), painted)
        assertEquals(old.progression!!, painted.progression!!, .0001)
        assertEquals(old.totalProgression!!, painted.totalProgression!!, .0001)
        val fontBefore = scrollScript(
            activity,
            web,
            "parseFloat(getComputedStyle(document.querySelector('p')).fontSize)",
        ).toDouble()
        settings.update(
            interaction.copy(
                textSizeSp = 26f,
                background = io.shenread.core.model.settings.ReaderBackgroundPresets.green,
            ),
        )
        compose.waitUntil(15_000) {
            scrollScript(
                activity,
                web,
                "parseFloat(getComputedStyle(document.querySelector('p')).fontSize)",
            ).toDouble() > fontBefore
        }
        ready("epub")
        activity.onActivity { assertNotSame(layout, field(resource, "layoutConfiguration")) }
        assertEquals(saved.epub?.cssSelector, deps.positions().position(id)!!.epub?.cssSelector)
    }

    private fun field(value: Any, name: String): Any? = value.javaClass.getDeclaredField(name).apply {
        isAccessible =
            true
    }.get(value)

    private fun continuousBlocks(view: View): Sequence<View> = sequence {
        if (view.javaClass.simpleName == "ContinuousTextBlockView") yield(view)
        if (view is ViewGroup) for (at in 0 until view.childCount) yieldAll(continuousBlocks(view.getChildAt(at)))
    }

    private fun scrollFragments(
        manager: androidx.fragment.app.FragmentManager,
    ): Sequence<androidx.fragment.app.Fragment> = sequence {
        for (fragment in manager.fragments) {
            if (fragment.javaClass.simpleName in
                setOf("EpubScrollResourceFragment", "EpubFlowChapterFragment")
            ) {
                yield(fragment)
            }
            yieldAll(scrollFragments(fragment.childFragmentManager))
        }
    }

    private fun scrollScript(activity: ActivityScenario<MainActivity>, web: WebView, script: String): String {
        val latch = java.util.concurrent.CountDownLatch(1)
        var value = "null"
        activity.onActivity {
            web.evaluateJavascript(script) {
                value = it
                latch.countDown()
            }
        }
        check(latch.await(5, java.util.concurrent.TimeUnit.SECONDS)) { "连续 EPUB 脚本未返回" }
        return value
    }

    internal fun showContinuousChrome(activity: ActivityScenario<MainActivity>) {
        if (compose.onAllNodesWithTag("book-search-open").fetchSemanticsNodes().isNotEmpty()) return
        compose.waitUntil(8_000) {
            var idle = true
            activity.onActivity { host ->
                val flow = readerWorkflowWebViews(host.window.decorView).firstOrNull()?.let { web ->
                    generateSequence(web.parent as? View) { it.parent as? View }.firstOrNull {
                        it.javaClass.simpleName ==
                            "EpubFlowRecycler"
                    }
                }
                if (flow != null) idle = flow.javaClass.getMethod("getScrollState").invoke(flow) == 0
            }
            idle
        }
        val bounds = Rect()
        activity.onActivity { host ->
            val target = readerWorkflowWebViews(host.window.decorView).firstOrNull { web ->
                web.getGlobalVisibleRect(bounds) && bounds.width() > 20 && bounds.height() > 20
            } ?: host.window.decorView
            target.getGlobalVisibleRect(bounds)
        }
        val down = android.os.SystemClock.uptimeMillis()
        for (action in listOf(android.view.MotionEvent.ACTION_DOWN, android.view.MotionEvent.ACTION_UP)) {
            val event = android.view.MotionEvent.obtain(
                down,
                android.os.SystemClock.uptimeMillis(),
                action,
                bounds.exactCenterX(),
                bounds.exactCenterY(),
                0,
            )
            event.source = android.view.InputDevice.SOURCE_TOUCHSCREEN
            try {
                assertTrue(instrumentation.uiAutomation.injectInputEvent(event, true))
            } finally {
                event.recycle()
            }
            android.os.SystemClock.sleep(40)
        }
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("book-search-open").fetchSemanticsNodes().isNotEmpty() }
    }

    @Test fun fastVerticalTxtRendersBothDirections() = verifyFastVerticalScrolling("txt")

    @Test fun txtWithOverAThousandChaptersScrollsFromChapterSixIntoSeven() = workflow(
        "txt",
        createFixture = { file, _ ->
            file.bufferedWriter(Charsets.UTF_8).use { writer ->
                for (chapter in 1..1105) {
                    writer.appendLine("第${chapter}章 连续阅读")
                    repeat(if (chapter <= 8) 24 else 1) { paragraph ->
                        writer.appendLine(
                            "第${chapter}章第${paragraph + 1}段。" + "纯文字正文用于验证连续上滑和跨章续读。".repeat(3),
                        )
                    }
                    writer.appendLine()
                }
            }
        },
    ) { deps, id, _, _ ->
        ready("text")
        assertEquals(1105, deps.chapters().observeChapters(id).first().size)
        val viewport = compose.onNodeWithTag("text-continuous-ready")
        val visited = mutableSetOf<Int>()
        for (attempt in 1..72) {
            viewport.performTouchInput { swipeUp(startY = height * .85f, endY = height * .15f, durationMillis = 650) }
            compose.waitForIdle()
            SystemClock.sleep(200)
            deps.positions().position(id)?.chapterIndex?.let(visited::add)
            if (6 in visited) break
        }
        assertTrue(
            "Expected to scroll through chapters 6 and 7, saved chapter indices: $visited",
            5 in visited && 6 in visited,
        )
        compose.onNodeWithTag("text-scroll-block:6:0").assertIsDisplayed()
    }

    @Test fun fastVerticalEpubRendersBothDirections() = verifyFastVerticalScrolling("epub")

    @Test fun fastVerticalPdfRendersBothDirections() = verifyFastVerticalScrolling("pdf")

    @Test fun fastVerticalComicRendersBothDirections() = verifyFastVerticalScrolling("cbz")

    @Test fun txtOneListShowsBothChaptersAndRestoresTheScrolledChapter() = workflow("txt") { deps, id, settings, _ ->
        ready("text")
        compose.waitUntil(20_000) {
            compose.onAllNodes(hasTestTag("text-scroll-block:0:0")).fetchSemanticsNodes().isNotEmpty() &&
                compose.onAllNodes(hasTestTag("text-scroll-block:1:0")).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("text-scroll-block:0:0").assertIsDisplayed()
        compose.onNodeWithTag("text-scroll-block:1:0").assertIsDisplayed()
        repeat(3) { compose.onNodeWithTag("text-continuous-ready").performTouchInput { swipeUp(durationMillis = 500) } }
        waitChapter(deps, id, 1)
        val saved = requireNotNull(deps.positions().position(id))
        lateinit var originalActivity: MainActivity
        onReaderMain {
            originalActivity = it
            it.recreate()
        }
        compose.waitUntil(15_000) {
            var recreated = false
            runCatching { onReaderMain { recreated = it !== originalActivity } }
            recreated
        }
        ready("text")
        compose.waitUntil(15_000) { runBlocking { deps.positions().position(id)?.chapterIndex == saved.chapterIndex } }
        assertEquals(saved.offset, deps.positions().position(id)!!.offset)
        settings.update(ReaderSettings(pageTurnEffect = ReaderPageTurnEffect.NONE))
        compose.waitUntil(15_000) { compose.onAllNodesWithTag("book-reader-text").fetchSemanticsNodes().isNotEmpty() }
        assertEquals(saved.chapterIndex, deps.positions().position(id)!!.chapterIndex)
    }

    @Test fun epubLoadsChaptersOnDemandWithBlankFooterAndKeepsProgress() = workflow(
        "epub",
        createFixture = { file, title -> epubFixture(file, title, paragraphCount = 8) },
    ) { deps, id, _, activity ->
        ready("epub")
        waitEpubModeReady(activity, ReaderPageTurnEffect.SCROLL)
        captureEpubFailureState(activity, "short-chapter")
        // This fixture extends beyond one viewport, so the chapter end is not visible yet.
        compose.waitUntil(25_000) { visibleResources(activity).size == 1 }
        assertEquals("未滚到章尾时只加载当前章节", 1, visibleResources(activity).size)
        // The native RecyclerView owns scrolling; inject with the device's pointer clock.
        // Stop on the observed chapter transition rather than assuming a fixed chapter height.
        val progress = mutableListOf<Double>()
        for (attempt in 0 until 12) {
            deps.positions().position(id)?.epub?.totalProgression?.let(progress::add)
            if ((deps.positions().position(id)?.chapterIndex ?: 0) >= 1) break
            realEpubSwipe()
            compose.waitForIdle()
        }
        waitChapter(deps, id, 1)
        val saved = requireNotNull(deps.positions().position(id))
        progress += requireNotNull(saved.epub?.totalProgression)
        assertTrue(
            "Forward scrolling must not decrease book progress: $progress",
            progress.zipWithNext().all { (previous, current) ->
                previous <= current
            },
        )
        assertTrue(progress.last() >= .5)
        var previous: WebView? = null
        onReaderMain { screen ->
            previous = readerWorkflowWebViews(screen.window.decorView).first { it.getGlobalVisibleRect(Rect()) }
        }
        onReaderMain { it.recreate() }
        compose.waitUntil(30_000) {
            var replaced = false
            runCatching {
                onReaderMain { screen ->
                    replaced = readerWorkflowWebViews(screen.window.decorView).any {
                        it !== previous && it.getGlobalVisibleRect(Rect()) && it.progress == 100
                    }
                }
            }
            replaced
        }
        ready("epub")
        assertEquals(saved.chapterIndex, deps.positions().position(id)!!.chapterIndex)
        assertEquals(saved.epub!!.progression!!, deps.positions().position(id)!!.epub!!.progression!!, .01)
    }

    @Test fun fixedEpubUsesAdjacentRealPagesInOneVerticalList() = workflow("fixed") { deps, id, _, activity ->
        ready("epub")
        compose.onNodeWithTag("epub-continuous-ready").performTouchInput { swipeUp(durationMillis = 700) }
        compose.waitUntil(20_000) { visibleResources(activity).size >= 2 }
        repeat(2) { compose.onNodeWithTag("epub-continuous-ready").performTouchInput { swipeUp(durationMillis = 600) } }
        waitChapter(deps, id, 1)
        val saved = requireNotNull(deps.positions().position(id))
        onReaderMain { it.recreate() }
        ready("epub")
        assertEquals(saved.chapterIndex, deps.positions().position(id)!!.chapterIndex)
    }

    private fun ready(kind: String) = compose.waitUntil(30_000) {
        compose.onAllNodesWithTag(kind + "-continuous-ready").fetchSemanticsNodes().isNotEmpty()
    }

    internal fun awaitSingleBookSearchResult() {
        val finished = SemanticsMatcher("completed book search with one result") { node ->
            node.config.getOrElse(androidx.compose.ui.semantics.SemanticsProperties.Text) { emptyList() }
                .any { it.text.startsWith("找到 1 处 ·") }
        }
        compose.waitUntil(30_000) { compose.onAllNodes(finished).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun waitChapter(deps: BookSearchWorkflowDependencies, id: BookId, minimum: Int) {
        compose.waitUntil(20_000) { runBlocking { (deps.positions().position(id)?.chapterIndex ?: -1) >= minimum } }
    }

    private fun visibleResources(activity: ActivityScenario<MainActivity>): Set<String> {
        var urls = emptySet<String>()
        activity.onActivity { host ->
            urls = readerWorkflowWebViews(host.window.decorView).filter { web ->
                val clip = Rect()
                web.getGlobalVisibleRect(clip) && clip.width() > 20 && clip.height() > 20
            }.mapNotNull { it.url }.filter { it.contains(".xhtml") }.toSet()
        }
        return urls
    }

    internal fun workflow(
        format: String,
        long: Boolean = false,
        createFixture: ((File, String) -> Unit)? = null,
        componentLaunch: Boolean = false,
        action: suspend (
            BookSearchWorkflowDependencies,
            BookId,
            ScopedReaderSettingsRepository,
            ActivityScenario<MainActivity>,
        ) -> Unit,
    ) = runBlocking {
        if (!injected) {
            hilt.inject()
            injected = true
        }
        val context = instrumentation.targetContext
        wakeReaderTestDevice()
        initializeTestWorkManager(context)
        val deps = EntryPointAccessors.fromApplication(context, BookSearchWorkflowDependencies::class.java)
        val settings = EntryPointAccessors.fromApplication(
            context,
            ReaderAppearanceWorkflowDependencies::class.java,
        ).settings() as ScopedReaderSettingsRepository
        val original = settings.settings.first()
        val group = deps.groups().selectedGroup.first()
        val title = "连续阅读-" + UUID.randomUUID()
        val extension = when (format) {
            "txt", "pdf", "cbz" -> format
            else -> "epub"
        }
        val file = File(context.cacheDir, title + "." + extension)
        if (createFixture != null) {
            createFixture(file, title)
        } else {
            when (format) {
                "txt" -> file.writeText(
                    (1..12).joinToString("\n") { chapter ->
                        "第" + chapter + "章 连续阅读\n章节目标" + chapter + "。\n" + (1..3).joinToString("\n") {
                            "本章正文段落，跨章拖动与准确阅读位置。".repeat(if (long) 100 else 2)
                        }
                    } + "\n" + title,
                )

                "fixed" -> fixedPageEpubFixture(file, title, pageCount = 4)

                "pdf", "cbz" -> fixedReadingFixture(file, format)

                else -> epubFixture(file, title, paragraphCount = if (long) 100 else 1)
            }
        }
        var id: BookId? = null
        try {
            settings.update(
                ReaderSettings(
                    pageTurnEffect = ReaderPageTurnEffect.SCROLL,
                    screenTimeout = io.shenread.core.model.settings.ReaderScreenTimeout.ALWAYS,
                ),
            )
            deps.groups().selectGroup(0)
            id = deps.publications().commit(deps.publications().prepare(Uri.fromFile(file).toString()), null).bookId
            val scenario = if (componentLaunch) {
                ActivityScenario.launch<MainActivity>(
                    android.content.Intent(context, MainActivity::class.java)
                        .addFlags(
                            android.content.Intent.FLAG_ACTIVITY_NEW_TASK or
                                android.content.Intent.FLAG_ACTIVITY_CLEAR_TASK,
                        ),
                )
            } else {
                ActivityScenario.launch(MainActivity::class.java)
            }
            scenario.use { activity ->
                activity.onActivity { it.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
                try {
                    val bookCard = hasTestTag("shelf-book:" + id.value) and hasAnyAncestor(hasTestTag("shelf-books"))
                    compose.waitUntil(20_000) { compose.onAllNodes(bookCard).fetchSemanticsNodes().isNotEmpty() }
                    compose.onNode(bookCard).performClick()
                    action(deps, id, settings, activity)
                } catch (error: Throwable) {
                    readerWorkflowFailureDiagnostics(activity, "continuous-" + format)
                    throw error
                }
            }
        } finally {
            id?.let {
                settings.followGlobal(it)
                deps.books().remove(it)
            }
            settings.update(original)
            deps.groups().selectGroup(group)
            file.delete()
        }
    }
}
