package io.shenread.core.data.repository

import android.content.Context
import android.net.Uri
import dagger.hilt.android.qualifiers.ApplicationContext
import io.shenread.core.common.di.IoDispatcher
import io.shenread.core.contracts.repository.*
import io.shenread.core.database.ShenReadDatabase
import io.shenread.core.model.book.*
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject

class ManagedBookExportRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val books: BookRepository,
    private val publications: LocalPublicationRepository,
    private val database: ShenReadDatabase,
    private val text: BookExportContent,
    private val comic: BookExportComic,
    private val backups: BookReadingBackupRepository,
    @IoDispatcher private val io: CoroutineDispatcher,
) : BookExportRepository {
    override suspend fun inspect(id: BookId): BookExportInfo = withContext(io) {
        val book = requireNotNull(books.getBook(id)) { "图书已不存在" }
        val publication = database.localPublicationDao().get(id.value)
        val name = book.name.replace(Regex("[\\/:*?\"<>|]"), "_").take(100).ifBlank { "图书" }
        val options = mutableListOf<BookExportOption>()
        val (cached, total) = if (publication != null) {
            options += BookExportOption(BookExportKind.ORIGINAL, publication.fileName, "application/octet-stream")
            publication.pageCount to publication.pageCount
        } else {
            val chapters = database.chapterDao().getChapters(id.value).filterNot { it.isVolume }
            val indices = chapters.map { it.chapterIndex }.toSet()
            val available = if (book.isLocal) {
                chapters.size
            } else {
                database.chapterDao().searchCacheMetadata(id.value)
                    .count { it.chapterIndex in indices }
            }
            if (book.type == BookType.TEXT) {
                options += BookExportOption(BookExportKind.TXT, name + ".txt", "text/plain")
                options += BookExportOption(BookExportKind.EPUB, name + ".epub", "application/epub+zip")
            } else if (book.type == BookType.IMAGE) {
                options += BookExportOption(BookExportKind.CBZ, name + ".cbz", "application/zip")
            }
            available to chapters.size
        }
        if (book.isLocal || book.type in setOf(BookType.TEXT, BookType.IMAGE)) {
            options += BookExportOption(BookExportKind.READING_BACKUP, name + ".lgrb", "application/zip")
        }
        options += BookExportOption(BookExportKind.READING_DATA_BACKUP, name + "-阅读数据.lgrb", "application/zip")
        BookExportInfo(options, cached, total, book.isLocal)
    }

    // SAF providers can throw arbitrary exceptions; delete the incomplete destination and always rethrow.
    @Suppress("TooGenericExceptionCaught")
    override suspend fun export(
        id: BookId,
        kind: BookExportKind,
        destination: String,
        applyReplacements: Boolean,
        allowPartial: Boolean,
        onProgress: (String) -> Unit,
    ) = withContext(io) {
        val info = inspect(id)
        require(info.options.any { it.kind == kind }) { "此图书不支持所选导出方式" }
        require(
            kind != BookExportKind.READING_BACKUP || info.isLocal || allowPartial ||
                info.cachedChapters == info.totalChapters,
        ) { "正文尚未全部缓存，请选择仅导出缓存或先下载全书" }
        val staged = File.createTempFile("book-export-", ".part", context.cacheDir)
        try {
            val stagedUri = Uri.fromFile(staged).toString()
            when (kind) {
                BookExportKind.ORIGINAL -> publications.exportOriginal(id, stagedUri)

                BookExportKind.READING_BACKUP -> backups.export(id, staged, allowPartial, onProgress)

                BookExportKind.READING_DATA_BACKUP -> backups.exportReadingData(id, staged)

                BookExportKind.TXT, BookExportKind.EPUB -> text.write(
                    id,
                    kind,
                    staged,
                    applyReplacements,
                    allowPartial,
                    onProgress,
                )

                BookExportKind.CBZ -> comic.write(id, staged, allowPartial, onProgress)
            }
            currentCoroutineContext().ensureActive()
            onProgress("正在写入所选位置")
            try {
                copyDestination(staged, destination)
            } catch (error: Exception) {
                // CreateDocument owns a new destination. Never leave a cancelled partial archive presented as complete.
                runCatching { context.contentResolver.delete(Uri.parse(destination), null, null) }
                throw error
            }
        } finally {
            staged.delete()
        }
    }
    private suspend fun copyDestination(staged: File, destination: String) {
        context.contentResolver.openOutputStream(Uri.parse(destination), "wt").use { output ->
            requireNotNull(output) { "无法写入所选位置" }
            staged.inputStream().use { input ->
                val buffer = ByteArray(64 * 1024)
                var count = input.read(buffer)
                while (count >= 0) {
                    currentCoroutineContext().ensureActive()
                    output.write(buffer, 0, count)
                    count = input.read(buffer)
                }
            }
        }
    }
    override suspend fun restoreBackup(uri: String): BookId = backups.restore(uri)
    override suspend fun prepareReadingBackup(uri: String): ReadingBackupPreview = backups.prepare(uri)
    override suspend fun restoreReadingBackup(token: String, restoreAppearance: Boolean): BookId =
        backups.restoreStaged(token, restoreAppearance)
    override suspend fun discardReadingBackup(token: String) = backups.discard(token)
    override suspend fun restoreReadingData(token: String, mode: BookBackupRestoreMode): BookId =
        backups.restoreReadingData(token, mode)

    override suspend fun restoreReadingDataTo(token: String, target: BookId, mode: BookBackupRestoreMode): BookId =
        backups.restoreReadingDataTo(token, target, mode)

    override suspend fun restoreReadingDataSelected(
        token: String,
        target: BookId?,
        options: BookReadingRestoreOptions,
    ): BookId = backups.restoreReadingDataSelected(token, target, options)
    override suspend fun backupHistory(): List<BookBackupHistory> = backups.history()
    override suspend fun prepareBackupHistory(id: String): ReadingBackupPreview = backups.prepareHistory(id)

    @Suppress("TooGenericExceptionCaught") // A newly selected SAF destination must not retain an incomplete archive.
    override suspend fun exportBackupHistory(id: String, destination: String) = withContext(io) {
        val file = backups.historyFile(id)
        try {
            copyDestination(file, destination)
        } catch (error: Exception) {
            runCatching { context.contentResolver.delete(Uri.parse(destination), null, null) }
            throw error
        }
    }
}
