package io.shenread.app

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import io.shenread.core.model.book.Book
import io.shenread.core.model.book.BookId
import io.shenread.core.model.book.BookshelfSort
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

@HiltAndroidTest
class BookshelfSortWorkflowTest {
    @get:Rule(order = 0)
    val hilt = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val compose = createEmptyComposeRule()

    @Test fun manualOrderAdvancesAfterReadingAndNewBooksFollowPins() = runBlocking {
        hilt.inject()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        initializeTestWorkManager(context)
        val deps = EntryPointAccessors.fromApplication(context, BookshelfWorkflowDependencies::class.java)
        val settings = deps.shelfSettings()
        val previousGroup = deps.groups().selectedGroup.first()
        val previousSort = settings.sort.first()
        val previousList = settings.listMode.first()
        val previousManual = settings.manualOrder(0).first()
        val previousManualTime = settings.manualOrderTime(0).first()
        val ids = listOf("a", "b", "pin", "new").associateWith { BookId("shelf-sort-$it") }
        try {
            deps.groups().selectGroup(0)
            settings.setListMode(true)
            for ((key, id) in ids.filterKeys { it != "new" }) {
                deps.books().upsert(Book(id, "排序验收$key", "作者", "missing-source", null, null, 0, 1, null, null, 0))
            }
            deps.books().updateProgress(ids.getValue("b"), "一章", System.currentTimeMillis())
            delay(20)
            deps.books().updateProgress(ids.getValue("a"), "一章", System.currentTimeMillis())
            delay(20)
            val newId = ids.getValue("new")
            deps.books().upsert(Book(newId, "排序验收new", "作者", "missing-source", null, null, 0, 1, null, null, 0))
            deps.shelfManagement().setPinned(listOf(ids.getValue("pin")), true)
            val manual = listOf("b", "a", "pin").map { ids.getValue(it).value }
            settings.setManualOrder(0, manual)
            ActivityScenario.launch(MainActivity::class.java).use {
                compose.waitUntil(10_000) {
                    compose.onAllNodesWithContentDescription("搜索书架").fetchSemanticsNodes().isNotEmpty()
                }
                compose.onNodeWithContentDescription("搜索书架").performClick()
                compose.onNodeWithTag("shelf-search").performTextInput("排序验收")
                awaitOrder(listOf("pin", "new", "b", "a"))
                deps.books().updateProgress(ids.getValue("a"), "二章", System.currentTimeMillis())
                awaitOrder(listOf("pin", "a", "new", "b"))
                compose.onNodeWithContentDescription("收起搜索").performClick()
                compose.onNodeWithContentDescription("筛选").performClick()
                compose.onNodeWithText("最后阅读时间").assertDoesNotExist()
                compose.onNodeWithText("手动排序").assertDoesNotExist()
                compose.onNodeWithContentDescription("关闭筛选").performClick()
                assertEquals(manual, settings.manualOrder(0).first())
            }
        } finally {
            deps.shelfManagement().deleteBooks(ids.values.toList())
            settings.setManualOrder(0, previousManual, previousManualTime)
            settings.setSort(previousSort)
            settings.setListMode(previousList)
            deps.groups().selectGroup(previousGroup)
        }
    }

    private fun awaitOrder(expected: List<String>) {
        val list = compose.onNode(hasScrollToIndexAction() and hasAnyAncestor(hasTestTag("shelf-books")))
        compose.waitUntil(10_000) {
            val indexForKey = list.fetchSemanticsNode().config[SemanticsProperties.IndexForKey]
            expected.map { indexForKey("shelf-sort-$it") } == expected.indices.toList()
        }
        expected.forEach { key ->
            list.performScrollToKey("shelf-sort-$key")
            compose.onNode(
                hasTestTag("shelf-book:shelf-sort-$key") and hasAnyAncestor(hasTestTag("shelf-books")),
            ).assertIsDisplayed()
        }
    }
}
