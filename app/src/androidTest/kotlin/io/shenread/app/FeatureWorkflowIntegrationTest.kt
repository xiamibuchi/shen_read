@file:Suppress("MagicNumber")

package io.shenread.app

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
import io.shenread.core.contracts.repository.*
import io.shenread.core.data.repository.BookmarkRepository
import io.shenread.core.data.repository.HighlightRepository
import io.shenread.core.datastore.ReaderSettingsStore
import io.shenread.core.model.book.*
import io.shenread.core.ui.component.bookImages
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.net.ServerSocket

@EntryPoint
@InstallIn(SingletonComponent::class)
interface FeatureWorkflowDependencies {
    fun books(): BookRepository
    fun sources(): BookSourceRepository
    fun chapters(): ChapterRepository
    fun groups(): BookGroupRepository
    fun storage(): StorageRepository
    fun positions(): LocalBookRepository
    fun bookmarks(): BookmarkRepository
    fun highlights(): HighlightRepository
    fun readerSettings(): ReaderSettingsStore
    fun images(): BookImageRepository
}

/** UI gestures run against real navigation, Hilt, Room, DataStore and a local two-source server. */
@HiltAndroidTest
class FeatureWorkflowIntegrationTest {
    @get:Rule(order = 0)
    val hilt = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val compose = createEmptyComposeRule()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val dependencies get() = EntryPointAccessors.fromApplication(
        context,
        FeatureWorkflowDependencies::class.java,
    )

    @Before fun inject() {
        hilt.inject()
        initializeTestWorkManager(context)
        coil3.SingletonImageLoader.setUnsafe(
            coil3.ImageLoader.Builder(context).bookImages(dependencies.images()).build(),
        )
    }

    @Test
    fun aggregateChooseSourceGroupPersistAndClearOnlyChapterContents() = runBlocking {
        SearchFixtureServer().use { server ->
            val enabled = dependencies.sources().observeAll().first().filter { it.enabled }.map { it.url }
            val previousGroup = dependencies.groups().selectedGroup.first()
            val previousSettings = dependencies.readerSettings().settings.first()
            var createdGroup: Long? = null
            val id = BookId("${server.base}/a/book/1")
            try {
                enabled.forEach { dependencies.sources().setEnabled(it, false) }
                dependencies.sources().import(server.sources())
                dependencies.groups().selectGroup(0)
                ActivityScenario.launch(MainActivity::class.java).use { activity ->
                    click("搜索")
                    compose.onNode(hasSetTextAction()).performTextInput(BOOK_NAME)
                    compose.onNode(hasText("搜索") and hasClickAction()).performClick()
                    waitText("文本 · 共 2 个书源")
                    compose.onAllNodes(hasText(BOOK_NAME) and !hasSetTextAction()).assertCountEquals(1)
                    click("选择书源")
                    click("测试源 A · 加入书架")
                    compose.waitUntil(10_000) { runBlocking { dependencies.books().getBook(id) != null } }
                    assertEquals("${server.base}/a", dependencies.books().getBook(id)?.origin)
                    compose.onNodeWithContentDescription("返回").performClick()
                    waitText(BOOK_NAME)
                    click("管理分组")
                    click("新建分组")
                    compose.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextInput(GROUP_NAME)
                    click("保存")
                    waitText(GROUP_NAME)
                    createdGroup = dependencies.groups().observeGroups().first().single { it.name == GROUP_NAME }.id
                    click("完成")
                    click("选择")
                    click(BOOK_NAME)
                    click("分组")
                    click(GROUP_NAME)
                    compose.waitUntil(5_000) {
                        runBlocking { dependencies.books().getBook(id)?.groupId == createdGroup }
                    }
                    click("分组：全部 ▾")
                    click(GROUP_NAME)
                    waitText("分组：$GROUP_NAME ▾")
                    activity.recreate()
                    waitText("分组：$GROUP_NAME ▾")
                    waitText(BOOK_NAME)

                    dependencies.chapters().cacheChapters(id, listOf(BookChapter(id, 0, "第一章")))
                    dependencies.chapters().cacheContent(id, 0, "保留测试的正文内容")
                    dependencies.books().updateProgress(id, "第一章", 12345)
                    val locator = ReadingLocator("network-v1", 8, 0)
                    dependencies.positions().savePosition(id, locator)
                    dependencies.bookmarks().add(id, 0, "第一章", 8, "清理后保留", locator)
                    dependencies.highlights().add(
                        id,
                        0,
                        TextRange(CharOffset(1), CharOffset(3)),
                        note = "高亮仍在",
                        locator = locator,
                    )
                    click("更多")
                    click("设置")
                    waitText("阅读设置")
                    click("增加字号")
                    compose.waitUntil(5_000) {
                        runBlocking {
                            dependencies.readerSettings().settings.first().textSizeSp >
                                previousSettings.textSizeSp
                        }
                    }
                    val row = compose.onNodeWithText("$BOOK_NAME · 1 章", substring = true)
                    compose.waitUntil(10_000) {
                        compose.onAllNodesWithText(
                            "$BOOK_NAME · 1 章",
                            substring = true,
                        ).fetchSemanticsNodes().isNotEmpty()
                    }
                    row.performScrollTo().performClick()
                    waitText("确认清理缓存")
                    click("确认清理")
                    compose.waitUntil(10_000) {
                        runBlocking { dependencies.storage().snapshot().books.none { it.id == id } }
                    }
                    assertEquals(1, dependencies.chapters().observeChapters(id).first().size)
                    assertEquals("第一章", dependencies.books().getBook(id)?.lastReadChapterTitle)
                    assertEquals(locator, dependencies.positions().position(id))
                    assertEquals("清理后保留", dependencies.bookmarks().observeByBook(id).first().single().note)
                    assertEquals("高亮仍在", dependencies.highlights().getByBook(id).single().note)
                }
            } finally {
                dependencies.books().remove(id)
                createdGroup?.let { dependencies.groups().delete(it) }
                dependencies.groups().selectGroup(previousGroup)
                dependencies.readerSettings().update(previousSettings)
                listOf("a", "b").forEach { dependencies.sources().delete("${server.base}/$it") }
                enabled.forEach { dependencies.sources().setEnabled(it, true) }
            }
        }
    }

