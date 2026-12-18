package io.shenread.core.data.repository

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import io.shenread.core.common.di.IoDispatcher
import io.shenread.core.contracts.repository.BookRepository
import io.shenread.core.contracts.repository.LanEpubManifest
import io.shenread.core.contracts.repository.LanEpubReadingOrder
import io.shenread.core.contracts.repository.LanEpubResource
import io.shenread.core.contracts.repository.LanEpubResourceDescriptor
import io.shenread.core.contracts.repository.LanEpubResourceRequest
import io.shenread.core.contracts.repository.LanEpubResourcesRepository
import io.shenread.core.contracts.repository.LanErrorCode
import io.shenread.core.contracts.repository.LanFailure
import io.shenread.core.contracts.repository.LocalPublicationRepository
import io.shenread.core.database.ShenReadDatabase
import io.shenread.core.epub.EpubEngines
import io.shenread.core.epub.EpubPackageGuard
import io.shenread.core.epub.EpubSession
import io.shenread.core.model.book.BookId
import io.shenread.core.model.book.BookType
import io.shenread.core.model.book.LocalEpub
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/** No ZIP entry, raw local path or native Readium object is exposed by this HTTP data boundary. */
@Singleton
class DeviceLanEpubResourcesRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val books: BookRepository,
    private val publications: LocalPublicationRepository,
    private val database: ShenReadDatabase,
    @IoDispatcher private val io: CoroutineDispatcher,
) : LanEpubResourcesRepository {
    private val slots = Semaphore(MAX_READERS)
    private val verified = linkedMapOf<String, Long>()

    override suspend fun manifest(bookId: String, revision: String): LanEpubManifest = ownedSession(bookId, revision) {
            _,
            session,
        ->
        LanEpubManifest(
            bookId,
            revision,
            session.metadata.readingOrder.mapIndexed { index, location ->
                LanEpubReadingOrder(location.href.substringBefore('#'), location.title ?: "第 ${index + 1} 节", index)
            },
            session.webResources.map { LanEpubResourceDescriptor(it.href, it.mediaType) },
            MAX_RESOURCE,
            MAX_CHAPTER,
        )
    }

    override suspend fun resource(request: LanEpubResourceRequest): LanEpubResource =
        ownedSession(request.bookId, request.revision) {
                _,
                session,
            ->
            val asset = session.webResource(request.href)
            LanEpubResource(asset.mediaType, asset.bytes)
        }

    private suspend fun <T> ownedSession(
        id: String,
        revision: String,
        action: suspend (LocalEpub, EpubSession) -> T,
    ): T = withContext(io) {
        withTimeout(TIMEOUT) {
            slots.withPermit {
                val key = BookId(id)
                checkOwnership(key)
                val epub = checkedRevision(key, revision)
                validate(epub)
                val engine = EpubEngines.create(context)
                // Resource-only sessions must not replace a live Android reader's speech registry entry.
                engine.open(epub.path, prepareReading = false).use { session ->
                    require(session.reflowable) { "固定版式 EPUB 暂不支持网页阅读" }
                    val result = action(epub, session)
                    checkOwnership(key)
                    checkedRevision(key, revision)
                    result
                }
            }
        }
    }

    private suspend fun checkOwnership(key: BookId) {
        val book = availableBook(key)
        if (book.origin != "loc_book:epub" || book.type != BookType.TEXT) {
            throw LanFailure(LanErrorCode.RESOURCE_UNAVAILABLE, "此图书不支持 EPUB 网页资源")
        }
        if (database.bookshelfDao().get(key.value)?.archived == true) {
            throw LanFailure(LanErrorCode.RESOURCE_UNAVAILABLE, "图书已移出书架")
        }
    }

    private suspend fun availableBook(key: BookId) =
        books.getBook(key) ?: throw LanFailure(LanErrorCode.RESOURCE_UNAVAILABLE, "图书已不存在")

    private suspend fun checkedRevision(key: BookId, revision: String): LocalEpub {
        val epub = publications.epub(key) ?: throw LanFailure(LanErrorCode.RESOURCE_UNAVAILABLE, "EPUB 原件暂时无法读取")
        if (epub.revision != revision) throw LanFailure(LanErrorCode.VERSION_MISMATCH, "EPUB 正文修订已变化，请重新打开图书")
        return epub
    }

    private suspend fun validate(epub: LocalEpub) {
        val file = File(epub.path)
        val stamp = file.length() xor file.lastModified()
        val key = epub.path + '\u0000' + epub.revision
        synchronized(verified) { if (verified[key] == stamp) return }
        val job = currentCoroutineContext()
        EpubPackageGuard.validate(file, job::ensureActive)
        synchronized(verified) {
            verified[key] = stamp
            while (verified.size > MAX_VERIFIED) verified.remove(verified.keys.first())
        }
    }

    private companion object {
        const val MAX_READERS = 2
        const val MAX_VERIFIED = 16
        const val MAX_RESOURCE = 8 * 1024 * 1024
        const val MAX_CHAPTER = 4 * 1024 * 1024
        const val TIMEOUT = 25_000L
    }
}
