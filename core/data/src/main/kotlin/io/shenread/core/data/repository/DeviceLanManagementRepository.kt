package io.shenread.core.data.repository

import android.content.Context
import androidx.room.withTransaction
import dagger.hilt.android.qualifiers.ApplicationContext
import io.shenread.core.common.di.IoDispatcher
import io.shenread.core.contracts.repository.*
import io.shenread.core.database.ShenReadDatabase
import io.shenread.core.database.entity.BookshelfEntryEntity
import io.shenread.core.model.book.Book
import io.shenread.core.model.book.BookId
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class DeviceLanManagementRepository @Inject constructor(
    @ApplicationContext context: Context,
    private val database: ShenReadDatabase,
    private val books: BookRepository,
    private val groups: BookGroupRepository,
    private val sources: BookSourceRepository,
    private val backups: SourceBackupRepository,
    diagnostics: SourceDiagnosticsRepository,
    private val sessions: SourceSessionRepository,
    @IoDispatcher private val io: CoroutineDispatcher,
    private val webCovers: LanBookCovers,
    private val covers: BookCoverRepository,
) : LanManagementRepository {
    private val imports = LanSourceImports(context, backups)
    private val tasks = LanSourceTasks(diagnostics, sessions, io)

    override suspend fun books(query: String, group: Long, page: Int, pageSize: Int): LanBookPage =
        books(query, group, page, pageSize, "recent")

    override suspend fun books(query: String, group: Long, page: Int, pageSize: Int, sort: String): LanBookPage =
        withContext(io) {
            checkedPage(page, pageSize)
            require(sort in setOf("recent", "name", "author", "updated")) { "排序方式无效" }
            require(query.length <= MAX_QUERY) { "搜索内容过长" }
            val rows = database.bookDao().managementPage(query.trim(), group, pageSize, page * pageSize, sort)
            val items = rows.mapNotNull { row ->
                books.getBook(BookId(row.bookUrl))?.let { managed(it, row.lastReadChapterTitle) }
            }
            LanBookPage(items, database.bookDao().managementCount(query.trim(), group), page, pageSize)
        }
    override suspend fun groups(): List<LanGroup> = withContext(io) {
        groups.observeGroups().first().map { LanGroup(it.id, it.name) }
    }
    override suspend fun createGroup(name: String): LanGroup = withContext(io) {
        val checked = name.trim()
        require(checked.length in 1..MAX_NAME) { "分组名称应为 1–256 个字符" }
        LanGroup(groups.create(checked), checked)
    }
    override suspend fun updateBook(request: LanBookUpdate): LanManagedBook = withContext(io) {
        require(request.name.trim().length in 1..MAX_NAME && request.author.length <= MAX_NAME) { "书名或作者长度无效" }
        database.withTransaction {
            val id = BookId(request.id)
            val current = requireNotNull(books.getBook(id)) { "图书已不存在" }
            require(
                database.bookshelfDao().get(request.id)?.let {
                    it.onShelf && !it.archived
                } != false,
            ) { "图书已移出书架，请刷新列表" }
            if (version(current) != request.version) {
                throw LanFailure(LanErrorCode.VERSION_MISMATCH, "图书信息已变化，请重新载入后编辑")
            }
            require(request.groupId == 0L || database.bookGroupDao().getAll().any { it.id == request.groupId }) {
                "分组已不存在，请重新选择"
            }
            val updated = current.copy(
                name = request.name.trim(),
                author = request.author.trim(),
                groupId = request.groupId,
                updatedAt = System.currentTimeMillis(),
            )
            books.upsert(updated)
            managed(updated, current.lastReadChapterTitle)
        }
    }
    override suspend fun removeBooks(ids: List<String>) = withContext(io) {
        require(ids.size in 1..MAX_BATCH) { "请选择 1–500 本图书" }
        database.withTransaction {
            ids.distinct().forEach { id ->
                require(books.getBook(BookId(id)) != null) { "图书已不存在，请刷新列表" }
                val old = database.bookshelfDao().get(id) ?: BookshelfEntryEntity(id)
                database.bookshelfDao().put(old.copy(archived = true, onShelf = false))
            }
        }
    }
    override suspend fun groupBooks(request: LanBookGroupUpdate) = withContext(io) {
        require(request.books.size in 1..MAX_BATCH) { "请选择 1–500 本图书" }
        database.withTransaction {
            require(request.groupId == 0L || database.bookGroupDao().getAll().any { it.id == request.groupId }) {
                "分组已不存在，请重新选择"
            }
            request.books.forEach { (id, expected) ->
                val current = books.getBook(BookId(id))
                if (current == null || version(current) != expected ||
                    database.bookshelfDao().get(id)?.let { !it.onShelf || it.archived } == true
                ) {
                    throw LanFailure(LanErrorCode.VERSION_MISMATCH, "部分图书已变化，请刷新后重新选择")
                }
            }
            database.bookDao().moveToGroup(request.books.keys.toList(), request.groupId)
        }
    }
    override suspend fun sourceHistory(url: String): String = withContext(io) {
        require(sources.getSource(url) != null) { "书源已不存在" }
        sessions.checkHistory(url)
    }
    override suspend fun cover(id: String): ByteArray? = withContext(io) {
        webCovers.read(shelfBook(id))
    }
    override suspend fun prepareCover(peer: String, id: String, version: String, bytes: ByteArray): LanCoverPreview =
        withContext(io) {
            checkVersion(shelfBook(id), version)
            webCovers.prepare(peer, id, version, bytes)
        }
    override suspend fun coverPreview(peer: String, token: String): ByteArray = withContext(io) {
        webCovers.preview(peer, token)
    }
    override suspend fun commitCover(peer: String, request: LanCoverCommit) = withContext(io) {
        if (request.reset) {
            covers.withReadingRestore {
                database.withTransaction {
                    checkVersion(shelfBook(request.id), request.version)
                    database.bookDao().setCustomCover(request.id, null)
                }
            }
        } else {
            webCovers.consume(peer, requireNotNull(request.token), request.id, request.version) { file ->
                covers.withReadingRestore {
                    database.withTransaction {
                        checkVersion(shelfBook(request.id), request.version)
                        covers.restoreInTransaction(BookId(request.id), file, cleanAfter = false)
                    }
                }
            }
        }
        covers.removeOrphans()
        Unit
    }
    private suspend fun shelfBook(id: String): Book {
        val book = requireNotNull(books.getBook(BookId(id))) { "图书已不存在" }
        require(database.bookshelfDao().get(id)?.let { it.onShelf && !it.archived } != false) { "图书已移出书架" }
        return book
    }
    private fun checkVersion(book: Book, expected: String) {
        if (version(book) != expected) throw LanFailure(LanErrorCode.VERSION_MISMATCH, "图书信息已变化，请刷新后重试")
    }
    override suspend fun sources(query: String, page: Int, pageSize: Int): LanSourcePage = withContext(io) {
        checkedPage(page, pageSize)
        require(query.length <= MAX_QUERY) { "搜索内容过长" }
        val rows = database.bookSourceDao().managementPage(query.trim(), pageSize, page * pageSize)
        LanSourcePage(
            rows.map { LanSourceItem(it.url, it.name, it.groupName, it.enabled, "") },
            database.bookSourceDao().managementCount(query.trim()),
            page,
            pageSize,
        )
    }
    override suspend fun sourceDetail(url: String): LanSourceDetail = withContext(io) {
        require(sources.getSource(url) != null) { "书源已不存在" }
        val text = sources.exportSelected(setOf(url))
        val node = com.google.gson.JsonParser.parseString(text).asJsonArray.single()
        LanSourceDetail(url, com.google.gson.GsonBuilder().setPrettyPrinting().create().toJson(node), hash(text))
    }

    override suspend fun saveSource(request: LanSourceSave): LanSourceDetail = withContext(io) {
        require(request.json.toByteArray(Charsets.UTF_8).size <= SourceBackupFormat.MAX_BYTES) { "书源内容超过 8 MiB" }
        imports.checkDepth(request.json)
        database.withTransaction {
            if (sourceDetail(request.url).version != request.version) {
                throw LanFailure(LanErrorCode.VERSION_MISMATCH, "书源已在手机或其他页面修改，请重新载入")
            }
            sources.replace(request.url, request.json)
            sourceDetail(request.url)
        }
    }
    override suspend fun batchSources(request: LanSourceBatch) = withContext(io) {
        require(request.urls.size in 1..MAX_BATCH) { "请选择 1–500 个书源" }
        if (request.action == "delete") {
            LanSourceDeletion(sources, backups).delete(request.urls) { action -> database.withTransaction { action() } }
            return@withContext
        }
        database.withTransaction {
            require(request.urls.all { sources.getSource(it) != null }) { "部分书源已不存在，请刷新列表" }
            when (request.action) {
                "enable" -> sources.setEnabled(request.urls, true)

                "disable" -> sources.setEnabled(request.urls, false)

                "group" -> {
                    val group = request.group.orEmpty().trim()
                    require(group.length <= MAX_NAME) { "分组名称过长" }
                    sources.setGroup(request.urls, group)
                }

                else -> error("不支持的书源操作")
            }
        }
    }
    override suspend fun exportSources(urls: Set<String>?): String = withContext(io) {
        if (urls == null) {
            sources.exportAll()
        } else {
            require(urls.isNotEmpty() && urls.size <= MAX_BATCH) { "请选择 1–500 个书源" }
            sources.exportSelected(urls)
        }
    }
    override suspend fun previewSources(peer: String, json: String) = withContext(io) { imports.prepare(peer, json) }
    override suspend fun commitSources(peer: String, id: String, overwrite: Boolean) = withContext(io) {
        imports.commit(peer, id, overwrite)
    }
    override fun checkSources(peer: String, request: LanSourceCheck) = tasks.check(peer, request)
    override fun debugSource(peer: String, request: LanSourceDebug) = tasks.debug(peer, request)
    override fun task(peer: String, id: String) = tasks.get(peer, id)
    override fun cancelTask(peer: String, id: String) = tasks.cancel(peer, id)
    override fun cancelTasks(peer: String?) = tasks.cancelAll(peer)
    override fun activateTasks(peer: String?) = tasks.activate(peer)

    private suspend fun managed(book: Book, progress: String?) = LanManagedBook(
        book.id.value,
        book.name,
        book.author,
        book.origin,
        book.groupId,
        version(book),
        webReadable(book.origin, book.type),
        progress,
        !book.effectiveCoverUrl.isNullOrBlank(),
        if (book.isLocal) {
            "本地原件"
        } else {
            database.chapterDao().downloadStorage(book.id.value).let {
                "已缓存 ${it.cachedChapters}/${it.chapters} 章"
            }
        },
        book.lastReadAt,
    )
    private fun version(book: Book) = hash(
        com.google.gson.Gson().toJson(
            listOf(
                book.id.value,
                book.name,
                book.author,
                book.origin,
                book.sourceBookUrl,
                book.groupId,
                book.effectiveCoverUrl,
                book.intro,
            ),
        ),
    )
    private fun checkedPage(page: Int, pageSize: Int) {
        require(page in 0..MAX_PAGE && pageSize in 1..MAX_PAGE_SIZE) { "分页参数无效" }
    }
    private fun hash(text: String) = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }
    private companion object {
        const val MAX_NAME = 256
        const val MAX_QUERY = 512
        const val MAX_BATCH = 500
        const val MAX_PAGE = 100_000
        const val MAX_PAGE_SIZE = 100
    }
}
