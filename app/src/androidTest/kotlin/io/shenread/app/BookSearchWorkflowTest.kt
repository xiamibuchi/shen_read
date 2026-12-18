@file:Suppress("MagicNumber")

package io.shenread.app

import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.WorkManager
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.components.SingletonComponent
import io.shenread.core.contracts.repository.*
import io.shenread.core.domain.localbook.ImportLocalBookUseCase
import io.shenread.core.model.book.*
import io.shenread.feature.reader.page.PaginatedTextView
import io.shenread.sync.work.DownloadBookWorker
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.io.IOException
import java.net.ServerSocket
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

@EntryPoint
@InstallIn(SingletonComponent::class)
interface BookSearchWorkflowDependencies {
    fun imports(): ImportLocalBookUseCase
    fun books(): BookRepository
    fun positions(): LocalBookRepository
    fun publications(): LocalPublicationRepository
    fun chapters(): ChapterRepository
    fun sources(): BookSourceRepository
    fun groups(): BookGroupRepository
}

/** Exercises the importer, persisted cache, search worker, reader navigation and saved positions. */
@HiltAndroidTest
class BookSearchWorkflowTest {
    @get:Rule(order = 0)
    val hilt = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val compose = createEmptyComposeRule()

    @Test fun txtDualColumnsKeepSearchAndExactProgressThroughPortraitAndRecreation() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        org.junit.Assume.assumeTrue(context.resources.configuration.smallestScreenWidthDp >= 600)
        val deps = dependencies()
        val appearance = EntryPointAccessors.fromApplication(context, ReaderAppearanceWorkflowDependencies::class.java)
        val scoped = appearance.settings() as io.shenread.core.data.repository.ScopedReaderSettingsRepository
        val original = scoped.settings.first()
        val group = deps.groups().selectedGroup.first()
        val title = "双栏 TXT-" + UUID.randomUUID()
        val target = "双栏深处搜索目标"
        val source = File(context.cacheDir, title + ".txt").apply {
            writeText("横屏正文，左栏读完继续右栏。\n".repeat(2000) + target + "\n末尾正文。".repeat(1000))
        }
        var id: BookId? = null
        try {
            scoped.update(io.shenread.core.model.settings.ReaderSettings())
            deps.groups().selectGroup(0)
            ActivityScenario.launch(MainActivity::class.java).use { activity ->
                activity.onActivity {
                    it.requestedOrientation =
                        android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
                }
                val book = importBook(deps, source, title).also { id = it }
                openBook(book)
                waitNativeColumns(activity, 2)
                compose.onNodeWithTag("book-reader-text").performTouchInput { click(centerRight) }
                waitPosition(deps, book) { it.offset > 0 }
                val saved = deps.positions().position(book)!!
                openSearch()
                query(target)
                waitText("找到 1 处")
                chooseHit()
                waitVisibleText(activity, target, requireHighlight = true)
                returnToOrigin(deps, book, saved)
                activity.onActivity {
                    it.requestedOrientation =
                        android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                }
                if (android.os.Build.VERSION.SDK_INT < 36) waitNativeColumns(activity, 1)
                waitPosition(deps, book) { it.offset == saved.offset }
                activity.recreate()
                waitPosition(deps, book) { it.offset == saved.offset }
            }
        } finally {
            deps.imports().cancel()
            id?.let { deps.books().remove(it) }
            scoped.update(original)
            deps.groups().selectGroup(group)
            source.delete()
        }
    }

    private fun waitNativeColumns(activity: ActivityScenario<MainActivity>, columns: Int) {
        compose.waitUntil(20_000) {
            var ready = false
            activity.onActivity { host ->
                ready = descendants(host.window.decorView).filterIsInstance<PaginatedTextView>().any { view ->
                    view.style.columns == columns && view.pageCount > 0 &&
                        !view.javaClass.getDeclaredField("isPaginating").apply { isAccessible = true }.getBoolean(view)
                }
            }
            ready
        }
    }

    @Test fun largeTxtFindsChineseAcrossBlocksReturnsAndSearchesAfterRecreation() = runBlocking {
        val deps = dependencies()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val title = "搜索 TXT-" + UUID.randomUUID()
        val crossing = "跨界中文密钥"
        val deep = "深处中文目标"
        val source = File(context.cacheDir, "$title.txt").apply {
            writeText(
                buildString {
                    // The first Chinese code point crosses byte 65536; the match spans indexed blocks.
                    append("a".repeat(65_534))
                    append(crossing)
                    appendLine()
                    append("b".repeat(150_000 - length))
                    append(deep)
                    appendLine()
                    append("末尾正文".repeat(25_000))
                    append("\nCASEneedle\n")
                },
                Charsets.UTF_8,
            )
        }
        val group = deps.groups().selectedGroup.first()
        var id: BookId? = null
        try {
            deps.groups().selectGroup(0)
            ActivityScenario.launch(MainActivity::class.java).use { activity ->
                val bookId = importBook(deps, source, title).also { id = it }
                openBook(bookId)
                waitPosition(deps, bookId) { it.chapterIndex == 0 && it.offset == 0L }
                val origin = deps.positions().position(bookId)!!
                openSearch()
                query("关闭时取消搜索")
                closeSearch()
                assertSamePlace(origin, deps.positions().position(bookId)!!)
                openSearch()
                query("不存在的搜索短语")
                waitText("已搜索的正文中没有匹配内容")
                assertSamePlace(origin, deps.positions().position(bookId)!!)
                query("aaa")
                waitText("后面还有匹配内容，可继续搜索下一批。")
                assertSamePlace(origin, deps.positions().position(bookId)!!)
                // Dismissal cancels outstanding work and leaves the original reader untouched.
                closeSearch()
                assertSamePlace(origin, deps.positions().position(bookId)!!)

                openSearch()
                query("被新关键词替换的旧搜索")
                query(deep)
                waitText("找到 1 处")
                assertSamePlace(origin, deps.positions().position(bookId)!!)
                chooseHit()
                waitVisibleText(activity, deep, requireHighlight = true)
                waitPosition(deps, bookId) { it.chapterIndex == 0 && it.offset in 140_000L..150_000L }
                returnToOrigin(deps, bookId, origin)

                openSearch()
                query(crossing)
                waitText("找到 1 处")
                chooseHit()
                waitVisibleText(activity, crossing, requireHighlight = true)
                waitPosition(deps, bookId) { it.chapterIndex == 0 && it.offset in 55_000L..65_534L }
                returnToOrigin(deps, bookId, origin)

                activity.recreate()
                waitPosition(deps, bookId) { it.offset == origin.offset && it.chapterIndex == origin.chapterIndex }
                openSearch()
                query("caseneedle")
                waitText("找到 1 处")
                compose.onNodeWithText("区分大小写").performClick()
                waitText("已搜索的正文中没有匹配内容")
                compose.onNodeWithText("区分大小写").performClick()
                waitText("找到 1 处")
                closeSearch()
                assertSamePlace(origin, deps.positions().position(bookId)!!)
            }
        } finally {
            deps.imports().cancel()
            id?.let { deps.books().remove(it) }
            deps.groups().selectGroup(group)
            source.delete()
        }
    }

    @Test fun fullTextSearchContinuesBeyondFiveHundredAndAdjacentNavigationCrossesBatches() = runBlocking {
        val deps = dependencies()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val title = "全文续搜-" + UUID.randomUUID()
        val keyword = "全文命中"
        val lines = (0 until 1103).map {
            "记录" + it.toString().padStart(4, '0') + "：" + "前文正文".repeat(6) + keyword + "后文正文".repeat(6) + "。"
        }
        val text = lines.joinToString("\n")
        val offsets = lines.indices.map { index -> text.indexOf(lines[index]) + lines[index].indexOf(keyword) }
        val source = File(context.cacheDir, title + ".txt").apply { writeText(text) }
        val group = deps.groups().selectedGroup.first()
        var id: BookId? = null
        try {
            deps.groups().selectGroup(0)
            ActivityScenario.launch(MainActivity::class.java).use { activity ->
                val bookId = importBook(deps, source, title).also { id = it }
                openBook(bookId)
                waitPosition(deps, bookId) { it.offset == 0L }
                val origin = deps.positions().position(bookId)!!
                openSearch()
                query(keyword)
                waitText("后面还有匹配内容，可继续搜索下一批。")
                compose.onNodeWithTag("book-search-next-page").performClick()
                waitText("第 2 批")
                waitText("找到 500 处")
                assertSamePlace(origin, deps.positions().position(bookId)!!)
                chooseHit()
                showReaderChrome()
                waitText("第 501 处")
                waitExactSearchHighlight(activity, text, offsets[500], keyword)
                compose.onNodeWithTag("book-search-previous-hit").performScrollTo().performClick()
                waitText("第 500 处")
                waitExactSearchHighlight(activity, text, offsets[499], keyword)
                compose.onNodeWithTag("book-search-next-hit").performScrollTo().performClick()
                waitText("第 501 处")
                waitExactSearchHighlight(activity, text, offsets[500], keyword)
                compose.onNodeWithTag("book-search-next-hit").performScrollTo().performClick()
                waitText("第 502 处")
                waitExactSearchHighlight(activity, text, offsets[501], keyword)
                compose.onNodeWithTag("book-search-show-results").performScrollTo().performClick()
                waitText("第 2 批")
                compose.onNodeWithTag("book-search-next-page").performClick()
                waitText("找到 103 处")
                compose.onNodeWithTag("book-search-next-page").assertIsNotEnabled()
                closeSearch()
                returnToOrigin(deps, bookId, origin)
            }
        } finally {
            deps.imports().cancel()
            id?.let { deps.books().remove(it) }
            deps.groups().selectGroup(group)
            source.delete()
        }
    }

    @Test fun epubSearchChangesResourceAndRestoresOriginalReadingPlace() = runBlocking {
        val deps = dependencies()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val title = "搜索 EPUB-" + UUID.randomUUID()
        val source = epubFixture(File(context.cacheDir, "$title.epub"), title)
        val group = deps.groups().selectedGroup.first()
        var id: BookId? = null
        try {
            deps.groups().selectGroup(0)
            ActivityScenario.launch(MainActivity::class.java).use { activity ->
                activity.onActivity { it.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
                val bookId = importBook(deps, source, title).also { id = it }
                openBook(bookId)
                waitResource(activity, "ch1.xhtml")
                waitPosition(deps, bookId) { it.chapterIndex == 0 }
                val origin = deps.positions().position(bookId)!!
                openSearch()
                query("第 2 节，第 80 段")
                compose.onNodeWithText("当前节").performClick()
                waitText("已搜索的正文中没有匹配内容")
                assertSamePlace(origin, deps.positions().position(bookId)!!)
                compose.onNodeWithText("全书").performClick()
                waitText("找到 1 处")
                chooseHit()
                waitResource(activity, "ch2.xhtml")
                waitPosition(deps, bookId) { it.chapterIndex == 1 && (it.epub?.progression ?: 0.0) > 0.5 }
                waitEpubSearchHighlight(activity, "ch2.xhtml", expected = true)
                showReaderChrome()
                compose.onNodeWithTag("book-search-return").performClick()
                waitResource(activity, "ch1.xhtml")
                waitPosition(deps, bookId) { it.chapterIndex == 0 && it.epub?.href == origin.epub?.href }
                waitEpubSearchHighlight(activity, "ch1.xhtml", expected = false)
                activity.recreate()
                waitResource(activity, "ch1.xhtml")
                openSearch()
                query("第 1 节，第 60 段")
                waitText("找到 1 处")
                chooseHit()
                waitPosition(deps, bookId) { it.chapterIndex == 0 && (it.epub?.progression ?: 0.0) > 0.3 }
            }
        } finally {
            deps.imports().cancel()
            id?.let { deps.books().remove(it) }
            deps.groups().selectGroup(group)
            source.delete()
        }
    }

    @Test fun onlineSearchUsesOnlyTwoCachedChaptersAndNeverFetchesMissingChapter() = runBlocking {
        val deps = dependencies()
        val group = deps.groups().selectedGroup.first()
        val title = "缓存搜索-" + UUID.randomUUID()
        val id = BookId("search-cache:" + UUID.randomUUID())
        SearchRequestProbe().use { server ->
            val source = server.url
            try {
                deps.groups().selectGroup(0)
                assertTrue(
                    deps.sources().import(
                        JSONObject().put("bookSourceUrl", source).put("bookSourceName", title)
                            .put("ruleContent", JSONObject().put("content", "body@text")).toString(),
                    ).isSuccess,
                )
                deps.books().upsert(
                    Book(id, title, "测试作者", source, null, null, 0, 3, null, null, 0, "$source/book"),
                )
                deps.chapters().cacheChapters(
                    id,
                    (0..2).map { BookChapter(id, it, "缓存第 " + (it + 1) + " 章", url = "$source/$it") },
                )
                deps.chapters().cacheContent(id, 0, "第一章正文，缓存检索目标，后续正文。")
                deps.chapters().cacheContent(id, 1, "第二章正文，缓存检索目标，后续正文。")
                ActivityScenario.launch(MainActivity::class.java).use {
                    openBook(id)
                    waitPosition(deps, id) { it.chapterIndex == 0 }
                    val origin = deps.positions().position(id)!!
                    openSearch()
                    query("缓存检索目标")
                    waitText("找到 2 处")
                    waitText("已搜索 2 / 3 章")
                    waitText("跳过 1 章（未缓存或读取失败）；这些内容未计入搜索。")
                    assertSamePlace(origin, deps.positions().position(id)!!)
                    assertEquals(0, server.requests.get())
                    chooseHit(chapterTitle = "缓存第 2 章")
                    waitPosition(deps, id) { it.chapterIndex == 1 }
                    returnToOrigin(deps, id, origin)
                    assertEquals(0, server.requests.get())
                }
            } finally {
                deps.books().remove(id)
                deps.sources().delete(source)
                deps.groups().selectGroup(group)
            }
        }
    }

    @Test fun explicitOnlineSearchDownloadsOnlyMissingChapterAndAutomaticallySearchesIt() = runBlocking {
        val deps = dependencies()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val group = deps.groups().selectedGroup.first()
        val title = "联网搜索-" + UUID.randomUUID()
        val id = BookId("search-online:" + UUID.randomUUID())
        SearchRequestProbe(mapOf("/2" to "<html><body>第三章正文，联网补齐目标，下载后的新正文。</body></html>")).use { server ->
            val source = server.url
            try {
                deps.groups().selectGroup(0)
                assertTrue(
                    deps.sources().import(
                        JSONObject().put("bookSourceUrl", source).put("bookSourceName", title)
                            .put("ruleContent", JSONObject().put("content", "body@text")).toString(),
                    ).isSuccess,
                )
                deps.books().upsert(
                    Book(id, title, "测试作者", source, null, null, 0, 3, null, null, 0, "$source/book"),
                )
                deps.chapters().cacheChapters(
                    id,
                    (0..2).map { BookChapter(id, it, "联网第 " + (it + 1) + " 章", url = "$source/$it") },
                )
                deps.chapters().cacheContent(id, 0, "第一章已经缓存，无目标词。")
                deps.chapters().cacheContent(id, 1, "第二章已经缓存，无目标词。")
                ActivityScenario.launch(MainActivity::class.java).use {
                    openBook(id)
                    waitPosition(deps, id) { it.chapterIndex == 0 }
                    val origin = deps.positions().position(id)!!
                    openSearch()
                    query("联网补齐目标")
                    waitText("已搜索的正文中没有匹配内容")
                    waitText("已搜索 2 / 3 章")
                    assertEquals(0, server.requests.get())
                    compose.onNodeWithText("当前章").performClick()
                    waitText("已搜索 1 / 1 章")
                    compose.onNodeWithTag("book-search-download").performScrollTo().performClick()
                    waitText("下载完成，已重新搜索缓存正文")
                    waitText("找到 1 处")
                    waitText("已搜索 3 / 3 章")
                    compose.onNodeWithText("全书").assertIsSelected()
                    assertEquals(1, server.requests.get())
                    assertSamePlace(origin, deps.positions().position(id)!!)
                    compose.onNodeWithTag("book-search-results").performScrollToIndex(1)
                    chooseHit()
                    waitPosition(deps, id) { it.chapterIndex == 2 }
                    returnToOrigin(deps, id, origin)
                }
            } finally {
                WorkManager.getInstance(context).cancelUniqueWork(DownloadBookWorker.uniqueWorkName(id.value))
                    .result.get(5, TimeUnit.SECONDS)
                deps.books().remove(id)
                deps.sources().delete(source)
                deps.groups().selectGroup(group)
            }
        }
    }

    @Test fun imageOnlyPdfDoesNotOfferSearchOrChangeProgress() = runBlocking {
        val deps = dependencies()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val title = "搜索入口 PDF-" + UUID.randomUUID()
        val source = File(context.cacheDir, "$title.pdf")
        val pdf = PdfDocument()
        try {
            val page = pdf.startPage(PdfDocument.PageInfo.Builder(400, 800, 1).create())
            page.canvas.drawColor(android.graphics.Color.WHITE)
            pdf.finishPage(page)
            source.outputStream().use(pdf::writeTo)
        } finally {
            pdf.close()
        }
        val group = deps.groups().selectedGroup.first()
        var id: BookId? = null
        try {
            deps.groups().selectGroup(0)
            ActivityScenario.launch(MainActivity::class.java).use {
                val bookId = importBook(deps, source, title).also { id = it }
                openBook(bookId)
                waitText("下一页")
                waitPosition(deps, bookId) { it.chapterIndex == 0 }
                val origin = deps.positions().position(bookId)!!
                compose.onAllNodesWithTag("book-search-open").assertCountEquals(0)
                compose.onNodeWithText("更多").performClick()
                compose.onAllNodesWithText("书内搜索").assertCountEquals(0)
                assertSamePlace(origin, deps.positions().position(bookId)!!)
            }
        } finally {
            deps.imports().cancel()
            id?.let { deps.books().remove(it) }
            deps.groups().selectGroup(group)
            source.delete()
        }
    }

    private fun dependencies(): BookSearchWorkflowDependencies {
        hilt.inject()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        initializeTestWorkManager(context)
        return EntryPointAccessors.fromApplication(context, BookSearchWorkflowDependencies::class.java)
    }

    private suspend fun importBook(deps: BookSearchWorkflowDependencies, file: File, title: String): BookId {
        deps.imports().start(Uri.fromFile(file).toString())
        compose.waitUntil(30_000) {
            runBlocking { deps.books().observeBookshelf().first().any { it.name == title } }
        }
        return deps.books().observeBookshelf().first().first { it.name == title }.id
    }

    private fun openBook(id: BookId) {
        val tag = "shelf-book:" + id.value
        compose.waitUntil(20_000) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag(tag).performClick()
    }

    private fun openSearch() {
        showReaderChrome()
        compose.onNodeWithTag("book-search-open").performClick()
        waitText("书内搜索")
        compose.onNodeWithTag("book-search-screen").assertIsDisplayed()
    }

    private fun showReaderChrome() {
        var lastTap = 0L
        compose.waitUntil(20_000) {
            val visible = compose.onAllNodesWithTag("book-search-open").fetchSemanticsNodes().isNotEmpty()
            // Immersive reading starts with hidden controls. Wait through page preparation, then tap to show them.
            val now = android.os.SystemClock.uptimeMillis()
            if (!visible && now - lastTap >= 1_000) {
                compose.onRoot().performTouchInput { click(center) }
                lastTap = now
            }
            visible
        }
    }

    private fun query(text: String) {
        compose.onNodeWithTag("book-search-query").performTextReplacement(text)
        compose.onNodeWithTag("book-search-query").performImeAction()
    }

    private fun chooseHit(chapterTitle: String? = null) {
        var hit = SemanticsMatcher("book search result") {
            it.config.getOrNull(SemanticsProperties.TestTag)?.startsWith("book-search-hit:") == true
        }
        if (chapterTitle != null) {
            compose.onNodeWithTag("book-search-results").performScrollToNode(hasText(chapterTitle))
            hit = hit and hasText(chapterTitle)
        }
        compose.onAllNodes(hit)[0].performClick()
        compose.waitUntil(20_000) { compose.onAllNodesWithTag("book-search-query").fetchSemanticsNodes().isEmpty() }
    }

    private fun closeSearch() {
        compose.onNodeWithText("关闭").performClick()
        compose.waitUntil(20_000) { compose.onAllNodesWithTag("book-search-query").fetchSemanticsNodes().isEmpty() }
    }

    private fun returnToOrigin(deps: BookSearchWorkflowDependencies, id: BookId, origin: ReadingLocator) {
        showReaderChrome()
        compose.onNodeWithTag("book-search-return").performClick()
        waitPosition(deps, id) { it.chapterIndex == origin.chapterIndex && it.offset == origin.offset }
        compose.onNodeWithTag("book-search-return").assertDoesNotExist()
    }

    private fun waitPosition(deps: BookSearchWorkflowDependencies, id: BookId, predicate: (ReadingLocator) -> Boolean) {
        compose.waitUntil(30_000) { runBlocking { deps.positions().position(id)?.let(predicate) == true } }
    }

    private fun waitText(text: String) {
        compose.waitUntil(30_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun waitResource(activity: ActivityScenario<MainActivity>, resource: String) {
        compose.waitUntil(30_000) {
            var found = false
            activity.onActivity { host ->
                found = descendants(host.window.decorView).filterIsInstance<WebView>()
                    .any { it.isShown && it.url?.contains(resource) == true }
            }
            found
        }
    }

    private fun waitVisibleText(activity: ActivityScenario<MainActivity>, text: String, requireHighlight: Boolean) {
        compose.waitUntil(30_000) {
            var found = false
            activity.onActivity { host ->
                found = descendants(host.window.decorView).filterIsInstance<PaginatedTextView>().any { view ->
                    val offset = view.text.indexOf(text)
                    view.isShown && offset >= 0 && view.pageCount > 0 && view.pageOfOffset(
                        offset,
                    ) == view.currentPage &&
                        (!requireHighlight || view.highlights.any { offset in it.range })
                }
            }
            found
        }
    }

    private fun waitExactSearchHighlight(
        activity: ActivityScenario<MainActivity>,
        original: String,
        expected: Int,
        keyword: String,
    ) {
        compose.waitUntil(30_000) {
            var found = false
            activity.onActivity { host ->
                found = descendants(host.window.decorView).filterIsInstance<PaginatedTextView>().any { view ->
                    val base = original.indexOf(view.text.take(80))
                    view.isShown && base >= 0 && view.highlights.any { overlay ->
                        val range = overlay.range
                        base + range.first == expected && range.last < view.text.length &&
                            view.text.substring(range) == keyword && view.pageOfOffset(range.first) == view.currentPage
                    }
                }
            }
            found
        }
    }

    private fun waitEpubSearchHighlight(activity: ActivityScenario<MainActivity>, resource: String, expected: Boolean) {
        // Readium 3.4.0 renders decorations into this dedicated group; verify real visible boxes.
        val script = """
            (() => {
                const group = document.querySelector('[data-group="shenread.search.transient"]');
                if (!group) return false;
                return Array.from(group.querySelectorAll('[data-style] *')).some(element => {
                    const box = element.getBoundingClientRect();
                    return box.width > 0 && box.height > 0 && box.right > 0 && box.bottom > 0
                        && box.left < innerWidth && box.top < innerHeight;
                });
            })()
        """.trimIndent()
        val matched = AtomicBoolean(false)
        try {
            compose.waitUntil(30_000) {
                activity.onActivity { host ->
                    descendants(host.window.decorView).filterIsInstance<WebView>()
                        .firstOrNull { it.isShown && it.url?.contains(resource) == true }
                        ?.evaluateJavascript(script) { matched.set(it == expected.toString()) }
                }
                matched.get()
            }
        } catch (error: androidx.compose.ui.test.ComposeTimeoutException) {
            dumpEpubSearchState(activity, resource)
            throw error
        }
    }

    private fun dumpEpubSearchState(activity: ActivityScenario<MainActivity>, resource: String) {
        val done = java.util.concurrent.CountDownLatch(1)
        activity.onActivity { host ->
            descendants(host.window.decorView).filterIsInstance<WebView>()
                .filter { it.url?.contains(resource) == true }.forEach { web ->
                    web.evaluateJavascript(
                        """
                        JSON.stringify({href:location.href, width:innerWidth, height:innerHeight,
                            x:scrollX, y:scrollY,
                            groups:Array.from(document.querySelectorAll('[data-group]')).map(g=>g.outerHTML.slice(0,2000)),
                            text:document.body.innerText.slice(0,100)})
                        """.trimIndent(),
                    ) {
                        android.util.Log.e(
                            "BookSearchProbe",
                            "shown=" + web.isShown + " bounds=" + web.width + "x" + web.height + " " + it,
                        )
                        done.countDown()
                    }
                }
        }
        done.await(2, TimeUnit.SECONDS)
    }

    private fun descendants(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) for (index in 0 until view.childCount) yieldAll(descendants(view.getChildAt(index)))
    }

    private fun assertSamePlace(expected: ReadingLocator, actual: ReadingLocator) {
        assertEquals(expected.revision, actual.revision)
        assertEquals(expected.chapterIndex, actual.chapterIndex)
        assertEquals(expected.offset, actual.offset)
        if (expected.epub == null) {
            assertNull(actual.epub)
        } else {
            assertEquals(expected.epub!!.href, actual.epub?.href)
            assertEquals(expected.epub!!.progression ?: 0.0, actual.epub?.progression ?: 0.0, 0.001)
        }
    }
}

/** A real HTTP endpoint makes accidental uncached reads observable without extra test dependencies. */
private class SearchRequestProbe(private val responses: Map<String, String> = emptyMap()) : AutoCloseable {
    private val socket = ServerSocket(0)
    val requests = AtomicInteger()
    val url = "http://127.0.0.1:" + socket.localPort
    private val worker = thread(name = "search-http-probe", isDaemon = true) {
        while (!socket.isClosed) {
            try {
                socket.accept().use { client ->
                    requests.incrementAndGet()
                    client.soTimeout = 2_000
                    val reader = client.getInputStream().bufferedReader()
                    val path = reader.readLine()?.split(' ')?.getOrNull(1)
                    while (!reader.readLine().isNullOrEmpty()) { /* Read through the HTTP headers. */ }
                    val bytes = responses[path].orEmpty().toByteArray(Charsets.UTF_8)
                    val headers = "HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=UTF-8\r\nContent-Length: " +
                        bytes.size + "\r\nConnection: close\r\n\r\n"
                    client.getOutputStream().write(headers.toByteArray(Charsets.US_ASCII))
                    client.getOutputStream().write(bytes)
                }
            } catch (_: IOException) {
                if (socket.isClosed) break
            }
        }
    }

    override fun close() {
        socket.close()
        worker.join(3_000)
    }
}
