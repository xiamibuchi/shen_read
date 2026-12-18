@file:Suppress("MagicNumber")

package io.shenread.core.data.repository

import com.google.common.truth.Truth.assertThat
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import io.shenread.core.contracts.repository.BookExportRepository
import io.shenread.core.contracts.repository.BookRepository
import io.shenread.core.contracts.repository.BookSourceRepository
import io.shenread.core.contracts.repository.LanTransferDecision
import io.shenread.core.contracts.repository.LanTransferExportRequest
import io.shenread.core.contracts.repository.LanTransferKind
import io.shenread.core.contracts.repository.LocalPublicationRepository
import io.shenread.core.contracts.repository.SourceBackupRepository
import io.shenread.core.model.book.BookBackupContent
import io.shenread.core.model.book.BookBackupRestoreMode
import io.shenread.core.model.book.BookId
import io.shenread.core.model.book.ReadingBackupPreview
import io.shenread.core.model.book.ShelfRestorePlan
import io.shenread.core.model.source.SourceBackupEntry
import io.shenread.core.model.source.SourceBackupPreview
import io.shenread.core.model.source.SourceBackupRestoreMode
import io.shenread.core.model.source.SourceBackupRestoreResult
import kotlinx.coroutines.test.runTest
import org.junit.Test
import java.io.File

class DeviceLanTransferRepositoryTest {
    private val books = mockk<BookRepository>()
    private val exports = mockk<BookExportRepository>()
    private val sources = mockk<SourceBackupRepository>()
    private val publications = mockk<LocalPublicationRepository>()
    private val sourceEntries = mockk<BookSourceRepository>()
    private val shelves = mockk<BookshelfBackupRepository>()
    private val repository = DeviceLanTransferRepository(books, exports, sources, publications, sourceEntries, shelves)

    @Test fun shelfTransferRequiresPreviewAndExplicitRestore() = runTest {
        val uri = "file:///tmp/shelf.zip"
        coEvery { shelves.export(uri, true) } returns 3
        val plan = ShelfRestorePlan("shelf-token", emptyList())
        coEvery { shelves.prepareRestore(uri) } returns plan
        coEvery { shelves.commitRestore(plan.token, plan.defaults()) } returns "已恢复书架"
        assertThat(repository.export(LanTransferExportRequest(LanTransferKind.SHELF), uri).title).contains("3")
        val preview = repository.preview(LanTransferKind.SHELF, uri)
        assertThat(preview.decisions).containsExactly(LanTransferDecision.RESTORE_SHELF)
        coVerify(exactly = 0) { shelves.commitRestore(any(), any()) }
        assertThat(repository.commit(LanTransferKind.SHELF, preview.token, LanTransferDecision.RESTORE_SHELF).message)
            .isEqualTo("已恢复书架")
        coVerify(exactly = 1) { shelves.commitRestore(plan.token, plan.defaults()) }
    }

    @Test fun selectedSourceExportIncludesOnlyRequestedSourcesAndRejectsMissingSelections() = runTest {
        val file = File.createTempFile("lan-selected-source", ".lgsb")
        val url = "https://selected.invalid"
        coEvery { sourceEntries.exportSelected(setOf(url)) } returns
            """[{"bookSourceUrl":"$url","bookSourceName":"所选源","enabled":false,"extra":"keep"}]"""
        try {
            val request = LanTransferExportRequest(LanTransferKind.SOURCES, sourceUrls = setOf(url))
            repository.export(request, file.toURI().toString())
            val archive = SourceBackupFormat.decode(file.readText())
            assertThat(archive.sources.size()).isEqualTo(1)
            assertThat(archive.sources.single().asJsonObject["bookSourceUrl"].asString).isEqualTo(url)
            assertThat(archive.sources.single().asJsonObject["enabled"].asBoolean).isFalse()
            assertThat(archive.sources.single().asJsonObject["extra"].asString).isEqualTo("keep")
            coVerify(exactly = 0) { sources.create() }
            coEvery { sourceEntries.exportSelected(setOf(url)) } returns "[]"
            val error = runCatching { repository.export(request, file.toURI().toString()) }.exceptionOrNull()
            assertThat(error).isInstanceOf(IllegalArgumentException::class.java)
        } finally {
            file.delete()
        }
    }

