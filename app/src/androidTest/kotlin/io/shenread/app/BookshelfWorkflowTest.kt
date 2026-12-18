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
import io.shenread.core.contracts.repository.BookGroupRepository
import io.shenread.core.contracts.repository.BookRepository
import io.shenread.core.contracts.repository.ChapterRepository
import io.shenread.core.data.repository.BookshelfManagementRepository
import io.shenread.core.datastore.BookshelfSettingsStore
import io.shenread.core.model.book.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

@EntryPoint
@InstallIn(SingletonComponent::class)
interface BookshelfWorkflowDependencies {
    fun books(): BookRepository
    fun chapters(): ChapterRepository
    fun groups(): BookGroupRepository
    fun shelfManagement(): BookshelfManagementRepository
    fun shelfSettings(): BookshelfSettingsStore
}

@HiltAndroidTest
class BookshelfWorkflowTest {
    @get:Rule(order = 0)
    val hilt = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val compose = createEmptyComposeRule()

    @Test fun historyRemovalDefaultsToKeepingTheBookAndCachedChapters() = runBlocking {
        hilt.inject()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        initializeTestWorkManager(context)
        val deps = EntryPointAccessors.fromApplication(context, BookshelfWorkflowDependencies::class.java)
        val id = BookId("shelf-history-removal")
        val title = "历史删除验收"
        val chapter = BookChapter(id, 0, "保留进度")
        try {
            deps.books().upsert(Book(id, title, "验收作者", "missing-source", null, null, 0, 1, null, null, 0))
            deps.chapters().cacheChapters(id, listOf(chapter))
            deps.chapters().cacheContent(id, 0, "保留正文")
            deps.books().updateProgress(id, chapter.title, System.currentTimeMillis())
            ActivityScenario.launch(MainActivity::class.java).use {
                click("阅读历史")
                val historyList = hasAnyAncestor(hasTestTag("shelf-history-list"))
                val card = compose.onNode(hasTestTag("shelf-book:${id.value}") and historyList)
                card.performScrollTo().performTouchInput { longClick() }
                waitText("已选 1 本")
                click("删除")
                val clear = compose.onNodeWithText("同时清理网络书籍的本地目录和正文缓存")
                clear.assertIsOff()
                capture("bookshelf-history-remove.png")
                click("删除记录")
                awaitRemovedHistory(deps, id)
                assertEquals(chapter.title, deps.books().getBook(id)?.lastReadChapterTitle)
                assertEquals(1, deps.chapters().observeChapters(id).first().size)
                assertEquals("保留正文", deps.chapters().getContent(id, 0)?.text)

                deps.books().updateProgress(id, chapter.title, System.currentTimeMillis())
                val manage = hasContentDescription("管理$title") and historyList
                compose.waitUntil(10_000) { compose.onAllNodes(manage).fetchSemanticsNodes().isNotEmpty() }
                compose.onNode(manage).performClick()
                compose.onNodeWithText("删除阅读记录").performScrollTo().performClick()
                clear.assertIsOff().performClick().assertIsOn()
                click("删除记录")
                awaitRemovedHistory(deps, id)
                assertEquals(chapter.title, deps.books().getBook(id)?.lastReadChapterTitle)
                assertTrue(deps.chapters().observeChapters(id).first().isEmpty())
            }
        } finally {
            deps.shelfManagement().deleteBooks(listOf(id))
        }
    }

    private fun awaitRemovedHistory(deps: BookshelfWorkflowDependencies, id: BookId) {
        compose.waitUntil(10_000) { runBlocking { deps.books().observeReadingRecords().first().none { it.id == id } } }
        compose.waitUntil(10_000) { compose.onAllNodesWithText("删除记录").fetchSemanticsNodes().isEmpty() }
    }

