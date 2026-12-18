package io.shenread.core.data.repository

import android.content.Context
import android.net.Uri
import androidx.room.withTransaction
import com.google.gson.Gson
import dagger.hilt.android.qualifiers.ApplicationContext
import io.shenread.core.common.di.IoDispatcher
import io.shenread.core.contracts.repository.*
import io.shenread.core.data.localbook.LocalBookBackup
import io.shenread.core.data.mapper.ChapterBodyCache
import io.shenread.core.data.mapper.contentCacheKey
import io.shenread.core.data.mapper.toBook
import io.shenread.core.database.ShenReadDatabase
import io.shenread.core.database.entity.*
import io.shenread.core.model.book.*
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

internal data class BookReadingArchive(
    val createdAt: Long = System.currentTimeMillis(),
    val book: BookEntity,
    val onShelf: Boolean = true,
    val archived: Boolean = false,
    val bookmarks: List<BookmarkEntity>,
    val highlights: List<HighlightEntity>,
    val position: ReadingPositionEntity?,
    val payload: String?,
    val chapters: List<BookChapterEntity>,
    val bodies: Map<Int, String>,
    val overrides: List<ChapterSourceOverride>,
    val hashes: Map<String, String>,
    val appearance: ArchivedReadingAppearance,
    val images: List<ArchivedComicPage>,
    val totalImages: Int,
    val totalChapters: Int,
    val content: BookBackupContent = BookBackupContent.FULL,
    val contentIdentity: String? = null,
    val chapterFingerprints: Map<Int, String> = emptyMap(),
    val epubRevisions: List<String> = emptyList(),
    val sessions: List<ReadingSessionEntity> = emptyList(),
)

