package io.shenread.app

import androidx.activity.compose.setContent
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.viewModelScope
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.test.core.app.ActivityScenario
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import io.shenread.app.navigation.PageNavHost
import io.shenread.core.contracts.repository.*
import io.shenread.core.contracts.source.SourceParser
import io.shenread.core.designsystem.theme.ShenReadTheme
import io.shenread.core.domain.usecase.*
import io.shenread.core.model.book.BookId
import io.shenread.feature.bookinfo.navigation.*
import io.shenread.feature.reader.navigation.*
import io.shenread.feature.search.SearchScreen
import io.shenread.feature.search.SearchUiState
import io.shenread.feature.search.SearchViewModel
import io.shenread.feature.search.navigation.SearchRoute
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.Closeable
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject

/** Real parsing, DB, detail and reader. Only the search source catalogue is limited to the fixture. */
@HiltAndroidTest
class UnshelvedReadingWorkflowTest {
    @get:Rule(order = 0)
    val hilt = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val compose = createEmptyComposeRule()

    @Inject lateinit var books: BookRepository

    @Inject lateinit var sources: BookSourceRepository

    @Inject lateinit var privacy: PrivacyRepository

    @Inject lateinit var parser: SourceParser

    @Inject lateinit var positions: LocalBookRepository

    @Inject lateinit var prepare: PrepareSearchHitForReadingUseCase

    @Inject lateinit var add: AddSearchHitToShelfUseCase

    @Inject lateinit var publications: LocalPublicationRepository

    @Inject lateinit var database: io.shenread.core.database.ShenReadDatabase

