package io.shenread.core.data.repository

import android.content.Context
import android.net.Uri
import androidx.room.withTransaction
import com.google.gson.Gson
import dagger.hilt.android.qualifiers.ApplicationContext
import io.shenread.core.common.di.IoDispatcher
import io.shenread.core.database.ShenReadDatabase
import io.shenread.core.database.entity.BookEntity
import io.shenread.core.database.entity.BookGroupEntity
import io.shenread.core.database.entity.BookshelfEntryEntity
import io.shenread.core.database.entity.ReadingPositionEntity
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import javax.inject.Inject

/** 可移植的书架清单；不包含书源、标注或本地文件，不代替 TXT 完整备份。 */
@javax.inject.Singleton
class BookshelfBackupRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val database: ShenReadDatabase,
    private val readingBackups: BookReadingBackupRepository?,
    @IoDispatcher private val io: CoroutineDispatcher,
) {
    internal constructor(context: Context, database: ShenReadDatabase, io: CoroutineDispatcher) :
        this(context, database, null, io)

    private val gson = Gson()
    private val restoreTasks = ShelfRestoreTasks(context, database, readingBackups)
    suspend fun previewArchive(uri: String): Int = withContext(io) {
        ShelfArchive(context, requireNotNull(readingBackups)).preview(uri)
    }
    suspend fun export(uri: String, includeLocal: Boolean = false): Int = withContext(io) {
        val snapshot = database.withTransaction {
            val books = database.bookDao().observeAll().first()
            ShelfManifest(
                books = books,
                groups = database.bookGroupDao().getAll(),
                entries = database.bookshelfDao().all(),
                positions = database.localDocumentDao().allPositions(),
            )
        }
        val bytes = gson.toJson(snapshot).toByteArray(Charsets.UTF_8)
        require(bytes.size <= MAX_BYTES) { "书架清单过大，无法导出" }
        if (includeLocal) {
            ShelfArchive(context, requireNotNull(readingBackups)).export(uri, snapshot, bytes)
        } else {
            checkNotNull(context.contentResolver.openOutputStream(Uri.parse(uri), "wt")) { "无法写入备份文件" }
                .use { it.write(bytes) }
        }
        snapshot.books.size
    }

    /** Manual callers present this plan; paired-device callers may use its conservative defaults. */
    suspend fun prepareRestore(uri: String): io.shenread.core.model.book.ShelfRestorePlan = withContext(io) {
        restoreTasks.prepare(uri)
    }

    suspend fun commitRestore(
        token: String,
        choices: List<io.shenread.core.model.book.ShelfRestoreChoice>,
        migrate: (suspend (io.shenread.core.model.book.BookId, io.shenread.core.model.book.Book) -> Unit)? = null,
        pauseRequested: () -> Boolean = { false },
    ): String = withContext(io) { restoreTasks.commit(token, choices, migrate, pauseRequested) }

    suspend fun discardRestore(token: String) = withContext(io) { restoreTasks.discard(token) }

    suspend fun restore(uri: String): String {
        val plan = prepareRestore(uri)
        return try {
            commitRestore(plan.token, plan.defaults())
        } finally {
            discardRestore(plan.token)
        }
    }
    private companion object {
        const val MAX_BYTES = 8 * 1024 * 1024
    }
}

internal data class ShelfManifest(
    val format: String = "shenread-bookshelf",
    val version: Int = 1,
    val books: List<BookEntity>,
    val groups: List<BookGroupEntity>,
    val entries: List<BookshelfEntryEntity>,
    val positions: List<ReadingPositionEntity>,
)

private const val MAX_MANIFEST_ITEMS = 10000
private const val MAX_BOOK_TYPE = 4

internal fun validateManifest(snapshot: ShelfManifest?) {
    requireNotNull(snapshot) { "备份文件为空" }
    require(snapshot.format == "shenread-bookshelf" && snapshot.version == 1) { "不是支持的书架清单备份" }
    require(
        snapshot.books.size <= MAX_MANIFEST_ITEMS && snapshot.groups.size <= MAX_MANIFEST_ITEMS &&
            snapshot.entries.size <= MAX_MANIFEST_ITEMS && snapshot.positions.size <= MAX_MANIFEST_ITEMS,
    ) { "备份条目过多" }
    require(snapshot.books.map { it.bookUrl }.distinct().size == snapshot.books.size) { "备份含重复书籍" }
    val ids = snapshot.books.map { it.bookUrl }.toSet()
    require(snapshot.groups.map { it.id }.distinct().size == snapshot.groups.size) { "备份含重复分组" }
    require(snapshot.entries.map { it.bookUrl }.distinct().size == snapshot.entries.size) { "备份含重复整理信息" }
    require(snapshot.positions.map { it.bookUrl }.distinct().size == snapshot.positions.size) { "备份含重复阅读位置" }
    require(snapshot.entries.all { it.bookUrl in ids } && snapshot.positions.all { it.bookUrl in ids }) {
        "备份包含没有所属图书的整理信息或阅读位置"
    }
    snapshot.books.forEach {
        require(it.bookUrl.isNotBlank() && it.name.isNotBlank() && it.origin.isNotBlank()) { "备份书籍信息不完整" }
        require(it.type in 0..MAX_BOOK_TYPE && it.totalChapterCount >= 0) { "备份书籍信息无效" }
    }
    snapshot.groups.forEach { require(it.id > 0 && it.name.isNotBlank()) { "备份分组信息无效" } }
}
