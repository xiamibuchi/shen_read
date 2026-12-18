package io.shenread.core.data.repository

import androidx.room.withTransaction
import io.shenread.core.common.di.IoDispatcher
import io.shenread.core.contracts.repository.BookRepository
import io.shenread.core.contracts.repository.PrivacyRepository
import io.shenread.core.contracts.repository.RefreshFailure
import io.shenread.core.contracts.repository.RefreshOutcome
import io.shenread.core.data.mapper.savedReadingIndex
import io.shenread.core.data.mapper.toBook
import io.shenread.core.data.mapper.toBookSummary
import io.shenread.core.data.mapper.toEntity
import io.shenread.core.database.ShenReadDatabase
import io.shenread.core.database.dao.BookDao
import io.shenread.core.datastore.ReaderSettingsStore
import io.shenread.core.model.book.Book
import io.shenread.core.model.book.BookId
import io.shenread.core.model.book.BookSummary
import io.shenread.core.model.book.BookType
import io.shenread.core.model.book.workIdentity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * offline-first 实现：所有读操作来自 Room，写操作先落库再考虑远端。
 *
 * 注意 [refreshBookInfo] 里的异常处理 —— 这是 kotlin.md 里强调的点：
 * `CancellationException` 必须重抛，否则协程取消信号会被吞掉，
 * 表现为「用户退出页面后后台任务还在跑」。
 */