    @Test fun searchDetailReadingAndMenuMembershipReuseProgressAfterRecreation() = runBlocking {
        hilt.inject()
        val context = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
        try {
            androidx.work.WorkManager.initialize(context, androidx.work.Configuration.Builder().build())
        } catch (_: IllegalStateException) { /* Another workflow may already have initialized it. */ }
        val recoveryMode = androidx.test.platform.app.InstrumentationRegistry.getArguments().getString("recoveryProbe")
        ReadingFixture().use { fixture ->
            val sourceJson = JSONObject().put("bookSourceUrl", fixture.base).put("bookSourceName", "未入架测试源")
                .put("searchUrl", "${fixture.base}/search?q={{key}}")
                .put(
                    "ruleSearch",
                    JSONObject().put("bookList", ".books li").put("name", "a@text").put("bookUrl", "a@href"),
                )
                .put(
                    "ruleBookInfo",
                    JSONObject().put("name", "h1@text").put("author", ".author@text").put("intro", ".intro@text"),
                )
                .put(
                    "ruleToc",
                    JSONObject().put("chapterList", ".toc a").put("chapterName", "text").put("chapterUrl", "href"),
                )
                .put("ruleContent", JSONObject().put("content", "#content@text"))
            assertTrue(sources.import(sourceJson.toString()).isSuccess)
            val id = BookId("${fixture.base}/book")
            try {
                val source = requireNotNull(sources.getSource(fixture.base))
                val catalogue = object : BookSourceRepository by sources {
                    override fun observeAll() = flowOf(listOf(source))
                    override fun observeVisible() = observeAll()
                }
                ActivityScenario.launch(MainActivity::class.java).use { activity ->
                    lateinit var search: SearchViewModel
                    activity.onActivity { host ->
                        host.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                        search = SearchViewModel(
                            SearchBooksUseCase(catalogue, parser, Dispatchers.IO),
                            add,
                            FindBookByUrlUseCase(catalogue, parser, Dispatchers.IO),
                            prepare,
                            SearchSourceCandidates(),
                            privacy,
                        )
                        host.setContent {
                            val nav = rememberNavController()
                            DisposableEffect(search) { onDispose { search.viewModelScope.cancel() } }
                            ShenReadTheme {
                                PageNavHost(navController = nav) {
                                    composable<io.shenread.feature.bookshelf.navigation.BookshelfRoute> {
                                        SearchScreen(onBack = {
                                        }, onBook = { nav.navigateToBookInfo(it) }, viewModel = search)
                                    }
                                    bookInfoScreen(onBack = {
                                        nav.popBackStack()
                                    }, onRead = { nav.navigateToReader(it) }, onSourceSwitched = {})
                                    readerScreen(onOpenReplaceRules = {}, onBack = { nav.popBackStack() })
                                }
                            }
                        }
                    }
                    waitForRoot()
                    compose.onNodeWithText("书名、作者或书籍网址").performTextInput("未入架")
                    compose.onNode(hasText("搜索") and hasClickAction()).performClick()
                    withTimeout(10_000) { fixture.searchStarted.await() }
                    repeat(2) {
                        activity.moveToState(Lifecycle.State.CREATED)
                        activity.moveToState(Lifecycle.State.RESUMED)
                    }
                    activity.moveToState(Lifecycle.State.CREATED)
                    fixture.releaseSearch.complete(Unit)
                    withTimeout(10_000) { search.uiState.first { it is SearchUiState.Results } }
                    activity.moveToState(Lifecycle.State.RESUMED)
                    waitText("未入架试读书")
                    compose.onNodeWithText("查看详情").performClick()
                    waitText("书籍详情")
                    waitText("加入书架")
                    assertFalse(books.observeShelfMembership(id).first())
                    assertTrue(books.observeBookshelf().first().none { it.id == id })
                    compose.onNodeWithText("开始阅读").performClick()
                    compose.waitUntil(20000) {
                        compose.onAllNodesWithTag("book-reader-text").fetchSemanticsNodes().isNotEmpty() ||
                            compose.onAllNodesWithTag("text-continuous-ready").fetchSemanticsNodes().isNotEmpty()
                    }
                    var lastTurn = 0L
                    compose.waitUntil(20000) {
                        val moved = runBlocking { positions.position(id)?.offset?.let { it > 0 } == true }
                        val now = android.os.SystemClock.uptimeMillis()
                        if (!moved && now - lastTurn >= 1200) {
                            if (compose.onAllNodesWithTag("book-reader-text").fetchSemanticsNodes().isNotEmpty()) {
                                var ready = false
                                activity.onActivity { host -> ready = nativePageReady(host.window.decorView) }
                                if (ready) {
                                    compose.onNodeWithTag("book-reader-text").performTouchInput {
                                        click(androidx.compose.ui.geometry.Offset(center.x * 1.6f, center.y))
                                    }
                                }
                            } else {
                                compose.onNodeWithTag("text-continuous-ready").performTouchInput { swipeUp() }
                            }
                            lastTurn = now
                        }
                        moved
                    }
                    showChrome()
                    waitForStablePosition(id)
                    val saved = requireNotNull(positions.position(id))
                    screenshot("unshelved-reader-menu")
                    if (recoveryMode != null) {
                        val stored = kotlinx.coroutines.withTimeout(10000) {
                            while (database.localDocumentDao().position(id.value)?.locatorJson == null) delay(50)
                            requireNotNull(database.localDocumentDao().position(id.value)).locatorJson
                        }
                        assertEquals(saved.offset, JSONObject(stored).getLong("offset"))
                        val book = requireNotNull(books.getBook(id))
                        val receipt = JSONObject().put("id", id.value).put("pid", android.os.Process.myPid())
                            .put("source", book.origin).put("sourceBook", book.sourceBookUrl).put("name", book.name)
                            .put(
                                "author",
                                book.author,
                            ).put("lastReadAt", book.lastReadAt).put("chapterTitle", book.lastReadChapterTitle)
                            .put(
                                "locator",
                                stored,
                            ).put("chapterUrl", database.chapterDao().getChapters(id.value).first().url)
                        java.io.FileOutputStream(java.io.File(context.filesDir, "unshelved-recovery-probe.json")).use {
                            it.write(receipt.toString().toByteArray())
                            it.fd.sync()
                        }
                        if (recoveryMode == "kill") while (true) delay(1000)
                        return@use
                    }
                    compose.onNodeWithTag("reader-shelf-toggle").assertTextContains("加入书架").performClick()
                    waitMembership(id, true)
                    waitText("移出书架")
                    compose.onNodeWithTag("reader-shelf-toggle").assertTextContains("移出书架").performClick()
                    waitMembership(id, false)
                    assertEquals(saved.offset, positions.position(id)?.offset)
                    assertTrue(books.observeReadingRecords().first().any { it.id == id && it.hasRead })
                    // The activity's normal navigation is restored here, so verify durable state after reconstruction.
                    activity.recreate()
                    assertFalse(books.observeShelfMembership(id).first())
                    assertEquals(saved.offset, positions.position(id)?.offset)
                    assertEquals(
                        id,
                        add(
                            io.shenread.core.model.source.SearchHit(
                                io.shenread.core.model.source.SearchResult("旧搜索结果", "", id.value),
                                source.url,
                                source.name,
                            ),
                        ),
                    )
                    assertTrue(books.observeShelfMembership(id).first())
                    assertEquals(saved.offset, positions.position(id)?.offset)
                }
            } finally {
                if (recoveryMode == null) {
                    books.remove(id)
                    sources.delete(fixture.base)
                }
            }
        }
    }

