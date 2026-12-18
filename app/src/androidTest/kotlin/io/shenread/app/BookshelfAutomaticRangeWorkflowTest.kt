package io.shenread.app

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
import org.junit.Rule
import org.junit.Test

@HiltAndroidTest
class BookshelfAutomaticRangeWorkflowTest {
    @get:Rule(order = 0)
    val hilt = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val compose = createEmptyComposeRule()

    @Test fun rangeFillsAcrossFolderEndpointsWhileFolderButtonStaysLocal(): Unit = runBlocking {
        hilt.inject()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        initializeTestWorkManager(context)
        val deps = EntryPointAccessors.fromApplication(context, BookshelfWorkflowDependencies::class.java)
        val settings = deps.shelfSettings()
        val previousGroup = deps.groups().selectedGroup.first()
        val previousList = settings.listMode.first()
        val previousOrder = settings.manualOrder(0).first()
        val previousTime = settings.manualOrderTime(0).first()
        val prefix = "自动区间${System.nanoTime()}"
        val firstGroup = deps.groups().create("$prefix 首组")
        val lastGroup = deps.groups().create("$prefix 尾组")
        val keys = listOf("r0", "a0", "a1", "a2", "r1", "b0", "b1", "b2", "r2")
        val ids = keys.associateWith { BookId("$prefix-$it") }
        try {
            deps.groups().selectGroup(0)
            settings.setListMode(false)
            keys.forEach { key ->
                deps.books().upsert(
                    Book(
                        ids.getValue(key), "$prefix $key", "作者", "missing-fixture", null, null,
                        when (key.first()) {
                            'a' -> firstGroup
                            'b' -> lastGroup
                            else -> 0
                        },
                        0, null, null, 0,
                    ),
                )
            }
            settings.setManualOrder(
                0,
                listOf(
                    ids.getValue("r0").value,
                    "shelf-folder:$firstGroup",
                    ids.getValue("r1").value,
                    "shelf-folder:$lastGroup",
                    ids.getValue("r2").value,
                ) + previousOrder,
            )
            settings.setManualOrder(firstGroup, listOf("a2", "a0", "a1").map { ids.getValue(it).value })
            settings.setManualOrder(lastGroup, listOf("b2", "b1", "b0").map { ids.getValue(it).value })
            ActivityScenario.launch(MainActivity::class.java).use {
                await(hasContentDescription("搜索书架"))
                compose.onNodeWithContentDescription("搜索书架").performClick()
                compose.onNodeWithTag("shelf-search").performTextInput(prefix)
                compose.onNodeWithTag("shelf-search").performImeAction()
                await(hasTestTag("shelf-book:${ids.getValue("r0").value}"))
                rootBook(ids.getValue("r0")).performTouchInput { longClick() }
                open(firstGroup)
                folderBook(ids.getValue("a0")).performClick()
                folderAction("区间").performClick()
                checkBook(prefix, "a2", false)
                checkBook(prefix, "a1", false)
                close()
                compose.onNodeWithText("区间").performClick()
                await(hasText("已选 3 本"))
                open(firstGroup)
                checkBook(prefix, "a2", true)
                checkBook(prefix, "a0", true)
                checkBook(prefix, "a1", false)
                folderAction("取消").performClick()
                folderBook(ids.getValue("a0")).performClick()
                close()
                rootBook(ids.getValue("r0")).performClick()
                open(lastGroup)
                folderBook(ids.getValue("b1")).performClick()
                close()
                compose.onNodeWithText("区间").performClick()
                await(hasText("已选 5 本"))
                checkBook(prefix, "r0", false)
                checkBook(prefix, "r1", true)
                checkBook(prefix, "r2", false)
                open(firstGroup)
                checkBook(prefix, "a2", false)
                checkBook(prefix, "a0", true)
                checkBook(prefix, "a1", true)
                close()
                open(lastGroup)
                checkBook(prefix, "b2", true)
                checkBook(prefix, "b1", true)
                checkBook(prefix, "b0", false)
                folderBook(ids.getValue("b1")).performClick()
                folderBook(ids.getValue("b0")).performClick()
                folderAction("区间").performClick()
                await(hasText("已选 3 本") and hasAnyAncestor(isDialog()))
                checkBook(prefix, "b1", true)
                repeat(3) { folderAction("区间").performClick() }
                close()
                open(firstGroup)
                checkBook(prefix, "a2", false)
            }
        } finally {
            deps.shelfManagement().deleteBooks(ids.values.toList())
            listOf(firstGroup, lastGroup).forEach { group ->
                if (deps.groups().observeGroups().first().any { it.id == group }) deps.groups().delete(group)
            }
            settings.setManualOrder(0, previousOrder, previousTime)
            settings.setListMode(previousList)
            deps.groups().selectGroup(previousGroup)
        }
    }

    private fun open(group: Long) {
        shelf(false).performScrollToNode(hasTestTag("shelf-folder:$group"))
        compose.onNodeWithTag("shelf-folder:$group").performClick()
        await(hasTestTag("folder-panel"))
    }
    private fun close() {
        compose.onNodeWithTag("folder-dismiss-area").performTouchInput { click(Offset(2f, 2f)) }
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("folder-panel").fetchSemanticsNodes().isEmpty() }
    }
    private fun checkBook(prefix: String, key: String, selected: Boolean) {
        val inside = compose.onAllNodesWithTag("folder-panel").fetchSemanticsNodes().isNotEmpty()
        shelf(inside).performScrollToNode(hasTestTag("shelf-book:$prefix-$key"))
        val node = compose.onNodeWithContentDescription("选择$prefix $key", useUnmergedTree = true)
        if (selected) node.assertIsOn() else node.assertIsOff()
    }
    private fun folderAction(text: String) = compose.onNode(hasText(text) and hasAnyAncestor(isDialog()))
    private fun rootBook(id: BookId): SemanticsNodeInteraction {
        shelf(false).performScrollToNode(hasTestTag("shelf-book:${id.value}"))
        return compose.onNode(hasTestTag("shelf-book:${id.value}") and !hasAnyAncestor(isDialog()))
    }
    private fun folderBook(id: BookId): SemanticsNodeInteraction {
        shelf(true).performScrollToNode(hasTestTag("shelf-book:${id.value}"))
        return compose.onNode(hasTestTag("shelf-book:${id.value}") and hasAnyAncestor(isDialog()))
    }
    private fun shelf(inside: Boolean) = compose.onNode(
        hasTestTag("shelf-books") and if (inside) hasAnyAncestor(isDialog()) else !hasAnyAncestor(isDialog()),
    )
    private fun await(matcher: SemanticsMatcher) = compose.waitUntil(15_000) {
        compose.onAllNodes(matcher).fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
    }
}