    @Test fun searchSortListFlagsAndArchiveRestoreThroughRealUi() = runBlocking {
        hilt.inject()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        initializeTestWorkManager(context)
        val deps = EntryPointAccessors.fromApplication(context, BookshelfWorkflowDependencies::class.java)
        val settings = deps.shelfSettings()
        val previousGroup = deps.groups().selectedGroup.first()
        val previousSort = settings.sort.first()
        val previousList = settings.listMode.first()
        val first = BookId("shelf-workflow-a")
        val second = BookId("shelf-workflow-b")
        try {
            deps.groups().selectGroup(0)
            settings.setListMode(false)
            settings.setSort(BookshelfSort.RECENT_READ)
            for ((id, name) in listOf(first to "书架验收甲", second to "书架验收乙")) {
                deps.books().upsert(Book(id, name, "验收作者", "missing-source", null, null, 0, 3, null, null, 0))
                deps.chapters().cacheChapters(id, (0..2).map { BookChapter(id, it, "第${it + 1}章") })
            }
            deps.books().updateProgress(first, "第2章", 123L)
            ActivityScenario.launch(MainActivity::class.java).use { activity ->
                waitText("书架验收甲")
                waitText("第 2 / 3 章")
                compose.onNodeWithContentDescription("搜索书架").performClick()
                compose.onNodeWithTag("shelf-search").performTextInput("书架验收甲")
                compose.waitUntil { compose.onAllNodesWithText("书架验收乙").fetchSemanticsNodes().isEmpty() }
                compose.onNodeWithTag("shelf-search").performTextClearance()
                compose.onNodeWithContentDescription("收起搜索").performClick()
                waitText("书架验收乙")
                openShelfSettings()
                compose.onNodeWithText("列表").performScrollTo().performClick()
                compose.onNodeWithText("紧凑").performScrollTo().performClick()
                androidx.test.espresso.Espresso.pressBack()
                waitText("待读 1 章")
                activity.recreate()
                waitText("书架验收甲")
                openShelfSettings()
                compose.onNodeWithText("紧凑").performScrollTo().assertIsSelected()
                compose.onNodeWithText("书名").assertDoesNotExist()
                androidx.test.espresso.Espresso.pressBack()
                shelfDescription("管理书架验收甲").performClick()
                click("置顶")
                compose.waitUntil {
                    runBlocking { deps.books().observeBookshelf().first().first { it.id == first }.pinned }
                }
                shelfDescription("管理书架验收甲").performClick()
                click("标记已读")
                shelfDescription("管理书架验收甲").performClick()
                compose.onNodeWithText("移出书架").performScrollTo().performClick()
                waitText("移出 1 本书？")
                click("移出书架")
                compose.waitUntil {
                    compose.onAllNodes(
                        hasText("书架验收甲") and hasAnyAncestor(hasTestTag("shelf-books")),
                    ).fetchSemanticsNodes().isEmpty()
                }
                selectShelfFilter("已移出")
                waitText("书架验收甲")
                shelfDescription("管理书架验收甲").performClick()
                click("加入书架")
                selectShelfFilter("全部状态")
                waitText("书架验收甲")
                assertEquals(123L, deps.books().getBook(first)?.lastReadAt)
                shelfDescription("管理书架验收甲").performClick()
                click("检查更新")
                waitText("更新失败", substring = true)
            }
        } finally {
            deps.books().remove(first)
            deps.books().remove(second)
            deps.groups().selectGroup(previousGroup)
            settings.setSort(previousSort)
            settings.setListMode(previousList)
        }
    }

