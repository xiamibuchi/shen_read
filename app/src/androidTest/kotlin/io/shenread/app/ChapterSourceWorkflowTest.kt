@file:Suppress("MagicNumber")

package io.shenread.app

import android.graphics.Bitmap
import android.view.View
import android.view.ViewGroup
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
import io.shenread.core.data.repository.ChapterSourceRepository
import io.shenread.core.model.book.*
import io.shenread.feature.reader.page.PaginatedTextView
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.IOException
import java.net.ServerSocket
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

@EntryPoint
@InstallIn(SingletonComponent::class)
interface ChapterSourceWorkflowDependencies : FeatureWorkflowDependencies {
    fun chapterSources(): ChapterSourceRepository
}

/** Real HTTP + real parser + Room + reader navigation; previews must never become the normal cache. */
@HiltAndroidTest
class ChapterSourceWorkflowTest {
    @get:Rule(order = 0)
    val hilt = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val compose = createEmptyComposeRule()

    @Test fun forbiddenDirectoryKeepsReasonAndOffersRetrySourceSwitchAndBack(): Unit = runBlocking {
        hilt.inject()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        initializeTestWorkManager(context)
        val deps = EntryPointAccessors.fromApplication(context, ChapterSourceWorkflowDependencies::class.java)
        val group = deps.groups().selectedGroup.first()
        ChapterSourceHttpFixture(pauseForbiddenResponse = true).use { server ->
            val id = BookId("blocked-directory:" + UUID.randomUUID())
            val origin = server.base + "/main"
            val reason = "目录请求被书源站点拒绝（HTTP 403），请重试或换源。"
            try {
                deps.groups().selectGroup(0)
                assertTrue(deps.sources().import(server.sources()).isSuccess)
                deps.books().upsert(
                    Book(
                        id, server.bookName, "换源作者", origin, null, null, 0, 0,
                        null, null, 0, server.base + "/main/book-forbidden",
                    ),
                )
                ActivityScenario.launch(MainActivity::class.java).use {
                    val shelf = compose.onNodeWithTag("shelf-book:" + id.value)
                    compose.waitUntil(20_000) {
                        compose.onAllNodesWithTag("shelf-book:" + id.value).fetchSemanticsNodes().isNotEmpty()
                    }
                    shelf.performClick()
                    compose.waitUntil(10_000) { "/main/toc-forbidden" in server.paths }
                    waitText("正在加载")
                    compose.onNodeWithContentDescription("返回").assertIsDisplayed().performClick()
                    shelf.assertIsDisplayed()
                    server.resumeForbiddenResponse()
                    shelf.performClick()
                    waitText(reason)
                    if (InstrumentationRegistry.getArguments().getString("captureReaderError") == "true") {
                        val screenshot = requireNotNull(instrumentation.uiAutomation.takeScreenshot())
                        val output = requireNotNull(context.getExternalFilesDir(null)).resolve("reader-error.png")
                        output.outputStream().use { screenshot.compress(Bitmap.CompressFormat.PNG, 100, it) }
                    }
                    compose.onNodeWithContentDescription("刷新").assertIsDisplayed().performClick()
                    compose.waitUntil(10_000) { server.paths.count { it == "/main/toc-forbidden" } >= 3 }
                    waitText(reason)
                    click("换源")
                    waitText("当前书源：$origin")
                    androidx.test.espresso.Espresso.pressBack()
                    waitText(reason)
                    compose.onNodeWithContentDescription("返回").assertIsDisplayed().performClick()
                    compose.waitUntil(20_000) {
                        compose.onAllNodesWithTag("shelf-book:" + id.value).fetchSemanticsNodes().isNotEmpty()
                    }
                    shelf.assertIsDisplayed()
                }
            } finally {
                deps.books().remove(id)
                deps.sources().delete(setOf(origin, server.base + "/alt"))
                deps.groups().selectGroup(group)
            }
        }
    }

