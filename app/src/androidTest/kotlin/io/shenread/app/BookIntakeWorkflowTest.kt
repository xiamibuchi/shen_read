package io.shenread.app

import android.content.Context
import androidx.activity.compose.setContent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import io.shenread.core.contracts.repository.BookGroupRepository
import io.shenread.core.contracts.repository.BookRepository
import io.shenread.core.domain.usecase.AddBookToShelfUseCase
import io.shenread.core.domain.usecase.BookIntakeDismissed
import io.shenread.core.model.book.Book
import io.shenread.core.model.book.BookId
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.UUID
import javax.inject.Inject

/** Actual Activity host, foreground choices, Room and recreation; no source server is needed. */
@HiltAndroidTest
class BookIntakeWorkflowTest {
    @get:Rule(order = 0)
    val hilt = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val compose = createEmptyComposeRule()

    @Inject lateinit var books: BookRepository

    @Inject lateinit var groups: BookGroupRepository

    @Inject lateinit var add: AddBookToShelfUseCase

    @Inject lateinit var shelfBackups: io.shenread.core.data.repository.BookshelfBackupRepository
    private val context: Context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun conflictSurvivesRecreationAndCoexistCarriesOnlySelectedFields() = runBlocking {
        hilt.inject()
        initializeTestWorkManager(context)
        val key = UUID.randomUUID().toString()
        val group = groups.create("导入验收-$key")
        val old = Book(
            BookId("intake-old:$key"), "作品 ${key.take(8)}", "作者Ａ", "old-source", null, null,
            group, 10, "第六章", 123, 0,
        )
        val input = old.copy(
            id = BookId("intake-new:$key"),
            author = "作者a",
            origin = "new-source",
            sourceBookUrl = "new-book",
            groupId = 0,
            lastReadAt = null,
            lastReadChapterTitle = null,
        )
        try {
            books.upsert(old)
            ActivityScenario.launch(MainActivity::class.java).use { activity ->
                val result = async(Dispatchers.Default) { add(input) }
                awaitTag("book-intake-conflict")
                compose.onNodeWithTag("intake-carry-分组").performScrollTo().performClick()
                compose.onNodeWithTag("intake-carry-作者").performScrollTo().performClick()
                activity.recreate()
                awaitTag("book-intake-conflict")
                compose.onNodeWithTag("intake-carry-分组").assertIsOn()
                compose.onNodeWithTag("intake-carry-作者").assertIsOn()
                capture("intake-conflict")
                compose.onNodeWithText("共存导入").performClick()
                assertEquals(input.id, withTimeout(10_000) { result.await() })
                val created = requireNotNull(books.getBook(input.id))
                assertEquals(group, created.groupId)
                assertEquals(old.author, created.author)
                assertNull(created.lastReadAt)
                assertNull(created.lastReadChapterTitle)
                assertEquals(old, books.getBook(old.id))
            }
        } finally {
            books.remove(input.id)
            books.remove(old.id)
            groups.delete(group)
        }
    }

    @Test fun skippingConflictCreatesNoIncomingBookAndRetainsOldHistory() = runBlocking {
        hilt.inject()
        initializeTestWorkManager(context)
        val key = UUID.randomUUID().toString()
        val old = Book(BookId("intake-skip-old:$key"), "作品 $key", "", "old-source", null, null, 0, 1, "第一章", 123, 0)
        val input = old.copy(id = BookId("intake-skip-new:$key"), origin = "new-source", sourceBookUrl = "new-book")
        try {
            books.upsert(old)
            ActivityScenario.launch(MainActivity::class.java).use {
                val result = async(Dispatchers.Default) { runCatching { add(input) }.exceptionOrNull() }
                awaitTag("book-intake-conflict")
                compose.onNodeWithText("跳过").performClick()
                assertTrue(withTimeout(10_000) { result.await() } is BookIntakeDismissed)
                assertNull(books.getBook(input.id))
                assertEquals(old, books.getBook(old.id))
            }
        } finally {
            books.remove(input.id)
            books.remove(old.id)
        }
    }

