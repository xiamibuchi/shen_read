package io.shenread.core.data.repository

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.room.withTransaction
import com.google.gson.Gson
import dagger.hilt.android.qualifiers.ApplicationContext
import io.shenread.core.common.di.IoDispatcher
import io.shenread.core.common.performance.readerStartupWork
import io.shenread.core.contracts.repository.LocalBookRepository
import io.shenread.core.contracts.repository.ReadingPositionSession
import io.shenread.core.data.localbook.LegacyTxtMigration
import io.shenread.core.data.localbook.LocalBookBackup
import io.shenread.core.data.localbook.LocalTextFiles
import io.shenread.core.data.localbook.PublicationFileVerification
import io.shenread.core.data.localbook.ReadingPositionWriter
import io.shenread.core.data.localbook.TxtFileCodec
import io.shenread.core.data.localbook.TxtManifest
import io.shenread.core.data.mapper.toBook
import io.shenread.core.data.sync.ProgressSyncJournal
import io.shenread.core.database.ShenReadDatabase
import io.shenread.core.database.entity.BookChapterEntity
import io.shenread.core.database.entity.BookEntity
import io.shenread.core.database.entity.LocalDocumentEntity
import io.shenread.core.database.entity.ReadingPositionEntity
import io.shenread.core.model.book.Book
import io.shenread.core.model.book.BookChapter
import io.shenread.core.model.book.BookId
import io.shenread.core.model.book.ChapterContent
import io.shenread.core.model.book.ReadingLocator
import io.shenread.core.model.book.ReadingSource
import io.shenread.core.model.book.TxtImportResult
import io.shenread.core.model.book.TxtMetadata
import io.shenread.core.model.book.TxtPreview
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