    @Test fun directReadBookMenuAndStableSelectionWithScopedBatchDelete() = runBlocking {
        hilt.inject()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        initializeTestWorkManager(context)
        val deps = EntryPointAccessors.fromApplication(context, BookshelfWorkflowDependencies::class.java)
        val previousGroup = deps.groups().selectedGroup.first()
        val previousList = deps.shelfSettings().listMode.first()
        val ids =
            listOf(BookId("shelf-interaction-a"), BookId("shelf-interaction-b"), BookId("shelf-interaction-hidden"))
        try {
            deps.groups().selectGroup(0)
            deps.shelfSettings().setListMode(false)
            ids.zip(listOf("书架批量交互验收甲", "书架批量交互验收乙", "保留书籍")).forEach { (id, name) ->
                deps.books().upsert(Book(id, name, "交互作者", "missing-source", null, null, 0, 1, null, null, 0))
                deps.chapters().cacheChapters(id, listOf(BookChapter(id, 0, "交互章节")))
                deps.chapters().cacheContent(id, 0, "用于验证书架点击直接阅读，以及阅读页菜单入口的正文。".repeat(20))
            }
            ActivityScenario.launch(MainActivity::class.java).use { activity ->
                waitText("书架批量交互验收甲")
                shelfNode("shelf-book:shelf-interaction-a").performClick()
                showReaderChrome()
                compose.onAllNodesWithText("书籍详情").assertCountEquals(0)
                click("更多")
                click("书籍信息")
                waitText("书籍详情")
                InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
                showReaderChrome()
                compose.onNodeWithContentDescription("返回书架").performClick()
                waitText("书架批量交互验收甲")
                shelfDescription("管理书架批量交互验收甲").performClick()
                capture("bookshelf-menu.png")
                click("换源")
                waitText("当前书源：missing-source")
                compose.onAllNodesWithText("书籍详情").assertCountEquals(0)
                activity.onActivity { it.onBackPressedDispatcher.onBackPressed() }
                waitText("书架批量交互验收甲")
                compose.onNodeWithContentDescription("搜索书架").performClick()
                compose.onNodeWithTag("shelf-search").performTextInput("书架批量交互验收")
                compose.waitUntil { compose.onAllNodesWithText("保留书籍").fetchSemanticsNodes().isEmpty() }
                val card = shelfNode("shelf-book:shelf-interaction-a")
                val before = card.fetchSemanticsNode().boundsInRoot
                capture("bookshelf-normal.png")
                card.performTouchInput { longClick(center) }
                waitText("已选 1 本")
                shelfDescription("选择书架批量交互验收甲", true).assertIsOn()
                val after = card.fetchSemanticsNode().boundsInRoot
                capture("bookshelf-selection.png")
                assertEquals(before.width, after.width, 0.5f)
                assertEquals(before.height, after.height, 0.5f)
                shelfDescription("管理书架批量交互验收甲").assertDoesNotExist()
                activity.recreate()
                waitText("已选 1 本")
                shelfNode("shelf-book:shelf-interaction-b").performClick()
                waitText("已选 2 本")
                click("全选")
                waitText("已选 0 本")
                compose.onNodeWithText("删除").assertIsNotEnabled()
                click("全选")
                click("删除")
                waitText("删除 2 本书？")
                compose.onNode(hasText("取消") and hasAnyAncestor(isDialog())).performClick()
                assertNotNull(deps.books().getBook(ids[0]))
                click("删除")
                click("永久删除")
                compose.waitUntil(10_000) { runBlocking { deps.books().getBook(ids[0]) == null } }
                assertNull(deps.books().getBook(ids[1]))
                assertNotNull(deps.books().getBook(ids[2]))
                assertTrue(deps.chapters().observeChapters(ids[0]).first().isEmpty())
            }
        } finally {
            deps.shelfManagement().deleteBooks(ids)
            deps.groups().selectGroup(previousGroup)
            deps.shelfSettings().setListMode(previousList)
        }
    }

    private fun shelfNode(tag: String) = compose.onNode(hasTestTag(tag) and hasAnyAncestor(hasTestTag("shelf-books")))
    private fun shelfDescription(text: String, unmerged: Boolean = false) = compose.onNode(
        hasContentDescription(text) and hasAnyAncestor(hasTestTag("shelf-books")),
        useUnmergedTree = unmerged,
    )

    private fun capture(name: String) {
        compose.waitForIdle()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val bitmap = instrumentation.uiAutomation.takeScreenshot()
        java.io.File(instrumentation.targetContext.getExternalFilesDir(null), name).outputStream().use {
            bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
        }
        bitmap.recycle()
    }

    private fun showReaderChrome() {
        compose.waitUntil(20_000) { compose.onAllNodesWithTag("book-reader-text").fetchSemanticsNodes().isNotEmpty() }
        if (compose.onAllNodesWithTag("reader-menu").fetchSemanticsNodes().isEmpty()) {
            compose.onNodeWithTag("book-reader-text").performTouchInput { click(center) }
        }
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("reader-menu").fetchSemanticsNodes().isNotEmpty() }
    }

    private fun selectShelfFilter(label: String) {
        compose.onNodeWithContentDescription("筛选").performClick()
        compose.onNodeWithText(label).performScrollTo().performClick()
        compose.onNodeWithContentDescription("关闭筛选").performClick()
    }

    private fun openShelfSettings() {
        compose.onNodeWithContentDescription("更多操作").performClick()
        compose.onNodeWithText("书架设置").performScrollTo().performClick()
    }

    private fun click(text: String) {
        waitText(text)
        compose.onNodeWithText(text).performClick()
    }
    private fun waitText(text: String, substring: Boolean = false) {
        compose.waitUntil(10_000) { compose.onAllNodesWithText(text, substring).fetchSemanticsNodes().isNotEmpty() }
    }
}