    @Test
    fun batchPreviewChoosesCoexistFreezesWhileRunningAndExposesPause(): Unit = runBlocking {
        hilt.inject()
        initializeTestWorkManager(context)
        val key = UUID.randomUUID().toString()
        val old = Book(BookId("shelf-preview:$key"), "书架预览验收", "作者", "old-source", null, null, 0, 1, null, null, 0)
        val input = io.shenread.core.database.entity.BookEntity(
            "incoming:$key", old.name, old.author, "new-source", null, null, 0, 1, null, null, 0,
        )
        val file = File.createTempFile("shelf-ui-", ".json", context.cacheDir)
        var plan: io.shenread.core.model.book.ShelfRestorePlan? = null
        try {
            books.upsert(old)
            val second = input.copy(
                bookUrl = "other:$key",
                sourceBookUrl = "other:$key",
                name = "另一本作品 ${key.take(8)}",
            )
            fun bookJson(book: io.shenread.core.database.entity.BookEntity) = org.json.JSONObject()
                .put("bookUrl", book.bookUrl).put("name", book.name).put("author", book.author)
                .put(
                    "origin",
                    book.origin,
                ).put("groupId", book.groupId).put("totalChapterCount", book.totalChapterCount)
                .put("updatedAt", book.updatedAt).put("sourceBookUrl", book.sourceBookUrl).put("type", book.type)
            file.writeText(
                org.json.JSONObject().put("format", "shenread-bookshelf").put("version", 1)
                    .put("books", org.json.JSONArray().put(bookJson(input)).put(bookJson(second)))
                    .put("groups", org.json.JSONArray()).put("entries", org.json.JSONArray())
                    .put("positions", org.json.JSONArray()).toString(),
            )
            val preview = shelfBackups.prepareRestore(android.net.Uri.fromFile(file).toString()).also { plan = it }
            val selected = CompletableDeferred<List<io.shenread.core.model.book.ShelfRestoreChoice>>()
            val paused = CompletableDeferred<Unit>()
            val busy = androidx.compose.runtime.mutableStateOf(false)
            ActivityScenario.launch(MainActivity::class.java).use { activity ->
                activity.onActivity { host ->
                    host.setContent {
                        io.shenread.core.designsystem.theme.ShenReadTheme {
                            io.shenread.core.ui.component.ShelfRestoreDialog(
                                preview,
                                busy.value,
                                {
                                    selected.complete(it)
                                    busy.value = true
                                },
                                {},
                                pause = {
                                    paused.complete(Unit)
                                    busy.value = false
                                },
                            )
                        }
                    }
                }
                awaitTag("shelf-restore-preview")
                compose.onAllNodesWithText("新增／共存").onFirst().performScrollTo().performClick()
                capture("shelf-plan")
                compose.onNodeWithTag("shelf-restore-confirm").performClick()
                assertEquals(io.shenread.core.model.book.ShelfRestoreAction.KEEP, selected.await().first().action)
                compose.onNodeWithTag("shelf-restore-confirm").assertIsNotEnabled()
                compose.onNodeWithText("暂停并编辑剩余项").performClick()
                withTimeout(10_000) { paused.await() }
                compose.onNodeWithTag("shelf-restore-confirm").assertIsEnabled()
            }
        } finally {
            plan?.let { shelfBackups.discardRestore(it.token) }
            books.remove(old.id)
            file.delete()
        }
    }

    private fun awaitTag(tag: String) = compose.waitUntil(15_000) {
        compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
    }

    private fun capture(name: String) {
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        listOf(
            "mkdir -p /data/local/tmp/shenread-intake-captures",
            "screencap -p /data/local/tmp/shenread-intake-captures/$name.png",
        ).forEach { command ->
            android.os.ParcelFileDescriptor.AutoCloseInputStream(automation.executeShellCommand(command)).use {
                it.readBytes()
            }
        }
    }
}
