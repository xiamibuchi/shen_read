@file:Suppress("MagicNumber")

package io.shenread.app

import android.net.Uri
import androidx.test.platform.app.InstrumentationRegistry
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import io.shenread.core.model.book.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.UUID
import java.util.zip.ZipFile

/** Production repositories, durable files and Room transactions, with no installed source or network. */
@HiltAndroidTest
class BookBackupManagementWorkflowTest {
    @get:Rule val hilt = HiltAndroidRule(this)

    @Test fun readingDataNeedsNoBodyAndCannotInventAMissingBook() = runBlocking {
        val deps = dependencies()
        val id = seed(deps, cached = false)
        val archive = temporary()
        try {
            deps.bookmarks().add(id, 0, "第一章", 2, "离线笔记")
            deps.exports().export(id, BookExportKind.READING_DATA_BACKUP, uri(archive))
            ZipFile(archive).use { zip ->
                val metadata = JSONObject(zip.getInputStream(zip.getEntry("reading-backup.json")).reader().readText())
                assertEquals("shenread-book", metadata.getString("archiveType"))
                assertEquals("READING_DATA", metadata.getString("content"))
                assertFalse(metadata.has("sources"))
                assertFalse(zip.entries().asSequence().any { it.name.startsWith("chapter-") })
            }
            deps.books().remove(id)
            val preview = deps.exports().prepareReadingBackup(uri(archive))
            assertEquals(BookBackupContent.READING_DATA, preview.content)
            assertFalse(preview.conflict)
            try {
                deps.exports().restoreReadingBackup(preview.token)
                fail("A data-only archive created a book without its original")
            } catch (_: IllegalArgumentException) { }
            assertNull(deps.books().getBook(id))
        } finally {
            deps.books().remove(id)
            archive.delete()
        }
    }

    @Test fun replacingProgressCreatesExportableSafetyCopyAndFencesOldReader() = runBlocking {
        val deps = dependencies()
        val id = seed(deps)
        val archive = temporary()
        val safety = temporary()
        val beforeHistory = deps.exports().backupHistory().map { it.id }.toSet()
        try {
            val original = ReadingLocator("cached", 2, 0, resource = "chapter")
            deps.positions().savePosition(id, original)
            deps.bookmarks().add(id, 0, "第一章", 2, "备份里的笔记")
            deps.exports().export(id, BookExportKind.READING_DATA_BACKUP, uri(archive))
            val oldReader = deps.positions().openPositionSession(id)
            oldReader.record(original.copy(offset = 8))
            deps.bookmarks().add(id, 0, "第一章", 8, "本机后来的笔记")
            val preview = deps.exports().prepareReadingBackup(uri(archive))
            assertTrue(preview.existingCompatible)
            deps.exports().restoreReadingData(preview.token, BookBackupRestoreMode.REPLACE_READING_DATA)
            oldReader.record(original.copy(offset = 99))
            oldReader.flush()
            assertEquals(original, deps.positions().position(id))
            assertEquals(listOf("备份里的笔记"), deps.bookmarks().observeByBook(id).first().map { it.note })
            assertEquals("第一章正文，可以继续阅读。", deps.chapters().getContent(id, 0)!!.text)
            val entry = deps.exports().backupHistory().first { it.id !in beforeHistory }
            deps.exports().exportBackupHistory(entry.id, uri(safety))
            val undo = deps.exports().prepareReadingBackup(uri(safety))
            deps.exports().restoreReadingData(undo.token, BookBackupRestoreMode.REPLACE_READING_DATA)
            assertEquals(8L, deps.positions().position(id)!!.offset)
            assertEquals(2, deps.bookmarks().observeByBook(id).first().size)
        } finally {
            deps.books().remove(id)
            archive.delete()
            safety.delete()
            cleanHistory(deps, beforeHistory)
        }
    }

