package io.shenread.core.data.repository

import android.content.Context
import android.net.Uri
import androidx.room.withTransaction
import dagger.hilt.android.qualifiers.ApplicationContext
import io.shenread.core.common.di.IoDispatcher
import io.shenread.core.data.localbook.*
import io.shenread.core.database.ShenReadDatabase
import io.shenread.core.epub.EpubEngines
import io.shenread.core.epub.EpubPackageGuard
import io.shenread.core.model.book.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/** Serializes reviewable edits; all file work runs off the reader's UI thread. */
@Singleton
class BookCorrectionRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val database: ShenReadDatabase,
    files: LocalTextFiles,
    @IoDispatcher private val io: CoroutineDispatcher,
) {
    private val lock = Mutex()
    private val txt = TxtCorrectionEditor(database, files)

    suspend fun draft(id: BookId, resume: ReadingLocator, selection: ReadingLocator? = null): BookCorrection =
        withContext(io) {
            lock.withLock {
                if (isTxt(id)) return@withLock txt.draft(id, resume, selection)
                val current = EpubCorrectionFiles.current(original(id))
                require(current.revision == resume.revision) { "正文已更新，请重新打开图书" }
                val location = requireNotNull(selection?.epub ?: resume.epub) { "请等待章节加载后再编辑" }
                val codec = EpubCorrectionCodec(File(current.path), location.href)
                BookCorrection(
                    id,
                    current.revision,
                    codec.resource,
                    location.title ?: "编辑本章",
                    codec.parts(selection?.epub),
                    resume,
                )
            }
        }

    suspend fun save(draft: BookCorrection, values: List<String>): ReadingLocator = withContext(io) {
        lock.withLock {
            require(values.size == draft.parts.size) { "编辑内容不完整" }
            if (isTxt(draft.bookId)) return@withLock txt.save(draft, values)
            val original = original(draft.bookId)
            val current = EpubCorrectionFiles.current(original)
            require(current.revision == draft.revision) { "正文已更新，请重新打开编辑" }
            if (draft.parts.map { it.text } == values) return@withLock draft.resume
            val temporary = File(File(original.path).parentFile, "correction-" + UUID.randomUUID() + ".part")
            try {
                val coroutine = currentCoroutineContext()
                EpubCorrectionCodec(File(current.path), draft.resource)
                    .rewrite(draft.parts, values, temporary, coroutine::ensureActive)
                FileOutputStream(temporary, true).use { it.fd.sync() }
                EpubPackageGuard.validate(temporary, coroutine::ensureActive)
                EpubEngines.create(context).open(temporary.path, prepareReading = false).use {
                    require(it.metadata.readingOrder.isNotEmpty())
                }
                val revision = TxtFileCodec.hash(temporary)
                val destination = File(temporary.parentFile, "corrected-$revision.epub")
                if (!destination.exists()) check(temporary.renameTo(destination)) { "无法保存校订副本，请检查存储空间" }
                require(TxtFileCodec.hash(destination) == revision) { "校订副本校验失败" }
                PublicationFileVerification.record(destination, revision)
                val history = EpubCorrectionFiles.revisions(original)
                coroutine.ensureActive()
                publishEpub(draft.bookId, original, history, history + revision, draft.resume, draft.resource)
            } finally {
                temporary.delete()
            }
        }
    }

    suspend fun undo(id: BookId, resume: ReadingLocator): ReadingLocator = withContext(io) {
        lock.withLock {
            if (isTxt(id)) return@withLock txt.undo(id, resume)
            val original = original(id)
            val history = EpubCorrectionFiles.revisions(original)
            require(history.last() == resume.revision) { "正文已更新，请重新打开图书" }
            require(history.size > 1) { "没有可撤销的校订" }
            publishEpub(id, original, history, history.dropLast(1), resume, null)
        }
    }

    suspend fun export(id: BookId, destination: String) = withContext(io) {
        lock.withLock {
            val source = if (isTxt(id)) txt.file(id) else File(EpubCorrectionFiles.current(original(id)).path)
            val output = requireNotNull(context.contentResolver.openOutputStream(Uri.parse(destination), "wt")) {
                "无法写入目标文件，请重新选择保存位置"
            }
            output.use { stream -> source.inputStream().use { it.copyTo(stream) } }
        }
    }

    private suspend fun isTxt(id: BookId): Boolean {
        val book = requireNotNull(database.bookDao().getByUrl(id.value)) { "图书不存在" }
        require(book.origin == "loc_book" || book.origin == "loc_book:epub") { "目前仅支持本地 TXT／EPUB 校订" }
        return book.origin == "loc_book"
    }

    private suspend fun original(id: BookId): LocalEpub {
        val row = requireNotNull(database.localPublicationDao().get(id.value)) { "EPUB 不存在" }
        require(row.format == "epub") { "目前仅支持 TXT／EPUB 校订" }
        val file = File(File(File(context.filesDir, "local-publications"), row.rawHash), "archive.zip")
        require(file.isFile && TxtFileCodec.hash(file) == row.rawHash) { "EPUB 原件校验失败" }
        return LocalEpub(file.path, row.rawHash)
    }

    // The atomic pointer is compensated if SQLite fails; immutable old archives remain readable.
    @Suppress("TooGenericExceptionCaught")
    private suspend fun publishEpub(
        id: BookId,
        original: LocalEpub,
        old: List<String>,
        next: List<String>,
        resume: ReadingLocator,
        resource: String?,
    ): ReadingLocator = withContext(NonCancellable) {
        fun move(anchor: ReadingLocator): ReadingLocator {
            val location = anchor.epub?.let {
                if (resource == null || it.href.substringBefore('#').removePrefix("/") == resource) {
                    it.copy(highlight = null, before = null, after = null, position = null, totalProgression = null)
                } else {
                    it
                }
            }
            return anchor.copy(revision = next.last(), epub = location)
        }
        try {
            database.withTransaction {
                check(database.localPublicationDao().get(id.value) != null) { "图书已删除" }
                CorrectionAnchors(database).move(id.value, old.last(), ::move)
                EpubCorrectionFiles.publish(original, next)
            }
        } catch (error: Exception) {
            EpubCorrectionFiles.publish(original, old)
            throw error
        }
        move(resume)
    }
}
