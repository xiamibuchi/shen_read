package io.shenread.core.data.repository

import android.content.Context
import android.net.Uri
import androidx.room.withTransaction
import com.google.gson.Gson
import io.shenread.core.data.mapper.toBook
import io.shenread.core.data.mapper.toBookSummary
import io.shenread.core.database.ShenReadDatabase
import io.shenread.core.database.entity.BookEntity
import io.shenread.core.database.entity.BookGroupEntity
import io.shenread.core.database.entity.BookshelfEntryEntity
import io.shenread.core.database.entity.ReadingPositionEntity
import io.shenread.core.model.book.*
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** A checked input and a frozen local comparison, owned until commit/discard. */
internal class ShelfRestoreTasks(
    private val context: Context,
    private val database: ShenReadDatabase,
    private val backups: BookReadingBackupRepository?,
) {
    private data class Snapshot(
        val books: List<BookEntity>,
        val entries: List<BookshelfEntryEntity>,
        val positions: List<ReadingPositionEntity>,
        val groups: List<BookGroupEntity>,
    ) {
        fun excluding(ids: Set<String>) = copy(
            books = books.filterNot { it.bookUrl in ids },
            entries = entries.filterNot { it.bookUrl in ids },
            positions = positions.filterNot { it.bookUrl in ids },
        )
    }
    private data class Task(
        val file: File,
        val archive: Boolean,
        val manifest: ShelfManifest,
        val local: Snapshot,
        val plan: ShelfRestorePlan,
        val completed: Set<BookId> = emptySet(),
    )
    private val tasks = ConcurrentHashMap<String, Task>()
    private val lock = Mutex()
    private val gson = Gson()

    suspend fun prepare(uri: String): ShelfRestorePlan {
        val file = File.createTempFile("shelf-plan-", ".input", context.cacheDir)
        var retained: String? = null
        try {
            val coroutine = currentCoroutineContext()
            val input = if (uri.startsWith("http://") || uri.startsWith("https://")) {
                java.net.URL(uri).openStream()
            } else {
                requireNotNull(context.contentResolver.openInputStream(Uri.parse(uri))) { "无法读取书架备份" }
            }
            input.use { source ->
                file.outputStream().use {
                    ReadingArchiveFiles.copy(source, it, ShelfArchive.ARCHIVE_LIMIT, coroutine::ensureActive)
                }
            }
            val stagedUri = Uri.fromFile(file).toString()
            val archive = ShelfArchive.isArchive(context, stagedUri)
            val bytes = if (archive) {
                ShelfArchive(context, requireNotNull(backups)).inspect(stagedUri)
            } else {
                require(file.length() <= ReadingArchiveFiles.METADATA_LIMIT) { "书架清单超过 8 MiB" }
                file.readBytes()
            }
            val manifest = ShelfManifestCodec.decode(bytes)
            validateManifest(manifest)
            val local = database.withTransaction { snapshot() }
            val token = UUID.randomUUID().toString()
            val plan = ShelfRestorePlanner.plan(token, manifest, local.books, local.entries, archive)
            coroutine.ensureActive()
            tasks[token] = Task(file, archive, manifest, local, plan)
            retained = token
            return plan
        } finally {
            if (retained == null || !currentCoroutineContext().isActive) {
                retained?.let { tasks.remove(it) }
                file.delete()
            }
        }
    }

    suspend fun discard(token: String) = withContext(NonCancellable) {
        lock.withLock { tasks.remove(token)?.file?.delete() }
        Unit
    }

    // Migration callback uses the same source validation as single-book source switching.
    @Suppress("TooGenericExceptionCaught") // Report partial commits and preserve the original failure.
    suspend fun commit(
        token: String,
        choices: List<ShelfRestoreChoice>,
        migrate: (suspend (BookId, Book) -> Unit)?,
        pauseRequested: () -> Boolean,
    ): String = lock.withLock {
        val task = requireNotNull(tasks[token]) { "恢复预览已失效，请重新选择备份" }
        val frozen = choices.toList()
        ShelfRestorePlanner.validate(task.plan, frozen)
        val locked = task.plan.rows.filter { it.completed }.flatMap { row ->
            row.candidates.filter { it.match == WorkMatch.SAME_INSTANCE }.map { it.book.id }
        }.toSet()
        require(frozen.none { it.action == ShelfRestoreAction.MIGRATE && it.targetBookId in locked }) {
            "已提交的迁移目标为只读，请选择其他目标或跳过"
        }
        require(migrate != null || frozen.none { it.action == ShelfRestoreAction.MIGRATE }) {
            "此入口不支持迁移，请在书架恢复预览中处理"
        }
        tasks.remove(token)
        val execution = Execution(task, frozen, migrate, pauseRequested)
        try {
            execution.run()
        } catch (error: Exception) {
            if (error is ShelfRestorePaused) throw error
            if (execution.migrated > 0 && error !is kotlinx.coroutines.CancellationException) {
                throw IllegalStateException(
                    "已迁移 ${execution.migrated} 本；剩余项未完成，重新预览可继续。${error.message.orEmpty()}",
                    error,
                )
            }
            throw error
        } finally {
            if (!execution.retained) task.file.delete()
        }
    }

    private inner class Execution(
        private var working: Task,
        private val choices: List<ShelfRestoreChoice>,
        private val migrate: (suspend (BookId, Book) -> Unit)?,
        private val pauseRequested: () -> Boolean,
    ) {
        var migrated = 0
            private set
        var retained = false
            private set
        private val completed = working.completed.toMutableSet()
        private val additions = choices.filter { it.action == ShelfRestoreAction.ADD }.map { it.bookId.value }.toSet()

        suspend fun run(): String {
            database.withTransaction { verify(working) }
            migrateBooks()
            pauseAtBoundary()
            return if (working.archive) {
                ShelfArchive(context, requireNotNull(backups)).restore(
                    Uri.fromFile(working.file).toString(),
                    shouldRestore = { it in additions },
                    beforeRestore = { database.withTransaction { verify(working) } },
                    beforeBook = {
                        database.withTransaction { verify(working) }
                        pauseAtBoundary()
                    },
                    afterBook = ::localPublished,
                ) {
                    pauseAtBoundary()
                    apply(working, choices, additions)
                }
            } else {
                apply(working, choices, emptySet())
            }
        }

        private suspend fun migrateBooks() {
            choices.filter { it.action == ShelfRestoreAction.MIGRATE }.forEach { choice ->
                database.withTransaction { verify(working) }
                pauseAtBoundary()
                val target = requireNotNull(choice.targetBookId)
                val incoming = working.plan.rows.first { it.book.id == choice.bookId }.book
                requireNotNull(migrate).invoke(target, incoming)
                migrated++
                completed += choice.bookId
                working = working.copy(
                    local = database.withTransaction {
                        verify(working, setOf(target.value))
                        val latest = requireNotNull(database.bookDao().getByUrl(target.value)).toBook()
                        require(latest.origin == incoming.origin && latest.sourceBookUrl == incoming.sourceBookUrl) {
                            "已迁移图书又被其他操作换源，请重新预览"
                        }
                        snapshot()
                    },
                )
            }
        }

        private suspend fun localPublished(id: String) {
            working = working.copy(
                local = database.withTransaction {
                    verify(working, setOf(id))
                    snapshot()
                },
            )
            apply(working, listOf(choices.single { it.bookId.value == id }), setOf(id))
            working = working.copy(local = database.withTransaction { snapshot() })
            completed += BookId(id)
        }

        private suspend fun pauseAtBoundary() {
            if (!pauseRequested()) return
            val checkpoint = checkpoint(working, choices, completed)
            retained = true
            throw ShelfRestorePaused(checkpoint)
        }
    }

    private suspend fun checkpoint(
        task: Task,
        choices: List<ShelfRestoreChoice>,
        completed: Set<BookId>,
    ): ShelfRestorePlan {
        val local = database.withTransaction { snapshot() }
        val token = UUID.randomUUID().toString()
        val fresh = ShelfRestorePlanner.plan(token, task.manifest, local.books, local.entries, task.archive)
        val selected = choices.associateBy { it.bookId }
        val plan = fresh.copy(
            rows = fresh.rows.map { row ->
                if (row.book.id in completed) {
                    row.copy(
                        completed = true,
                        actions = setOf(ShelfRestoreAction.KEEP),
                        defaultAction = ShelfRestoreAction.KEEP,
                        reason = "已提交，此项只读；阅读数据及整理结果保留",
                    )
                } else {
                    row.copy(defaultChoice = selected[row.book.id]?.takeIf { it.action in row.actions })
                }
            },
        )
        tasks[token] = Task(task.file, task.archive, task.manifest, local, plan, completed.toSet())
        return plan
    }

    private suspend fun snapshot(): Snapshot {
        val books = database.bookDao().getAllForProgressSync().sortedBy { it.bookUrl }
        return Snapshot(
            books,
            database.bookshelfDao().all().sortedBy { it.bookUrl },
            database.localDocumentDao().allPositions().sortedBy { it.bookUrl },
            database.bookGroupDao().getAll().sortedBy { it.id },
        )
    }

    private suspend fun verify(task: Task, published: Set<String> = emptySet()) {
        val current = snapshot()
        val index = WorkCandidateIndex(current.books.map { it.toBookSummary() })
        val relevant = task.manifest.books.map { it.bookUrl }.toMutableSet()
        relevant += task.plan.rows.map { it.book.id.value }
        task.plan.rows.forEach { row -> relevant += row.candidates.map { it.book.id.value } }
        task.manifest.books.forEach { book -> relevant += index.candidates(book.toBook()).map { it.book.id.value } }
        val sources = task.manifest.books.filterNot { it.origin.startsWith("loc_book") }
            .map { it.origin to it.sourceBookUrl.ifBlank { it.bookUrl } }.toSet()
        relevant += current.books.filter { (it.origin to it.sourceBookUrl.ifBlank { it.bookUrl }) in sources }
            .map { it.bookUrl }
        val names = task.manifest.groups.map { it.name.lowercase(java.util.Locale.ROOT) }.toSet()
        val groupIds = (task.local.books + current.books).filter { it.bookUrl in relevant }.map { it.groupId }.toSet()
        fun scoped(value: Snapshot) = value.excluding(published).let { snapshot ->
            snapshot.copy(
                books = snapshot.books.filter { it.bookUrl in relevant },
                entries = snapshot.entries.filter { it.bookUrl in relevant },
                positions = snapshot.positions.filter { it.bookUrl in relevant },
                groups = snapshot.groups.filter {
                    it.id in groupIds || it.name.lowercase(java.util.Locale.ROOT) in names
                },
            )
        }
        require(scoped(current) == scoped(task.local)) {
            "预览后书籍、阅读位置或整理信息已变化，请重新预览；已提交的本地书会保留"
        }
    }

    private suspend fun apply(task: Task, choices: List<ShelfRestoreChoice>, published: Set<String>): String =
        database.withTransaction {
            verify(task)
            val input = task.manifest
            val inputBooks = input.books.associateBy { it.bookUrl }
            val rows = task.plan.rows.associateBy { it.book.id }
            val groups = mutableMapOf<Long, Long>()
            var added = 0
            var organized = 0
            var deleted = 0
            choices.forEach { choice ->
                if (choice.action == ShelfRestoreAction.DELETE) {
                    requireNotNull(database.bookDao().getByUrl(choice.bookId.value)) { "待删除记录已不存在，请重新预览" }
                    database.bookDao().deleteByUrl(choice.bookId.value)
                    deleted++
                    return@forEach
                }
                val book = requireNotNull(inputBooks[choice.bookId.value])
                when (choice.action) {
                    ShelfRestoreAction.ADD -> {
                        val current = database.bookDao().getByUrl(book.bookUrl)
                        require(current == null || book.bookUrl in published) { "新增图书已存在，请重新预览" }
                        val groupId = mapGroup(book.groupId, input, groups)
                        // Custom cover paths from another installation are never portable.
                        database.bookDao().upsert((current ?: book.copy(customCoverUrl = null)).copy(groupId = groupId))
                        input.entries.firstOrNull { it.bookUrl == book.bookUrl }?.let {
                            database.bookshelfDao().put(
                                it.copy(contentUpdatedAt = 0, checkedAt = 0, refreshError = null),
                            )
                        }
                        if (current == null) restorePosition(book, input)
                        added++
                    }

                    ShelfRestoreAction.RESTORE_ORGANIZATION -> {
                        val same = requireNotNull(rows[choice.bookId]).candidates.single {
                            it.match == WorkMatch.SAME_INSTANCE
                        }
                        val id = same.book.id.value
                        val current = requireNotNull(database.bookDao().getByUrl(id))
                        if (choice.restoreGroup) {
                            database.bookDao().upsert(current.copy(groupId = mapGroup(book.groupId, input, groups)))
                        }
                        val incoming = input.entries.firstOrNull { it.bookUrl == book.bookUrl }
                        if (choice.restoreShelfState && incoming != null) {
                            val existing = database.bookshelfDao().get(id) ?: BookshelfEntryEntity(id)
                            database.bookshelfDao().put(
                                existing.copy(
                                    pinned = incoming.pinned,
                                    finished = incoming.finished,
                                    tags = incoming.tags,
                                    // A backup cannot silently remove a current shelf member.
                                    onShelf = existing.onShelf || incoming.onShelf,
                                    archived = existing.archived && incoming.archived,
                                ),
                            )
                        }
                        organized++
                    }

                    ShelfRestoreAction.KEEP, ShelfRestoreAction.SKIP, ShelfRestoreAction.MIGRATE,
                    ShelfRestoreAction.DELETE,
                    -> Unit
                }
            }
            val migrated = choices.count { it.action == ShelfRestoreAction.MIGRATE }
            "新增 $added 本，迁移 $migrated 本，恢复整理 $organized 本，删除 $deleted 本；保留或跳过 ${choices.size - added - organized - migrated - deleted} 本"
        }

    private suspend fun restorePosition(book: BookEntity, input: ShelfManifest) {
        input.positions.firstOrNull { it.bookUrl == book.bookUrl }?.let {
            if (database.localDocumentDao().position(book.bookUrl) == null) database.localDocumentDao().savePosition(it)
        }
    }

    private suspend fun mapGroup(id: Long, input: ShelfManifest, mapped: MutableMap<Long, Long>): Long {
        if (id == 0L) return 0
        mapped[id]?.let { return it }
        val group = input.groups.firstOrNull { it.id == id } ?: return 0
        val existing = database.bookGroupDao().getAll()
        val result = existing.firstOrNull { it.name.equals(group.name, true) }?.id
            ?: database.bookGroupDao().insert(BookGroupEntity(name = group.name, order = existing.size))
        mapped[id] = result
        return result
    }
}