    @Test fun mergingNotesIsIdempotentPreservesDifferentNotesAtSamePositionAndKeepsProgress() = runBlocking {
        val deps = dependencies()
        val id = seed(deps)
        val archive = temporary()
        val beforeHistory = deps.exports().backupHistory().map { it.id }.toSet()
        try {
            deps.bookmarks().add(id, 0, "第一章", 2, "旧笔记")
            deps.positions().savePosition(id, ReadingLocator("cached", 2, 0, resource = "chapter"))
            deps.exports().export(id, BookExportKind.READING_DATA_BACKUP, uri(archive))
            val mark = deps.bookmarks().observeByBook(id).first().single()
            deps.database().bookmarkDao().updateNote(id.value, mark.id, "本机修改")
            val reader = deps.positions().openPositionSession(id)
            reader.record(ReadingLocator("cached", 7, 0, resource = "chapter"))
            repeat(2) {
                val preview = deps.exports().prepareReadingBackup(uri(archive))
                deps.exports().restoreReadingData(preview.token, BookBackupRestoreMode.MERGE_NOTES)
            }
            assertEquals(
                setOf("旧笔记", "本机修改"),
                deps.bookmarks().observeByBook(id).first().map { it.note }.toSet(),
            )
            assertEquals(2, deps.bookmarks().observeByBook(id).first().size)
            assertEquals(7L, deps.positions().position(id)!!.offset)
            reader.record(ReadingLocator("cached", 9, 0, resource = "chapter"))
            reader.flush()
            assertEquals(9L, deps.positions().position(id)!!.offset)
        } finally {
            deps.books().remove(id)
            archive.delete()
            cleanHistory(deps, beforeHistory)
        }
    }

    @Test fun changedBodyRejectsOldCoordinatesWithoutChangingCurrentRecords() = runBlocking {
        val deps = dependencies()
        val id = seed(deps)
        val archive = temporary()
        try {
            val position = ReadingLocator("cached", 2, 0, resource = "chapter")
            deps.positions().savePosition(id, position)
            deps.exports().export(id, BookExportKind.READING_DATA_BACKUP, uri(archive))
            deps.chapters().cacheContent(id, 0, "版本已变化，偏移不能直接使用")
            val preview = deps.exports().prepareReadingBackup(uri(archive))
            assertFalse(preview.existingCompatible)
            try {
                deps.exports().restoreReadingData(preview.token, BookBackupRestoreMode.REPLACE_READING_DATA)
                fail("Mismatching body accepted")
            } catch (_: IllegalArgumentException) { }
            assertEquals(position, deps.positions().position(id))
            assertEquals("版本已变化，偏移不能直接使用", deps.chapters().getContent(id, 0)!!.text)
        } finally {
            deps.books().remove(id)
            archive.delete()
        }
    }

    @Test fun correctedEpubAndItsUndoChainSurviveFullBackup() = runBlocking {
        val deps = dependencies()
        val corrections = EntryPointAccessors.fromApplication(context(), CorrectionWorkflowDependencies::class.java)
        val source = epubFixture(File(context().cacheDir, "backup-correction-${UUID.randomUUID()}.epub"), "精校备份")
        val archive = temporary()
        val id = deps.publications().commit(deps.publications().prepare(uri(source)), null).bookId
        try {
            val original = deps.publications().epub(id)!!
            val resume = ReadingLocator(
                original.revision,
                0,
                0,
                resource = "epub",
                epub = EpubLocation(href = "OEBPS/ch1.xhtml"),
            )
            val draft = corrections.corrections().draft(id, resume)
            val edited = corrections.corrections().save(
                draft,
                draft.parts.mapIndexed { index, part ->
                    if (index == 0) part.text + "已校订" else part.text
                },
            )
            deps.exports().export(id, BookExportKind.READING_BACKUP, uri(archive))
            deps.books().remove(id)
            deps.exports().restoreBackup(uri(archive))
            assertEquals(edited.revision, deps.publications().epub(id)!!.revision)
            val undone = corrections.corrections().undo(id, edited)
            assertEquals(original.revision, undone.revision)
        } finally {
            deps.books().remove(id)
            source.delete()
            archive.delete()
        }
    }

    private fun dependencies(): BookExportWorkflowDependencies {
        hilt.inject()
        return EntryPointAccessors.fromApplication(context(), BookExportWorkflowDependencies::class.java)
    }
    private suspend fun seed(deps: BookExportWorkflowDependencies, cached: Boolean = true): BookId {
        val id = BookId("backup-management:${UUID.randomUUID()}")
        deps.books().upsert(Book(id, "备份管理", "作者", "https://not-installed.invalid", null, null, 0, 1, null, null, 0))
        deps.chapters().cacheChapters(id, listOf(BookChapter(id, 0, "第一章")))
        if (cached) deps.chapters().cacheContent(id, 0, "第一章正文，可以继续阅读。")
        return id
    }
    private suspend fun cleanHistory(deps: BookExportWorkflowDependencies, before: Set<String>) {
        deps.exports().backupHistory().filter { it.id !in before }.forEach {
            File(File(context().filesDir, "reading-backup-history"), it.id + ".lgrb").delete()
        }
    }
    private fun context() = InstrumentationRegistry.getInstrumentation().targetContext
    private fun temporary() = File.createTempFile("backup-management-", ".lgrb", context().cacheDir)
    private fun uri(file: File) = Uri.fromFile(file).toString()
}