    @Test fun epubReaderUsesTheSameTopRightShelfAction() = runBlocking {
        hilt.inject()
        val context = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
        try {
            androidx.work.WorkManager.initialize(context, androidx.work.Configuration.Builder().build())
        } catch (_: IllegalStateException) { }
        val title = "EPUB 书架操作-" + java.util.UUID.randomUUID()
        val file = epubFixture(java.io.File(context.cacheDir, "$title.epub"), title, paragraphCount = 20)
        var id: BookId? = null
        try {
            val preview = publications.prepare(android.net.Uri.fromFile(file).toString())
            val bookId = publications.commit(preview, null).bookId.also { id = it }
            books.setShelfMembership(bookId, false)
            ActivityScenario.launch(MainActivity::class.java).use { activity ->
                activity.onActivity { host ->
                    host.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    host.setContent {
                        val nav = rememberNavController()
                        ShenReadTheme {
                            PageNavHost(navController = nav) {
                                composable<io.shenread.feature.bookshelf.navigation.BookshelfRoute> {
                                    LaunchedEffect(Unit) { nav.navigateToReader(bookId) }
                                }
                                readerScreen(onOpenReplaceRules = {}, onBack = { nav.popBackStack() })
                            }
                        }
                    }
                }
                waitForRoot()
                showChrome()
                screenshot("epub-reader-shelf-menu")
                waitText("加入书架")
                compose.onNodeWithTag("reader-shelf-toggle").performClick()
                waitMembership(bookId, true)
                waitText("移出书架")
                compose.onNodeWithTag("reader-shelf-toggle").performClick()
                waitMembership(bookId, false)
                assertNotNull(publications.epub(bookId))
                assertNotNull(books.getBook(bookId))
            }
        } finally {
            id?.let { books.remove(it) }
            file.delete()
        }
    }