@Singleton
class BookReadingBackupRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val database: ShenReadDatabase,
    private val books: BookRepository,
    private val local: ManagedLocalBookRepository,
    private val publications: ManagedLocalPublicationRepository,
    private val covers: BookCoverRepository,
    private val sources: ChapterSourceRepository,
    private val content: CachedBookSearchContentRepository,
    private val appearance: ReadingBackupAppearance,
    private val comics: ReadingBackupComics,
    private val readingData: BookReadingDataBackups,
    private val epubBackups: ReadingBackupEpub,
    @IoDispatcher private val io: CoroutineDispatcher,
) {
    private val gson = Gson()
    private data class Staged(val directory: File, val archive: BookReadingArchive)
    private val staged = ConcurrentHashMap<String, Staged>()
    private val restoreLock = Mutex()
    private val journal get() = File(context.filesDir, "reading-restore-pending")
    private val startedAt = System.currentTimeMillis()

    suspend fun export(id: BookId, target: File, partial: Boolean = false, progress: (String) -> Unit) =
        withContext(io) {
            local.flushPosition(id)
            val directory = Files.createTempDirectory(context.cacheDir.toPath(), "reading-backup-").toFile()
            try {
                val book = requireNotNull(database.bookDao().getByUrl(id.value)) { "图书不存在" }
                val publication = database.localPublicationDao().get(id.value)
                val originalDocument = database.localDocumentDao().get(id.value)
                val isLocal = book.origin.startsWith("loc_book")
                val snapshot = if (!isLocal && book.type == BookType.TEXT.sourceValue) content.snapshot(id) else null
                val cacheMetadata = database.chapterDao().searchCacheMetadata(id.value)
                val originalOverrides = sources.backup(id)
                val extension = publication?.fileName?.substringAfterLast('.', "bin")?.lowercase(java.util.Locale.ROOT)
                val payload = if (isLocal) "payload." + (extension ?: "zip") else null
                if (payload != null) {
                    val uri = Uri.fromFile(File(directory, payload)).toString()
                    if (publication != null) publications.exportOriginal(id, uri) else local.export(id, uri)
                }
                val cached = snapshotCached(book, directory, partial, progress)
                val profile = appearance.snapshot(id, directory)
                val epubRevisions = epubBackups.snapshot(id, directory)
                appearance.validate(profile, directory)
                covers.asset(id)?.copyTo(File(directory, "cover.jpg"))
                val assets = directory.listFiles().orEmpty().associateBy { it.name }
                val coroutine = currentCoroutineContext()
                val hashes = assets.mapValues { ReadingArchiveFiles.hash(it.value, coroutine::ensureActive) }
                val archive = database.withTransaction {
                    BookReadingArchive(
                        book = book,
                        onShelf = database.bookshelfDao().get(id.value)?.onShelf ?: true,
                        archived = database.bookshelfDao().get(
                            id.value,
                        )?.archived ?: false,
                        bookmarks = database.bookmarkDao().getByBook(id.value),
                        highlights = database.highlightDao().getByBook(
                            id.value,
                        ),
                        position = database.localDocumentDao().position(id.value),
                        payload = payload,
                        chapters = cached.chapters,
                        bodies = cached.bodies,
                        overrides = sources.backup(id),
                        hashes = hashes,
                        appearance = profile, images = cached.images, totalImages = cached.totalImages,
                        totalChapters = chapterCount(publication, book, cached.chapters),
                        contentIdentity = readingData.identity(id),
                        chapterFingerprints = if (isLocal) emptyMap() else readingData.fingerprints(id),
                        epubRevisions = epubRevisions,
                        sessions = database.readingSessionDao().byBook(id.value),
                    )
                }
                require(snapshot == null || content.isCurrent(snapshot)) { "备份期间正文或书源已变化，请重试" }
                require(archive.overrides == originalOverrides && sources.backup(id) == originalOverrides) {
                    "备份期间章节来源已变化，请重试"
                }
                val sameChapters = database.chapterDao().getChapters(id.value) == cached.chapters
                val sameCache = database.chapterDao().searchCacheMetadata(id.value) == cacheMetadata
                require(isLocal || (sameChapters && sameCache)) { "备份期间缓存已变化，请重试" }
                require(
                    database.bookDao().getByUrl(id.value) == book &&
                        database.localDocumentDao().get(id.value) == originalDocument &&
                        database.localPublicationDao().get(id.value) == publication,
                ) { "备份期间图书已变化，请重试" }
                require(archive.contentIdentity == readingData.identity(id)) { "备份期间正文已变化，请重试" }
                validateManifest(archive)
                epubBackups.validate(archive, directory)
                val metadata = ReadingArchiveCodec.encode(archive)
                ReadingArchiveFiles.write(target, metadata, assets, coroutine::ensureActive)
            } finally {
                directory.deleteRecursively()
            }
        }

    private data class CachedArchive(
        val chapters: List<BookChapterEntity>,
        val bodies: Map<Int, String>,
        val images: List<ArchivedComicPage>,
        val totalImages: Int,
    )

    private fun chapterCount(
        publication: LocalPublicationEntity?,
        book: BookEntity,
        chapters: List<BookChapterEntity>,
    ): Int = publication?.pageCount ?: if (book.origin.startsWith("loc_book")) {
        book.totalChapterCount
    } else {
        chapters.count { !it.isVolume }
    }

    private suspend fun snapshotCached(
        book: BookEntity,
        directory: File,
        partial: Boolean,
        progress: (String) -> Unit,
    ): CachedArchive {
        if (book.origin.startsWith("loc_book")) return CachedArchive(emptyList(), emptyMap(), emptyList(), 0)
        val id = BookId(book.bookUrl)
        val chapters = database.chapterDao().getChapters(id.value)
        val bodies = linkedMapOf<Int, String>()
        val images = mutableListOf<ArchivedComicPage>()
        var totalImages = 0
        for (chapter in chapters.filterNot { it.isVolume }) {
            currentCoroutineContext().ensureActive()
            val key = contentCacheKey(id, chapter.chapterIndex)
            val length = database.chapterDao().contentByteLength(key)
            require(length == null || length <= ReadingArchiveFiles.METADATA_LIMIT) { "单章缓存超过 8 MiB" }
            val cached = database.chapterDao().getContent(key) ?: continue
            require(cached.content.length <= ReadingArchiveFiles.METADATA_LIMIT) { "单章缓存过大" }
            when (val body = ChapterBodyCache.decode(cached.content)) {
                is ChapterBody.Images -> {
                    require(book.type == BookType.IMAGE.sourceValue) { "备份正文类型不符" }
                    totalImages += body.urls.size
                    images += comics.snapshot(id, chapter.chapterIndex, body, directory, progress)
                }

                is ChapterBody.Text -> require(book.type == BookType.TEXT.sourceValue) { "备份正文类型不符" }

                else -> error("此类媒体暂不支持阅读备份")
            }
            val name = "chapter-" + chapter.chapterIndex + ".txt"
            File(directory, name).writeText(cached.content, Charsets.UTF_8)
            bodies[chapter.chapterIndex] = name
            progress("正在备份已缓存正文 " + bodies.size + " 章")
            require(directory.listFiles().orEmpty().sumOf { it.length() } <= ReadingArchiveFiles.TOTAL_LIMIT) {
                "阅读备份超过 1 GiB，请按卷导出"
            }
        }
        require(bodies.isNotEmpty()) { "尚无可阅读正文，请先下载章节" }
        require(partial || (bodies.size == chapters.count { !it.isVolume } && images.size == totalImages)) {
            "正文或漫画图片尚未全部下载，请选择仅导出缓存或先下载全书"
        }
        require(book.type != BookType.IMAGE.sourceValue || images.isNotEmpty()) { "没有已下载漫画图片" }
        return CachedArchive(chapters, bodies, images, totalImages)
    }

    /** Copy once, verify all assets, then keep a private staged token for the preview. */
    suspend fun prepare(uri: String): ReadingBackupPreview {
        var token: String? = null
        try {
            return prepareOnIo(uri) { token = it }
        } finally {
            if (!currentCoroutineContext().isActive) withContext(NonCancellable + io) { token?.let { discard(it) } }
        }
    }

    @Suppress("TooGenericExceptionCaught")
    private suspend fun prepareOnIo(uri: String, ready: (String) -> Unit): ReadingBackupPreview = withContext(io) {
        val directory = Files.createTempDirectory(context.cacheDir.toPath(), "reading-restore-").toFile()
        try {
            val file = File(directory, "input.lgrb")
            val coroutine = currentCoroutineContext()
            context.contentResolver.openInputStream(Uri.parse(uri)).use { input ->
                requireNotNull(input) { "无法读取备份" }
                file.outputStream().use {
                    ReadingArchiveFiles.copy(input, it, ReadingArchiveFiles.ARCHIVE_LIMIT) { coroutine.ensureActive() }
                }
            }
            val archive = ReadingArchiveCodec.decode(ReadingArchiveFiles.metadata(file))
            ReadingArchiveFiles.extract(file, directory, archive.hashes) { coroutine.ensureActive() }
            validateManifest(archive)
            appearance.validate(archive.appearance, directory)
            validateBodies(archive, directory)
            epubBackups.validate(archive, directory)
            val token = UUID.randomUUID().toString()
            val preview = preview(token, archive, directory)
            coroutine.ensureActive()
            staged[token] = Staged(directory, archive)
            ready(token)
            preview
        } catch (error: Exception) {
            directory.deleteRecursively()
            throw error
        }
    }

    internal fun stagedBookId(token: String): String =
        requireNotNull(staged[token]) { "备份预览已失效，请重新选择文件" }.archive.book.bookUrl

    suspend fun discard(token: String) = withContext(NonCancellable + io) {
        staged.remove(token)?.directory?.deleteRecursively()
        Unit
    }

    suspend fun restore(uri: String, restoreAppearance: Boolean = false): BookId {
        val preview = prepare(uri)
        return try {
            restoreStaged(preview.token, restoreAppearance)
        } finally {
            discard(preview.token)
        }
    }

    /** Room publishes book, chapters and records together; files/preferences have a recovery journal. */
    @Suppress("TooGenericExceptionCaught")
    suspend fun restoreStaged(token: String, restoreAppearance: Boolean): BookId = withContext(io) {
        restoreLock.withLock {
            recoverPending()
            val value = requireNotNull(staged.remove(token)) { "备份预览已失效，请重新选择文件" }
            val archive = value.archive
            val directory = value.directory
            val id = BookId(archive.book.bookUrl)
            var created: BookId? = null
            var prepared: LocalPublicationPreview? = null
            try {
                require(books.getBook(id) == null) { "书架已有此书，当前进度与标注已保留；请先另行备份或移除当前书籍" }
                require(archive.content == BookBackupContent.FULL) { "此备份仅含阅读数据，请先导入原书" }
                val expanded = archive.hashes.keys.sumOf { File(directory, it).length() }
                require(context.filesDir.usableSpace >= expanded + ReadingArchiveFiles.METADATA_LIMIT) {
                    "存储空间不足，无法恢复图书及阅读资源"
                }
                archive.payload?.let { name ->
                    validateLocalPayload(archive, File(directory, name))
                    prepared = publications.prepare(Uri.fromFile(File(directory, name)).toString())
                }
                val coroutine = currentCoroutineContext()
                val restore: suspend (BookId) -> Unit = { imported ->
                    require(imported == id) { "备份原件与书籍身份不符" }
                    coroutine.ensureActive()
                    val cover = if (archive.payload != null) books.getBook(id)?.coverUrl else archive.book.coverUrl
                    books.upsert(archive.book.toBook().copy(coverUrl = cover, customCoverUrl = null, groupId = 0))
                    database.bookshelfDao().put(
                        BookshelfEntryEntity(id.value, onShelf = archive.onShelf, archived = archive.archived),
                    )
                    comics.restore(id, archive.images, directory)
                    epubBackups.restore(id, archive, directory)
                    restoreRecords(id, archive, directory)
                    File(directory, "cover.jpg").takeIf { it.isFile }?.let { covers.restoreInTransaction(id, it) }
                    if (restoreAppearance) {
                        appearance.restore(id, archive.appearance, directory)
                    } else {
                        appearance.clear(id)
                    }
                    coroutine.ensureActive()
                }
                covers.withReadingRestore {
                    if (prepared != null) {
                        publications.commitWithReceipt(requireNotNull(prepared), null, restore) {
                            created = it
                            writeJournal(it)
                        }
                    } else {
                        database.withTransaction {
                            require(database.bookDao().getByUrl(id.value) == null) { "此书已存在，恢复不会覆盖已有内容" }
                            require(!archive.book.origin.startsWith("loc_book")) { "备份缺少原件" }
                            books.upsert(archive.book.toBook().copy(customCoverUrl = null, groupId = 0))
                            created = id
                            writeJournal(id)
                            restore(id)
                        }
                    }
                }
                withContext(NonCancellable) { check(!journal.exists() || journal.delete()) { "无法清理恢复任务记录" } }
                id
            } catch (error: Exception) {
                try {
                    withContext(NonCancellable) {
                        // Never remove an independently imported duplicate.
                        created?.takeIf { database.bookDao().getByUrl(it.value) == null }?.let {
                            appearance.clear(it)
                            comics.remove(it)
                            covers.removeOrphans()
                            publications.removeOrphans()
                            local.removeOrphans()
                        }
                        journal.delete()
                    }
                } catch (rollback: Exception) {
                    error.addSuppressed(rollback)
                }
                throw error
            } finally {
                withContext(NonCancellable) { prepared?.let { publications.discard(it) } }
                directory.deleteRecursively()
            }
        }
    }

    /** A committed Room transaction is complete; otherwise discard its external profile/assets. */
    suspend fun recover() = withContext(io) {
        restoreLock.withLock {
            recoverPending()
            context.cacheDir.listFiles().orEmpty().filter {
                it.isDirectory && it.lastModified() < startedAt &&
                    (it.name.startsWith("reading-restore-") || it.name.startsWith("reading-backup-"))
            }.forEach { it.deleteRecursively() }
        }
    }

    private suspend fun recoverPending() {
        if (!journal.isFile) return
        val id = BookId(journal.readText(Charsets.UTF_8))
        if (database.bookDao().getByUrl(id.value) == null) {
            appearance.clear(id)
            comics.remove(id)
            covers.removeOrphans()
            publications.removeOrphans()
            local.removeOrphans()
        }
        check(journal.delete()) { "无法清理上次未完成的恢复任务，请重试" }
    }

    private fun writeJournal(id: BookId) {
        val atomic = android.util.AtomicFile(journal)
        val output = atomic.startWrite()
        output.write(id.value.toByteArray(Charsets.UTF_8))
        atomic.finishWrite(output)
    }

    private suspend fun preview(token: String, archive: BookReadingArchive, directory: File): ReadingBackupPreview {
        val profile = appearance.decode(archive.appearance)
        val candidates = archive.book.toBook().workCandidates(books.observeReadingRecords().first())
        val compatible = candidates.filter { readingData.compatible(archive.retarget(it.book.id)) }
            .map { it.book.id }.toSet()
        return ReadingBackupPreview(
            token, archive.book.name, archive.book.author, archive.payload != null,
            if (archive.payload != null) archive.totalChapters else archive.bodies.size, archive.totalChapters,
            archive.images.size,
            archive.totalImages - archive.images.size,
            archive.bookmarks.size,
            archive.highlights.size,
            "cover.jpg" in archive.hashes, archive.appearance.followedGlobal, archive.appearance.fontName,
            profile.background?.name, archive.hashes.keys.sumOf { File(directory, it).length() },
            books.getBook(BookId(archive.book.bookUrl)) != null,
            createdAt = archive.createdAt,
            content = archive.content,
            existingCompatible = readingData.compatible(archive),
            candidates = candidates,
            compatibleTargets = compatible,
        )
    }

    private fun validateBodies(archive: BookReadingArchive, directory: File) {
        for ((index, name) in archive.bodies) {
            val file = File(directory, name)
            require(file.length() <= ReadingArchiveFiles.METADATA_LIMIT) { "备份单章正文过大" }
            when (val body = ChapterBodyCache.decode(file.readText(Charsets.UTF_8))) {
                is ChapterBody.Text -> require(archive.book.type == BookType.TEXT.sourceValue) { "备份正文类型不符" }

                is ChapterBody.Images -> {
                    require(archive.book.type == BookType.IMAGE.sourceValue) { "备份正文类型不符" }
                    require(archive.images.filter { it.chapter == index }.all { it.page in body.urls.indices }) {
                        "备份漫画页序与正文不符"
                    }
                }

                else -> error("备份正文类型无效")
            }
        }
    }

    private suspend fun validateLocalPayload(archive: BookReadingArchive, payload: File) {
        val coroutine = currentCoroutineContext()
        if (archive.payload?.endsWith(".zip") == true && archive.book.origin == "loc_book") {
            val metadata = java.util.zip.ZipFile(payload).use { zip ->
                val entry = requireNotNull(zip.getEntry("backup.json")) { "TXT 备份缺少元数据" }
                require(entry.size in 0..ReadingArchiveFiles.METADATA_LIMIT) { "TXT 备份元数据过大" }
                val output = java.io.ByteArrayOutputStream()
                zip.getInputStream(entry).use {
                    ReadingArchiveFiles.copy(it, output, ReadingArchiveFiles.METADATA_LIMIT, coroutine::ensureActive)
                }
                gson.fromJson(output.toString(Charsets.UTF_8.name()), LocalBookBackup.Snapshot::class.java)
            }
            require(metadata.book.bookUrl == archive.book.bookUrl) { "TXT 备份书籍身份不符" }
            require(database.localDocumentDao().byHash(metadata.document.rawHash) == null) { "此原件已经导入，不能覆盖" }
        } else {
            require(database.localPublicationDao().byHash(ReadingArchiveFiles.hash(payload)) == null) { "此原件已经导入，不能覆盖" }
        }
    }

    private suspend fun restoreRecords(id: BookId, archive: BookReadingArchive, directory: File) {
        database.withTransaction {
            if (archive.payload ==
                null
            ) {
                database.chapterDao().upsertChapters(archive.chapters.map { it.copy(bookUrl = id.value) })
            }
            sources.restore(id, archive.overrides)
            for ((index, name) in archive.bodies) {
                require(name in archive.hashes) { "备份正文缺失" }
                require(File(directory, name).length() <= ReadingArchiveFiles.METADATA_LIMIT) { "备份单章正文过大" }
                val raw = File(directory, name).readText(Charsets.UTF_8)
                val body = ChapterBodyCache.decode(raw)
                val value = if (body is ChapterBody.Images) {
                    ChapterBodyCache.encode(comics.portable(body, index, archive.images))
                } else {
                    raw
                }
                database.chapterDao().upsertContent(
                    ChapterContentEntity(
                        contentCacheKey(id, index),
                        id.value,
                        index,
                        value,
                        System.currentTimeMillis(),
                    ),
                )
            }
            readingData.mergeNotes(archive)
            archive.sessions.forEach { session ->
                database.readingSessionDao().upsert(session.copy(bookId = id.value))
            }
            archive.position?.let { position ->
                // Pixel scroll offsets do not transfer between different screens.
                val restored = if (archive.payload == null && archive.book.type == BookType.IMAGE.sourceValue) {
                    val locator = gson.fromJson(position.locatorJson, ReadingLocator::class.java)
                    position.copy(locatorJson = gson.toJson(locator.copy(offsetInChapter = 0)))
                } else {
                    position
                }
                database.localDocumentDao().savePosition(restored.copy(bookUrl = id.value))
            }
        }
    }
    private fun validateManifest(archive: BookReadingArchive) {
        require(archive.book.bookUrl.isNotBlank() && archive.book.bookUrl.length <= MAX_BOOK_ID) { "备份书籍标识无效" }
        validateContentMode(archive)
        require(archive.totalChapters in 0..MAX_RECORDS && archive.totalImages >= archive.images.size) { "备份目录统计无效" }
        require(
            archive.images.size <= MAX_RECORDS && archive.images.map { it.chapter to it.page }.distinct().size ==
                archive.images.size,
        ) { "备份漫画页序无效" }
        require(
            archive.images.all {
                it.chapter in archive.bodies && it.page >= 0 &&
                    it.asset in archive.hashes && it.asset.matches(Regex("image-[0-9a-f]{64}[.]img")) &&
                    archive.hashes[it.asset] == it.asset.removePrefix("image-").removeSuffix(".img")
            },
        ) { "备份漫画图片缺失" }
        require(archive.payload == null || archive.payload in archive.hashes) { "备份原件缺失" }
        require(archive.bodies.values.all { it in archive.hashes }) { "备份正文缺失" }
        val indices = archive.chapters.map { it.chapterIndex }.toSet()
        require(indices.size == archive.chapters.size && indices.all { it >= 0 }) { "备份目录无效" }
        require(archive.bodies.keys.all { it in indices }) { "备份正文与目录不匹配" }
        require(
            archive.bookmarks.size <= MAX_RECORDS && archive.highlights.size <= MAX_RECORDS &&
                archive.chapters.size <= MAX_RECORDS && archive.overrides.size <= MAX_RECORDS &&
                archive.sessions.size <= MAX_RECORDS && archive.sessions.all { it.durationMs >= 0 },
        ) { "备份阅读数据过多" }
        archive.bookmarks.forEach { BookmarkSourceMappings.decode(it.sourceMappingsJson) }
        val referenced = archive.bookmarks.map { it.chapterIndex } + archive.highlights.map { it.chapterIndex } +
            listOfNotNull(
                archive.position?.let {
                    gson.fromJson(it.locatorJson, ReadingLocator::class.java).chapterIndex
                },
            )
        if (!archive.book.origin.startsWith("loc_book")) {
            require(
                archive.chapterFingerprints.keys == referenced.toSet() &&
                    archive.chapterFingerprints.values.all { it == "missing" || it.matches(Regex("[a-f0-9]{64}")) },
            ) {
                "备份阅读位置的正文版本记录无效"
            }
        }
    }

    suspend fun exportReadingData(id: BookId, target: File) = withContext(io) {
        local.flushPosition(id)
        validateManifest(readingData.export(id, target))
        Unit
    }

    private fun validateContentMode(archive: BookReadingArchive) {
        require(BookType.entries.any { it.sourceValue == archive.book.type }) { "备份类型不支持" }
        if (archive.content == BookBackupContent.READING_DATA) {
            require(archive.payload == null && archive.bodies.isEmpty()) { "阅读数据备份不应包含正文" }
        } else {
            require(
                archive.payload != null ||
                    archive.book.type in setOf(BookType.TEXT.sourceValue, BookType.IMAGE.sourceValue),
            ) {
                "此网络资源没有可移植的完整正文，请备份阅读数据或导出原件"
            }
            require(archive.payload != null || archive.bodies.isNotEmpty()) { "备份缺少可阅读正文" }
        }
    }

    suspend fun history(): List<BookBackupHistory> = withContext(io) { readingData.history() }
    suspend fun prepareHistory(id: String): ReadingBackupPreview =
        prepare(withContext(io) { Uri.fromFile(readingData.historyFile(id)).toString() })
    internal fun historyFile(id: String): File = readingData.historyFile(id)

    suspend fun restoreReadingData(token: String, mode: BookBackupRestoreMode): BookId = withContext(io) {
        val value = requireNotNull(staged[token]) { "备份预览已失效，请重新选择文件" }
        restoreReadingDataTo(token, BookId(value.archive.book.bookUrl), mode)
    }

    suspend fun restoreReadingDataTo(token: String, target: BookId, mode: BookBackupRestoreMode): BookId =
        restoreReadingDataSelected(token, target, BookReadingRestoreOptions(mode))

    suspend fun restoreReadingDataSelected(
        token: String,
        targetId: BookId?,
        options: BookReadingRestoreOptions,
    ): BookId = withContext(io) {
        restoreLock.withLock {
            val value = requireNotNull(staged.remove(token)) { "备份预览已失效，请重新选择文件" }
            try {
                val target = targetId ?: BookId(value.archive.book.bookUrl)
                val candidates = value.archive.book.toBook().workCandidates(books.observeReadingRecords().first())
                require(candidates.any { it.book.id == target }) { "恢复目标已变化，请重新预览" }
                readingData.restore(value.archive.retarget(target), options)
            } finally {
                value.directory.deleteRecursively()
            }
        }
    }
    private companion object {
        const val MAX_RECORDS = 20_000
        const val MAX_BOOK_ID = 2048
    }
}