@Singleton
class OfflineFirstBookRepository @Inject constructor(
    private val bookDao: BookDao,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
    private val database: ShenReadDatabase,
    private val chapters: javax.inject.Provider<io.shenread.core.contracts.repository.ChapterRepository>,
    private val publications: javax.inject.Provider<ManagedLocalPublicationRepository>,
    private val covers: javax.inject.Provider<BookCoverRepository>? = null,
    private val appearanceStore: ReaderSettingsStore? = null,
    private val sourceRepository: io.shenread.core.contracts.repository.BookSourceRepository? = null,
    private val sourceParser: io.shenread.core.contracts.source.SourceParser? = null,
    private val sourceEvents: javax.inject.Provider<io.shenread.core.contracts.source.SourceEvents>? = null,
    private val readingSessions: io.shenread.core.contracts.repository.ReadingSessionRepository? = null,
    private val privacy: PrivacyRepository? = null,
) : BookRepository {

    override fun observeBookshelf(groupId: Long): Flow<List<BookSummary>> = visible(readingRecords(groupId))
        .map { rows -> rows.filter { it.onShelf || it.archived } }

    override fun observeReadingRecords(): Flow<List<BookSummary>> = visible(readingRecords(0, historyOnly = true))

    override fun observeShelfMembership(id: BookId): Flow<Boolean> = database.bookshelfDao().observeMembership(id.value)

    override suspend fun saveForReading(book: Book) = withContext(ioDispatcher) {
        database.withTransaction {
            val existing = bookDao.getByUrl(book.id.value) ?: bookDao.findSourceBook(book.origin, book.sourceBookUrl)
            if (existing == null) {
                bookDao.upsert(book.toEntity())
                database.bookshelfDao().put(
                    io.shenread.core.database.entity.BookshelfEntryEntity(book.id.value, onShelf = false),
                )
            }
            BookId(existing?.bookUrl ?: book.id.value)
        }
    }

    override suspend fun refreshMetadata(id: BookId): Unit = withContext(ioDispatcher) {
        val book = bookDao.getByUrl(id.value) ?: return@withContext
        if (book.origin.startsWith("loc_book")) return@withContext
        val url = book.sourceBookUrl.ifBlank { book.bookUrl }
        if (io.shenread.core.data.source.SourceItemType.isDirectMedia(url, BookType.fromSource(book.type))) {
            return@withContext
        }
        val source = sourceRepository?.getSource(book.origin) ?: return@withContext
        val info = sourceParser?.bookInfo(source, url) ?: return@withContext
        database.withTransaction {
            bookDao.updateSourceMetadata(
                book.bookUrl,
                book.origin,
                book.sourceBookUrl,
                info.name,
                info.author,
                info.coverUrl,
                info.intro,
            )
            info.type?.let { updateType(id, book.origin, url, it) }
        }
    }

    override suspend fun updateSourceType(id: BookId, origin: String, url: String, type: BookType) {
        withContext(ioDispatcher) { database.withTransaction { updateType(id, origin, url, type) } }
    }

    private suspend fun updateType(id: BookId, origin: String, url: String, type: BookType) {
        if (bookDao.updateSourceType(id.value, origin, url, type.sourceValue) != 0) {
            database.chapterDao().clearContents(id.value)
        }
    }

    override suspend fun setShelfMembership(id: BookId, onShelf: Boolean) = withContext(ioDispatcher) {
        database.withTransaction {
            checkNotNull(bookDao.getByUrl(id.value)) { "书籍不存在" }
            val old = database.bookshelfDao().get(id.value)
                ?: io.shenread.core.database.entity.BookshelfEntryEntity(id.value)
            if (onShelf && !old.onShelf) bookDao.updateAddedAt(id.value, System.currentTimeMillis())
            database.bookshelfDao().put(old.copy(onShelf = onShelf, archived = !onShelf))
            old.onShelf != onShelf
        }.also { changed ->
            if (changed) sourceEvents?.get()?.enqueue(id, if (onShelf) "addBookShelf" else "delBookShelf")
        }
        Unit
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private fun readingRecords(groupId: Long, historyOnly: Boolean = false): Flow<List<BookSummary>> {
        val changes = database.invalidationTracker.createFlow(
            "books",
            "bookshelf_entries",
            "book_chapters",
            "chapter_contents",
            "local_documents",
            "local_publications",
            "reading_positions",
            "private_book_targets",
            "private_group_targets",
        )
        return changes.paceBookshelfQueries().map {
            database.bookshelfDao().get(groupId, historyOnly)
        }.distinctUntilChanged().mapLatest { rows ->
            rows.map { row ->
                val summary = row.book.toBookSummary().copy(
                    lastReadAt = row.book.lastReadAt,
                    addedAt = row.book.addedAt,
                    isLocal = row.book.origin.startsWith("loc_book"),
                    fileName = row.fileName,
                    totalChapterCount = row.book.totalChapterCount,
                    readIndex = row.savedReadingIndex() ?: row.readIndex,
                    latestChapter = row.latestChapter,
                    cachedChapters = row.cachedChapters,
                    pinned = row.pinned,
                    isPrivate = row.bookPrivate || row.groupPrivate,
                    finished = row.finished,
                    archived = row.archived,
                    onShelf = row.onShelf,
                    tags = row.tags,
                    updatedAt = row.contentUpdatedAt, refreshError = row.refreshError, checkedAt = row.checkedAt,
                )
                summary.copy(
                    localOriginalAvailable = if (summary.isLocal) {
                        publications.get().isOriginalAvailable(summary.id)
                    } else {
                        true
                    },
                )
            }
        }.flowOn(ioDispatcher)
    }

    private fun visible(source: Flow<List<BookSummary>>): Flow<List<BookSummary>> =
        kotlinx.coroutines.flow.combine(source, privacy?.unlocked ?: kotlinx.coroutines.flow.flowOf(true)) {
                books,
                unlocked,
            ->
            if (unlocked) books else books.filterNot { it.isPrivate }
        }

    override fun observeBook(id: BookId): Flow<Book?> = database.bookChanges
        .observe(id.value, io.shenread.core.database.BookChangeTopic.BOOK).map { bookDao.getByUrl(id.value) }
        .distinctUntilChanged().map { it?.toBook() }.flowOn(ioDispatcher)

    override suspend fun getBook(id: BookId): Book? = withContext(ioDispatcher) {
        bookDao.getByUrl(id.value)?.toBook()
    }

    override suspend fun upsert(book: Book) {
        val added = withContext(ioDispatcher) {
            database.withTransaction {
                val newBook = sourceEvents != null && bookDao.getByUrl(book.id.value) == null
                bookDao.upsert(book.toEntity())
                newBook
            }
        }
        if (added) sourceEvents?.get()?.enqueue(book.id, "addBookShelf")
    }

    override suspend fun remove(id: BookId) {
        withContext(ioDispatcher) {
            val snapshot = bookDao.getByUrl(id.value)?.toBook()
            val onShelf = snapshot != null && sourceEvents != null &&
                (database.bookshelfDao().get(id.value)?.onShelf ?: true)
            val localPages = bookDao.getByUrl(id.value)?.origin in setOf(
                ManagedLocalPublicationRepository.ORIGIN,
                ManagedLocalPublicationRepository.CBR_ORIGIN,
                ManagedLocalPublicationRepository.RAR_ORIGIN,
                ManagedLocalPublicationRepository.SEVEN_ZIP_ORIGIN,
                ManagedLocalPublicationRepository.EPUB_ORIGIN,
                ManagedLocalPublicationRepository.MOBI_ORIGIN,
                ManagedLocalPublicationRepository.PDF_ORIGIN,
                ManagedLocalPublicationRepository.AZW4_ORIGIN,
                ManagedLocalPublicationRepository.MEDIA_ORIGIN,
            )
            bookDao.deleteByUrl(id.value)
            if (snapshot != null && onShelf) sourceEvents?.get()?.enqueueSnapshot(snapshot, "delBookShelf")
            clearDeletedBookAppearance(id)
            if (localPages) publications.get().removeOrphans()
            covers?.get()?.removeOrphans()
        }
    }

    @Suppress("CyclomaticComplexMethod", "CognitiveComplexMethod")
    override suspend fun mergeDuplicate(
        target: BookId,
        duplicate: BookId,
    ): io.shenread.core.model.book.DuplicateMergeResult = withContext(ioDispatcher) {
        require(target != duplicate) { "归并目标与重复记录不能相同" }
        val result = database.withTransaction {
            val keep = checkNotNull(bookDao.getByUrl(target.value)) { "归并目标不存在" }
            val remove = checkNotNull(bookDao.getByUrl(duplicate.value)) { "重复记录不存在" }
            val keepBook = keep.toBook()
            val removeBook = remove.toBook()
            require(!keepBook.isLocal && !removeBook.isLocal) { "本地原件不能通过此入口归并" }
            require(keepBook.workIdentity().match(removeBook.workIdentity()) != null) {
                "两条记录不是可归并的同一作品"
            }
            val sameSource = keep.origin == remove.origin &&
                keep.sourceBookUrl.ifBlank { keep.bookUrl } == remove.sourceBookUrl.ifBlank { remove.bookUrl }
            val keepEntry = database.bookshelfDao().get(target.value)
            val removeEntry = database.bookshelfDao().get(duplicate.value)
            val mergedTags = listOf(keepEntry?.tags.orEmpty(), removeEntry?.tags.orEmpty())
                .flatMap { it.split(',', '，') }
                .map { it.trim() }
                .filter { it.isNotBlank() }
                .distinct()
                .joinToString(", ")
            val sourceProgressWins = sameSource &&
                (keep.lastReadAt ?: 0L) < (remove.lastReadAt ?: 0L)
            val sessionMerge = readingSessions?.mergeBookSessions(target, duplicate)
            bookDao.upsert(
                keep.copy(
                    name = keep.name.ifBlank { remove.name },
                    author = keep.author.ifBlank { remove.author },
                    coverUrl = keep.coverUrl ?: remove.coverUrl,
                    intro = keep.intro ?: remove.intro,
                    groupId = if (keep.groupId == 0L) remove.groupId else keep.groupId,
                    customCoverUrl = keep.customCoverUrl ?: remove.customCoverUrl,
                    lastReadChapterTitle = if (sourceProgressWins) {
                        remove.lastReadChapterTitle
                    } else {
                        keep.lastReadChapterTitle
                    },
                    lastReadAt = if (sourceProgressWins) remove.lastReadAt else keep.lastReadAt,
                ),
            )
            if (keepEntry != null || removeEntry != null) {
                database.bookshelfDao().put(
                    (keepEntry ?: io.shenread.core.database.entity.BookshelfEntryEntity(target.value)).copy(
                        onShelf = (keepEntry?.onShelf ?: true) || (removeEntry?.onShelf ?: false),
                        pinned = (keepEntry?.pinned ?: false) || (removeEntry?.pinned ?: false),
                        finished = (keepEntry?.finished ?: false) || (removeEntry?.finished ?: false),
                        tags = mergedTags,
                    ),
                )
            }
            val bookmarks = database.bookmarkDao().reassignBook(duplicate.value, target.value)
            val highlights = database.highlightDao().reassignBook(duplicate.value, target.value)
            val sourcePosition = database.localDocumentDao().position(duplicate.value)
            if (database.localDocumentDao().position(target.value) == null && sourcePosition != null) {
                database.localDocumentDao().savePosition(sourcePosition.copy(bookUrl = target.value))
            }
            database.localDocumentDao().deletePosition(duplicate.value)
            bookDao.deleteByUrl(duplicate.value)
            io.shenread.core.model.book.DuplicateMergeResult(
                target,
                duplicate,
                bookmarks,
                highlights,
                sourceProgressWins,
                sessionMerge?.moved ?: 0,
                sessionMerge?.duplicates ?: 0,
                sessionMerge?.durationMs ?: 0,
            )
        }
        covers?.get()?.removeOrphans()
        result
    }

    @Suppress("TooGenericExceptionCaught") // Room deletion has committed; optional preference cleanup cannot undo it.
    private suspend fun clearDeletedBookAppearance(id: BookId) {
        val store = appearanceStore ?: return
        withContext(NonCancellable) {
            try {
                store.followGlobal(id)
            } catch (failure: Exception) {
                android.util.Log.w("ReaderAppearance", "Deleted book profile cleanup failed", failure)
            }
        }
    }

    override suspend fun restoreToShelf(id: BookId) {
        setShelfMembership(id, true)
    }

    override suspend fun findBySource(origin: String, sourceBookUrl: String): Book? = withContext(ioDispatcher) {
        bookDao.findSourceBook(origin, sourceBookUrl)?.toBook()
    }

    override suspend fun saveForReadingWithCarry(
        book: Book,
        from: Book,
        options: io.shenread.core.model.book.BookCarryOptions,
    ): BookId = withContext(ioDispatcher) {
        database.withTransaction {
            val id = saveForReading(book)
            carryBookFields(database, covers?.get(), from, id, options)
            id
        }
    }
    override suspend fun changeSource(book: Book) = withContext(ioDispatcher) {
        database.withTransaction {
            checkNotNull(bookDao.getByUrl(book.id.value)) { "书籍不存在" }
            database.chapterSourceDao().invalidate(book.id.value)
            database.chapterDao().clearContents(book.id.value)
            database.chapterDao().deleteChapters(book.id.value)
            bookDao.upsert(book.toEntity())
        }
    }

    @Suppress("CognitiveComplexMethod")
    override suspend fun changeSource(
        book: Book,
        expected: Book,
        chapters: List<io.shenread.core.model.book.BookChapter>,
    ) = withContext(ioDispatcher) {
        changeSource(book, expected, chapters, io.shenread.core.model.book.SourceMigrationOptions())
    }

    @Suppress("CognitiveComplexMethod")
    override suspend fun changeSource(
        book: Book,
        expected: Book,
        chapters: List<io.shenread.core.model.book.BookChapter>,
        options: io.shenread.core.model.book.SourceMigrationOptions,
    ) = withContext(ioDispatcher) {
        database.withTransaction {
            val current = checkNotNull(bookDao.getByUrl(book.id.value)) { "书籍不存在" }
            check(
                current.origin == expected.origin && current.type == expected.type.sourceValue &&
                    current.sourceBookUrl.ifBlank { current.bookUrl } == expected.sourceBookUrl,
            ) { "来源已被其他操作修改，请重新选择" }
            val other = bookDao.findSourceBook(book.origin, book.sourceBookUrl)
            require(other == null || other.bookUrl == book.id.value) {
                "目标来源已作为另一实例存在，请打开已有书；此次迁移未执行"
            }
            database.chapterSourceDao().invalidate(book.id.value)
            // A source change replaces the directory. Keep only downloaded bodies whose
            // chapter title still matches; this is the safe equivalent of MD3's cache-folder
            // move. Explicit deletion skips even these matches.
            val oldChapters = database.chapterDao().getChapters(book.id.value)
            val oldBodies = if (options.deleteDownloadedChapters) {
                emptyMap()
            } else {
                oldChapters.mapNotNull { chapter ->
                    database.chapterDao().getContent(
                        io.shenread.core.data.mapper.contentCacheKey(book.id, chapter.chapterIndex),
                    )?.let { chapter.title.trim() to it.content }
                }.toMap()
            }
            database.chapterDao().clearContents(book.id.value)
            database.chapterDao().deleteChapters(book.id.value)
            bookDao.upsert(
                book.toEntity().copy(
                    addedAt = current.addedAt,
                    groupId = if (options.migrateGroup) current.groupId else 0L,
                    customCoverUrl = if (options.migrateCover) current.customCoverUrl else null,
                    name = if (options.migrateName) book.name else current.name,
                    author = if (options.migrateAuthor) book.author else current.author,
                    intro = if (options.migrateIntro && options.migrateRemark) book.intro else current.intro,
                    lastReadAt = if (options.migrateProgress) current.lastReadAt else null,
                    lastReadChapterTitle = if (options.migrateProgress) current.lastReadChapterTitle else null,
                ),
            )
            if (options.migrateChapters) {
                database.chapterDao().upsertChapters(chapters.map { it.toEntity() })
                oldBodies.forEach { (title, content) ->
                    chapters.firstOrNull { it.title.trim() == title }?.let { chapter ->
                        database.chapterDao().upsertContent(
                            io.shenread.core.database.entity.ChapterContentEntity(
                                io.shenread.core.data.mapper.contentCacheKey(book.id, chapter.index),
                                book.id.value,
                                chapter.index,
                                content,
                                System.currentTimeMillis(),
                            ),
                        )
                    }
                }
            }
        }
    }

    override suspend fun updateProgress(id: BookId, chapterTitle: String?, readAt: Long) {
        withContext(ioDispatcher) { bookDao.updateProgress(id.value, chapterTitle, readAt) }
        sourceEvents?.get()?.enqueue(id, "saveRead")
    }

    /**
     * 显式同步真实目录；内容更新时间由目录事务维护，不改元数据修改时间。
     */
    @Suppress("TooGenericExceptionCaught")
    override suspend fun refreshBookInfo(id: BookId): RefreshOutcome = try {
        withContext(ioDispatcher) {
            val existing = bookDao.getByUrl(id.value)
                ?: return@withContext RefreshOutcome.Failed(
                    RefreshFailure.Unexpected("书籍不存在: ${id.value}"),
                )
            sourceEvents?.get()?.enqueue(id, "startShelfRefresh")
            val count = if (existing.origin.startsWith("loc_book")) 1 else chapters.get().syncChapters(id)
            sourceEvents?.get()?.enqueue(id, "endShelfRefresh")
            if (count > 0) {
                RefreshOutcome.Updated
            } else {
                RefreshOutcome.Failed(RefreshFailure.Unexpected("目录获取失败，请检查网络或书源"))
            }
        }
    } catch (e: CancellationException) {
        // 必须重抛：吞掉会让父作用域的取消信号丢失
        throw e
    } catch (e: Exception) {
        RefreshOutcome.Failed(RefreshFailure.Unexpected(e.message))
    }
}