    @Test
    fun pasteBookUrlParsesDetailsAndAddsTheSelectedSource() = runBlocking {
        SearchFixtureServer().use { server ->
            val enabled = dependencies.sources().observeAll().first().filter { it.enabled }.map { it.url }
            val id = BookId("${server.base}/a/book/2")
            try {
                enabled.forEach { dependencies.sources().setEnabled(it, false) }
                dependencies.sources().import(server.sources())
                ActivityScenario.launch(MainActivity::class.java).use {
                    click("搜索")
                    compose.onNode(hasSetTextAction()).performTextInput(id.value)
                    click("识别网址")
                    waitText(URL_BOOK_NAME)
                    click("选择书源")
                    click("测试源 A · 加入书架")
                    compose.waitUntil(10_000) { runBlocking { dependencies.books().getBook(id) != null } }
                    val added = dependencies.books().getBook(id)!!
                    assertEquals(URL_BOOK_NAME, added.name)
                    assertEquals("网址作者", added.author)
                    assertEquals("网址详情完整简介", added.intro)
                    assertEquals("${server.base}/a", added.origin)
                }
            } finally {
                dependencies.books().remove(id)
                listOf("a", "b").forEach { dependencies.sources().delete("${server.base}/$it") }
                enabled.forEach { dependencies.sources().setEnabled(it, true) }
            }
        }
    }

