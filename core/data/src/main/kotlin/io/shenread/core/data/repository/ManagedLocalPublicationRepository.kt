package io.shenread.core.data.repository

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import androidx.room.withTransaction
import dagger.hilt.android.qualifiers.ApplicationContext
import io.shenread.core.common.di.IoDispatcher
import io.shenread.core.common.performance.readerStartupWork
import io.shenread.core.contracts.repository.LocalPublicationRepository
import io.shenread.core.data.localbook.ArchivePage
import io.shenread.core.data.localbook.ComicPageArchive
import io.shenread.core.data.localbook.EpubCorrectionFiles
import io.shenread.core.data.localbook.LocalMediaMetadata
import io.shenread.core.data.localbook.LocalPublicationCovers
import io.shenread.core.data.localbook.LocalPublicationSniffer
import io.shenread.core.data.localbook.PageArchive
import io.shenread.core.data.localbook.PublicationFileVerification
import io.shenread.core.data.mapper.toBook
import io.shenread.core.data.mapper.toChapter
import io.shenread.core.database.ShenReadDatabase
import io.shenread.core.database.entity.BookChapterEntity
import io.shenread.core.database.entity.BookEntity
import io.shenread.core.database.entity.LocalPublicationEntity
import io.shenread.core.database.entity.ReadingPositionEntity
import io.shenread.core.epub.EpubEngines
import io.shenread.core.epub.EpubPackageGuard
import io.shenread.core.epub.EpubPublicationDetails
import io.shenread.core.mobi.MobiArtifacts
import io.shenread.core.mobi.MobiConverters
import io.shenread.core.mobi.MobiOutputFormat
import io.shenread.core.model.book.*
import io.shenread.core.model.book.ReadingLocator
import io.shenread.core.pdf.PdfEngines
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.ZipFile
import javax.inject.Inject
import javax.inject.Singleton

