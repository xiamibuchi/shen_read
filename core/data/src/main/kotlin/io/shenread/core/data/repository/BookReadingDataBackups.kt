package io.shenread.core.data.repository

import android.content.Context
import androidx.room.withTransaction
import dagger.hilt.android.qualifiers.ApplicationContext
import io.shenread.core.database.ShenReadDatabase
import io.shenread.core.model.book.*
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import java.util.UUID
import javax.inject.Inject

/** Reading-data archives need no cached body. Restoring them never imports a source or changes a body. */
class BookReadingDataBackups @Inject constructor(
    @ApplicationContext private val context: Context,
    private val database: ShenReadDatabase,
    private val local: ManagedLocalBookRepository,
    private val epub: ReadingBackupEpub,
    private val appearance: ReadingBackupAppearance,
    private val sources: ChapterSourceRepository,
) {
    private val historyRoot get() = File(context.filesDir, "reading-backup-history")

    internal suspend fun identity(id: BookId): String? = database.localDocumentDao().get(id.value)?.revision
        ?: epub.identity(id) ?: database.localPublicationDao().get(id.value)?.rawHash

    internal suspend fun fingerprints(id: BookId): Map<Int, String> {
        val gson = com.google.gson.Gson()
        val indices = database.bookmarkDao().getByBook(id.value).map { it.chapterIndex } +
            database.highlightDao().getByBook(id.value).map { it.chapterIndex } +
            listOfNotNull(
                database.localDocumentDao().position(id.value)?.let {
                    gson.fromJson(it.locatorJson, ReadingLocator::class.java).chapterIndex
                },
            )
        return indices.distinct().associateWith { index ->
            val body = database.chapterDao().getContent(io.shenread.core.data.mapper.contentCacheKey(id, index))
            body?.content?.let(::digest) ?: "missing"
        }
    }

    internal suspend fun compatible(archive: BookReadingArchive): Boolean {
        val id = BookId(archive.book.bookUrl)
        val book = database.bookDao().getByUrl(id.value) ?: return false
        if (book.type != archive.book.type || book.origin != archive.book.origin) return false
        if (book.origin.startsWith("loc_book")) {
            return archive.contentIdentity != null && archive.contentIdentity == identity(id)
        }
        if (book.sourceBookUrl != archive.book.sourceBookUrl || sources.backup(id) != archive.overrides) return false
        val chapters = database.chapterDao().getChapters(id.value).associateBy { it.chapterIndex }
        return archive.chapterFingerprints.all { (index, hash) ->
            hash != "missing" && chapters[index] == archive.chapters.find { it.chapterIndex == index } &&
                database.chapterDao().getContent(io.shenread.core.data.mapper.contentCacheKey(id, index))
                    ?.content?.let(::digest) == hash
        }
    }

    internal suspend fun export(id: BookId, target: File): BookReadingArchive {
        val directory = Files.createTempDirectory(context.cacheDir.toPath(), "reading-backup-").toFile()
        try {
            val profile = appearance.snapshot(id, directory)
            val assets = directory.listFiles().orEmpty().associateBy { it.name }
            val coroutine = currentCoroutineContext()
            val hashes = assets.mapValues { ReadingArchiveFiles.hash(it.value, coroutine::ensureActive) }
            val archive = database.withTransaction {
                val book = requireNotNull(database.bookDao().getByUrl(id.value)) { "图书已不存在" }
                BookReadingArchive(
                    book = book, onShelf = database.bookshelfDao().get(id.value)?.onShelf ?: true,
                    archived = database.bookshelfDao().get(
                        id.value,
                    )?.archived ?: false,
                    bookmarks = database.bookmarkDao().getByBook(id.value),
                    highlights = database.highlightDao().getByBook(id.value),
                    position = database.localDocumentDao().position(id.value),
                    payload = null, chapters = database.chapterDao().getChapters(id.value),
                    bodies = emptyMap(), overrides = sources.backup(id), hashes = hashes, appearance = profile,
                    images = emptyList(), totalImages = 0, totalChapters = book.totalChapterCount,
                    content = BookBackupContent.READING_DATA, contentIdentity = identity(id),
                    chapterFingerprints = if (book.origin.startsWith("loc_book")) emptyMap() else fingerprints(id),
                )
            }
            ReadingArchiveFiles.write(target, ReadingArchiveCodec.encode(archive), assets, coroutine::ensureActive)
            return archive
        } finally {
            directory.deleteRecursively()
        }
    }

    internal suspend fun restore(archive: BookReadingArchive, mode: BookBackupRestoreMode): BookId =
        restore(archive, BookReadingRestoreOptions(mode))

    internal suspend fun restore(archive: BookReadingArchive, options: BookReadingRestoreOptions): BookId {
        require(options.hasSelection) { "请至少选择一种阅读数据" }
        val id = BookId(archive.book.bookUrl)
        val action: suspend () -> BookId = {
            require(compatible(archive)) { "本机正文或书源版本与备份不一致，请先恢复对应原书，不能直接套用阅读位置" }
            check(historyRoot.isDirectory || historyRoot.mkdirs()) { "无法创建安全副本目录" }
            val key = UUID.randomUUID().toString()
            val temporary = File(historyRoot, "$key.part")
            try {
                val before = export(id, temporary)
                // Publish a durable safety archive before any mutation. Never trim the last usable version here.
                java.io.FileOutputStream(temporary, true).use { it.fd.sync() }
                check(temporary.renameTo(File(historyRoot, "$key.lgrb"))) { "无法保存安全副本，恢复未执行" }
                database.withTransaction {
                    require(compatible(archive) && unchanged(before)) { "准备恢复期间阅读数据已变化，请重新选择备份" }
                    applySelected(archive, options)
                }
                id
            } finally {
                temporary.delete()
            }
        }
        return if (options.progress) {
            local.replacePosition(id, action)
        } else {
            local.flushPosition(id)
            action()
        }
    }

    private suspend fun applySelected(archive: BookReadingArchive, options: BookReadingRestoreOptions) {
        val id = BookId(archive.book.bookUrl)
        if (options.mode == BookBackupRestoreMode.REPLACE_READING_DATA) {
            if (options.bookmarks) {
                database.bookmarkDao().getByBook(id.value).forEach {
                    database.bookmarkDao().deleteById(it.id)
                }
            }
            if (options.highlights) {
                database.highlightDao().getByBook(id.value).forEach {
                    database.highlightDao().deleteById(it.id)
                }
            }
        }
        if (options.progress) {
            database.localDocumentDao().deletePosition(id.value)
            archive.position?.let { database.localDocumentDao().savePosition(it) }
            val current = requireNotNull(database.bookDao().getByUrl(id.value))
            database.bookDao().upsert(
                current.copy(
                    lastReadChapterTitle = archive.book.lastReadChapterTitle,
                    lastReadAt = archive.book.lastReadAt,
                ),
            )
        }
        mergeNotes(
            archive.copy(
                bookmarks = if (options.bookmarks) archive.bookmarks else emptyList(),
                highlights = if (options.highlights) archive.highlights else emptyList(),
            ),
        )
    }

    private suspend fun unchanged(before: BookReadingArchive): Boolean {
        val id = before.book.bookUrl
        return database.bookDao().getByUrl(id) == before.book &&
            database.bookmarkDao().getByBook(id) == before.bookmarks &&
            database.highlightDao().getByBook(id) == before.highlights &&
            database.localDocumentDao().position(id) == before.position &&
            identity(BookId(id)) == before.contentIdentity
    }

    internal suspend fun mergeNotes(archive: BookReadingArchive) {
        val bookmarks = database.bookmarkDao().getByBook(archive.book.bookUrl).toMutableList()
        for (note in archive.bookmarks) {
            if (bookmarks.none {
                    it.copy(id = 0, sourceMappingsJson = null) == note.copy(id = 0, sourceMappingsJson = null) &&
                        BookmarkSourceMappings.decode(it.sourceMappingsJson) ==
                        BookmarkSourceMappings.decode(note.sourceMappingsJson)
                }
            ) {
                database.bookmarkDao().insert(note.copy(id = 0))
                bookmarks += note
            }
        }
        val highlights = database.highlightDao().getByBook(archive.book.bookUrl).toMutableList()
        for (note in archive.highlights) {
            if (highlights.none { it.copy(id = 0) == note.copy(id = 0) }) {
                database.highlightDao().upsert(note.copy(id = 0))
                highlights += note
            }
        }
    }

    internal fun history(): List<BookBackupHistory> = historyRoot.listFiles().orEmpty()
        .filter { it.extension == "lgrb" }.map { file ->
            val archive = ReadingArchiveCodec.decode(ReadingArchiveFiles.metadata(file))
            BookBackupHistory(file.nameWithoutExtension, archive.book.name, archive.createdAt, file.length())
        }.sortedByDescending { it.createdAt }

    internal fun historyFile(id: String): File {
        require(id.matches(Regex("[a-f0-9]{8}(-[a-f0-9]{4}){3}-[a-f0-9]{12}"))) { "安全副本标识无效" }
        return File(historyRoot, "$id.lgrb").also { require(it.isFile) { "安全副本不存在" } }
    }

    private fun digest(value: String): String = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
}
