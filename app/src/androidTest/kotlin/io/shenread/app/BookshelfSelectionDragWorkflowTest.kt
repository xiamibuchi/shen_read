package io.shenread.app

import android.graphics.Bitmap
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.geometry.Offset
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
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

@HiltAndroidTest
class BookshelfSelectionDragWorkflowTest {
    @get:Rule(order = 0)
    val hilt = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val compose = createEmptyComposeRule()

    @Test fun folderDetailsAndSourceActionsReachTheirOwnCallbacks(): Unit = runBlocking {
        hilt.inject()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        initializeTestWorkManager(context)
        val deps = EntryPointAccessors.fromApplication(context, BookshelfWorkflowDependencies::class.java)
        val previousGroup = deps.groups().selectedGroup.first()
        val previousList = deps.shelfSettings().listMode.first()
        val prefix = "分组操作${System.nanoTime()}"
        val group = deps.groups().create(prefix)
        val id = BookId("$prefix-book")
        var details: BookId? = null
        var source: BookId? = null
        var reads = 0
        try {
            deps.groups().selectGroup(0)
            deps.shelfSettings().setListMode(false)
            deps.books().upsert(Book(id, prefix, "作者", "fixture", null, null, group, 1, null, null, 0))
            ActivityScenario.launch(MainActivity::class.java).use { activity ->
                activity.onActivity { host ->
                    host.setContent {
                        MaterialTheme {
                            io.shenread.feature.bookshelf.BookshelfScreen(
                                onBookClick = { details = it },
                                onSearchClick = {},
                                onSourceClick = {},
                                onReadBook = { reads++ },
                                onSwitchSource = { source = it },
                            )
                        }
                    }
                }
                compose.waitUntil(10_000) {
                    compose.onAllNodesWithContentDescription("搜索书架").fetchSemanticsNodes().isNotEmpty()
                }
                compose.onNodeWithContentDescription("搜索书架").performClick()
                compose.onNodeWithTag("shelf-search").performTextInput(prefix)
                awaitTag("shelf-folder:$group")
                compose.onNodeWithTag("shelf-folder:$group").performClick()
                awaitTag("shelf-book:${id.value}")
                compose.onNodeWithContentDescription("管理$prefix").performClick()
                compose.onNodeWithText("图书详情").performClick()
                compose.waitForIdle()
                assertEquals(id, details)
                assertEquals(0, reads)
                assertEquals(group, deps.groups().selectedGroup.first())
                compose.onNodeWithTag("folder-panel").assertIsDisplayed()
                compose.onNodeWithContentDescription("管理$prefix").performClick()
                compose.onNodeWithText("换源").performClick()
                compose.waitForIdle()
                assertEquals(id, source)
                assertEquals(0, reads)
                assertEquals(group, deps.groups().selectedGroup.first())
                compose.onNodeWithTag("folder-panel").assertIsDisplayed()
                folderBook(id).performClick()
                compose.waitForIdle()
                assertEquals(1, reads)
                assertEquals(group, deps.groups().selectedGroup.first())
                compose.onNodeWithTag("folder-panel").assertIsDisplayed()
            }
        } finally {
            deps.shelfManagement().deleteBooks(listOf(id))
            if (deps.groups().observeGroups().first().any { it.id == group }) deps.groups().delete(group)
            deps.shelfSettings().setListMode(previousList)
            deps.groups().selectGroup(previousGroup)
        }
    }