    @SpecialDeviceTest
    @Test fun verifyUnshelvedRecordAfterProcessRestart(): Unit = runBlocking {
        org.junit.Assume.assumeTrue(
            androidx.test.platform.app.InstrumentationRegistry.getArguments().getString("verifyRecovery") == "true",
        )
        hilt.inject()
        val context = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
        try {
            androidx.work.WorkManager.initialize(context, androidx.work.Configuration.Builder().build())
        } catch (_: IllegalStateException) { }
        val file = java.io.File(context.filesDir, "unshelved-recovery-probe.json")
        val receipt = JSONObject(file.readText())
        val id = BookId(receipt.getString("id"))
        try {
            assertNotEquals(receipt.getInt("pid"), android.os.Process.myPid())
            val book = requireNotNull(books.getBook(id))
            assertEquals(receipt.getString("source"), book.origin)
            assertEquals(receipt.getString("sourceBook"), book.sourceBookUrl)
            assertEquals(receipt.getString("name"), book.name)
            assertEquals(receipt.getString("author"), book.author)
            assertTrue(requireNotNull(book.lastReadAt) >= receipt.getLong("lastReadAt"))
            assertEquals(receipt.getString("chapterTitle"), book.lastReadChapterTitle)
            assertFalse(books.observeShelfMembership(id).first())
            assertTrue(books.observeBookshelf().first().none { it.id == id })
            assertTrue(books.observeReadingRecords().first().any { it.id == id && it.hasRead })
            val expected = JSONObject(receipt.getString("locator"))
            assertEquals(receipt.getString("locator"), database.localDocumentDao().position(id.value)?.locatorJson)
            assertEquals(expected.getLong("offset"), positions.position(id)?.offset)
            assertEquals(receipt.getString("chapterUrl"), database.chapterDao().getChapters(id.value).first().url)
            val cached = requireNotNull(database.chapterDao().getContent("${id.value}#0"))
            assertTrue(cached.content.contains("试读正文"))
            ActivityScenario.launch<MainActivity>(
                android.content.Intent(context, MainActivity::class.java)
                    .addFlags(
                        android.content.Intent.FLAG_ACTIVITY_NEW_TASK or
                            android.content.Intent.FLAG_ACTIVITY_CLEAR_TASK,
                    ),
            ).use {
                waitForRoot()
                compose.onNodeWithText("历史", useUnmergedTree = true).performClick()
                compose.waitUntil(15000) {
                    compose.onAllNodesWithTag("shelf-book:${id.value}").fetchSemanticsNodes().isNotEmpty()
                }
                compose.onNodeWithTag("shelf-book:${id.value}").performClick()
                compose.waitUntil(20000) {
                    compose.onAllNodesWithTag("book-reader-text").fetchSemanticsNodes().isNotEmpty() ||
                        compose.onAllNodesWithTag("text-continuous-ready").fetchSemanticsNodes().isNotEmpty()
                }
                showChrome()
                waitForStablePosition(id)
                assertEquals(expected.getLong("offset"), positions.position(id)?.offset)
                assertFalse(books.observeShelfMembership(id).first())
            }
            android.util.Log.i(
                "UnshelvedRecovery",
                "restored pid=${android.os.Process.myPid()} oldPid=${receipt.getInt(
                    "pid",
                )} id=${id.value} offset=${expected.getLong(
                    "offset",
                )} chapter=${expected.getInt("chapterIndex")} source=${book.origin}",
            )
        } finally {
            books.remove(id)
            sources.delete(receipt.getString("source"))
            file.delete()
        }
    }

    private fun nativePageReady(view: android.view.View): Boolean {
        if (view is io.shenread.feature.reader.page.PaginatedTextView && view.pageCount > 1) return true
        return view is android.view.ViewGroup && (0 until view.childCount).any { nativePageReady(view.getChildAt(it)) }
    }

    private fun waitForRoot() {
        compose.waitUntil(10000) {
            runCatching { compose.onAllNodes(isRoot()).fetchSemanticsNodes().isNotEmpty() }.getOrDefault(false)
        }
    }

    private fun screenshot(name: String) {
        val instrumentation = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation()
        java.io.File(instrumentation.targetContext.cacheDir, "$name.png").outputStream().use { output ->
            instrumentation.uiAutomation.takeScreenshot().let { bitmap ->
                bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, output)
                bitmap.recycle()
            }
        }
    }

    private fun waitText(text: String) {
        try {
            compose.waitUntil(20000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
        } catch (error: ComposeTimeoutException) {
            throw AssertionError("未找到：$text\n${compose.onRoot().printToString()}", error)
        }
    }
    private fun waitForStablePosition(id: BookId) {
        var previous = -1L
        var since = android.os.SystemClock.uptimeMillis()
        compose.waitUntil(10000) {
            val offset = runBlocking { positions.position(id)?.offset } ?: -1L
            val now = android.os.SystemClock.uptimeMillis()
            if (offset != previous) {
                previous = offset
                since = now
            }
            offset > 0 && now - since >= 800
        }
    }

    private fun waitMembership(id: BookId, value: Boolean) {
        compose.waitUntil(10000) { runBlocking { books.observeShelfMembership(id).first() == value } }
    }
    private fun showChrome() {
        var lastTap = 0L
        compose.waitUntil(15000) {
            val visible = compose.onAllNodesWithTag("reader-shelf-toggle").fetchSemanticsNodes().isNotEmpty()
            val now = android.os.SystemClock.uptimeMillis()
            if (!visible && now - lastTap > 1000) {
                compose.onRoot().performTouchInput { click(center) }
                lastTap = now
            }
            visible
        }
    }
}

private class ReadingFixture : Closeable {
    private val socket = ServerSocket(0)
    private val active = AtomicBoolean(true)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val searchStarted = CompletableDeferred<Unit>()
    val releaseSearch = CompletableDeferred<Unit>()
    val base = "http://127.0.0.1:${socket.localPort}"
    init {
        scope.launch {
            while (active.get()) {
                val client = try {
                    socket.accept()
                } catch (_: java.io.IOException) {
                    break
                }
                launch {
                    client.use {
                        val input = it.getInputStream().bufferedReader()
                        val path = input.readLine()?.split(' ')?.getOrNull(1).orEmpty()
                        while (!input.readLine().isNullOrEmpty()) Unit
                        val body = when {
                            path.startsWith("/search") -> {
                                searchStarted.complete(Unit)
                                releaseSearch.await()
                                "<ul class=books><li><a href='/book'>未入架试读书</a></li></ul>"
                            }

                            path.startsWith("/chapter") -> "<div id=content>" + "试读正文，翻页后继续保留位置。<br>".repeat(5000) +
                                "</div>"

                            else ->
                                "<h1>未入架试读书</h1><p class=author>测试作者</p>" +
                                    "<p class=intro>完整详情</p><div class=toc><a href='/chapter'>第一章</a></div>"
                        }.toByteArray()
                        it.getOutputStream().apply {
                            write(
                                (
                                    "HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\n" +
                                        "Content-Length: ${body.size}\r\nConnection: close\r\n\r\n"
                                    ).toByteArray(),
                            )
                            write(body)
                            flush()
                        }
                    }
                }
            }
        }
    }
    override fun close() {
        active.set(false)
        socket.close()
        scope.cancel()
    }
}
