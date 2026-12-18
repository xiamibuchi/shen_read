package io.shenread.core.data.repository

import io.shenread.core.contracts.repository.BookExportRepository
import io.shenread.core.contracts.repository.BookRepository
import io.shenread.core.contracts.repository.BookSourceRepository
import io.shenread.core.contracts.repository.LanArchiveDescription
import io.shenread.core.contracts.repository.LanArchivePreview
import io.shenread.core.contracts.repository.LanImportReceipt
import io.shenread.core.contracts.repository.LanTransferDecision
import io.shenread.core.contracts.repository.LanTransferExportRequest
import io.shenread.core.contracts.repository.LanTransferKind
import io.shenread.core.contracts.repository.LanTransferRepository
import io.shenread.core.contracts.repository.LocalPublicationRepository
import io.shenread.core.contracts.repository.SourceBackupRepository
import io.shenread.core.model.book.BookBackupContent
import io.shenread.core.model.book.BookBackupRestoreMode
import io.shenread.core.model.book.BookExportKind
import io.shenread.core.model.book.BookId
import io.shenread.core.model.book.LocalPublicationPreview
import io.shenread.core.model.book.ShelfRestorePlan
import io.shenread.core.model.book.workCandidates
import io.shenread.core.model.source.SourceBackupRestoreMode
import kotlinx.coroutines.flow.first
import java.io.File
import java.net.URI
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/** Existing checked previews, safety copies and restore transactions remain the only library writers. */
@Singleton
class DeviceLanTransferRepository @Inject constructor(
    private val books: BookRepository,
    private val exports: BookExportRepository,
    private val sources: SourceBackupRepository,
    private val publications: LocalPublicationRepository,
    private val sourceEntries: BookSourceRepository,
    private val shelves: BookshelfBackupRepository,
) : LanTransferRepository {
    private data class Known(val kind: LanTransferKind, val preview: LanArchivePreview)
    private val known = ConcurrentHashMap<String, Known>()
    private val originals = ConcurrentHashMap<String, LocalPublicationPreview>()
    private val shelfPlans = ConcurrentHashMap<String, ShelfRestorePlan>()

    override suspend fun export(request: LanTransferExportRequest, destination: String): LanArchiveDescription {
        if (request.kind == LanTransferKind.SHELF) {
            val count = shelves.export(destination, includeLocal = true)
            return LanArchiveDescription("书架备份（$count 本）", "书架备份.zip")
        }
        if (request.kind == LanTransferKind.SOURCES) {
            request.sourceUrls?.let { urls ->
                require(urls.size in 1..MAX_SELECTED_SOURCES) { "请选择 1–500 个书源" }
                val entries = SourceBackupFormat.sources(sourceEntries.exportSelected(urls))
                require(entries.size() == urls.size) { "部分书源已不存在，请重新选择" }
                File(URI(destination)).writeText(SourceBackupFormat.encode(SourceBackupFormat.create(entries)))
                return LanArchiveDescription("书源备份（${entries.size()} 个）", "书源备份.lgsb")
            }
            val snapshot = sources.create()
            sources.export(snapshot.id, destination)
            return LanArchiveDescription("书源备份（${snapshot.count} 个）", "书源备份.lgsb")
        }
        val id = BookId(requireNotNull(request.bookId) { "请选择要发送的图书" })
        val book = requireNotNull(books.getBook(id)) { "图书已不存在" }
        val kind = when (request.kind) {
            LanTransferKind.BOOK -> BookExportKind.READING_BACKUP
            LanTransferKind.READING_DATA -> BookExportKind.READING_DATA_BACKUP
            LanTransferKind.ORIGINAL -> BookExportKind.ORIGINAL
            LanTransferKind.SOURCES -> error("已处理书源导出")
            LanTransferKind.SHELF -> error("已处理书架导出")
        }
        val info = exports.inspect(id)
        val option = info.options.firstOrNull { it.kind == kind }
            ?: error("此图书不支持所选导出方式；可选择完整图书备份")
        exports.export(id, kind, destination, allowPartial = request.allowPartial)
        return LanArchiveDescription(book.name, option.fileName, info.cachedChapters, info.totalChapters)
    }

    override suspend fun preview(kind: LanTransferKind, uri: String): LanArchivePreview {
        val preview = when (kind) {
            LanTransferKind.SOURCES -> sourcePreview(uri)

            LanTransferKind.SHELF -> {
                val plan = shelves.prepareRestore(uri)
                shelfPlans[plan.token] = plan
                LanArchivePreview(
                    plan.token,
                    "书架备份",
                    count = plan.rows.size,
                    existing = plan.hasConflicts,
                    decisions = listOf(LanTransferDecision.RESTORE_SHELF),
                )
            }

            LanTransferKind.ORIGINAL -> originalPreview(uri)

            LanTransferKind.BOOK, LanTransferKind.READING_DATA -> bookPreview(kind, uri)
        }
        known[preview.token] = Known(kind, preview)
        return preview
    }

    private suspend fun sourcePreview(uri: String): LanArchivePreview {
        val value = sources.prepare(uri)
        return LanArchivePreview(
            value.id,
            "书源备份",
            existing = value.entries.any { it.existing },
            compatible = true,
            added = value.added,
            changed = value.changed,
            count = value.entries.size,
            decisions = if (value.changed > 0) {
                listOf(
                    LanTransferDecision.KEEP_SOURCES,
                    LanTransferDecision.UPDATE_SOURCES,
                )
            } else {
                listOf(LanTransferDecision.KEEP_SOURCES)
            },
        )
    }

    private suspend fun bookPreview(kind: LanTransferKind, uri: String): LanArchivePreview {
        val value = exports.prepareReadingBackup(uri)
        val expected = if (kind == LanTransferKind.BOOK) BookBackupContent.FULL else BookBackupContent.READING_DATA
        if (value.content != expected) {
            exports.discardReadingBackup(value.token)
            error("备份内容类型不符，请选择${if (value.content == BookBackupContent.FULL) "完整图书" else "阅读数据"}后重新传送")
        }
        val decisions = when {
            value.conflict && value.existingCompatible ->
                listOf(LanTransferDecision.MERGE_NOTES, LanTransferDecision.REPLACE_READING_DATA)

            !value.conflict && value.content == BookBackupContent.FULL -> listOf(LanTransferDecision.ADD_NEW)

            else -> emptyList()
        }
        return LanArchivePreview(
            value.token, value.title, value.author,
            value.conflict || value.candidates.isNotEmpty(), value.existingCompatible,
            bookmarks = value.bookmarks, highlights = value.highlights, cachedChapters = value.cachedChapters,
            totalChapters = value.totalChapters, decisions = decisions,
        )
    }

    private suspend fun originalPreview(uri: String): LanArchivePreview {
        val value = publications.prepare(uri)
        val title = when (value) {
            is LocalPublicationPreview.Epub -> value.title
            is LocalPublicationPreview.Text -> value.value.fileName
            is LocalPublicationPreview.Pdf -> value.fileName
            is LocalPublicationPreview.Pages -> value.fileName
            is LocalPublicationPreview.Media -> value.title
        }
        val author = (value as? LocalPublicationPreview.Epub)?.author.orEmpty()
        val book = publications.inspectImport(value)
        val existing = if (book != null) {
            book.workCandidates(books.observeReadingRecords().first()).isNotEmpty()
        } else {
            (value as? LocalPublicationPreview.Text)?.value?.bookId != null
        }
        originals[value.token] = value
        return LanArchivePreview(
            value.token,
            title,
            author,
            existing = existing,
            compatible = true,
            decisions = listOf(LanTransferDecision.ADD_NEW),
        )
    }

    override suspend fun commit(kind: LanTransferKind, token: String, decision: LanTransferDecision): LanImportReceipt {
        val value = requireNotNull(known[token]) { "导入预览已失效，请重新预览" }
        require(value.kind == kind && decision in value.preview.decisions) { "预览不支持所选导入方式" }
        val result = when (kind) {
            LanTransferKind.SHELF -> {
                val plan = requireNotNull(shelfPlans[token]) { "书架预览已失效，请重新预览" }
                LanImportReceipt(message = shelves.commitRestore(plan.token, plan.defaults()))
            }

            LanTransferKind.SOURCES -> {
                val mode = when (decision) {
                    LanTransferDecision.KEEP_SOURCES -> SourceBackupRestoreMode.KEEP_EXISTING
                    LanTransferDecision.UPDATE_SOURCES -> SourceBackupRestoreMode.UPDATE_MATCHING
                    else -> error("书源恢复方式无效")
                }
                sources.restore(token, mode).let {
                    LanImportReceipt(added = it.added, updated = it.updated, safetyId = it.safetyId)
                }
            }

            LanTransferKind.ORIGINAL -> {
                val preview = requireNotNull(originals[token]) { "原件预览已失效，请重新预览" }
                publications.commit(preview, null).let { LanImportReceipt(bookId = it.bookId.value) }
            }

            LanTransferKind.BOOK, LanTransferKind.READING_DATA -> {
                val id = when (decision) {
                    LanTransferDecision.ADD_NEW -> exports.restoreReadingBackup(token, restoreAppearance = false)

                    LanTransferDecision.MERGE_NOTES ->
                        exports.restoreReadingData(token, BookBackupRestoreMode.MERGE_NOTES)

                    LanTransferDecision.REPLACE_READING_DATA ->
                        exports.restoreReadingData(token, BookBackupRestoreMode.REPLACE_READING_DATA)

                    else -> error("图书恢复方式无效")
                }
                LanImportReceipt(bookId = id.value)
            }
        }
        known.remove(token)
        originals.remove(token)
        shelfPlans.remove(token)
        return result
    }

    override suspend fun discard(kind: LanTransferKind, token: String) {
        val value = known[token] ?: return
        require(value.kind == kind)
        when (kind) {
            LanTransferKind.SOURCES -> sources.discard(token)

            LanTransferKind.SHELF -> {
                shelfPlans.remove(token)
                shelves.discardRestore(token)
            }

            LanTransferKind.ORIGINAL -> originals[token]?.let { publications.discard(it) }

            LanTransferKind.BOOK, LanTransferKind.READING_DATA -> exports.discardReadingBackup(token)
        }
        known.remove(token)
        originals.remove(token)
    }

    private companion object {
        const val MAX_SELECTED_SOURCES = 500
    }
}
