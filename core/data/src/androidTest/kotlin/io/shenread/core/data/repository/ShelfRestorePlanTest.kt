package io.shenread.core.data.repository

import android.content.Context
import android.net.Uri
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.gson.Gson
import io.shenread.core.database.ShenReadDatabase
import io.shenread.core.database.entity.*
import io.shenread.core.model.book.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class ShelfRestorePlanTest {
    private lateinit var context: Context
    private lateinit var database: ShenReadDatabase
    private lateinit var repository: BookshelfBackupRepository
    private val files = mutableListOf<File>()
    private val old = BookEntity("old", "同名作品", "作者", "source-a", null, null, 0, 8, "第四章", 123L, 1L, addedAt = 1)

    @Before fun setup() {
        context = ApplicationProvider.getApplicationContext()
        database = Room.inMemoryDatabaseBuilder(context, ShenReadDatabase::class.java).build()
        repository = BookshelfBackupRepository(context, database, Dispatchers.IO)
    }

    @After fun cleanup() {
        database.close()
        files.forEach { it.delete() }
    }

    @Test fun previewAndConservativeDefaultsPreserveAllExistingOrganizationAndProgress() = runBlocking {
        database.bookDao().upsert(old)
        val state = BookshelfEntryEntity(old.bookUrl, pinned = true, tags = "本机整理")
        database.bookshelfDao().put(state)
        val input = old.copy(groupId = 9, lastReadAt = 1, lastReadChapterTitle = "第一章")
        val plan = repository.prepareRestore(manifest(input))
        assertEquals(old, database.bookDao().getByUrl(old.bookUrl))
        assertEquals(state, database.bookshelfDao().get(old.bookUrl))
        repository.commitRestore(plan.token, plan.defaults())
        assertEquals(old, database.bookDao().getByUrl(old.bookUrl))
        assertEquals(state, database.bookshelfDao().get(old.bookUrl))
        assertTrue(database.bookGroupDao().getAll().isEmpty())
    }

    @Test fun explicitOrganizationRestoreMapsGroupWithoutRemovingShelfMemberOrCopyingProgress() = runBlocking {
        database.bookDao().upsert(old)
        database.bookshelfDao().put(BookshelfEntryEntity(old.bookUrl, onShelf = true))
        val plan = repository.prepareRestore(manifest(old.copy(groupId = 9)))
        repository.commitRestore(
            plan.token,
            listOf(
                ShelfRestoreChoice(
                    BookId(old.bookUrl),
                    ShelfRestoreAction.RESTORE_ORGANIZATION,
                    restoreGroup = true,
                    restoreShelfState = true,
                ),
            ),
        )
        val actual = requireNotNull(database.bookDao().getByUrl(old.bookUrl))
        assertEquals("备份分组", database.bookGroupDao().getAll().single().name)
        assertTrue(actual.groupId > 0)
        assertEquals(old.lastReadAt, actual.lastReadAt)
        assertEquals(old.lastReadChapterTitle, actual.lastReadChapterTitle)
        assertTrue(requireNotNull(database.bookshelfDao().get(old.bookUrl)).onShelf)
        assertFalse(requireNotNull(database.bookshelfDao().get(old.bookUrl)).archived)
    }

    @Test fun sameWorkDifferentVersionRequiresExplicitCoexistAndKeepsIndependentPosition() = runBlocking {
        database.bookDao().upsert(old)
        val incoming = old.copy(
            bookUrl = "new",
            sourceBookUrl = "new",
            origin = "source-b",
            customCoverUrl = "file:///old-device/cover",
        )
        val uri = manifest(incoming)
        val plan = repository.prepareRestore(uri)
        assertEquals(ShelfRestoreAction.KEEP, plan.rows.single().defaultAction)
        repository.commitRestore(plan.token, plan.defaults())
        assertNull(database.bookDao().getByUrl("new"))
        val next = repository.prepareRestore(uri)
        repository.commitRestore(next.token, listOf(ShelfRestoreChoice(BookId("new"), ShelfRestoreAction.ADD)))
        assertEquals(old, database.bookDao().getByUrl("old"))
        assertNull(database.bookDao().getByUrl("new")?.customCoverUrl)
        assertNull(database.localDocumentDao().position("old"))
    }

    @Test fun readingAfterPreviewRejectsWholeManifestBeforeCreatingGroupsOrBooks() = runBlocking {
        database.bookDao().upsert(old)
        val plan = repository.prepareRestore(manifest(old.copy(bookUrl = "new", sourceBookUrl = "new", groupId = 9)))
        database.bookDao().updateProgress("old", "第五章", 456L)
        val choices = listOf(ShelfRestoreChoice(BookId("new"), ShelfRestoreAction.ADD))
        assertTrue(runCatching { repository.commitRestore(plan.token, choices) }.isFailure)
        assertNull(database.bookDao().getByUrl("new"))
        assertTrue(database.bookGroupDao().getAll().isEmpty())
        assertEquals(456L, database.bookDao().getByUrl("old")?.lastReadAt)
    }

    @Test fun unrelatedReadingDoesNotInvalidateThePlan() = runBlocking {
        database.bookDao().upsert(old)
        val incoming = old.copy(
            bookUrl = "different-work",
            sourceBookUrl = "different-work",
            name = "另一本作品",
            author = "另一作者",
        )
        val plan = repository.prepareRestore(manifest(incoming))
        database.bookDao().updateProgress("old", "第五章", 456L)
        repository.commitRestore(plan.token, plan.defaults())
        assertNotNull(database.bookDao().getByUrl(incoming.bookUrl))
        assertEquals(456L, database.bookDao().getByUrl("old")?.lastReadAt)
    }

    @Test fun failedValidatedMigrationDoesNotCreateNewBookOrAlterOldProgress() = runBlocking {
        database.bookDao().upsert(old)
        val incoming = old.copy(bookUrl = "new-version", sourceBookUrl = "new-version", origin = "source-b")
        val plan = repository.prepareRestore(manifest(incoming))
        val choice =
            ShelfRestoreChoice(BookId(incoming.bookUrl), ShelfRestoreAction.MIGRATE, targetBookId = BookId(old.bookUrl))
        val failure = runCatching {
            repository.commitRestore(plan.token, listOf(choice), migrate = { _, _ -> error("目标没有有效目录") })
        }.exceptionOrNull()
        assertTrue(failure?.message.orEmpty().contains("有效目录"))
        assertEquals(old, database.bookDao().getByUrl(old.bookUrl))
        assertNull(database.bookDao().getByUrl(incoming.bookUrl))
        assertTrue(database.bookGroupDao().getAll().isEmpty())
    }

    @Test fun skippedBooksDoNotPublishDependentGroupsEntriesOrPositionsAndTokenCannotReplay() = runBlocking {
        val plan = repository.prepareRestore(manifest(old.copy(groupId = 9)))
        val skip = listOf(ShelfRestoreChoice(BookId(old.bookUrl), ShelfRestoreAction.SKIP))
        repository.commitRestore(plan.token, skip)
        assertTrue(database.bookDao().getAllForProgressSync().isEmpty())
        assertTrue(database.bookGroupDao().getAll().isEmpty())
        assertTrue(database.bookshelfDao().all().isEmpty())
        assertTrue(runCatching { repository.commitRestore(plan.token, skip) }.isFailure)
    }

    @Test fun pauseKeepsCommittedRowsReadOnlyAndResumesOnlyRemainingChoices() = runBlocking {
        val second = old.copy(bookUrl = "old-2", sourceBookUrl = "old-2", name = "另一作品")
        database.bookDao().upsert(old)
        database.bookDao().upsert(second)
        val firstInput = old.copy(bookUrl = "new-1", sourceBookUrl = "new-1", origin = "source-b")
        val secondInput = second.copy(bookUrl = "new-2", sourceBookUrl = "new-2", origin = "source-b")
        val plan = repository.prepareRestore(manifest(listOf(firstInput, secondInput)))
        val pause = java.util.concurrent.atomic.AtomicBoolean(false)
        val committed = mutableListOf<BookId>()
        val migrate: suspend (BookId, Book) -> Unit = { target, incoming ->
            val current = requireNotNull(database.bookDao().getByUrl(target.value))
            database.bookDao().upsert(current.copy(origin = incoming.origin, sourceBookUrl = incoming.sourceBookUrl))
            committed += target
            if (target.value == old.bookUrl) pause.set(true)
        }
        val choices = listOf(
            ShelfRestoreChoice(
                BookId(firstInput.bookUrl),
                ShelfRestoreAction.MIGRATE,
                targetBookId = BookId(old.bookUrl),
            ),
            ShelfRestoreChoice(
                BookId(secondInput.bookUrl),
                ShelfRestoreAction.MIGRATE,
                targetBookId = BookId(second.bookUrl),
            ),
        )
        val result = runCatching {
            repository.commitRestore(plan.token, choices, migrate, pause::get)
        }.exceptionOrNull()
        assertTrue(result is ShelfRestorePaused)
        val paused = (result as ShelfRestorePaused).plan
        assertTrue(paused.rows.first().completed)
        assertEquals(setOf(ShelfRestoreAction.KEEP), paused.rows.first().actions)
        assertFalse(paused.rows.last().completed)
        assertEquals(second.origin, database.bookDao().getByUrl(second.bookUrl)?.origin)
        repository.commitRestore(paused.token, paused.defaults(), migrate)
        assertEquals(listOf(BookId(old.bookUrl), BookId(second.bookUrl)), committed)
        assertEquals(old.lastReadAt, database.bookDao().getByUrl(old.bookUrl)?.lastReadAt)
        assertEquals("source-b", database.bookDao().getByUrl(second.bookUrl)?.origin)
        assertNull(database.bookDao().getByUrl(firstInput.bookUrl))
    }

    private fun manifest(book: BookEntity): String = manifest(listOf(book))

    private fun manifest(books: List<BookEntity>): String {
        val file = File.createTempFile("shelf-test-", ".json", context.cacheDir).also { files += it }
        file.writeText(
            Gson().toJson(
                ShelfManifest(
                    books = books,
                    groups = listOf(BookGroupEntity(9, "备份分组", 0)),
                    entries = books.map { BookshelfEntryEntity(it.bookUrl, onShelf = false, archived = true) },
                    positions = emptyList(),
                ),
            ),
        )
        return Uri.fromFile(file).toString()
    }
}
