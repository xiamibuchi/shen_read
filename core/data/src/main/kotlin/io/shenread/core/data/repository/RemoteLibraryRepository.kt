// Report source, storage and protocol failures per item; cancellation propagates.
@file:Suppress("TooGenericExceptionCaught")

package io.shenread.core.data.repository

import android.content.Context
import android.net.Uri
import androidx.room.withTransaction
import dagger.hilt.android.qualifiers.ApplicationContext
import io.shenread.core.contracts.repository.BookIntakeNeedsDecision
import io.shenread.core.contracts.repository.BookRepository
import io.shenread.core.contracts.repository.LibraryBookResolver
import io.shenread.core.data.download.DirectFileDownloader
import io.shenread.core.data.download.DownloadFiles
import io.shenread.core.data.remotelibrary.*
import io.shenread.core.database.ShenReadDatabase
import io.shenread.core.database.entity.DownloadTaskEntity
import io.shenread.core.database.entity.LibraryTaskEntity
import io.shenread.core.database.entity.RemoteBookLinkEntity
import io.shenread.core.model.book.BookId
import io.shenread.core.model.book.BookIntakeChooser
import io.shenread.core.model.book.BookUrlMode
import io.shenread.core.model.book.LibraryEntry
import io.shenread.core.model.book.LibraryOperation
import io.shenread.core.model.book.LibraryTask
import io.shenread.core.model.book.LibraryTaskState
import io.shenread.core.model.book.LocalPublicationPreview
import io.shenread.core.model.book.RemoteBookLink
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import java.io.File
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/** Persistent item results are shared by URL import, remote browsing and download management. */
@Singleton
class RemoteLibraryRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val database: ShenReadDatabase,
    val accounts: LibraryServers,
    private val publications: ManagedLocalPublicationRepository,
    private val texts: ManagedLocalBookRepository,
    private val books: BookRepository,
    private val downloader: DirectFileDownloader,
    private val files: DownloadFiles,
    private val resolver: LibraryBookResolver,
) {
    private val dao get() = database.remoteLibraryDao()
    private val records get() = database.downloadTaskDao()
    private companion object {
        const val MAX_BATCH = 200
    }
    private val root get() = File(context.filesDir, "library-downloads").apply { mkdirs() }
    val tasks = combine(dao.observeTasks(), records.observe()) { rows, transfers ->
        val byIdentity = transfers.associateBy { it.identity }
        rows.map { row ->
            val transfer = byIdentity["library:" + row.id]
            val stored = transfer?.state ?: row.state
            val state = if (stored in
                listOf("WAITING", "QUEUED")
            ) {
                LibraryTaskState.QUEUED
            } else {
                LibraryTaskState.valueOf(stored)
            }
            val message = transfer?.message ?: when (state) {
                LibraryTaskState.PAUSED -> "已暂停，下载进度保留"
                LibraryTaskState.QUEUED -> "等待网络或系统调度"
                LibraryTaskState.CANCELLED -> "已取消；已导入图书保留"
                else -> row.message
            }
            LibraryTask(
                row.id, row.label, LibraryOperation.valueOf(row.operation), state, message,
                row.serverId, transfer?.bookId?.takeIf { it.isNotBlank() } ?: row.bookId,
                transfer?.downloaded ?: row.bytes, transfer?.total ?: row.total, row.mode == "ARCHIVE",
                workConflict = row.mode in setOf("WORK_CONFLICT", "ONLINE_CONFLICT"),
            )
        }
    }
    val links = dao.observeLinks().map { rows ->
        rows.map {
            RemoteBookLink(it.serverId, it.path, it.bookId, it.etag, it.modified, it.size, it.member)
        }
    }

    suspend fun browse(server: String, path: String = ""): List<LibraryEntry> = withContext(Dispatchers.IO) {
        LibraryHttp(accounts.connection(server)).list(path)
    }

    suspend fun enqueueUrls(input: String, mode: BookUrlMode): List<String> = database.withTransaction {
        val urls = input.lines().map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        require(urls.size <= MAX_BATCH) { "一次最多添加 200 个网址" }
        urls.map { url ->
            val active = dao.active("URL", url, null)
            if (active != null) {
                active.id
            } else {
                val valid = runCatching { url.toHttpUrl() }.isSuccess
                val task = LibraryTaskEntity(
                    UUID.randomUUID().toString(),
                    url,
                    "URL",
                    if (valid) "QUEUED" else "FAILED",
                    if (valid) "等待识别" else "请输入完整的 HTTP 或 HTTPS 网址",
                    url,
                    mode = mode.name,
                )
                insertTask(task)
                task.id
            }
        }
    }

    suspend fun enqueue(server: String, entries: List<LibraryEntry>, update: Boolean = false): List<String> =
        database.withTransaction {
            entries.filterNot { it.directory }.flatMap { entry ->
                val operation = if (update) "UPDATE" else "DOWNLOAD"
                dao.active(operation, entry.path, server)?.let { listOf(it.id) } ?: run {
                    val allLinks = if (update) dao.links(server, entry.path) else emptyList()
                    if (update) require(allLinks.isNotEmpty()) { "此远程文件尚未关联本地图书" }
                    (if (allLinks.isEmpty()) listOf(null) else allLinks).map { link ->
                        val task = LibraryTaskEntity(
                            UUID.randomUUID().toString(),
                            entryLabel(entry, link),
                            operation, "QUEUED",
                            "等待下载", entry.path, server, if (update) link?.bookId else null,
                            etag = entry.etag, modified = entry.modified, total = entry.size,
                            archiveEntry = link?.member?.takeIf { it.isNotEmpty() },
                        )
                        insertTask(task)
                        task.id
                    }
                }
            }
        }

    suspend fun enqueueUpload(
        server: String,
        folder: String,
        bookId: String,
        name: String,
        overwrite: Boolean,
    ): String = database.withTransaction {
        require(name.isNotBlank() && !name.contains('/') && !name.contains('\\') && name !in setOf(".", "..")) {
            "请填写文件名，不包含目录"
        }
        val segment = "https://library.invalid/".toHttpUrl().newBuilder().addPathSegment(name).build()
            .encodedPath.removePrefix("/")
        val path = folder + segment
        dao.active("UPLOAD", path, server)?.id ?: run {
            val task = LibraryTaskEntity(
                UUID.randomUUID().toString(), name, "UPLOAD", "QUEUED", "等待上传",
                path, server, bookId, overwrite = overwrite,
            )
            insertTask(task)
            task.id
        }
    }

    suspend fun retry(id: String, encoding: String? = null): Unit = database.withTransaction {
        val task = dao.task(id) ?: return@withTransaction
        require(transfer(task.id).state in listOf("PAUSED", "FAILED", "CANCELLED", "WAITING_INPUT")) { "任务仍在运行" }
        dao.put(task.copy(state = "QUEUED", message = "等待重试", encoding = encoding ?: task.encoding))
        records.resume(transfer(id).id)
    }

    suspend fun pending(): List<String> = records.pending().filter { it.kind == "LIBRARY" }
        .map { it.identity.removePrefix("library:") }

    suspend fun allTaskIds(): List<String> = dao.observeTasks().first().map { it.id }

    suspend fun transferId(id: String): Long = transfer(id).id

    private suspend fun transfer(id: String): DownloadTaskEntity {
        records.byIdentity("library:" + id)?.let { return it }
        val task = requireNotNull(dao.task(id)) { "导入任务不存在" }
        insertTask(task)
        return requireNotNull(records.byIdentity("library:" + id))
    }

    private suspend fun insertTask(task: LibraryTaskEntity) {
        dao.put(task)
        records.insert(
            DownloadTaskEntity(
                identity = "library:" + task.id, bookId = task.bookId.orEmpty(),
                chapterIndex = null, title = task.label, url = task.input, kind = "LIBRARY",
                state = if (task.state == "QUEUED") "WAITING" else task.state, downloaded = task.bytes,
                total = task.total, fileName = "download.bin", message = task.message, createdAt = task.createdAt,
            ),
        )
    }

    suspend fun encodingPreview(id: String, encoding: String?): LocalPublicationPreview.Text =
        withContext(Dispatchers.IO) {
            val task = requireNotNull(dao.task(id))
            require(transfer(id).state == "WAITING_INPUT") { "任务已变化，请刷新" }
            val file = requireNotNull(downloaded(task.id)) { "下载原件丢失，请重试下载" }
            val preview = texts.prepare(Uri.fromFile(file).toString())
            try {
                LocalPublicationPreview.Text(texts.preview(preview.token, encoding))
            } finally {
                texts.discard(preview.token)
            }
        }

    suspend fun uploadChoices(): List<Pair<String, String>> = database.bookDao().getAllForProgressSync()
        .filter { it.origin.startsWith("loc_book") }.map { it.bookUrl to it.name }

    suspend fun archiveChoices(id: String): List<String> = withContext(Dispatchers.IO) {
        val task = requireNotNull(dao.task(id))
        require(transfer(id).state == "WAITING_INPUT" && task.mode == "ARCHIVE") { "压缩包任务已变化" }
        LibraryArchives.entries(requireNotNull(downloaded(id)) { "压缩包原件不存在，请重新下载" })
    }

    suspend fun selectArchive(id: String, names: Set<String>): List<String> = withContext(Dispatchers.IO) {
        val parent = requireNotNull(dao.task(id))
        require(transfer(id).state == "WAITING_INPUT" && parent.mode == "ARCHIVE") { "压缩包任务已变化" }
        require(names.isNotEmpty() && names.size <= MAX_BATCH) { "请选择 1 至 200 本图书" }
        val original = requireNotNull(downloaded(id)) { "压缩包原件不存在" }
        val choices = LibraryArchives.entries(original).toSet()
        require(choices.containsAll(names)) { "包内目录已变化，请重新选择" }
        val children = mutableListOf<LibraryTaskEntity>()
        try {
            names.forEach { entry ->
                val child = parent.copy(
                    id = UUID.randomUUID().toString(),
                    label = entry,
                    state = "QUEUED",
                    mode = "FILE",
                    message = "等待导入包内图书",
                    bytes = 0,
                    encoding = null,
                    archiveEntry = entry,
                )
                children += child
                LibraryArchives.extract(original, entry, directory(child.id))
            }
            database.withTransaction {
                require(transfer(id).state == "WAITING_INPUT") { "任务已取消" }
                children.forEach { insertTask(it) }
                val message = "已拆分 ${children.size} 本图书，请查看各项结果"
                dao.put(parent.copy(state = "COMPLETED", message = message))
                records.libraryResult("library:" + id, "", message)
            }
        } catch (error: Exception) {
            children.forEach { directory(it.id).deleteRecursively() }
            throw error
        }
        discardFiles(id)
        children.map { it.id }
    }

    suspend fun originalName(bookId: String): String = database.localDocumentDao().get(bookId)?.fileName
        ?: database.localPublicationDao().get(bookId)?.fileName ?: error("本地原件不存在")

    /** Invoked exclusively by AssetDownloadRunner under the shared admission, retry and cancellation policy. */
    internal suspend fun executeTransfer(record: DownloadTaskEntity) {
        require(record.kind == "LIBRARY")
        val id = record.identity.removePrefix("library:")
        val task = requireNotNull(dao.task(id)) { "导入任务不存在" }
        ensureRunning(id)
        dao.status(id, "RUNNING", "正在处理")
        try {
            if (task.operation == "UPLOAD") upload(task) else import(task, resolver::resolve)
        } catch (conflict: BookIntakeNeedsDecision) {
            awaitIntake(task, "ONLINE_CONFLICT", requireNotNull(conflict.message))
        } finally {
            withContext(NonCancellable) {
                if (dao.task(id)?.state == "RUNNING") dao.status(id, "QUEUED", "等待恢复")
            }
        }
    }

    suspend fun resolveConflict(id: String, choose: BookIntakeChooser) = withContext(Dispatchers.IO) {
        val task = requireNotNull(dao.task(id)) { "导入任务已不存在" }
        database.withTransaction {
            require(transfer(id).state == "WAITING_INPUT") { "任务已变化，请刷新" }
            records.state(transfer(id).id, "RUNNING", "正在核对作品")
            dao.status(id, "RUNNING", "正在核对作品")
        }
        try {
            if (task.mode == "ONLINE_CONFLICT") {
                complete(task, resolver.resolveInteractive(task.input), "已按选择处理作品冲突")
            } else {
                val downloaded = requireNotNull(downloaded(id)) { "下载原件不可用，请重新下载" }
                val file = unpackOrWait(task, downloaded) ?: return@withContext
                val remote = task.serverId?.let { remoteVersion(task, LibraryHttp(accounts.connection(it))) }
                importFile(task, file, remote) { book, candidates, targets ->
                    choose(book, candidates, targets).also { ensureRunning(id) }
                }
            }
        } finally {
            withContext(NonCancellable) {
                if (dao.task(id)?.state == "RUNNING") awaitIntake(task, task.mode, "导入尚未完成，可重新处理或取消")
            }
        }
    }

    private suspend fun awaitIntake(task: LibraryTaskEntity, mode: String, message: String) {
        database.withTransaction {
            dao.put(task.copy(state = "WAITING_INPUT", mode = mode, message = message))
            records.finish(transfer(task.id).id, "WAITING_INPUT", message)
        }
    }

    internal suspend fun discardFiles(id: String) = withContext(Dispatchers.IO) {
        directory(id).deleteRecursively()
        records.byIdentity("library:" + id)?.let { files.discard(it.id) }
    }

    internal suspend fun removeDownloadTask(id: String, transferId: Long) = withContext(Dispatchers.IO) {
        database.withTransaction {
            check(directory(id).deleteRecursively()) { "无法删除导入临时文件" }
            files.discard(transferId)
            dao.deleteTask(id)
            records.delete(transferId)
        }
    }

    private suspend fun import(task: LibraryTaskEntity, detail: suspend (String) -> BookId) =
        withContext(Dispatchers.IO) {
            if (task.operation == "URL" && task.mode == "DETAIL") {
                complete(task, detail(task.input), "已加入书架")
                return@withContext
            }
            val connection = task.serverId?.let { accounts.connection(it) }
            val http = LibraryHttp(connection)
            val expected = connection?.let { remoteVersion(task, http) }
            val linked = task.serverId?.let { server ->
                dao.links(server, task.input).find { it.member == task.archiveEntry.orEmpty() }
            }
            if (task.operation == "UPDATE" && linked != null && expected != null && unchanged(linked, expected)) {
                complete(task, BookId(linked.bookId), "远端文件未变化")
                return@withContext
            }
            val downloaded = downloadOrDetail(task, http, expected, detail) ?: return@withContext
            if (expected != null) {
                val after = http.stat(task.input) ?: error("下载期间远端文件被移除，请刷新后重试")
                require(
                    after.etag == expected.etag && after.size == expected.size && after.modified == expected.modified,
                ) {
                    "下载期间远端文件变化，请刷新后重试"
                }
            }
            ensureRunning(task.id)
            val original = unpackOrWait(task, downloaded) ?: return@withContext
            if (connection != null) {
                require(accounts.connection(connection.server.id) == connection) {
                    "下载期间书库配置发生变化，请确认服务器后重试"
                }
            }
            importFile(task, original, expected)
        }

    private suspend fun remoteVersion(task: LibraryTaskEntity, http: LibraryHttp): LibraryEntry {
        val entry = http.stat(task.input) ?: error("远端文件已移除，本地书籍保留")
        require(!entry.directory) { "请选择文件" }
        require(task.etag == null || task.etag == entry.etag) { "远端文件已变化，请刷新书库后重新添加" }
        return entry
    }

    @Suppress("ThrowsCount") // Preserve cancellation and the original file error when source fallback also fails.
    private suspend fun downloadOrDetail(
        task: LibraryTaskEntity,
        http: LibraryHttp,
        expected: LibraryEntry?,
        detail: suspend (String) -> BookId,
    ): File? {
        val common = transfer(task.id)
        val url = http.fileUrl(task.input)
        if (records.retarget(common.id, url) > 0 && common.url.startsWith("http")) files.discard(common.id)
        downloaded(task.id)?.let { return it }
        val file = try {
            http.download(
                task.input, files.directory(common.id), expected, task.mode == "FILE",
                progress = { _, _ -> ensureRunning(task.id) },
                downloader = downloader, checkpoint = transfer(task.id),
                saveCheckpoint = { update ->
                    records.progress(common.id, update.bytes, update.total, update.etag, update.modified)
                    update.notice?.let { records.retry(common.id, common.retries, 0, it) }
                },
                saveName = { name, mime -> records.fileMetadata(common.id, name, mime) },
            )
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            if (error is io.shenread.core.contracts.source.TransientNetworkException ||
                task.operation != "URL" || task.mode != "AUTO"
            ) {
                throw error
            }
            // Detail pages may need source cookies or scripted requests unavailable to the file client.
            try {
                complete(task, detail(task.input), "已通过书源识别并加入书架")
            } catch (
                cancelled: CancellationException,
            ) {
                throw cancelled
            } catch (conflict: BookIntakeNeedsDecision) {
                throw conflict
            } catch (_: Exception) {
                throw error
            }
            return null
        }
        if (file == null) complete(task, detail(task.input), "已识别详情网址并加入书架")
        return file
    }

    private suspend fun unpackOrWait(task: LibraryTaskEntity, file: File): File? {
        if (LibraryArchives.entries(file).isEmpty()) return file
        val member = task.archiveEntry
        if (member != null) return LibraryArchives.extract(file, member, File(directory(task.id), "member"))
        dao.put(task.copy(state = "WAITING_INPUT", mode = "ARCHIVE", message = "压缩包已下载，请选择包内图书"))
        records.finish(transfer(task.id).id, "WAITING_INPUT", "压缩包已下载，请选择包内图书")
        return null
    }

    private suspend fun prepareFile(task: LibraryTaskEntity, file: File): LocalPublicationPreview {
        val uri = Uri.fromFile(file).toString()
        if (task.operation != "UPDATE") return publications.prepare(uri)
        val id = BookId(requireNotNull(task.bookId))
        return if (database.localDocumentDao().get(id.value) != null) {
            LocalPublicationPreview.Text(texts.prepareReplacement(id, uri))
        } else {
            publications.prepareReplacement(id, uri)
        }
    }

    private suspend fun importFile(
        task: LibraryTaskEntity,
        file: File,
        remote: LibraryEntry?,
        choose: BookIntakeChooser? = null,
    ) {
        var preview = prepareFile(task, file)
        try {
            val common = transfer(task.id)
            records.progress(common.id, file.length(), file.length(), common.etag, common.lastModified)
            if (preview is LocalPublicationPreview.Text && task.encoding == null) {
                dao.status(task.id, "WAITING_INPUT", "文件已下载，请确认正文编码")
                records.finish(transfer(task.id).id, "WAITING_INPUT", "文件已下载，请确认正文编码")
                return
            }
            val decision = if (task.operation == "UPDATE") {
                LibraryIntakeDecision(preview)
            } else {
                LibraryIntakePolicy(publications, books).decide(preview, choose)
            }
            if (decision == null) {
                awaitIntake(task, "WORK_CONFLICT", "发现本机作品候选；下载原件已保留，请核对共存或迁移")
                return
            }
            preview = decision.preview
            ensureRunning(task.id)
            dao.progress(task.id, file.length(), file.length(), "正在校验并导入")
            val publish: suspend () -> Unit = {
                publications.commitLinked(preview, task.encoding) { id ->
                    ensureRunning(task.id)
                    decision.from?.let { publications.carryIntakeFields(it, id, decision.carry) }
                    if (remote != null && task.serverId != null) {
                        dao.put(
                            RemoteBookLinkEntity(
                                requireNotNull(task.serverId),
                                remote.path,
                                id.value,
                                remote.etag,
                                remote.modified,
                                remote.size,
                                task.archiveEntry.orEmpty(),
                            ),
                        )
                    }
                    books.restoreToShelf(id)
                    val name = database.bookDao().getByUrl(id.value)?.name.orEmpty()
                    val message = if (task.operation == "UPDATE") {
                        "原件已更新，阅读记录保留；内容改版后请核对位置，未匹配标注保留原锚点"
                    } else {
                        "已导入《$name》"
                    }
                    records.libraryResult("library:" + task.id, id.value, message)
                    dao.put(
                        task.copy(
                            state = "COMPLETED",
                            bookId = id.value,
                            message = message,
                            bytes = file.length(),
                            total = file.length(),
                        ),
                    )
                }
            }
            // Publication/TXT commits own the replacement fence, including source-link publication.
            publish()
        } finally {
            withContext(NonCancellable) {
                publications.discard(preview)
                if (dao.task(task.id)?.state == "COMPLETED") discardFiles(task.id)
            }
        }
    }

    private suspend fun upload(task: LibraryTaskEntity) = withContext(Dispatchers.IO) {
        val connection = accounts.connection(requireNotNull(task.serverId))
        val http = LibraryHttp(connection)
        val existing = http.stat(task.input)
        require(existing == null || task.overwrite) { "远端已有同名文件，请另存或明确选择覆盖" }
        val etag = existing?.etag
        require(existing == null || (etag != null && !etag.startsWith("W/"))) { "远端不支持安全覆盖，请另存文件" }
        val id = BookId(requireNotNull(task.bookId))
        val file = File(directory(task.id).apply { mkdirs() }, "upload-original")
        try {
            if (database.localDocumentDao().get(id.value) != null) {
                texts.exportOriginal(id, Uri.fromFile(file).toString())
            } else {
                publications.exportOriginal(id, Uri.fromFile(file).toString())
            }
            ensureRunning(task.id)
            http.upload(task.input, file, etag)
            val remote = requireNotNull(http.stat(task.input)) { "上传后无法确认远端文件，请刷新书库" }
            require(accounts.connection(connection.server.id) == connection) {
                "上传期间书库配置变化，文件已写入原服务器，请确认配置后刷新"
            }
            withContext(NonCancellable) {
                database.withTransaction {
                    dao.put(
                        RemoteBookLinkEntity(
                            connection.server.id,
                            remote.path,
                            id.value,
                            remote.etag,
                            remote.modified,
                            remote.size,
                        ),
                    )
                    ensureRunning(task.id)
                    dao.put(task.copy(state = "COMPLETED", bookId = id.value, message = "已上传并关联远程文件"))
                    records.libraryResult("library:" + task.id, id.value, "已上传并关联远程文件")
                }
                discardFiles(task.id)
            }
        } finally {
            file.delete()
        }
    }

    private suspend fun complete(task: LibraryTaskEntity, id: BookId, message: String) {
        database.withTransaction {
            ensureRunning(task.id)
            books.restoreToShelf(id)
            dao.put(task.copy(state = "COMPLETED", bookId = id.value, message = message))
            records.libraryResult("library:" + task.id, id.value, message)
        }
        discardFiles(task.id)
    }

    private suspend fun ensureRunning(id: String) {
        currentCoroutineContext().ensureActive()
        if (transfer(id).state != "RUNNING") throw CancellationException("任务已暂停或取消")
    }

    private fun directory(id: String): File {
        require(id.matches(Regex("[a-zA-Z0-9-]{1,80}")))
        return File(root, id)
    }
    private suspend fun downloaded(id: String): File? {
        val staged = directory(id).listFiles()?.firstOrNull {
            it.isFile &&
                it.name !in setOf("download.part", "upload-original")
        }
        if (staged != null) return staged
        return files.completed(transfer(id)).takeIf { it.isFile }
    }

    private fun unchanged(link: RemoteBookLinkEntity, entry: LibraryEntry): Boolean =
        if (link.etag != null && entry.etag != null) {
            link.etag == entry.etag
        } else {
            link.modified > 0 && entry.modified > 0 && link.modified == entry.modified && link.size == entry.size
        }

    private fun entryLabel(entry: LibraryEntry, link: RemoteBookLinkEntity?): String =
        link?.member?.takeIf { it.isNotEmpty() }?.let { "${entry.name} / $it" } ?: entry.name
}