    @Test fun previewCancelConfirmSearchAndRestoreDefaultPreserveLogicalChapterAndPositions() = runBlocking {
        hilt.inject()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        initializeTestWorkManager(context)
        val deps = EntryPointAccessors.fromApplication(context, ChapterSourceWorkflowDependencies::class.java)
        val group = deps.groups().selectedGroup.first()
        ChapterSourceHttpFixture().use { server ->
            val id = BookId("chapter-source:" + UUID.randomUUID())
            try {
                seed(deps, server, id)
                ActivityScenario.launch(MainActivity::class.java).use { activity ->
                    val tag = "shelf-book:" + id.value
                    compose.waitUntil(20_000) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }
                    compose.onNodeWithTag(tag).performClick()
                    waitBody(activity, server.oldText)
                    waitPosition(deps, id) { it.chapterIndex == 0 }
                    val oldPosition = requireNotNull(deps.positions().position(id))
                    selectPreview(server)
                    click("取消")
                    waitBody(activity, server.oldText)
                    assertEquals(server.oldText, deps.chapters().getContent(id, 0)!!.text)
                    assertTrue(deps.chapterSources().backup(id).isEmpty())
                    assertFalse(server.paths.contains("/main/ch0"))
                    assertEquals(oldPosition, deps.positions().position(id))

                    selectPreview(server)
                    click("确认替换本章")
                    waitText("确认阅读位置")
                    assertEquals(oldPosition.revision, deps.positions().position(id)!!.revision)
                    click("原第一章 · 从章首阅读")
                    waitBody(activity, server.newText)
                    waitPosition(deps, id) { it.revision != oldPosition.revision }
                    assertEquals(server.base + "/main/ch0", deps.chapters().getContent(id, 0)!!.chapter.url)
                    assertEquals(server.base + "/main", deps.books().getBook(id)!!.origin)
                    assertEquals("另一章保留正文", deps.chapters().getContent(id, 1)!!.text)
                    searchNewBody()
                    activity.recreate()
                    waitBody(activity, server.newText)
                    openChapterSource()
                    compose.onNodeWithTag("chapter-source-clear").performScrollTo().performClick()
                    waitText("恢复本章默认来源？")
                    click("确认恢复")
                    waitText("确认阅读位置")
                    click("原第一章 · 从章首阅读")
                    waitBody(activity, server.oldText)
                    assertTrue(server.paths.contains("/main/ch0"))
                    assertFalse(deps.chapterSources().backup(id).single().active)
                    assertEquals("另一章保留正文", deps.chapters().getContent(id, 1)!!.text)
                }
            } finally {
                deps.books().remove(id)
                deps.sources().delete(setOf(server.base + "/main", server.base + "/alt"))
                deps.groups().selectGroup(group)
            }
        }
    }

    private suspend fun seed(deps: ChapterSourceWorkflowDependencies, server: ChapterSourceHttpFixture, id: BookId) {
        deps.groups().selectGroup(0)
        assertTrue(deps.sources().import(server.sources()).isSuccess)
        deps.books().upsert(
            Book(
                id, server.bookName, "换源作者", server.base + "/main", null, null, 0, 2,
                null, null, 0, server.base + "/main/book",
            ),
        )
        deps.chapters().cacheChapters(
            id,
            listOf(
                BookChapter(id, 0, "原第一章", url = server.base + "/main/ch0"),
                BookChapter(id, 1, "原第二章", url = server.base + "/main/ch1"),
            ),
        )
        deps.chapters().cacheContent(id, 0, server.oldText)
        deps.chapters().cacheContent(id, 1, "另一章保留正文")
    }

    private fun selectPreview(server: ChapterSourceHttpFixture) {
        openChapterSource()
        compose.onNodeWithTag("chapter-source-filter").performTextReplacement(server.targetName)
        click(server.targetName)
        click(server.bookName + " · 换源作者")
        click("2. 后章实际对应原第一章")
        waitText("目标章节：后章实际对应原第一章")
        compose.onNodeWithTag("chapter-source-confirm").assertIsEnabled()
    }

    private fun searchNewBody() {
        compose.onNodeWithTag("book-search-open").performClick()
        waitText("书内搜索")
        compose.onNodeWithTag("book-search-query").performTextReplacement("替代版独有关键词")
        compose.onNodeWithTag("book-search-query").performImeAction()
        waitText("找到 1 处")
        click("关闭")
    }

    private fun openChapterSource() {
        val title = hasText("原第一章", substring = true) and hasClickAction()
        compose.waitUntil(20_000) { compose.onAllNodes(title).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(title).performTouchInput { longClick() }
        click("本章换源")
        waitText("筛选已启用文字书源")
    }

    private fun click(text: String) {
        waitText(text)
        compose.onNode(hasText(text) and hasClickAction() and !hasSetTextAction()).performClick()
    }

    private fun waitText(text: String) = compose.waitUntil(25_000) {
        compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
    }

    private fun waitPosition(
        deps: ChapterSourceWorkflowDependencies,
        id: BookId,
        condition: (ReadingLocator) -> Boolean,
    ) {
        compose.waitUntil(20_000) { runBlocking { deps.positions().position(id)?.let(condition) == true } }
    }

    private fun waitBody(activity: ActivityScenario<MainActivity>, text: String) {
        compose.waitUntil(20_000) {
            var found = false
            activity.onActivity { found = findReader(it.window.decorView)?.text?.contains(text) == true }
            found
        }
    }

    private fun findReader(view: View): PaginatedTextView? {
        if (view is PaginatedTextView && view.isShown) return view
        if (view is ViewGroup) {
            for (index in 0 until view.childCount) {
                findReader(view.getChildAt(index))?.let { return it }
            }
        }
        return null
    }
}