    @Test fun batchIntoFolderThenExitAsABlockRetainsTheChosenPositionAfterRecreation() = runBlocking {
        hilt.inject()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        initializeTestWorkManager(context)
        val deps = EntryPointAccessors.fromApplication(context, BookshelfWorkflowDependencies::class.java)
        val previousGroup = deps.groups().selectedGroup.first()
        val previousList = deps.shelfSettings().listMode.first()
        val previousOrder = deps.shelfSettings().manualOrder(0).first()
        val previousTime = deps.shelfSettings().manualOrderTime(0).first()
        val prefix = "拖动专项${System.nanoTime()}"
        val ids = listOf("a", "b", "c", "d", "e", "keep").map { BookId("$prefix-$it") }
        val sourceGroup = deps.groups().create("$prefix 原分组")
        val destinationGroup = deps.groups().create("$prefix 目标分组")
        try {
            deps.groups().selectGroup(0)
            deps.shelfSettings().setListMode(false)
            ids.forEachIndexed { index, id ->
                deps.books().upsert(
                    Book(
                        id, "$prefix $index", "作者", "missing-fixture", null, null,
                        when (index) {
                            0, 1 -> sourceGroup
                            4 -> destinationGroup
                            else -> 0
                        },
                        1, "原进度", 100L, 0,
                    ),
                )
            }
            ActivityScenario.launch(MainActivity::class.java).use { activity ->
                compose.waitUntil(15_000) {
                    compose.onAllNodesWithContentDescription("搜索书架").fetchSemanticsNodes().isNotEmpty()
                }
                compose.onNodeWithContentDescription("搜索书架").performClick()
                compose.onNodeWithTag("shelf-search").performTextInput(prefix)
                compose.waitForIdle()
                rootShelfNode("shelf-book:${ids[2].value}").performTouchInput { longClick() }
                rootShelfNode("shelf-book:${ids[3].value}").performClick()
                dragTo("shelf-book:${ids[2].value}", "shelf-folder:$destinationGroup")
                awaitCondition {
                    deps.books().getBook(ids[2])?.groupId == destinationGroup &&
                        deps.books().getBook(ids[3])?.groupId == destinationGroup
                }
                compose.waitUntil(10_000) { compose.onAllNodesWithText("反选").fetchSemanticsNodes().isEmpty() }
                compose.onNodeWithTag("shelf-folder:$sourceGroup").performClick()
                awaitTag("shelf-book:${ids[0].value}")
                folderBook(ids[0]).performTouchInput { longClick() }
                folderBook(ids[1]).performClick()
                compose.onNode(hasText("区间") and hasAnyAncestor(isDialog())).performClick()
                val gesture = compose.onNode(hasTestTag("shelf-books") and hasAnyAncestor(isDialog()))
                val origin = gesture.fetchSemanticsNode().boundsInRoot.topLeft
                val start = folderBook(ids[0]).fetchSemanticsNode().boundsInRoot.center
                val panel = compose.onNodeWithTag("folder-window").fetchSemanticsNode().boundsInRoot
                gesture.performTouchInput {
                    down(start - origin)
                    advanceEventTime(800)
                    moveTo(Offset(1f, panel.center.y) - origin, delayMillis = 500)
                }
                compose.waitForIdle()
                assertEquals(sourceGroup, deps.books().getBook(ids[0])!!.groupId)
                val target = rootShelfNode("shelf-book:${ids[5].value}").fetchSemanticsNode().boundsInRoot
                gesture.performTouchInput {
                    moveTo(Offset(target.right - 3, target.top + 3) - origin, delayMillis = 500)
                }
                compose.waitForIdle()
                screenshot("shelf-drag-root-preview.png")
                gesture.performTouchInput { up() }
                awaitCondition {
                    deps.books().getBook(ids[0])?.groupId == 0L &&
                        deps.books().getBook(ids[1])?.groupId == 0L
                }
                compose.waitUntil(10_000) { compose.onAllNodesWithTag("folder-panel").fetchSemanticsNodes().isEmpty() }
                val order = deps.shelfSettings().manualOrder(0).first()
                val first = order.indexOf(ids[0].value)
                val second = order.indexOf(ids[1].value)
                assertTrue(first >= 0 && second >= 0 && kotlin.math.abs(first - second) == 1)
                assertTrue(maxOf(first, second) < order.indexOf(ids[5].value))
                assertEquals("原进度", deps.books().getBook(ids[0])!!.lastReadChapterTitle)
                activity.recreate()
                awaitTag("shelf-book:${ids[0].value}")
                assertEquals(order, deps.shelfSettings().manualOrder(0).first())
                screenshot("shelf-drag-root-settled.png")
            }
        } finally {
            deps.shelfManagement().deleteBooks(ids)
            deps.groups().observeGroups().first().filter { it.id in setOf(sourceGroup, destinationGroup) }
                .forEach { deps.groups().delete(it.id) }
            deps.shelfSettings().setManualOrder(0, previousOrder, previousTime)
            deps.shelfSettings().setListMode(previousList)
            deps.groups().selectGroup(previousGroup)
        }
    }

    private fun dragTo(sourceTag: String, targetTag: String) {
        val target = rootShelfNode(targetTag).fetchSemanticsNode().boundsInRoot.center
        val source = rootShelfNode(sourceTag)
        val origin = source.fetchSemanticsNode().boundsInRoot.topLeft
        source.performTouchInput {
            down(center)
            advanceEventTime(800)
            moveTo(target - origin, delayMillis = 500)
            up()
        }
    }

    private fun rootShelfNode(tag: String) = compose.onNode(
        hasTestTag(tag) and
            hasAnyAncestor(hasTestTag("shelf-books")) and !hasAnyAncestor(isDialog()),
    )
    private fun folderBook(id: BookId) =
        compose.onNode(hasTestTag("shelf-book:${id.value}") and hasAnyAncestor(isDialog()))

    private fun awaitTag(tag: String) = compose.waitUntil(15_000) {
        compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
    }
    private fun awaitCondition(condition: suspend () -> Boolean) =
        compose.waitUntil(15_000) { runBlocking { condition() } }
    private fun screenshot(name: String) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        // Surface composition can finish after Compose becomes idle on the emulator.
        instrumentation.uiAutomation.waitForIdle(300, 5_000)
        java.io.File(instrumentation.targetContext.getExternalFilesDir(null), name).outputStream().use {
            instrumentation.uiAutomation.takeScreenshot().compress(Bitmap.CompressFormat.PNG, 100, it)
        }
    }
}
