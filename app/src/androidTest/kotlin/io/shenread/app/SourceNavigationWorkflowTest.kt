package io.shenread.app

import android.app.Activity
import android.os.Bundle
import android.webkit.WebView
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import io.shenread.core.contracts.repository.BookRepository
import io.shenread.core.contracts.repository.BookSourceRepository
import io.shenread.core.data.source.SourceNavigationCommand
import io.shenread.core.data.source.SourceWebPageSession
import io.shenread.core.model.book.BookId
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.net.ServerSocket
import javax.inject.Inject
import kotlin.concurrent.thread

class SourceExternalTargetActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val grants = intent.flags and (
            android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or
                android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            )
        setContentView(
            android.widget.TextView(this).apply {
                text = "外部应用接收|${intent.data?.scheme}|${intent.hasExtra("secret")}|$grants"
            },
        )
    }
}

@HiltAndroidTest
class SourceNavigationWorkflowTest {
    @Inject lateinit var sessions: io.shenread.core.data.repository.SourceSessionRepository

    @Inject lateinit var navigation: io.shenread.core.data.source.SourceNavigationRequests

    @Test fun purchaseActionRequiresConfirmationAndCancelDoesNotExecuteSourceScript(): Unit = runBlocking {
        hilt.inject()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        initializeTestWorkManager(context)
        BookServer().use { server ->
            val source = server.url
            val id = BookId("$source/book")
            sources.import(
                """{"bookSourceUrl":"$source","bookSourceName":"购买流程验收",
              "ruleBookInfo":{"name":"h1@text","author":"#author@text"},
              "ruleToc":{"chapterList":"a","chapterName":"text","chapterUrl":"href"},
              "ruleContent":{"payAction":"source.put('purchase-fixture','confirmed');true"}}""",
            )
            try {
                ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                    scenario.onActivity {
                        navigation.addBook("$source/book", source)
                    }
                    compose.waitUntil(20_000) { compose.onAllNodesWithText("桥接测试书").fetchSemanticsNodes().isNotEmpty() }
                    compose.onNodeWithText("加入书架").performClick()
                    compose.waitUntil(20_000) { compose.onAllNodesWithText("书籍详情").fetchSemanticsNodes().isNotEmpty() }
                    books.updateProgress(id, "第一章", System.currentTimeMillis())
                    compose.onNodeWithContentDescription("更多操作").performClick()
                    compose.onNodeWithText("章节购买").performClick()
                    compose.onNodeWithText("取消").performClick()
                    assertNull(sessions.variables(source)["data:purchase-fixture"])
                    compose.onNodeWithContentDescription("更多操作").performClick()
                    compose.onNodeWithText("章节购买").performClick()
                    compose.onNodeWithText("继续").performClick()
                    compose.waitUntil(20_000) { sessions.variables(source)["data:purchase-fixture"] == "confirmed" }
                    assertEquals("confirmed", sessions.variables(source)["data:purchase-fixture"])
                }
            } finally {
                books.remove(id)
                sources.delete(source)
            }
        }
    }

    @get:Rule(order = 0)
    val hilt = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val compose = createEmptyComposeRule()

    @Inject lateinit var sources: BookSourceRepository

    @Inject lateinit var books: BookRepository

    @Test fun webpageAddBookPreviewsThenSavesAndNavigatesToBookInfo(): Unit = runBlocking {
        hilt.inject()
        initializeTestWorkManager(InstrumentationRegistry.getInstrumentation().targetContext)
        BookServer().use { server ->
            val source = server.url
            val bookId = BookId("$source/book")
            sources.import(
                """{"bookSourceUrl":"$source","bookSourceName":"桥接书源验收",
                "ruleBookInfo":{"name":"h1@text","author":"#author@text"},
                "ruleToc":{"chapterList":"a","chapterName":"text","chapterUrl":"href"}}
            """,
            )
            var view: WebView? = null
            var network: SourceWebPageSession? = null
            try {
                ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                    scenario.onActivity { activity ->
                        val web = WebView(activity).apply { settings.javaScriptEnabled = true }
                        view = web
                        val session = activity.sourceWebPages.attach(web, "$source/page", source)
                        network = session
                        web.loadDataWithBaseURL(
                            "$source/page",
                            session.html("<html><script>java.addBook('book');</script></html>"),
                            "text/html",
                            "utf-8",
                            null,
                        )
                    }
                    compose.waitUntil(20_000) { compose.onAllNodesWithText("加入图书").fetchSemanticsNodes().isNotEmpty() }
                    compose.waitUntil(20_000) { compose.onAllNodesWithText("桥接测试书").fetchSemanticsNodes().isNotEmpty() }
                    screenshot("source-add-book-dialog.png")
                    assertNull(books.getBook(bookId))
                    compose.onNodeWithText("加入书架").performClick()
                    compose.waitUntil(20_000) { runBlocking { books.getBook(bookId) != null } }
                    compose.waitUntil(20_000) { compose.onAllNodesWithText("加入图书").fetchSemanticsNodes().isEmpty() }
                    compose.waitUntil(20_000) { compose.onAllNodesWithText("书籍详情").fetchSemanticsNodes().isNotEmpty() }
                    assertEquals(source, books.getBook(bookId)?.origin)
                    assertTrue(books.observeShelfMembership(bookId).first())
                    scenario.onActivity {
                        network?.close()
                        view?.destroy()
                    }
                }
            } finally {
                books.remove(bookId)
                sources.delete(source)
            }
        }
    }

    @Test fun externalIntentIsSanitizedThenOpenedOnlyAfterNativeConfirmation() {
        hilt.inject()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        initializeTestWorkManager(instrumentation.targetContext)
        val testPackage = instrumentation.context.packageName
        val raw = "intent://target/#Intent;scheme=shenread-test-external;package=$testPackage;" +
            "component=bad/private;launchFlags=0x3;S.secret=hidden;end"
        val command = SourceNavigationCommand.External(raw, null, "https://external.test")
        val clean = sourceExternalIntent(command)
        assertNull(clean.component)
        assertNull(clean.selector)
        assertNull(clean.extras)
        assertEquals(0, clean.flags)
        val monitor = instrumentation.addMonitor(SourceExternalTargetActivity::class.java.name, null, false)
        var web: WebView? = null
        var network: SourceWebPageSession? = null
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    val page = WebView(activity).apply { settings.javaScriptEnabled = true }
                    web = page
                    val session = activity.sourceWebPages.attach(
                        page,
                        "https://external.test/page",
                        "https://external.test",
                    )
                    network = session
                    val html = "<html><script>java.openUrl(${org.json.JSONObject.quote(raw)});</script></html>"
                    page.loadDataWithBaseURL(
                        "https://external.test/page",
                        session.html(html),
                        "text/html",
                        "utf-8",
                        null,
                    )
                }
                compose.waitUntil(10_000) { compose.onAllNodesWithText("打开外部应用").fetchSemanticsNodes().isNotEmpty() }
                screenshot("source-external-dialog.png")
                assertEquals(0, monitor.hits)
                compose.onNodeWithText("打开").performClick()
                val deadline = System.currentTimeMillis() + 10_000
                var received = false
                while (!received && System.currentTimeMillis() < deadline) {
                    val root = instrumentation.uiAutomation.rootInActiveWindow
                    received = root?.packageName?.toString() == testPackage && hasReceipt(root)
                    if (!received) Thread.sleep(50)
                }
                assertTrue("External app did not receive the sanitized URI", received)
                instrumentation.uiAutomation.executeShellCommand("input keyevent 4").close()
                scenario.onActivity {
                    network?.close()
                    web?.destroy()
                }
            }
        } finally {
            instrumentation.removeMonitor(monitor)
        }
    }

    private fun hasReceipt(node: android.view.accessibility.AccessibilityNodeInfo?): Boolean = node != null &&
        (
            node.text?.toString() == "外部应用接收|shenread-test-external|false|0" ||
                (0 until node.childCount).any { hasReceipt(node.getChild(it)) }
            )

    @Test fun privateFileAndContentTargetsCannotBeLaunchedFromIntentUris() {
        val targets =
            listOf("file:///data/private", "content://private/secret", "intent://private/#Intent;scheme=file;end")
        targets.forEach { url ->
            assertThrows(IllegalArgumentException::class.java) {
                sourceExternalIntent(SourceNavigationCommand.External(url, null, null))
            }
        }
    }

    @Test fun legacyAddLinkUsesThePreviewAtStartupAndOnNewIntent(): Unit = runBlocking {
        hilt.inject()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        initializeTestWorkManager(context)
        BookServer().use { server ->
            val source = server.url
            sources.import(
                """{"bookSourceUrl":"$source","bookSourceName":"链接加书验收",
                "ruleBookInfo":{"name":"h1@text","author":"#author@text"}}
            """,
            )
            val link = android.net.Uri.parse("legado://import/addToBookshelf").buildUpon()
                .appendQueryParameter("src", "$source/book").appendQueryParameter("origin", source).build()
            fun intent() = android.content.Intent(android.content.Intent.ACTION_VIEW, link)
                .setClass(context, MainActivity::class.java).addFlags(android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP)
            try {
                ActivityScenario.launch<MainActivity>(intent()).use { scenario ->
                    compose.waitUntil(20_000) { compose.onAllNodesWithText("桥接测试书").fetchSemanticsNodes().isNotEmpty() }
                    compose.onNodeWithText("取消").performClick()
                    compose.waitUntil(10_000) { compose.onAllNodesWithText("加入图书").fetchSemanticsNodes().isEmpty() }
                    scenario.onActivity { it.startActivity(intent()) }
                    compose.waitUntil(20_000) { compose.onAllNodesWithText("桥接测试书").fetchSemanticsNodes().isNotEmpty() }
                    compose.onNodeWithText("取消").performClick()
                    assertNull(books.getBook(BookId("$source/book")))
                }
            } finally {
                sources.delete(source)
            }
        }
    }

    private fun screenshot(name: String) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val image = requireNotNull(instrumentation.uiAutomation.takeScreenshot())
        try {
            java.io.File(instrumentation.targetContext.getExternalFilesDir(null), name).outputStream().use {
                image.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
            }
        } finally {
            image.recycle()
        }
    }

    private class BookServer : AutoCloseable {
        private val server = ServerSocket(0)
        val url = "http://127.0.0.1:${server.localPort}/test-${java.util.UUID.randomUUID()}"
        private val worker = thread(isDaemon = true) {
            while (!server.isClosed) {
                val socket = runCatching { server.accept() }.getOrNull() ?: break
                socket.use {
                    it.soTimeout = 5000
                    val input = it.getInputStream().bufferedReader()
                    while (!input.readLine().isNullOrEmpty()) { /* Consume HTTP headers. */ }
                    val html = "<html><h1>桥接测试书</h1><p id='author'>作者</p>" +
                        "<a href='/chapter'>第一章</a></html>"
                    val bytes = html.toByteArray()
                    val headers = "HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=UTF-8\r\n" +
                        "Content-Length: ${bytes.size}\r\nConnection: close\r\n\r\n"
                    it.getOutputStream().write(headers.toByteArray() + bytes)
                }
            }
        }
        override fun close() {
            server.close()
            worker.join(5000)
        }
    }
}