/** Owns immutable originals. Cache removal never removes a publication or its page anchors. */
@Singleton
@Suppress("TooGenericExceptionCaught") // Storage transactions roll back any decoder or database failure.
class ManagedLocalPublicationRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val database: ShenReadDatabase,
    private val textBooks: ManagedLocalBookRepository,
    @IoDispatcher private val io: CoroutineDispatcher,
    private val covers: BookCoverRepository? = null,
) : LocalPublicationRepository {
    private data class Session(
        val directory: File,
        val hash: String,
        val name: String,
        val pages: List<ArchivePage>,
        val epub: EpubMetadata? = null,
        val pdfPages: Int? = null,
        val mobi: Boolean = false,
        val sourceFormat: String? = null,
        val replacing: LocalPublicationEntity? = null,
        val media: LocalMediaMetadata? = null,
    )
    private val archives: PageArchive = ComicPageArchive()
    private val sessions = ConcurrentHashMap<String, Session>()
    private val indices = LinkedHashMap<String, List<ArchivePage>>(INDEX_CACHE_SIZE, LOAD_FACTOR, true)
    private val lock = publicationLock
    private var recovered = false
    private val startedAt = System.currentTimeMillis()
    private val root get() = File(context.filesDir, "local-publications").apply { mkdirs() }
    private val cache get() = File(context.cacheDir, "local-pages").apply { mkdirs() }

    override suspend fun isOriginalAvailable(bookId: BookId): Boolean = withContext(io) {
        database.localPublicationDao().get(bookId.value)?.let { publication ->
            File(File(root, publication.rawHash), "archive.zip").isFile
        } ?: textBooks.isOriginalAvailable(bookId)
    }

    init {
        context.registerComponentCallbacks(object : android.content.ComponentCallbacks2 {
            override fun onConfigurationChanged(newConfig: android.content.res.Configuration) = Unit
            override fun onLowMemory() = releaseDecoder()
            override fun onTrimMemory(level: Int) {
                if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) releaseDecoder()
            }
            private fun releaseDecoder() {
                CoroutineScope(io).launch { archives.close() }
            }
        })
    }

    override suspend fun prepare(uri: String, progress: (String) -> Unit): LocalPublicationPreview {
        var prepared: LocalPublicationPreview? = null
        try {
            return withContext(io) { prepareOnIo(uri, progress).also { prepared = it } }
        } catch (error: kotlinx.coroutines.CancellationException) {
            withContext(NonCancellable + io) { prepared?.let { discard(it) } }
            throw error
        }
    }

    private suspend fun prepareOnIo(uri: String, progress: (String) -> Unit): LocalPublicationPreview {
        lock.withLock { recover() }
        val source = Uri.parse(uri)
        val name = displayName(source)
        val prefix = requireNotNull(context.contentResolver.openInputStream(source)) { "无法打开文件，请重新选择" }
            .use { input ->
                (0 until LocalPublicationSniffer.PREFIX_BYTES)
                    .mapNotNull { input.read().takeIf { it >= 0 }?.toByte() }.toByteArray()
            }
        val kind = LocalPublicationSniffer.detect(name, prefix)
        if (kind == LocalPublicationSniffer.Kind.TEXT) {
            return LocalPublicationPreview.Text(textBooks.prepare(uri, progress))
        }
        val dir = lock.withLock {
            File(root, "staging-${UUID.randomUUID()}").apply {
                check(mkdir())
                activeStaging += canonicalPath
            }
        }
        try {
            progress("正在保存本地原件")
            val original = File(dir, "archive.zip")
            val limit = when (kind) {
                LocalPublicationSniffer.Kind.MOBI -> MobiConverters.MAX_INPUT_BYTES
                LocalPublicationSniffer.Kind.MEDIA -> Long.MAX_VALUE
                else -> ARCHIVE_LIMIT
            }
            val hash = copyOriginal(source, original, progress, limit)
            progress("正在识别图书内容与页面目录")
            return when (kind) {
                LocalPublicationSniffer.Kind.MEDIA -> prepareMedia(dir, original, hash, name)

                LocalPublicationSniffer.Kind.PDF -> preparePdf(dir, original, hash, name, progress)

                LocalPublicationSniffer.Kind.MOBI -> prepareMobi(dir, hash, name, progress)

                LocalPublicationSniffer.Kind.ZIP -> prepareZip(dir, original, hash, name, progress)

                LocalPublicationSniffer.Kind.RAR -> preparePages(
                    dir,
                    original,
                    hash,
                    name,
                    if (name.endsWith(".cbr", ignoreCase = true)) "cbr" else "rar",
                )

                LocalPublicationSniffer.Kind.SEVEN_ZIP -> preparePages(dir, original, hash, name, "7z")

                LocalPublicationSniffer.Kind.TEXT -> error("文本应使用 TXT 导入流程")
            }
        } finally {
            withContext(NonCancellable) {
                lock.withLock {
                    if (sessions.values.none { it.directory == dir }) {
                        android.util.Log.d("LocalBooks", "Cleaning unretained publication stage: ${dir.name}")
                        activeStaging.remove(dir.canonicalPath)
                        dir.deleteRecursively()
                    }
                }
            }
        }
    }

    private suspend fun preparePdf(
        dir: File,
        original: File,
        hash: String,
        name: String,
        progress: (String) -> Unit,
        sourceFormat: String = "pdf",
    ): LocalPublicationPreview {
        progress("正在读取 PDF 页数")
        val count = PdfEngines.create().open(original.path).use { it.pageCount }
        LocalPublicationCovers.pdf(context, dir, original)
        val token = UUID.randomUUID().toString()
        sessions[token] = Session(dir, hash, name, emptyList(), pdfPages = count, sourceFormat = sourceFormat)
        return LocalPublicationPreview.Pdf(token, name, count, sourceFormat)
    }

    private fun prepareMedia(dir: File, original: File, hash: String, name: String): LocalPublicationPreview.Media {
        val metadata = LocalMediaMetadata.read(original, name)
        val token = UUID.randomUUID().toString()
        sessions[token] = Session(dir, hash, name, emptyList(), media = metadata)
        return LocalPublicationPreview.Media(
            token,
            name,
            metadata.title,
            metadata.author,
            metadata.video,
            metadata.durationMs,
        )
    }

    private suspend fun prepareZip(
        dir: File,
        original: File,
        hash: String,
        name: String,
        progress: (String) -> Unit,
    ): LocalPublicationPreview {
        val isEpub = EpubPackageGuard.isEpub(original)
        require(isEpub || !name.endsWith(".epub", ignoreCase = true)) { "EPUB 缺少有效的容器信息" }
        if (isEpub) {
            progress("正在解析 EPUB 目录")
            EpubPackageGuard.validate(original, currentCoroutineContext()::ensureActive)
            val metadata = EpubEngines.create(context).open(original.path, prepareReading = false).use { it.metadata }
            LocalPublicationCovers.epub(context, dir, original)
            val token = UUID.randomUUID().toString()
            sessions[token] = Session(dir, hash, name, emptyList(), metadata)
            return LocalPublicationPreview.Epub(
                token,
                name,
                metadata.title.ifBlank { name.substringBeforeLast('.') },
                metadata.author,
                metadata.readingOrder.size,
            )
        }
        val backup = ZipFile(original).use {
            it.getEntry("backup.json") != null && it.getEntry("manifest.json") != null
        }
        return if (backup) {
            val preview = textBooks.prepare(Uri.fromFile(original).toString(), progress)
            LocalPublicationPreview.Text(preview)
        } else {
            progress("正在识别漫画页面")
            preparePages(dir, original, hash, name, "cbz")
        }
    }

    private suspend fun preparePages(
        dir: File,
        original: File,
        hash: String,
        name: String,
        format: String,
    ): LocalPublicationPreview.Pages {
        val pages = archives.inspect(original, currentCoroutineContext()::ensureActive)
        val token = UUID.randomUUID().toString()
        sessions[token] = Session(dir, hash, name, pages, sourceFormat = format)
        return LocalPublicationPreview.Pages(token, name, pages.size, pages.take(PREVIEW_PAGES).map { it.id })
    }

    private suspend fun prepareMobi(
        dir: File,
        hash: String,
        name: String,
        progress: (String) -> Unit,
    ): LocalPublicationPreview {
        progress("正在转换 MOBI 图文和目录")
        val converted = MobiArtifacts.create(context, dir, hash)
        val file = File(converted.path)
        if (converted.format == MobiOutputFormat.PDF) {
            return preparePdf(dir, file, hash, name, progress, "azw4")
        }
        require(!name.endsWith(".azw4", ignoreCase = true)) { "此文件不是 AZW4 Print Replica 文档" }
        EpubPackageGuard.validate(file, currentCoroutineContext()::ensureActive)
        val metadata = EpubEngines.create(context).open(file.path, prepareReading = false).use { it.metadata }
        LocalPublicationCovers.epub(context, dir, file)
        val token = UUID.randomUUID().toString()
        sessions[token] = Session(dir, hash, name, emptyList(), epub = metadata, mobi = true)
        return LocalPublicationPreview.Epub(
            token,
            name,
            metadata.title,
            metadata.author,
            metadata.readingOrder.size,
            format = "mobi",
        )
    }

    private suspend fun copyOriginal(source: Uri, original: File, progress: (String) -> Unit, limit: Long): String {
        val coroutine = currentCoroutineContext()
        val hash = MessageDigest.getInstance("SHA-256")
        requireNotNull(context.contentResolver.openInputStream(source)) { "无法打开原文件" }.use { input ->
            FileOutputStream(original).use { output ->
                val buffer = ByteArray(COPY_BUFFER)
                var copied = 0L
                var reported = 0L
                while (true) {
                    coroutine.ensureActive()
                    val count = input.read(buffer)
                    if (count < 0) break
                    copied += count
                    require(copied <= limit) { "原件超过 ${limit / MIB} MiB，请按卷分开导入" }
                    hash.update(buffer, 0, count)
                    output.write(buffer, 0, count)
                    if (copied - reported >= REPORT_BYTES) {
                        progress("正在保存原件：${copied / MIB} MiB")
                        reported = copied
                    }
                }
                output.fd.sync()
            }
        }
        return hash.digest().toHex()
    }

    override suspend fun preview(preview: LocalPublicationPreview, encoding: String?): LocalPublicationPreview =
        when (preview) {
            is LocalPublicationPreview.Text -> LocalPublicationPreview.Text(textBooks.preview(preview.token, encoding))
            is LocalPublicationPreview.Pages -> preview
            is LocalPublicationPreview.Epub -> preview
            is LocalPublicationPreview.Pdf -> preview
            is LocalPublicationPreview.Media -> preview
        }

    override suspend fun inspectImport(preview: LocalPublicationPreview): Book = withContext(io) {
        if (preview is LocalPublicationPreview.Text) return@withContext textBooks.inspectImport(preview.value)
        val session = requireNotNull(sessions[preview.token]) { "导入预览已失效" }
        val existing = database.localPublicationDao().byHash(session.hash)
        val id = session.replacing?.bookUrl ?: existing?.bookUrl
        id?.let { database.bookDao().getByUrl(it) }?.let { return@withContext it.toBook() }
        val title = session.media?.title ?: session.epub?.title?.takeIf { it.isNotBlank() }
            ?: session.name.substringBeforeLast('.').ifBlank { "本地图书" }
        session.bookEntity("pending:${preview.token}", title, session.chapterEntities("pending").size).toBook()
    }

    override suspend fun canReplace(preview: LocalPublicationPreview, bookId: BookId): Boolean = withContext(io) {
        if (preview is LocalPublicationPreview.Text) {
            return@withContext !preview.value.isBackup && database.localDocumentDao().get(bookId.value) != null
        }
        val session = sessions[preview.token] ?: return@withContext false
        val previous = database.localPublicationDao().get(bookId.value) ?: return@withContext false
        session.format() == previous.format && session.chapterEntities(bookId.value).isNotEmpty()
    }

    override suspend fun selectReplacement(
        preview: LocalPublicationPreview,
        bookId: BookId,
        expected: Book?,
    ): LocalPublicationPreview = withContext(io) {
        require(canReplace(preview, bookId)) { "目标格式不兼容或新目录无效，旧书已保留" }
        if (preview is LocalPublicationPreview.Text) {
            return@withContext LocalPublicationPreview.Text(
                textBooks.selectReplacement(preview.value, bookId, expected),
            )
        }
        lock.withLock {
            val previous = database.withTransaction {
                require(expected == null || database.bookDao().getByUrl(bookId.value)?.toBook() == expected) {
                    "旧书已变化，请重新预览"
                }
                requireNotNull(database.localPublicationDao().get(bookId.value))
            }
            val session = requireNotNull(sessions[preview.token])
            sessions[preview.token] = session.copy(replacing = previous)
        }
        preview
    }

    override suspend fun commitIntake(
        preview: LocalPublicationPreview,
        encoding: String?,
        from: Book?,
        options: BookCarryOptions,
        progress: (String) -> Unit,
    ): LocalPublicationResult {
        if (from == null || options == BookCarryOptions()) return commit(preview, encoding, progress)
        return commitLinked(preview, encoding) { id -> carryBookFields(database, covers, from, id, options) }
    }

    internal suspend fun carryIntakeFields(from: Book, to: BookId, options: BookCarryOptions) =
        carryBookFields(database, covers, from, to, options)

    override suspend fun commit(
        preview: LocalPublicationPreview,
        encoding: String?,
        progress: (String) -> Unit,
    ): LocalPublicationResult = when (preview) {
        is LocalPublicationPreview.Text -> textBooks.commit(preview.token, encoding, progress).let {
            LocalPublicationResult(it.bookId, it.name, it.chapterCount, "章")
        }

        is LocalPublicationPreview.Pages,
        is LocalPublicationPreview.Epub,
        is LocalPublicationPreview.Pdf,
        is LocalPublicationPreview.Media,
        -> withContext(io) {
            commitProtected(preview.token) { commitPublication(preview.token, progress) }
        }
    }

    /** Prepare and validate the new original before touching the currently readable publication. */
    internal suspend fun prepareReplacement(bookId: BookId, uri: String): LocalPublicationPreview {
        val previous = requireNotNull(database.localPublicationDao().get(bookId.value)) { "本地图书不存在" }
        val preview = prepare(uri)
        try {
            require(preview !is LocalPublicationPreview.Text) { "远端文件格式改变，请作为新书导入" }
            lock.withLock {
                val session = requireNotNull(sessions[preview.token])
                require(session.format() == previous.format) { "远端文件格式改变，请作为新书导入" }
                sessions[preview.token] = session.copy(replacing = previous)
            }
            return preview
        } catch (error: Exception) {
            discard(preview)
            throw error
        }
    }

    /** Only reports a new publication, before cancellable result delivery or preview cleanup. */
    internal suspend fun commitWithReceipt(
        preview: LocalPublicationPreview,
        encoding: String?,
        beforeCommit: suspend (BookId) -> Unit = {},
        onPublished: (BookId) -> Unit,
    ): LocalPublicationResult = when (preview) {
        is LocalPublicationPreview.Text -> textBooks.commitWithReceipt(
            preview.token,
            encoding,
            beforeCommit,
            onPublished,
        ).let {
            LocalPublicationResult(it.bookId, it.name, it.chapterCount, "章")
        }

        is LocalPublicationPreview.Pages,
        is LocalPublicationPreview.Epub,
        is LocalPublicationPreview.Pdf,
        is LocalPublicationPreview.Media,
        -> withContext(io) {
            commitProtected(preview.token) { commitPublication(preview.token, {}, onPublished, beforeCommit) }
        }
    }

    internal suspend fun commitLinked(
        preview: LocalPublicationPreview,
        encoding: String?,
        beforeCommit: suspend (BookId) -> Unit,
    ): LocalPublicationResult = when (preview) {
        is LocalPublicationPreview.Text -> textBooks.commitLinked(preview.token, encoding, beforeCommit).let {
            LocalPublicationResult(it.bookId, it.name, it.chapterCount, "章")
        }

        else -> withContext(io) {
            commitProtected(preview.token) { commitPublication(preview.token, {}, beforeCommit = beforeCommit) }
        }
    }

    private suspend fun commitProtected(
        token: String,
        action: suspend () -> LocalPublicationResult,
    ): LocalPublicationResult {
        val replacing = sessions[token]?.replacing
        val locked: suspend () -> LocalPublicationResult = { lock.withLock { action() } }
        return if (replacing == null) locked() else textBooks.replacePosition(BookId(replacing.bookUrl), locked)
    }

    // Roll back both SQLite and the published file for any storage/Room failure, then propagate.
    @Suppress("TooGenericExceptionCaught", "CognitiveComplexMethod", "CyclomaticComplexMethod")
    private suspend fun commitPublication(
        token: String,
        progress: (String) -> Unit,
        onPublished: ((BookId) -> Unit)? = null,
        beforeCommit: suspend (BookId) -> Unit = {},
    ): LocalPublicationResult {
        val session = requireNotNull(sessions[token]) { "导入预览已失效，请重新选择文件" }
        val epub = session.epub
        val count = if (session.media != null) 1 else epub?.readingOrder?.size ?: session.pdfPages ?: session.pages.size
        val unit = if (session.media != null) {
            "项"
        } else if (epub != null) {
            "节"
        } else {
            "页"
        }
        val existing = database.localPublicationDao().byHash(session.hash)
        if (existing != null) {
            require(session.replacing == null || session.replacing.bookUrl == existing.bookUrl) {
                "新原件已作为另一本书导入，请打开已有图书"
            }
            require(onPublished == null) { "此原件已经导入，不能覆盖" }
            val book = requireNotNull(database.bookDao().getByUrl(existing.bookUrl))
            verifyOriginal(File(File(root, existing.rawHash), "archive.zip"), existing.rawHash)
            database.withTransaction { beforeCommit(BookId(book.bookUrl)) }
            discardPublication(token)
            return LocalPublicationResult(BookId(book.bookUrl), book.name, existing.pageCount, "$unit（已在书架）")
        }
        progress(if (epub != null) "正在保存 EPUB 目录" else "正在建立页面目录")
        currentCoroutineContext().ensureActive()
        val format = session.format()
        val identity = if (format in PAGE_FORMATS) "pages" else format
        val id = session.replacing?.bookUrl ?: "local://$identity/${session.hash}"
        val name = session.media?.title ?: epub?.title?.takeIf { it.isNotBlank() }
            ?: session.name.substringBeforeLast('.').ifBlank { "本地图书" }
        val destination = File(root, session.hash)
        checkStaging(session)
        // A previous book with this hash may have been deleted in the same process.
        if (destination.exists()) check(destination.deleteRecursively()) { "无法清理旧原件，请重试" }
        // Once publishing starts, complete the small DB transaction even if the dialog closes.
        return withContext(NonCancellable) {
            publishPublication(session, destination)
            var committed = false
            try {
                PublicationFileVerification.record(File(destination, "archive.zip"), session.hash)
                database.withTransaction {
                    val previous = session.replacing
                    if (previous != null) {
                        require(database.localPublicationDao().get(id)?.rawHash == previous.rawHash) {
                            "图书已被其他任务更新，请重新检查"
                        }
                    }
                    if (onPublished != null) {
                        require(
                            database.bookDao().getByUrl(id) == null &&
                                database.localPublicationDao().byHash(session.hash) == null,
                        ) {
                            "此书已经导入，恢复不会覆盖已有内容"
                        }
                    }
                    val book = if (previous == null) {
                        session.bookEntity(id, name, count)
                    } else {
                        requireNotNull(database.bookDao().getByUrl(id)).copy(
                            totalChapterCount = count,
                            coverUrl = session.bookEntity(id, name, count).coverUrl,
                            updatedAt = System.currentTimeMillis(),
                        )
                    }
                    database.bookDao().upsert(book)
                    database.localPublicationDao().put(
                        LocalPublicationEntity(
                            id,
                            session.hash,
                            format,
                            session.name,
                            count,
                        ),
                    )
                    if (previous != null) {
                        // Keep the original revision and anchors for explicit re-location; never relabel an old index.
                        database.chapterDao().deleteChapters(id)
                    }
                    database.chapterDao().upsertChapters(session.chapterEntities(id))
                    onPublished?.invoke(BookId(id))
                    beforeCommit(BookId(id))
                }
                if (epub == null) indices[session.hash] = session.pages
                if (indices.size > INDEX_CACHE_SIZE) indices.remove(indices.keys.first())
                committed = true
                LocalPublicationResult(BookId(id), name, count, unit)
            } catch (error: Exception) {
                if (!destination.renameTo(session.directory)) {
                    destination.deleteRecursively()
                    sessions.remove(token)
                    activeStaging.remove(session.directory.canonicalPath)
                }
                throw error
            } finally {
                if (committed) {
                    sessions.remove(token)
                    activeStaging.remove(session.directory.canonicalPath)
                }
            }
        }
    }

    private fun checkStaging(session: Session) {
        val staged = session.directory.isDirectory && File(session.directory, "archive.zip").isFile
        if (!staged) {
            android.util.Log.e(
                "LocalBooks",
                "Publication staging disappeared before publish: ${session.directory.name}, " +
                    "leased=${session.directory.canonicalPath in activeStaging}, " +
                    "owner=${System.identityHashCode(this)}",
            )
        }
        check(staged) { "导入原件暂存已失效，请重新选择文件；已有图书原件仍保留" }
    }

    private fun publishPublication(session: Session, destination: File) {
        val published = !destination.exists() && session.directory.renameTo(destination)
        if (!published) {
            android.util.Log.e(
                "LocalBooks",
                "Publication publish failed: staging=${session.directory.isDirectory}, " +
                    "target=${destination.exists()}, owner=${System.identityHashCode(this)}",
            )
        }
        check(published) { "原文件保存失败，请检查存储空间" }
    }

    private fun Session.bookEntity(id: String, title: String, count: Int) = BookEntity(
        bookUrl = id, name = title, author = media?.author ?: epub?.author.orEmpty(),
        origin = origin(),
        coverUrl = LocalPublicationCovers.file(File(root, hash)).takeIf { it.isFile }
            ?.let { Uri.fromFile(it).toString() },
        intro = when {
            media != null -> if (media.video) "本地视频" else "本地音频"
            sourceFormat == "azw4" -> "本地 AZW4 · " + count + " 页"
            mobi -> "本地 MOBI · $count 节"
            epub != null -> "本地 EPUB · $count 节"
            pdfPages != null -> "本地 PDF · $count 页"
            else -> "本地漫画 · $count 页"
        },
        groupId = 0, totalChapterCount = count, lastReadChapterTitle = null, lastReadAt = null,
        updatedAt = System.currentTimeMillis(),
        type = when {
            media != null -> if (media.video) BookType.VIDEO.sourceValue else BookType.AUDIO.sourceValue
            epub != null -> BookType.TEXT.sourceValue
            else -> BookType.IMAGE.sourceValue
        },
    )

    private fun Session.origin(): String = when {
        media != null -> MEDIA_ORIGIN
        sourceFormat in PAGE_FORMATS -> "loc_book:$sourceFormat"
        sourceFormat == "azw4" -> AZW4_ORIGIN
        mobi -> MOBI_ORIGIN
        epub != null -> EPUB_ORIGIN
        pdfPages != null -> PDF_ORIGIN
        else -> ORIGIN
    }

    private fun Session.chapterEntities(id: String): List<BookChapterEntity> =
        media?.let { listOf(BookChapterEntity(id, 0, it.title, url = "media:$hash")) }
            ?: epub?.readingOrder?.mapIndexed { index, location ->
                BookChapterEntity(id, index, location.title ?: "第 ${index + 1} 节", url = location.href)
            } ?: pdfPages?.let { count ->
            (0 until count).map { index -> BookChapterEntity(id, index, "第 ${index + 1} 页", url = "pdf-page:$index") }
        } ?: pages.mapIndexed { index, page ->
            val title = "${index + 1} / ${pages.size} · " + page.id.substringAfterLast('/')
            BookChapterEntity(id, index, title, url = page.id)
        }

    private fun Session.format(): String = when {
        media != null -> if (media.video) "video" else "audio"
        sourceFormat != null -> sourceFormat
        mobi -> "mobi"
        epub != null -> "epub"
        pdfPages != null -> "pdf"
        else -> "cbz"
    }

    override suspend fun discard(preview: LocalPublicationPreview) {
        when (preview) {
            is LocalPublicationPreview.Text -> textBooks.discard(preview.token)

            is LocalPublicationPreview.Pages,
            is LocalPublicationPreview.Epub,
            is LocalPublicationPreview.Pdf,
            is LocalPublicationPreview.Media,
            -> withContext(io) {
                lock.withLock { discardPublication(preview.token) }
            }
        }
    }

    /** Caller holds publicationLock, including the duplicate-original branch of commit. */
    private fun discardPublication(token: String) {
        sessions.remove(token)?.directory?.let {
            android.util.Log.d("LocalBooks", "Discarding publication stage: ${it.name}")
            activeStaging.remove(it.canonicalPath)
            it.deleteRecursively()
        }
    }

    override suspend fun details(bookId: BookId): PublicationDetails? = withContext(io) {
        val row = database.localPublicationDao().get(bookId.value) ?: return@withContext null
        val original = File(File(root, row.rawHash), "archive.zip")
        require(original.isFile) { "图书原件丢失，请重新导入原文件" }
        val fields = if (row.format in setOf("epub", "mobi")) {
            val current = requireNotNull(epub(bookId))
            EpubPublicationDetails.read(File(current.path))
        } else {
            emptyList()
        }
        PublicationDetails(row.fileName, original.length(), fields)
    }

    override suspend fun epub(bookId: BookId): LocalEpub? = withContext(io) {
        // Immutable snapshot reads must not take publicationLock: progress validation can own a Room transaction,
        // while import/cleanup own publicationLock before entering Room. File publication stays under that lock.
        recover()
        val row = database.localPublicationDao().get(bookId.value)?.takeIf { it.format in setOf("epub", "mobi") }
            ?: return@withContext null
        val original = File(File(root, row.rawHash), "archive.zip")
        require(original.isFile) { "图书原件丢失，请重新导入原文件" }
        val verify = PublicationFileVerification.cancellable(currentCoroutineContext()::ensureActive)
        verify(original, row.rawHash)
        if (row.format == "mobi") {
            val converted = MobiArtifacts.read(
                requireNotNull(original.parentFile),
                row.rawHash,
                verify,
            )
            val extension = row.fileName.substringAfterLast('.').lowercase(Locale.ROOT)
                .takeIf { it in setOf("mobi", "azw", "azw3") } ?: "mobi"
            LocalEpub(converted.path, converted.revision, "mobi", extension)
        } else {
            EpubCorrectionFiles.current(LocalEpub(original.path, row.rawHash), verify)
        }
    }

    internal suspend fun matchesPageRevision(bookId: BookId, revision: String): Boolean =
        database.localPublicationDao().get(bookId.value)?.rawHash == revision

    internal suspend fun prepareFixedPosition(bookId: BookId, locator: ReadingLocator): suspend () -> Unit {
        val chapter = requireNotNull(database.chapterDao().getChapter(bookId.value, locator.chapterIndex)) {
            "阅读页码超出范围"
        }.toChapter()
        val page = requireNotNull(content(bookId, chapter).body.fixedWebPage()) { "图书没有固定页面" }
        require(
            locator.revision == page.revision && locator.pageId == page.id &&
                locator.resource == page.format.resource &&
                locator.offset == page.index.toLong() && locator.sourceKey == null && locator.epub == null,
        ) { "图书版本或页面标识不一致" }
        locator.viewport?.let { viewport ->
            require(
                viewport.x in 0f..1f && viewport.y in 0f..1f && viewport.zoom.isFinite() && viewport.zoom > 0 &&
                    (page.format == LocalPageFormat.IMAGE || viewport.comicPart == null),
            ) { "页内位置无效" }
        }
        return {
            require(matchesPageRevision(bookId, page.revision)) { "正文版本已变化" }
            require(database.chapterDao().getChapter(bookId.value, page.index)?.url == chapter.url) {
                "页面目录已变化"
            }
        }
    }

    suspend fun content(bookId: BookId, chapter: BookChapter): ChapterContent = withContext(io) {
        lock.withLock {
            recover()
            val publication = requireNotNull(database.localPublicationDao().get(bookId.value)) { "本地图书记录不存在" }
            val original = File(File(root, publication.rawHash), "archive.zip")
            require(original.isFile) { "本地原件丢失，请重新导入原文件" }
            val coroutine = currentCoroutineContext()
            if (publication.format in setOf("audio", "video")) {
                require(chapter.url == "media:${publication.rawHash}" && chapter.index == 0) { "本地媒体版本已变化" }
                val book = requireNotNull(database.bookDao().getByUrl(bookId.value))
                return@withLock ChapterContent(
                    chapter,
                    "",
                    isLocal = true,
                    revision = publication.rawHash,
                    applyReplacements = false,
                    body = ChapterBody.Media(Uri.fromFile(original).toString(), video = publication.format == "video"),
                    sourceKey = ReadingSource.key(book.origin, book.sourceBookUrl.ifBlank { book.bookUrl }),
                )
            }
            if (publication.format in setOf("pdf", "azw4")) return@withLock pdfContent(original, publication, chapter)
            val pages = indices[publication.rawHash] ?: run {
                PublicationFileVerification.cancellable(coroutine::ensureActive)(original, publication.rawHash)
                archives.inspect(original, coroutine::ensureActive).also {
                    require(it.size == publication.pageCount) { "页面目录与原件不符" }
                    indices[publication.rawHash] = it
                    if (indices.size > INDEX_CACHE_SIZE) indices.remove(indices.keys.first())
                }
            }
            val page = requireNotNull(pages.find { it.id == chapter.url }) { "页面不存在" }
            val cached = materialize(original, publication.rawHash, page, coroutine::ensureActive)
            ChapterContent(
                chapter,
                "",
                isLocal = true,
                revision = publication.rawHash,
                applyReplacements = false,
                body = ChapterBody.Images(
                    listOf(Uri.fromFile(cached).toString()),
                    LocalPage(page.id, chapter.index, publication.pageCount, publication.rawHash),
                ),
            )
        }
    }

    private suspend fun pdfContent(
        original: File,
        publication: LocalPublicationEntity,
        chapter: BookChapter,
    ): ChapterContent {
        require(chapter.index in 0 until publication.pageCount && chapter.url == "pdf-page:${chapter.index}") {
            "PDF 页码无效"
        }
        val pdf = if (publication.format == "azw4") {
            MobiArtifacts.pdfFile(requireNotNull(original.parentFile))
        } else {
            original
        }
        if (!indices.containsKey(publication.rawHash)) {
            verifyOriginal(original, publication.rawHash)
            if (publication.format == "azw4") {
                val artifact = MobiArtifacts.read(
                    requireNotNull(original.parentFile),
                    publication.rawHash,
                    PublicationFileVerification.cancellable(currentCoroutineContext()::ensureActive),
                )
                require(artifact.format == MobiOutputFormat.PDF) { "AZW4 转换产物类型无效" }
            }
            val count = PdfEngines.create().open(pdf.path).use { it.pageCount }
            require(count == publication.pageCount) { "PDF 页码目录与原件不符" }
            indices[publication.rawHash] = emptyList()
            if (indices.size > INDEX_CACHE_SIZE) indices.remove(indices.keys.first())
        }
        return ChapterContent(
            chapter,
            "",
            isLocal = true,
            revision = publication.rawHash,
            applyReplacements = false,
            body = ChapterBody.Pdf(
                pdf.path,
                LocalPage(
                    "pdf-page:${chapter.index}",
                    chapter.index,
                    publication.pageCount,
                    publication.rawHash,
                    LocalPageFormat.PDF,
                ),
            ),
        )
    }

    private fun materialize(original: File, hash: String, page: ArchivePage, check: () -> Unit): File {
        val key = MessageDigest.getInstance("SHA-256").digest(page.id.toByteArray()).toHex()
        val target = File(cache, "$hash-$key.${page.id.substringAfterLast('.').lowercase(Locale.ROOT)}")
        if (!target.isFile) {
            val temporary = File(cache, "${target.name}.part")
            try {
                FileOutputStream(temporary).use { archives.extract(original, page, it, check) }
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(temporary.path, bounds)
                require(bounds.outWidth > 0 && bounds.outHeight > 0) { "无法解码图片：${page.id}" }
                require(bounds.outWidth.toLong() * bounds.outHeight <= PAGE_PIXEL_LIMIT) { "图片尺寸过大，请拆分长图" }
                kotlin.check(temporary.renameTo(target)) { "页面缓存写入失败" }
            } finally {
                temporary.delete()
            }
        }
        target.setLastModified(System.currentTimeMillis())
        val files = cache.listFiles().orEmpty().filter { it.isFile }.sortedByDescending { it.lastModified() }
        var bytes = 0L
        files.forEachIndexed { index, file ->
            bytes += file.length()
            if (index >= KEEP_RECENT_PAGES && bytes > CACHE_LIMIT && file != target) file.delete()
        }
        return target
    }

    private suspend fun verifyOriginal(original: File, expected: String) =
        PublicationFileVerification.cancellable(currentCoroutineContext()::ensureActive)(original, expected)

    override suspend fun exportOriginal(bookId: BookId, destination: String) = withContext(io) {
        val document = requireNotNull(database.localPublicationDao().get(bookId.value)) { "本地图书原件不存在" }
        val original = File(File(root, document.rawHash), "archive.zip")
        val coroutine = currentCoroutineContext()
        original.inputStream().use { input ->
            val stream = requireNotNull(context.contentResolver.openOutputStream(Uri.parse(destination), "wt")) {
                "无法写入目标文件"
            }
            stream.use { output ->
                val buffer = ByteArray(COPY_BUFFER)
                while (true) {
                    coroutine.ensureActive()
                    val count = input.read(buffer)
                    if (count < 0) break
                    output.write(buffer, 0, count)
                }
            }
        }
    }

    private fun recover() {
        val schedule = synchronized(this) {
            if (recovered) {
                false
            } else {
                recovered = true
                true
            }
        }
        if (!schedule) return
        readerStartupWork.defer {
            try {
                lock.withLock {
                    val hashes = database.localPublicationDao().all().map { it.rawHash }.toSet()
                    root.listFiles().orEmpty().filter {
                        it.isDirectory && it.lastModified() < startedAt && it.name !in hashes &&
                            it.canonicalPath !in activeStaging
                    }.forEach {
                        android.util.Log.d("LocalBooks", "Recovering inactive publication directory: ${it.name}")
                        it.deleteRecursively()
                    }
                    cache.listFiles().orEmpty().filter {
                        it.lastModified() < startedAt &&
                            (it.extension == "part" || it.name.substringBefore('-') !in hashes)
                    }.forEach { it.delete() }
                    EpubEngines.retainBookCaches(context, hashes.map { File(root, it) }.toSet())
                }
            } catch (error: Exception) {
                if (error is kotlinx.coroutines.CancellationException) throw error
                android.util.Log.w("LocalBooks", "Deferred publication cleanup failed", error)
            }
        }
    }

    /** Run after DB deletion, outside its transaction, to avoid lock/SQLite inversion. */
    suspend fun removeOrphans() = withContext(io) {
        lock.withLock {
            val hashes = database.localPublicationDao().all().map { it.rawHash }.toSet()
            root.listFiles().orEmpty().filter { it.isDirectory && it.name.matches(HASH_NAME) && it.name !in hashes }
                .forEach {
                    check(it.deleteRecursively()) { "部分图书原件未能清理，请稍后重试" }
                    EpubEngines.removeBookCaches(context, it)
                }
            indices.keys.retainAll(hashes)
            cache.listFiles().orEmpty().filter { it.name.substringBefore('-') !in hashes }.forEach { it.delete() }
            EpubEngines.retainBookCaches(context, hashes.map { File(root, it) }.toSet())
        }
    }

    private fun displayName(uri: Uri): String {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) return cursor.getString(0).orEmpty().take(FILE_NAME_LIMIT)
        }
        return uri.lastPathSegment.orEmpty().substringAfterLast('/').take(FILE_NAME_LIMIT)
    }

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

    companion object {
        // Hilt/test graphs can overlap while deferred recovery from another graph is still running.
        // Register before parsing has produced a Session; release only after discard or successful publish.
        private val publicationLock = Mutex()
        private val activeStaging = mutableSetOf<String>()
        const val ORIGIN = "loc_book:cbz"
        const val CBR_ORIGIN = "loc_book:cbr"
        const val RAR_ORIGIN = "loc_book:rar"
        const val SEVEN_ZIP_ORIGIN = "loc_book:7z"
        const val EPUB_ORIGIN = "loc_book:epub"
        const val PDF_ORIGIN = "loc_book:pdf"
        const val AZW4_ORIGIN = "loc_book:azw4"
        const val MOBI_ORIGIN = "loc_book:mobi"
        const val MEDIA_ORIGIN = "loc_book:media"
        private val PAGE_FORMATS = setOf("cbz", "cbr", "rar", "7z")
        private const val ARCHIVE_LIMIT = 2L * 1024 * 1024 * 1024
        private const val CACHE_LIMIT = 256L * 1024 * 1024
        private const val COPY_BUFFER = 64 * 1024
        private const val MIB = 1024 * 1024
        private const val REPORT_BYTES = 8 * MIB
        private const val PREVIEW_PAGES = 5
        private const val INDEX_CACHE_SIZE = 4
        private const val LOAD_FACTOR = 0.75f
        private const val PAGE_PIXEL_LIMIT = 256_000_000L
        private const val KEEP_RECENT_PAGES = 3
        private const val FILE_NAME_LIMIT = 255
        private val HASH_NAME = Regex("[0-9a-f]{64}")
    }
}