    @Test fun sourcePreviewNeverWritesAndExplicitKeepUsesExistingSafeRestore() = runTest {
        coEvery { sources.prepare("uri") } returns SourceBackupPreview(
            "source-token",
            1,
            listOf(SourceBackupEntry("新增", "new", false, false), SourceBackupEntry("变化", "old", true, true)),
        )
        coEvery { sources.restore("source-token", SourceBackupRestoreMode.KEEP_EXISTING) } returns
            SourceBackupRestoreResult(1, 0, "safety")
        val preview = repository.preview(LanTransferKind.SOURCES, "uri")
        assertThat(preview.added).isEqualTo(1)
        assertThat(preview.changed).isEqualTo(1)
        assertThat(preview.decisions).containsExactly(
            LanTransferDecision.KEEP_SOURCES,
            LanTransferDecision.UPDATE_SOURCES,
        )
        coVerify(exactly = 0) { sources.restore(any(), any()) }
        val receipt = repository.commit(LanTransferKind.SOURCES, preview.token, LanTransferDecision.KEEP_SOURCES)
        assertThat(receipt.added).isEqualTo(1)
        assertThat(receipt.updated).isEqualTo(0)
        assertThat(receipt.safetyId).isEqualTo("safety")
        coVerify(exactly = 1) { sources.restore("source-token", SourceBackupRestoreMode.KEEP_EXISTING) }
    }

    @Test fun existingCompatibleBookRequiresExplicitMergeOrPositionReplacement() = runTest {
        coEvery { exports.prepareReadingBackup("uri") } returns
            preview().copy(conflict = true, existingCompatible = true)
        coEvery { exports.restoreReadingData("token", BookBackupRestoreMode.MERGE_NOTES) } returns BookId("book")
        val preview = repository.preview(LanTransferKind.BOOK, "uri")
        assertThat(preview.decisions).containsExactly(
            LanTransferDecision.MERGE_NOTES,
            LanTransferDecision.REPLACE_READING_DATA,
        )
        coVerify(exactly = 0) { exports.restoreReadingData(any(), any()) }
        val invalid = runCatching {
            repository.commit(LanTransferKind.BOOK, preview.token, LanTransferDecision.ADD_NEW)
        }.exceptionOrNull()
        assertThat(invalid).isInstanceOf(IllegalArgumentException::class.java)
        val receipt = repository.commit(LanTransferKind.BOOK, preview.token, LanTransferDecision.MERGE_NOTES)
        assertThat(receipt.bookId).isEqualTo("book")
        coVerify(exactly = 1) { exports.restoreReadingData("token", BookBackupRestoreMode.MERGE_NOTES) }
    }

    @Test fun incompatibleOrMissingOriginalNeverOffersCoordinateReplacement() = runTest {
        coEvery { exports.prepareReadingBackup("incompatible") } returns
            preview().copy(conflict = true, existingCompatible = false)
        coEvery { exports.prepareReadingBackup("reading-data") } returns
            preview().copy(content = BookBackupContent.READING_DATA)
        val incompatible = repository.preview(LanTransferKind.BOOK, "incompatible")
        val missing = repository.preview(LanTransferKind.READING_DATA, "reading-data")
        assertThat(incompatible.decisions).isEmpty()
        assertThat(missing.decisions).isEmpty()
        coVerify(exactly = 0) { exports.restoreReadingData(any(), any()) }
        coVerify(exactly = 0) { exports.restoreReadingBackup(any(), any()) }
    }

    private fun preview() = ReadingBackupPreview(
        "token", "图书", "作者", true, 3, 3, 0, 0,
        2, 1, false, true, null, null, 100, false,
    )

    @Test fun addingPairedDeviceBookDoesNotRestoreGlobalReaderSettings() = runTest {
        coEvery { exports.prepareReadingBackup("uri") } returns preview()
        coEvery { exports.restoreReadingBackup("token", false) } returns BookId("book")
        val staged = repository.preview(LanTransferKind.BOOK, "uri")
        repository.commit(LanTransferKind.BOOK, staged.token, LanTransferDecision.ADD_NEW)
        coVerify(exactly = 1) { exports.restoreReadingBackup("token", false) }
        coVerify(exactly = 0) { exports.restoreReadingBackup(any(), true) }
    }
}
