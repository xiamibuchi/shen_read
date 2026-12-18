package io.shenread.app

import android.graphics.Bitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import io.shenread.core.model.book.Book
import io.shenread.core.model.book.BookId
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import java.io.File

@HiltAndroidTest
class BookshelfFolderWorkflowTest {
    @get:Rule(order = 0)
    val hilt = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val compose = createEmptyComposeRule()

    @Test fun dragMergeOpenSelectPinAndDeleteFolder() = runBlocking {
        hilt.inject()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        initializeTestWorkManager(context)
        val deps = EntryPointAccessors.fromApplication(context, BookshelfWorkflowDependencies::class.java)
        val previousGroup = deps.groups().selectedGroup.first()
        val previousList = deps.shelfSettings().listMode.first()
        val previousPins = deps.shelfSettings().pinnedGroups.first()
        val duplicateName = "重名验收-${System.nanoTime()}"
        val duplicateGroup = deps.groups().create(duplicateName)
        val ids = listOf("a", "b", "c").map { BookId("folder-workflow-$it") }
        try {
            deps.groups().selectGroup(0)
            deps.shelfSettings().setListMode(false)
            ids.forEachIndexed { index, id ->
                deps.books().upsert(Book(id, "分组验收$index", "作者", "missing-source", null, null, 0, 1, null, null, 0))
            }
            ActivityScenario.launch(MainActivity::class.java).use {
                compose.waitUntil(10_000) {
                    compose.onAllNodesWithContentDescription("搜索书架").fetchSemanticsNodes().isNotEmpty()
                }
                compose.onNodeWithContentDescription("搜索书架").performClick()
                compose.onNodeWithTag("shelf-search").performTextInput("分组验收")
                compose.onNodeWithTag("shelf-search").performImeAction()
                compose.waitUntil(10_000) {
                    compose.onAllNodesWithTag("shelf-folder:$duplicateGroup").fetchSemanticsNodes().isEmpty()
                }
                awaitTag("shelf-book:${ids[0].value}")
                drag("shelf-book:${ids[0].value}", "shelf-book:${ids[1].value}")
                compose.waitUntil(10_000) { runBlocking { deps.books().getBook(ids[0])!!.groupId > 0 } }
                val group = deps.books().getBook(ids[0])!!.groupId
                assertEquals(group, deps.books().getBook(ids[1])!!.groupId)
                awaitTag("shelf-folder:$group")
                drag("shelf-book:${ids[2].value}", "shelf-folder:$group")
                compose.waitUntil(10_000) { runBlocking { deps.books().getBook(ids[2])!!.groupId == group } }
                compose.onNodeWithTag("shelf-folder:$group").performClick()
                awaitTag("shelf-book:${ids[0].value}")
                compose.waitUntil(10_000) {
                    compose.onAllNodes(hasText("3 本") and hasAnyAncestor(isDialog())).fetchSemanticsNodes().isNotEmpty()
                }
                ids.forEach { id ->
                    compose.onNode(hasTestTag("shelf-books") and hasAnyAncestor(isDialog()))
                        .performScrollToNode(hasTestTag("shelf-book:${id.value}"))
                    compose.onNode(
                        hasTestTag("shelf-book:${id.value}") and hasAnyAncestor(isDialog()),
                    ).assertIsDisplayed()
                }
                val originalName = deps.groups().observeGroups().first().first { it.id == group }.name
                compose.onNodeWithTag("folder-name").performClick()
                compose.onNodeWithTag("folder-name-editor").performTextReplacement(duplicateName)
                compose.onNodeWithTag("folder-name-editor").performImeAction()
                compose.waitForIdle()
                assertEquals(originalName, deps.groups().observeGroups().first().first { it.id == group }.name)
                compose.onNodeWithTag("folder-name-editor").assertExists()
                screenshot("folder-duplicate-name.png")
                compose.onNodeWithTag("folder-name-editor").performClick()
                compose.onNodeWithTag("folder-name-editor").performTextReplacement("分组验收已改名")
                compose.onNodeWithTag("folder-name-editor").performImeAction()
                compose.waitUntil(10_000) {
                    runBlocking { deps.groups().observeGroups().first().first { it.id == group }.name == "分组验收已改名" }
                }
                compose.onNodeWithTag("folder-name").assertTextEquals("分组验收已改名")
                screenshot("folder-grid.png")
                compose.onNodeWithText("关闭").assertDoesNotExist()
                compose.onNodeWithText("管理分组").assertDoesNotExist()
                compose.onNodeWithTag("folder-dismiss-area").performTouchInput {
                    click(androidx.compose.ui.geometry.Offset(4f, 4f))
                }
                compose.onNodeWithTag("shelf-folder:$group").performTouchInput { longClick() }
                compose.onNodeWithContentDescription("选择分组分组验收已改名", useUnmergedTree = true).assertIsOn()
                compose.onNodeWithText("分组").assertDoesNotExist()
                compose.onNodeWithText("下载").assertIsEnabled()
                compose.onNodeWithText("更多").performClick()
                compose.onNodeWithText("置顶").performClick()
                compose.waitUntil(10_000) {
                    runBlocking { group.toString() in deps.shelfSettings().pinnedGroups.first() }
                }
                ids.forEach { id -> assertFalse(deps.books().observeBookshelf().first().first { it.id == id }.pinned) }
                compose.waitUntil(10_000) { compose.onAllNodesWithText("取消").fetchSemanticsNodes().isEmpty() }
                deps.shelfSettings().setListMode(true)
                awaitTag("shelf-folder:$group")
                screenshot("folder-list.png")
                compose.onNodeWithTag("shelf-folder:$group").performTouchInput { longClick() }
                compose.onNodeWithContentDescription("选择分组分组验收已改名", useUnmergedTree = true).assertIsOn()
                compose.onNodeWithText("删除").performClick()
                compose.onNodeWithText("删除 1 个分组及 3 本书？").assertIsDisplayed()
                compose.onNodeWithText("永久删除").performClick()
                compose.waitUntil(10_000) { runBlocking { deps.books().getBook(ids[0]) == null } }
                compose.waitUntil(10_000) {
                    runBlocking { deps.groups().observeGroups().first().none { it.id == group } }
                }
            }
        } finally {
            val ownGroups = ids.mapNotNull { deps.books().getBook(it)?.groupId?.takeIf { id -> id > 0 } }.toSet()
            deps.shelfManagement().deleteBooks(ids)
            deps.groups().observeGroups().first().filter { it.id in ownGroups }.forEach { deps.groups().delete(it.id) }
            deps.groups().delete(duplicateGroup)
            deps.shelfSettings().setPinnedGroups(previousPins)
            deps.shelfSettings().setListMode(previousList)
            deps.groups().selectGroup(previousGroup)
        }
    }

    private fun awaitTag(tag: String) = compose.waitUntil(10_000) {
        compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
    }

    private fun drag(sourceTag: String, targetTag: String) {
        val target = compose.onNodeWithTag(targetTag).fetchSemanticsNode().boundsInRoot.center
        val source = compose.onNodeWithTag(sourceTag)
        val origin = source.fetchSemanticsNode().boundsInRoot.topLeft
        source.performTouchInput {
            down(center)
            advanceEventTime(800)
            moveTo(target - origin)
            advanceEventTime(100)
        }
        compose.waitForIdle()
        screenshot(
            if (targetTag.startsWith(
                    "shelf-book:",
                )
            ) {
                "shelf-book-merge-preview.png"
            } else {
                "shelf-folder-merge-preview.png"
            },
        )
        source.performTouchInput { up() }
        compose.waitForIdle()
    }

    private fun screenshot(name: String) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.uiAutomation.waitForIdle(250, 5_000)
        val file = File(instrumentation.targetContext.getExternalFilesDir(null), name)
        file.outputStream().use {
            instrumentation.uiAutomation.takeScreenshot().compress(Bitmap.CompressFormat.PNG, 100, it)
        }
    }
}