private class ChapterSourceHttpFixture(pauseForbiddenResponse: Boolean = false) : AutoCloseable {
    private val socket = ServerSocket(0)
    val base = "http://127.0.0.1:" + socket.localPort
    val bookName = "本章换源回归-" + UUID.randomUUID()
    val targetName = "本章目标源-" + UUID.randomUUID()
    val oldText = "原来源旧正文，唯一旧锚点。此处是默认版本，取消预览后仍然保留这一段。"
    val newText = "替代版独有关键词。全新版本的正文，与旧锚点完全不同，需要确认可靠阅读位置。"
    val paths = CopyOnWriteArrayList<String>()
    private val forbiddenResponse = CountDownLatch(if (pauseForbiddenResponse) 1 else 0)
    private val worker = thread(name = "chapter-source-http", isDaemon = true) {
        while (!socket.isClosed) {
            try {
                socket.accept().use { connection ->
                    connection.soTimeout = 2_000
                    val reader = connection.getInputStream().bufferedReader()
                    val path = reader.readLine().orEmpty().split(' ').getOrNull(1).orEmpty().substringBefore('?')
                    while (!reader.readLine().isNullOrEmpty()) { /* consume HTTP headers */ }
                    paths += path
                    if (path == "/main/toc-forbidden") forbiddenResponse.await(25, TimeUnit.SECONDS)
                    val bytes = response(path).toByteArray(Charsets.UTF_8)
                    val status = if (path == "/main/toc-forbidden") "403 Forbidden" else "200 OK"
                    val header = "HTTP/1.1 $status\r\nContent-Type: text/html; charset=UTF-8\r\nContent-Length: " +
                        bytes.size + "\r\nConnection: close\r\n\r\n"
                    connection.getOutputStream().write(header.toByteArray(Charsets.US_ASCII))
                    connection.getOutputStream().write(bytes)
                }
            } catch (_: IOException) {
                if (socket.isClosed) break
            }
        }
    }

    fun sources(): String = JSONArray().apply {
        listOf("main" to "本章原来源", "alt" to targetName).forEach { (path, name) ->
            put(
                JSONObject().put("bookSourceUrl", base + "/" + path).put("bookSourceName", name)
                    .put("searchUrl", base + "/" + path + "/search?q={{key}}")
                    .put(
                        "ruleSearch",
                        JSONObject().put("bookList", "li").put("name", "a@text")
                            .put("author", ".author@text").put("bookUrl", "a@href"),
                    )
                    .put("ruleBookInfo", JSONObject().put("tocUrl", ".toc@href"))
                    .put(
                        "ruleToc",
                        JSONObject().put("chapterList", ".chapter").put("chapterName", "text")
                            .put("chapterUrl", "href"),
                    )
                    .put("ruleContent", JSONObject().put("content", "body@text")),
            )
        }
    }.toString()

    private fun response(path: String) = when (path) {
        "/main/book-forbidden" -> "<a class='toc' href='/main/toc-forbidden'>目录</a>"

        "/main/toc-forbidden" -> "<html><body>Access denied</body></html>"

        "/alt/search" -> "<li><a href='/alt/book'>" + bookName + "</a><span class='author'>换源作者</span></li>"

        "/alt/book" -> "<a class='toc' href='/alt/toc'>目录</a>"

        "/alt/toc" ->
            "<a class='chapter' href='/alt/ch0'>同序号但不是目标章</a>" +
                "<a class='chapter' href='/alt/ch1'>后章实际对应原第一章</a>"

        "/alt/ch0" -> "<html><body>此章不应被自动选择</body></html>"

        "/alt/ch1" -> "<html><body>" + newText + "</body></html>"

        "/main/ch0" -> "<html><body>" + oldText + "</body></html>"

        else -> "<html><body>未知请求</body></html>"
    }

    fun resumeForbiddenResponse() = forbiddenResponse.countDown()

    override fun close() {
        resumeForbiddenResponse()
        socket.close()
        worker.join(3_000)
    }
}