// Application boundary: report provider/decoder/database errors while propagating cancellation.
@Suppress("TooGenericExceptionCaught")
@Singleton
class ManagedLocalBookRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val database: ShenReadDatabase,
    private val files: LocalTextFiles,
    @IoDispatcher private val io: CoroutineDispatcher,
    private val progressSync: ProgressSyncJournal = ProgressSyncJournal(database),
) : LocalBookRepository {
    private data class Session(
        val dir: File,
        val fileName: String,
        val uri: String?,
        val bookId: String? = null,
        val expectedRevision: String? = null,
        val backup: LocalBookBackup.Snapshot? = null,
        val originalName: String = "original.bin",
        val expectedRawHash: String? = null,
        val preparedRawHash: String? = null,
    )
    private val sessions = ConcurrentHashMap<String, Session>()
    private val commitMutex = Mutex()
    private val dao get() = database.localDocumentDao()
    private val gson = Gson()
    private val legacy = LegacyTxtMigration(database, files)
    private companion object {
        const val PROGRESS_INTERVAL_NS = 100_000_000L
        const val COPY_BUFFER = 65536
        const val KIB = 1024
        const val TOC_PREVIEW_COUNT = 30
    }
    private var recovered = false
    private val startedAt = System.currentTimeMillis()
    private val positionWriter = ReadingPositionWriter(
        CoroutineScope(SupervisorJob() + io),
        ::persistPosition,
        { android.util.Log.e("ReadingPosition", "无法保存阅读进度", it) },
        persistWithOrigin = ::persistRecordedPosition,
    )

    override suspend fun isOriginalAvailable(bookId: BookId): Boolean = withContext(io) {
        val document = dao.get(bookId.value) ?: return@withContext false
        val directory = runCatching { files.directory(bookId.value, document.revision) }.getOrNull()
            ?: return@withContext false
        val original = if (document.rawHash.startsWith("legacy:")) {
            File(directory, "original.bin")
        } else {
            runCatching { files.original(directory, document.rawHash) }.getOrNull()
        }
        original?.isFile == true
    }

    override fun recordPosition(bookId: BookId, locator: ReadingLocator) {
        positionWriter.recordLegacy(bookId, locator)
    }

    internal suspend fun flushPosition(bookId: BookId) = positionWriter.flushAccepted(bookId)

    internal suspend fun <T> replacePosition(bookId: BookId, action: suspend () -> T): T =
        positionWriter.replace(bookId, action)

    /** The LAN sample hands off only on explicit confirmation; stale browser bases cannot overwrite readers. */
    internal suspend fun acceptWebHandoff(
        bookId: BookId,
        expected: ReadingLocator?,
        locator: ReadingLocator,
        validate: suspend () -> Unit,
        onCommitted: suspend () -> Unit = {},
        publish: Boolean = true,
    ) = withContext(io) {
        positionWriter.replace(bookId) {
            database.withTransaction {
                val current = dao.position(bookId.value)?.let {
                    gson.fromJson(it.locatorJson, ReadingLocator::class.java)
                }
                require(current == expected) { "手机阅读位置已变化，请重新打开网页图书后选择接续位置" }
                require(database.bookDao().getByUrl(bookId.value) != null) { "图书已不存在" }
                validate()
                persistPositionValue(bookId, locator, publish, publish)
                onCommitted()
            }
        }
    }

    override suspend fun prepare(uri: String, progress: (String) -> Unit): TxtPreview = withContext(io) {
        recover()
        val token = UUID.randomUUID().toString()
        val dir = File(files.root, "staging-$token").apply { check(mkdirs()) }
        try {
            val parsed = Uri.parse(uri)
            val name = runCatching {
                context.contentResolver.query(parsed, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                    ?.use { if (it.moveToFirst()) it.getString(0) else null }
            }.getOrNull() ?: parsed.lastPathSegment?.substringAfterLast('/') ?: "未命名.txt"
            val rawDigest = java.security.MessageDigest.getInstance("SHA-256")
            var lastProgress = 0L
            context.contentResolver.openInputStream(parsed).use { input ->
                requireNotNull(input) { "无法读取所选文件，请重新选择" }
                FileOutputStream(File(dir, "original.bin")).use { output ->
                    val buffer = ByteArray(COPY_BUFFER)
                    var count = 0L
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val size = input.read(buffer)
                        if (size < 0) break
                        output.write(buffer, 0, size)
                        rawDigest.update(buffer, 0, size)
                        count += size
                        val now = System.nanoTime()
                        if (now - lastProgress >= PROGRESS_INTERVAL_NS) {
                            lastProgress = now
                            progress("正在复制 ${count / KIB} KiB")
                        }
                    }
                    output.fd.sync()
                }
            }
            val inputFile = File(dir, "original.bin")
            val snapshot = if (LocalBookBackup.isZip(inputFile)) {
                val archive = File(dir, "archive.zip")
                check(inputFile.renameTo(archive))
                val coroutine = currentCoroutineContext()
                LocalBookBackup.extract(archive, dir) { coroutine.ensureActive() }
            } else {
                null
            }
            sessions[token] = Session(
                dir,
                snapshot?.document?.fileName ?: name,
                uri,
                backup = snapshot,
                preparedRawHash = rawDigest.digest().joinToString("") { "%02x".format(it) },
            )
            preview(token, null)
        } catch (error: Exception) {
            sessions.remove(token)
            dir.deleteRecursively()
            throw error
        }
    }

    override suspend fun prepareEncoding(bookId: BookId): TxtPreview = withContext(io) {
        recover()
        commitMutex.withLock { if (dao.get(bookId.value) == null) legacy.migrate(bookId.value) }
        val doc = dao.get(bookId.value) ?: error("这是旧版导入的书籍，请重新选择原 TXT 导入；现有正文仍可阅读")
        val dir = files.directory(doc.bookUrl, doc.revision)
        val raw = if (doc.rawHash.startsWith("legacy:")) File(dir, "original.bin") else files.original(dir, doc.rawHash)
        require(raw.isFile) { "原始文件不可用，无法更改编码；现有正文仍可阅读" }
        require(TxtFileCodec.hash(raw) == doc.rawHash) { "原件校验失败，请重新选择原文件；现有正文仍可阅读" }
        val token = UUID.randomUUID().toString()
        sessions[token] = Session(
            dir,
            doc.fileName,
            doc.sourceUri,
            doc.bookUrl,
            doc.revision,
            originalName = raw.name,
            expectedRawHash = doc.rawHash,
        )
        preview(token, doc.charsetOverride ?: doc.charset).copy(charsetOverride = doc.charsetOverride)
    }

    override suspend fun prepareReplacement(bookId: BookId, uri: String): TxtPreview = withContext(io) {
        val preview = prepare(uri)
        val session = checkNotNull(sessions[preview.token])
        require(session.backup == null) { "更新原件请选择 TXT，备份请从书架导入" }
        val document = dao.get(bookId.value)
        sessions[preview.token] = session.copy(
            bookId = bookId.value,
            expectedRevision = document?.revision,
            expectedRawHash = document?.rawHash,
        )
        preview.copy(bookId = bookId)
    }

    internal suspend fun inspectImport(preview: TxtPreview): Book = withContext(io) {
        val session = requireNotNull(sessions[preview.token]) { "导入预览已失效" }
        val hash = rawHash(session, File(session.dir, session.originalName))
        val id = session.bookId ?: dao.byHash(hash)?.bookUrl ?: session.backup?.book?.bookUrl
        val existing = id?.let { database.bookDao().getByUrl(it) }
        if (existing != null) return@withContext existing.toBook()
        session.backup?.book?.let { return@withContext it.toBook() }
        val (title, author) = TxtMetadata.splitNameAuthor(session.fileName.substringBeforeLast('.'))
        Book(BookId("pending:${preview.token}"), title, author, "loc_book", null, null, 0, 0, null, null, 0)
    }

    internal suspend fun selectReplacement(preview: TxtPreview, bookId: BookId, expected: Book?): TxtPreview =
        withContext(io) {
            val session = requireNotNull(sessions[preview.token]) { "导入预览已失效" }
            require(session.backup == null) { "阅读备份不能作为替换原件，请使用恢复阅读数据" }
            val document = database.withTransaction {
                require(expected == null || database.bookDao().getByUrl(bookId.value)?.toBook() == expected) {
                    "旧书已变化，请重新预览"
                }
                requireNotNull(dao.get(bookId.value)) { "目标不是可替换的 TXT" }
            }
            sessions[preview.token] = session.copy(
                bookId = bookId.value,
                expectedRevision = document.revision,
                expectedRawHash = document.rawHash,
            )
            preview.copy(bookId = bookId)
        }

    override suspend fun preview(token: String, charset: String?): TxtPreview = withContext(io) {
        val session = sessions[token] ?: error("导入预览已失效，请重新选择文件")
        session.backup?.let { snapshot ->
            return@withContext TxtPreview(
                token,
                session.fileName,
                snapshot.document.charset,
                "恢复《${snapshot.book.name}》：含正文、目录、书签、高亮及阅读进度。已有同本书时合并标注并保留当前进度。",
                isBackup = true,
            )
        }
        val original = File(session.dir, session.originalName)
        val detected = runCatching { TxtFileCodec.detect(original) }
        val encoding = charset ?: detected.getOrDefault("GB18030")
        val result = runCatching { TxtFileCodec.preview(original, encoding) }
        TxtPreview(
            token,
            session.fileName,
            encoding,
            result.getOrDefault(""),
            if (charset == null && detected.isFailure) {
                "自动识别未能确定编码，请手动选择并检查预览"
            } else if (result.isFailure) {
                "此编码无法解码正文，请选择其他编码"
            } else {
                "请确认正文没有乱码，可手动切换编码；完整文件将在确认后校验。"
            },
            session.bookId?.let(::BookId),
        )
    }

    override suspend fun commit(token: String, charset: String?, progress: (String) -> Unit): TxtImportResult =
        commitInternal(token, charset, progress, null)

    /** Receipt is synchronous after our own fresh publication; decoding remains cancellable. */
    internal suspend fun commitWithReceipt(
        token: String,
        charset: String?,
        beforeCommit: suspend (BookId) -> Unit = {},
        onPublished: (BookId) -> Unit,
    ): TxtImportResult = commitInternal(token, charset, {}, onPublished, beforeCommit)

    /** Remote imports publish their task result and source association in the same transaction as the book. */
    internal suspend fun commitLinked(
        token: String,
        charset: String?,
        beforeCommit: suspend (BookId) -> Unit,
    ): TxtImportResult = commitInternal(token, charset, {}, null, beforeCommit)

    private suspend fun commitInternal(
        token: String,
        charset: String?,
        progress: (String) -> Unit,
        onPublished: ((BookId) -> Unit)?,
        beforeCommit: suspend (BookId) -> Unit = {},
    ): TxtImportResult = withContext(io) {
        val replacing = sessions[token]?.bookId
        val action: suspend () -> TxtImportResult = {
            commitDocument(token, charset, progress, onPublished, beforeCommit)
        }
        if (replacing == null) action() else positionWriter.replace(BookId(replacing), action)
    }

    private suspend fun commitDocument(
        token: String,
        charset: String?,
        progress: (String) -> Unit,
        onPublished: ((BookId) -> Unit)?,
        beforeCommit: suspend (BookId) -> Unit = {},
    ): TxtImportResult = withContext(io) {
        commitMutex.withLock {
            val session = sessions[token] ?: error("导入预览已失效，请重新选择文件")
            val original = File(session.dir, session.originalName)
            val hash = rawHash(session, original)
            if (onPublished != null) require(dao.byHash(hash) == null) { "此原件已经导入，不能覆盖" }
            existingImport(session, hash)?.let { result ->
                database.withTransaction { beforeCommit(result.bookId) }
                discard(token)
                return@withLock result
            }
            val encoding = session.backup?.document?.charset ?: charset ?: TxtFileCodec.detect(original)
            val previous = session.bookId?.let { dao.get(it) }
            val tocRule = existingTocRule(previous)
            val duplicate = dao.byHash(hash)
            require(session.bookId == null || duplicate == null || duplicate.bookUrl == session.bookId) {
                "此文件已作为另一本书存在，请从书架打开已有书籍"
            }
            val working = File(files.root, "work-${UUID.randomUUID()}").apply { check(mkdirs()) }
            try {
                progress("正在解码、校验正文并建立目录")
                val coroutine = currentCoroutineContext()
                val manifest = if (session.backup == null) {
                    TxtFileCodec.normalize(original, File(working, "content.utf8"), encoding, tocRule) {
                        coroutine.ensureActive()
                    }
                } else {
                    File(session.dir, "content.utf8").copyTo(File(working, "content.utf8"))
                    File(session.dir, "manifest.json").reader().use { gson.fromJson(it, TxtManifest::class.java) }
                }
                if (session.bookId != null) {
                    require(manifest.chapters.any { it.end > it.start }) { "新原件没有有效正文目录，旧书和进度已保留" }
                }
                progress("正在保存原件和索引")
                if (original.exists()) {
                    original.copyTo(File(working, "original.bin"))
                    FileOutputStream(File(working, "original.bin"), true).use { it.fd.sync() }
                }
                FileOutputStream(File(working, "manifest.json")).use { output ->
                    output.write(gson.toJson(manifest).toByteArray())
                    output.fd.sync()
                }
                val id = documentId(session, hash)
                val destination = files.directory(id, manifest.revision)
                check(destination.parentFile!!.isDirectory || destination.parentFile!!.mkdirs())
                if (destination.exists()) {
                    check(TxtFileCodec.hash(File(destination, "content.utf8")) == manifest.revision) {
                        "已有正文校验失败，请重新导入"
                    }
                    publishOriginal(working, destination, hash)
                } else {
                    check(working.renameTo(destination)) { "无法发布本地正文，请检查存储空间后重试" }
                }
                PublicationFileVerification.record(File(destination, "content.utf8"), manifest.revision)
                val indexName = "index-${UUID.randomUUID()}.json"
                FileOutputStream(File(destination, indexName)).use { output ->
                    output.write(gson.toJson(manifest).toByteArray())
                    output.fd.sync()
                }
                coroutine.ensureActive()
                val book = publishFresh(id, hash, onPublished, beforeCommit) {
                    saveDocument(session, id, hash, encoding, charset, manifest, indexName, previous)
                }
                discard(token)
                TxtImportResult(BookId(id), book.name, manifest.chapters.size, encoding)
            } finally {
                working.deleteRecursively()
            }
        }
    }

    private fun existingTocRule(previous: LocalDocumentEntity?): String =
        previous?.let { files.manifest(it.bookUrl, it.revision, it.indexName).tocRule }
            ?.takeUnless { it == "LEGACY" } ?: "AUTO"

    private suspend fun publishFresh(
        id: String,
        hash: String,
        onPublished: ((BookId) -> Unit)?,
        beforeCommit: suspend (BookId) -> Unit,
        save: suspend () -> BookEntity,
    ): BookEntity = withContext(NonCancellable) {
        val published = database.withTransaction {
            if (onPublished != null) {
                require(database.bookDao().getByUrl(id) == null && dao.byHash(hash) == null) {
                    "此书已经导入，恢复不会覆盖已有内容"
                }
            }
            save().also {
                onPublished?.invoke(BookId(id))
                beforeCommit(BookId(id))
            }
        }
        published
    }

    private fun rawHash(session: Session, original: File): String =
        session.backup?.document?.rawHash ?: session.preparedRawHash ?: TxtFileCodec.hash(original)

    private fun publishOriginal(working: File, destination: File, hash: String) {
        val raw = File(working, "original.bin")
        if (!raw.isFile) return
        val variant = files.originalVariant(destination, hash)
        if (!variant.isFile) check(raw.renameTo(variant)) { "无法发布更新后的原件，请重试" }
        check(TxtFileCodec.hash(variant) == hash) { "原件校验失败，请重新选择文件" }
    }

    private suspend fun documentId(session: Session, hash: String): String {
        val backupId = session.backup?.book?.bookUrl?.takeIf { database.bookDao().getByUrl(it) == null }
        return session.bookId ?: dao.byHash(hash)?.bookUrl ?: backupId ?: "local:${UUID.randomUUID()}"
    }

    private suspend fun existingImport(session: Session, hash: String): TxtImportResult? {
        if (session.bookId != null) return null
        val existing = dao.byHash(hash) ?: return null
        // Never report a damaged duplicate as a successful import.
        files.manifest(existing.bookUrl, existing.revision, existing.indexName)
        val original = files.original(files.directory(existing.bookUrl, existing.revision), existing.rawHash)
        require(original.isFile && TxtFileCodec.hash(original) == hash) {
            "已有托管原件不可用或校验失败；旧书正文与进度已保留，请通过原件更新或备份恢复修复"
        }
        session.backup?.let { snapshot -> database.withTransaction { restoreAnnotations(existing.bookUrl, snapshot) } }
        val book = checkNotNull(database.bookDao().getByUrl(existing.bookUrl))
        return TxtImportResult(BookId(existing.bookUrl), book.name, book.totalChapterCount, existing.charset)
    }

    private suspend fun saveDocument(
        session: Session,
        id: String,
        hash: String,
        encoding: String,
        charset: String?,
        manifest: TxtManifest,
        indexName: String,
        previous: LocalDocumentEntity?,
    ): BookEntity = database.withTransaction {
        check(session.bookId == null || dao.get(id)?.revision == session.expectedRevision) { "书籍已被更新，请重新预览" }
        check(session.bookId == null || dao.get(id)?.rawHash == session.expectedRawHash) { "原件已更新，请重新预览" }
        val existing = database.bookDao().getByUrl(id)
        val rawName = session.fileName.substringBeforeLast('.').ifBlank { "未命名" }
        val (name, author) = TxtMetadata.splitNameAuthor(rawName)
        val updated = existing?.copy(totalChapterCount = manifest.chapters.size, updatedAt = System.currentTimeMillis())
            ?: session.backup?.book?.copy(bookUrl = id, sourceBookUrl = id)
            ?: BookEntity(
                id, name, author, "loc_book", null, null, 0, manifest.chapters.size,
                null, null, System.currentTimeMillis(),
            )
        database.bookDao().upsert(updated)
        database.chapterDao().deleteChapters(id)
        database.chapterDao().upsertChapters(
            manifest.chapters.mapIndexed { index, chapter ->
                val url = "txt:${manifest.revision}:$index"
                BookChapterEntity(
                    bookUrl = id,
                    chapterIndex = index,
                    title = chapter.title,
                    isVolume = false,
                    url = url,
                )
            },
        )
        dao.put(
            LocalDocumentEntity(
                id, manifest.revision, hash, session.fileName, encoding,
                session.backup?.document?.charsetOverride ?: charset, session.uri, indexName,
                previous?.bypassRules ?: session.backup?.document?.bypassRules ?: false,
            ),
        )
        session.backup?.let { restoreAnnotations(id, it) }
        updated
    }

    override suspend fun discard(token: String) = withContext(io) {
        sessions.remove(token)?.takeIf { it.dir.name.startsWith("staging-") }?.dir?.deleteRecursively()
        Unit
    }

    override suspend fun rebuildToc(bookId: BookId, rule: String) = withContext(io) {
        recover()
        commitMutex.withLock {
            val doc = dao.get(bookId.value) ?: error("请先阅读此书以完成旧数据迁移")
            val manifest = files.manifest(doc.bookUrl, doc.revision, doc.indexName)
            val dir = files.directory(doc.bookUrl, doc.revision)
            val coroutine = currentCoroutineContext()
            val rebuilt = TxtFileCodec.reindex(File(dir, "content.utf8"), manifest, rule) { coroutine.ensureActive() }
            val indexName = "index-${UUID.randomUUID()}.json"
            FileOutputStream(File(dir, indexName)).use { output ->
                output.write(gson.toJson(rebuilt).toByteArray())
                output.fd.sync()
            }
            coroutine.ensureActive()
            withContext(NonCancellable) {
                database.withTransaction {
                    check(dao.get(bookId.value) == doc) { "书籍已变更，请重新生成目录" }
                    database.chapterDao().deleteChapters(doc.bookUrl)
                    database.chapterDao().upsertChapters(
                        rebuilt.chapters.mapIndexed { index, chapter ->
                            BookChapterEntity(doc.bookUrl, index, chapter.title, url = "txt:${doc.revision}:$index")
                        },
                    )
                    database.chapterDao().updateChapterCount(doc.bookUrl, rebuilt.chapters.size)
                    dao.put(doc.copy(indexName = indexName))
                }
            }
        }
    }

    override suspend fun previewToc(bookId: BookId, rule: String): List<String> = withContext(io) {
        val doc = dao.get(bookId.value) ?: error("请先阅读此书以完成旧数据迁移")
        val manifest = files.manifest(doc.bookUrl, doc.revision, doc.indexName)
        val coroutine = currentCoroutineContext()
        val rebuilt = TxtFileCodec.reindex(
            File(files.directory(doc.bookUrl, doc.revision), "content.utf8"),
            manifest,
            rule,
        ) {
            coroutine.ensureActive()
        }
        listOf("共 ${rebuilt.chapters.size} 章") + rebuilt.chapters.take(TOC_PREVIEW_COUNT).map { it.title }
    }

    override suspend fun setReplacementsEnabled(bookId: BookId, enabled: Boolean) = withContext(io) {
        commitMutex.withLock {
            val doc = dao.get(bookId.value) ?: error("请先载入本地书正文")
            dao.put(doc.copy(bypassRules = !enabled))
        }
    }

    override suspend fun textRange(bookId: BookId, revision: String, start: Long, end: Long): String = withContext(io) {
        val doc = dao.get(bookId.value) ?: error("本地书不存在")
        require(doc.revision == revision) { "正文已变更，请重新选择文字" }
        require(end - start in 0..TxtFileCodec.MAX_WINDOW) { "选区超过 128 Ki 字符，请缩小选区或备份整本书" }
        TxtFileCodec.read(
            File(files.directory(doc.bookUrl, revision), "content.utf8"),
            files.manifest(doc.bookUrl, revision, doc.indexName),
            start,
            end,
        )
    }

    override suspend fun export(bookId: BookId, uri: String) = withContext(io) {
        val snapshot = database.withTransaction {
            val doc = dao.get(bookId.value) ?: error("请先阅读此书以完成旧数据迁移")
            LocalBookBackup.Snapshot(
                book = checkNotNull(database.bookDao().getByUrl(doc.bookUrl)),
                document = doc,
                bookmarks = database.bookmarkDao().getByBook(doc.bookUrl),
                highlights = database.highlightDao().getByBook(doc.bookUrl),
                position = dao.position(doc.bookUrl),
            )
        }
        val manifest = files.manifest(
            snapshot.document.bookUrl,
            snapshot.document.revision,
            snapshot.document.indexName,
        )
        val coroutine = currentCoroutineContext()
        context.contentResolver.openOutputStream(Uri.parse(uri), "wt").use { output ->
            requireNotNull(output) { "无法写入备份，请重新选择保存位置" }
            LocalBookBackup.write(
                snapshot,
                files.directory(snapshot.document.bookUrl, snapshot.document.revision),
                manifest,
                output,
            ) {
                coroutine.ensureActive()
            }
        }
    }

    internal suspend fun exportOriginal(bookId: BookId, destination: String) = withContext(io) {
        val doc = requireNotNull(dao.get(bookId.value)) { "TXT 原件不存在" }
        val original = files.original(files.directory(bookId.value, doc.revision), doc.rawHash)
        val check = currentCoroutineContext()
        PublicationFileVerification.cancellable(check::ensureActive)(original, doc.rawHash)
        original.inputStream().use { input ->
            requireNotNull(context.contentResolver.openOutputStream(Uri.parse(destination), "wt")).use { output ->
                val buffer = ByteArray(COPY_BUFFER)
                while (true) {
                    check.ensureActive()
                    val count = input.read(buffer)
                    if (count < 0) break
                    output.write(buffer, 0, count)
                }
            }
        }
    }

    private suspend fun restoreAnnotations(id: String, snapshot: LocalBookBackup.Snapshot) {
        val existingBookmarks = database.bookmarkDao().getByBook(id)
        for (bookmark in snapshot.bookmarks) {
            if (existingBookmarks.none {
                    it.chapterIndex == bookmark.chapterIndex &&
                        it.charOffset == bookmark.charOffset &&
                        it.locatorJson == bookmark.locatorJson &&
                        it.note == bookmark.note
                }
            ) {
                database.bookmarkDao().insert(bookmark.copy(id = 0, bookUrl = id))
            }
        }
        val existingHighlights = database.highlightDao().getByBook(id)
        for (highlight in snapshot.highlights) {
            if (existingHighlights.none {
                    it.chapterIndex == highlight.chapterIndex &&
                        it.startOffset == highlight.startOffset &&
                        it.endOffset == highlight.endOffset &&
                        it.locatorJson == highlight.locatorJson &&
                        it.note == highlight.note
                }
            ) {
                database.highlightDao().upsert(highlight.copy(id = 0, bookUrl = id))
            }
        }
        if (dao.position(id) == null) snapshot.position?.let { dao.savePosition(it.copy(bookUrl = id)) }
    }

    override suspend fun position(bookId: BookId): ReadingLocator? = positionWriter.read(bookId) {
        withContext(io) {
            dao.position(bookId.value)?.let { gson.fromJson(it.locatorJson, ReadingLocator::class.java) }
        }
    }

    override fun openPositionSession(bookId: BookId): ReadingPositionSession {
        val session = positionWriter.open(bookId)
        return object : ReadingPositionSession {
            private var initial = true
            override fun record(locator: ReadingLocator) {
                if (initial) session.recordLocal(locator) else session.record(locator)
                initial = false
            }
            override fun recordLocal(locator: ReadingLocator) {
                session.recordLocal(locator)
                initial = false
            }
            override suspend fun flush() = withContext(io) { session.flush() }
        }
    }

    override suspend fun savePosition(bookId: BookId, locator: ReadingLocator) {
        positionWriter.saveLegacy(bookId, locator)
    }

    private suspend fun persistPosition(bookId: BookId, locator: ReadingLocator) =
        persistRecordedPosition(bookId, locator, true)

    private suspend fun persistRecordedPosition(bookId: BookId, locator: ReadingLocator, publish: Boolean) =
        persistPositionValue(bookId, locator, publish, true)

    private suspend fun persistPositionValue(
        bookId: BookId,
        locator: ReadingLocator,
        publish: Boolean,
        updateJournal: Boolean,
    ) = withContext(io) {
        database.withTransaction {
            val book = database.bookDao().getByUrl(bookId.value)
            if (book != null) {
                if (locator.resource == "media" && locator.sourceKey != null && locator.sourceKey !=
                    ReadingSource.key(book.origin, book.sourceBookUrl.ifBlank { book.bookUrl })
                ) {
                    return@withTransaction
                }
                val previous = dao.position(bookId.value)?.let {
                    gson.fromJson(it.locatorJson, ReadingLocator::class.java)
                }
                dao.savePosition(ReadingPositionEntity(bookId.value, gson.toJson(locator)))
                val sameSource = locator.sourceKey == null || locator.sourceKey ==
                    ReadingSource.key(book.origin, book.sourceBookUrl.ifBlank { book.bookUrl })
                val title = locator.chapterTitle?.takeIf { it.isNotBlank() } ?: if (sameSource) {
                    database.chapterDao().getChapter(bookId.value, locator.chapterIndex)?.title
                } else {
                    book.lastReadChapterTitle
                }
                database.bookDao().updateProgress(bookId.value, title, System.currentTimeMillis())
                if (updateJournal) {
                    if (publish) {
                        progressSync.record(bookId, previous, locator)
                    } else {
                        progressSync.normalize(bookId, previous, locator)
                    }
                }
            }
        }
    }

    internal suspend fun content(bookId: BookId, chapterIndex: Int, offset: Long): ChapterContent? = withContext(io) {
        recover()
        if (dao.get(bookId.value) == null) commitMutex.withLock { legacy.migrate(bookId.value) }
        val doc = dao.get(bookId.value) ?: return@withContext null
        val manifest = files.manifest(doc.bookUrl, doc.revision, doc.indexName)
        val chapter = manifest.chapters.getOrNull(chapterIndex) ?: return@withContext null
        val chapterLength = chapter.end - chapter.start
        val local = offset.coerceIn(0, maxOf(0, chapterLength - 1))
        var blockIndex = TxtFileCodec.blockIndexAt(manifest.blocks, chapter.start + local)
        var block = manifest.blocks[blockIndex]
        // A boundary can move right to complete an emoji/combining sequence. The preceding window owns that tail.
        if (blockIndex > 0 && chapter.start + local < files.boundary(doc.bookUrl, manifest, block.start)) {
            blockIndex--
            block = manifest.blocks[blockIndex]
        }
        val start = if (chapterLength <= TxtFileCodec.MAX_WINDOW) {
            chapter.start
        } else {
            maxOf(chapter.start, files.boundary(doc.bookUrl, manifest, block.start))
        }
        val end = if (chapterLength <= TxtFileCodec.MAX_WINDOW) {
            chapter.end
        } else {
            minOf(chapter.end, files.boundary(doc.bookUrl, manifest, block.end))
        }
        val text = files.read(doc.bookUrl, manifest, start, end)
        ChapterContent(
            BookChapter(bookId, chapterIndex, chapter.title),
            text,
            revision = doc.revision,
            canonicalStart = chapter.start,
            windowOffset = start - chapter.start,
            chapterLength = chapterLength,
            isLocal = true,
            applyReplacements = false,
        )
    }

    override suspend fun resolve(bookId: BookId, locator: ReadingLocator): ReadingLocator? =
        resolveAll(bookId, listOf(locator)).first()

    override suspend fun length(bookId: BookId): Long? = withContext(io) {
        val doc = dao.get(bookId.value) ?: return@withContext null
        files.manifest(doc.bookUrl, doc.revision, doc.indexName).length
    }

    override suspend fun locateFraction(bookId: BookId, fraction: Double): ReadingLocator? = withContext(io) {
        require(fraction.isFinite())
        val doc = dao.get(bookId.value) ?: return@withContext null
        val manifest = files.manifest(doc.bookUrl, doc.revision, doc.indexName)
        resolve(
            bookId,
            ReadingLocator(
                doc.revision,
                (fraction.coerceIn(0.0, 1.0) * (manifest.length - 1)).toLong(),
                0,
            ),
        )
    }

    override suspend fun resolveAll(bookId: BookId, locators: List<ReadingLocator>): List<ReadingLocator?> =
        withContext(io) {
            val doc = dao.get(bookId.value) ?: return@withContext locators
            val manifest = files.manifest(doc.bookUrl, doc.revision, doc.indexName)
            val old = locators.filter { it.revision != doc.revision }
            val queries = (
                old + old.filter { it.endOffset != null }.map {
                    it.copy(quote = it.endQuote, before = it.endBefore, after = it.endAfter)
                }
                ).distinct()
            val positions = findQuotes(doc, manifest, queries)
            locators.map { resolveLocator(it, doc.revision, manifest, positions) }
        }

    private fun resolveLocator(
        locator: ReadingLocator,
        revision: String,
        manifest: TxtManifest,
        positions: Map<ReadingLocator, Long?>,
    ): ReadingLocator? {
        val start = (if (locator.revision == revision) locator.offset else positions[locator]) ?: return null
        if (start !in 0..manifest.length) return null
        val endQuery = locator.copy(quote = locator.endQuote, before = locator.endBefore, after = locator.endAfter)
        val end = if (locator.revision == revision ||
            locator.endOffset == null
        ) {
            locator.endOffset
        } else {
            positions[endQuery]
        }
        if (locator.endOffset != null && (end == null || end !in start..manifest.length)) return null
        var low = 0
        var high = manifest.chapters.lastIndex
        while (low < high) {
            val mid = (low + high + 1) ushr 1
            if (manifest.chapters[mid].start <= start) low = mid else high = mid - 1
        }
        return locator.copy(
            revision = revision,
            offset = start,
            endOffset = end,
            chapterIndex = low,
            offsetInChapter = start - manifest.chapters[low].start,
        )
    }

    /** Read each block once for the entire annotation batch; retain global uniqueness checks. */
    private suspend fun findQuotes(
        doc: LocalDocumentEntity,
        manifest: TxtManifest,
        locators: List<ReadingLocator>,
    ): Map<ReadingLocator, Long?> {
        if (locators.isEmpty()) return emptyMap()
        val queries = locators.associateWith {
            if (it.quote.isEmpty()) it.copy(quote = it.before, before = "", after = "") else it
        }
        val found = mutableMapOf<ReadingLocator, Long?>()
        val ambiguous = mutableSetOf<ReadingLocator>()
        val overlap = queries.values.maxOf { it.quote.length + it.before.length + it.after.length }
        val file = File(files.directory(doc.bookUrl, doc.revision), "content.utf8")
        for (block in manifest.blocks) {
            currentCoroutineContext().ensureActive()
            val start = maxOf(0, block.start - overlap)
            val text = TxtFileCodec.read(file, manifest, start, minOf(manifest.length, block.end + overlap))
            for ((original, query) in queries) {
                if (query.quote.isEmpty() || original in ambiguous) continue
                for (absolute in quotePositions(text, start, block, query)) {
                    val anchor = absolute + if (original.quote.isEmpty()) original.before.length else 0
                    if (found[original] != null && found[original] != anchor) {
                        ambiguous += original
                        found[original] = null
                        break
                    }
                    found[original] = anchor
                }
            }
        }
        return found
    }

    private fun quotePositions(
        text: String,
        start: Long,
        block: io.shenread.core.model.book.TextBlockIndex,
        query: ReadingLocator,
    ): Sequence<Long> = sequence {
        var index = text.indexOf(query.quote)
        while (index >= 0) {
            val absolute = start + index
            if (absolute >= block.start && absolute < block.end && index >= query.before.length &&
                text.regionMatches(index - query.before.length, query.before, 0, query.before.length) &&
                text.regionMatches(index + query.quote.length, query.after, 0, query.after.length)
            ) {
                yield(absolute)
            }
            index = text.indexOf(query.quote, index + 1)
        }
    }

    private suspend fun recover() = commitMutex.withLock {
        if (recovered) return@withLock
        recovered = true
        readerStartupWork.defer {
            try {
                commitMutex.withLock {
                    // Never delete a current import, edit, or the retained correction revision chain.
                    val referenced = dao.all().map {
                        files.directory(it.bookUrl, it.revision).parentFile!!.canonicalPath
                    }.toSet()
                    val active = sessions.values.map { it.dir.canonicalPath }.toSet()
                    files.root.listFiles().orEmpty().filter {
                        it.lastModified() < startedAt && it.canonicalPath !in referenced && it.canonicalPath !in active
                    }.forEach { it.deleteRecursively() }
                }
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                android.util.Log.w("LocalBooks", "Deferred TXT cleanup failed", error)
            }
        }
    }

    /** Compensation after a rolled-back restore; preserve active staging and every referenced revision chain. */
    internal suspend fun removeOrphans() = withContext(io) {
        commitMutex.withLock {
            val referenced = dao.all().map {
                files.directory(it.bookUrl, it.revision).parentFile!!.canonicalPath
            }.toSet()
            files.root.listFiles().orEmpty().filter { directory ->
                !directory.name.startsWith("staging-") && !directory.name.startsWith("work-") &&
                    directory.canonicalPath !in referenced
            }.forEach { check(it.deleteRecursively()) { "无法清理未完成的文本恢复，请重试" } }
        }
    }
}