    @Test
    fun allCacheCategoriesPreserveImportedTxtAndTheSettingsBackupPickerCanFindIt() = runBlocking {
        val input = java.io.File(context.cacheDir, "存储保护回归.txt").apply {
            writeText("第一章 开始\n本地原件和索引必须保留。这是唯一内容。")
        }
        val previousGroup = dependencies.groups().selectedGroup.first()
        val preview = dependencies.positions().prepare(android.net.Uri.fromFile(input).toString())
        val imported = dependencies.positions().commit(preview.token, null)
        try {
            val content = dependencies.chapters().getContent(imported.bookId, 0)!!
            dependencies.bookmarks().add(imported.bookId, 0, "第一章", 1, "本地书签")
            io.shenread.core.model.settings.StorageKind.entries.forEach { dependencies.storage().clear(it) }
            assertFalse(input.exists())
            assertEquals(content.text, dependencies.chapters().getContent(imported.bookId, 0)?.text)
            assertTrue(dependencies.storage().snapshot().localAssetBytes > 0)
            assertEquals("本地书签", dependencies.bookmarks().observeByBook(imported.bookId).first().single().note)
            dependencies.groups().selectGroup(0)
            ActivityScenario.launch(MainActivity::class.java).use {
                click("更多")
                click("设置")
                val backup = compose.onNodeWithText("备份本地 TXT（正文与标注）")
                waitText("备份本地 TXT（正文与标注）")
                backup.performScrollTo().performClick()
                waitText("选择要备份的本地书")
                waitText(imported.name)
                click("取消")
            }
        } finally {
            dependencies.books().remove(imported.bookId)
            dependencies.groups().selectGroup(previousGroup)
            input.delete()
        }
    }

    private fun waitText(text: String) {
        try {
            compose.waitUntil(15_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
        } catch (error: ComposeTimeoutException) {
            compose.onRoot(useUnmergedTree = true).printToLog("FeatureWorkflow")
            throw AssertionError("Expected UI text: $text", error)
        }
    }

    private fun click(text: String) {
        waitText(text)
        compose.onNodeWithText(text).performClick()
    }

    companion object {
        private const val BOOK_NAME = "搜索聚合回归书"
        private const val URL_BOOK_NAME = "网址识别回归书"
        private const val GROUP_NAME = "回归分组"
    }
}

private class SearchFixtureServer : java.io.Closeable {
    private val socket = ServerSocket(0)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val base = "http://127.0.0.1:${socket.localPort}"

    fun sources(): String = JSONArray().apply {
        listOf("a" to "A", "b" to "B").forEach { (path, name) ->
            put(
                JSONObject().put("bookSourceUrl", "$base/$path").put("bookSourceName", "测试源 $name")
                    .put("searchUrl", "$base/$path/search?q={{key}}")
                    .put("bookUrlPattern", Regex.escape(base) + "/$path/book/.*")
                    .put(
                        "ruleSearch",
                        JSONObject().put("bookList", "li").put("name", "a@text")
                            .put("author", ".author@text").put("bookUrl", "a@href"),
                    )
                    .put(
                        "ruleBookInfo",
                        JSONObject().put("name", "h1@text").put("author", ".author@text")
                            .put("intro", "p@text").put("tocUrl", ".toc@href"),
                    ),
            )
        }
    }.toString()

    init {
        scope.launch {
            while (isActive) {
                val connection = runCatching { socket.accept() }.getOrNull() ?: break
                launch {
                    connection.use {
                        val input = it.getInputStream().bufferedReader()
                        val path = input.readLine().orEmpty().substringAfter(' ').substringBefore(' ')
                        while (!input.readLine().isNullOrEmpty()) { /* consume HTTP headers */ }
                        val source = if (path.startsWith("/b/")) "b" else "a"
                        val html = if (path.contains("/search")) {
                            val row = "<li><a href='/$source/book/1'>搜索聚合回归书</a><span class='author'>回归作者</span></li>"
                            row + row
                        } else {
                            "<h1>网址识别回归书</h1><span class='author'>网址作者</span>" +
                                "<p>网址详情完整简介</p><a class='toc' href='/toc'>目录</a>"
                        }
                        val body = html.toByteArray()
                        it.getOutputStream().apply {
                            write(
                                (
                                    "HTTP/1.1 200 OK\r\nContent-Length: ${body.size}\r\n" +
                                        "Content-Type: text/html; charset=utf-8\r\nConnection: close\r\n\r\n"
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
        socket.close()
        scope.cancel()
    }
}
