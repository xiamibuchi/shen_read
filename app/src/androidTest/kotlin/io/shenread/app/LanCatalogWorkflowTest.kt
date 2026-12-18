@file:Suppress("MagicNumber")

package io.shenread.app

import androidx.test.platform.app.InstrumentationRegistry
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.components.SingletonComponent
import io.shenread.core.contracts.repository.BookRepository
import io.shenread.core.contracts.repository.BookSourceRepository
import io.shenread.core.contracts.repository.LanCatalogRepository
import io.shenread.core.contracts.repository.LanCatalogRequest
import io.shenread.core.contracts.repository.LanCatalogSelection
import io.shenread.core.contracts.repository.LanManagementRepository
import io.shenread.core.contracts.repository.LocalBookRepository
import io.shenread.core.model.book.BookId
import io.shenread.core.model.book.ReadingLocator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.Closeable
import java.net.ServerSocket
import java.util.UUID

@EntryPoint
@InstallIn(SingletonComponent::class)
interface LanCatalogDependencies {
    fun catalog(): LanCatalogRepository
    fun sources(): BookSourceRepository
    fun books(): BookRepository
    fun management(): LanManagementRepository
    fun positions(): LocalBookRepository
}

/** Actual phone source parser, localhost HTML fixture, production Room and repeated shelf restoration. */
@HiltAndroidTest
class LanCatalogWorkflowTest {
    @get:Rule val hilt = HiltAndroidRule(this)

    @Test fun onlineSearchLoadsDetailsAndAddsWithoutOverwritingAnExistingBooksProgress() = runBlocking {
        hilt.inject()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        initializeTestWorkManager(context)
        val deps = EntryPointAccessors.fromApplication(context, LanCatalogDependencies::class.java)
        val peer = "catalog-test-${UUID.randomUUID()}"
        CatalogFixture().use { fixture ->
            val id = BookId("${fixture.base}/book/1")
            try {
                assertTrue(deps.sources().import(fixture.source()).failures.isEmpty())
                val task = deps.catalog().start(peer, LanCatalogRequest("在线图书", setOf(fixture.base)))
                val completed = withTimeout(15_000) {
                    var value = deps.catalog().task(peer, task.id)
                    while (value.state == "running") {
                        delay(20)
                        value = deps.catalog().task(peer, task.id)
                    }
                    value
                }
                assertEquals("completed", completed.state)
                assertEquals(1, completed.results.size)
                assertEquals("在线搜索命中", completed.results.single().name)
                assertNull(deps.books().getBook(id))
                val selection = LanCatalogSelection(task.id, completed.results.single().id)
                val detail = deps.catalog().detail(peer, selection)
                assertEquals("在线详情图书", detail.name)
                assertEquals("详情作者", detail.author)
                assertEquals("来自手机同一个书源引擎的详情", detail.intro)
                val first = deps.catalog().add(peer, selection)
                assertEquals(id.value, first.bookId)
                assertFalse(first.existing)
                val added = requireNotNull(deps.books().getBook(id))
                assertEquals(fixture.base, added.origin)
                assertEquals("在线详情图书", added.name)
                val progress = ReadingLocator("network", 42, 3, resource = "chapter", chapterTitle = "手机最新章节")
                deps.positions().savePosition(id, progress)
                deps.books().upsert(requireNotNull(deps.books().getBook(id)).copy(name = "手机自定义书名"))
                val before = requireNotNull(deps.books().getBook(id))
                deps.management().removeBooks(listOf(id.value))
                val again = deps.catalog().add(peer, selection)
                assertTrue(again.existing)
                assertEquals(before, deps.books().getBook(id))
                assertEquals(progress, deps.positions().position(id))
                assertTrue(deps.management().books("手机自定义书名", 0, 0, 100).items.any { it.id == id.value })
                assertTrue(deps.catalog().add(peer, selection).existing)
                assertEquals(before, deps.books().getBook(id))
            } finally {
                deps.catalog().cancelAll(peer)
                deps.books().remove(id)
                deps.sources().delete(fixture.base)
            }
        }
    }
}

private class CatalogFixture : Closeable {
    private val socket = ServerSocket(0)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val base = "http://127.0.0.1:${socket.localPort}"

    fun source() = JSONObject().put("bookSourceUrl", base).put("bookSourceName", "LAN 在线搜书测试")
        .put("searchUrl", "$base/search?q={{key}}")
        .put(
            "ruleSearch",
            JSONObject().put("bookList", "li").put("name", "a@text")
                .put("bookUrl", "a@href").put("author", ".author@text"),
        )
        .put(
            "ruleBookInfo",
            JSONObject().put("name", "h1@text").put("author", ".author@text")
                .put("intro", "p@text"),
        ).toString()

    init {
        scope.launch {
            while (isActive) {
                val connection = runCatching { socket.accept() }.getOrNull() ?: break
                launch {
                    connection.use { client ->
                        val input = client.getInputStream().bufferedReader()
                        val path = input.readLine().orEmpty().substringAfter(' ').substringBefore(' ')
                        while (!input.readLine().isNullOrEmpty()) { /* consume headers */ }
                        val html = if (path.startsWith("/search")) {
                            "<li><a href='/book/1'>在线搜索命中</a><span class='author'>搜索作者</span></li>"
                        } else {
                            "<h1>在线详情图书</h1><span class='author'>详情作者</span><p>来自手机同一个书源引擎的详情</p>"
                        }
                        val bytes = html.toByteArray(Charsets.UTF_8)
                        client.getOutputStream().apply {
                            write(
                                (
                                    "HTTP/1.1 200 OK\r\nContent-Length: ${bytes.size}\r\n" +
                                        "Content-Type: text/html; charset=utf-8\r\nConnection: close\r\n\r\n"
                                    ).toByteArray(),
                            )
                            write(bytes)
                            flush()
                        }
                    }
                }
            }
        }
    }
    override fun close() {
        socket.close()
        scope.cancel()
    }
}
