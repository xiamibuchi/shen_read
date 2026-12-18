package io.shenread.core.data.sync

import android.content.Context
import androidx.room.withTransaction
import com.google.gson.Gson
import dagger.hilt.android.qualifiers.ApplicationContext
import io.shenread.core.common.di.IoDispatcher
import io.shenread.core.contracts.repository.ProgressSyncRepository
import io.shenread.core.data.repository.DeviceWebReadingRepository
import io.shenread.core.data.repository.ManagedLocalBookRepository
import io.shenread.core.data.repository.ManagedLocalPublicationRepository
import io.shenread.core.data.repository.WebProgressProtocol
import io.shenread.core.database.ShenReadDatabase
import io.shenread.core.database.entity.ReadingPositionEntity
import io.shenread.core.epub.EpubEngines
import io.shenread.core.model.book.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
@OptIn(ExperimentalCoroutinesApi::class)
class WebDavProgressSyncRepository @Inject constructor(
    private val store: ProgressAccountStore,
    private val journal: ProgressSyncJournal,
    private val database: ShenReadDatabase,
    private val transport: WebDavProgressTransport,
    private val cloudTransport: CloudProgressTransport,
    private val local: ManagedLocalBookRepository,
    private val publications: ManagedLocalPublicationRepository,
    @ApplicationContext private val context: Context,
    @IoDispatcher private val io: CoroutineDispatcher,
    private val reading: DeviceWebReadingRepository,
) : ProgressSyncRepository {
    override suspend fun resumeIfUnread(bookId: BookId): ReadingLocator? = withContext(io) {
        reading.resumeIfUnread(bookId)
    }
    private val lock = Mutex()
    private val gson = Gson()
    private val state = MutableStateFlow(ProgressSyncStatus())
    override val status = state.asStateFlow()
    override val settings = journal.account.map { it?.settings ?: ProgressSyncSettings() }.distinctUntilChanged()
    override val books = journal.account.flatMapLatest { account ->
        if (account == null) {
            flowOf(emptyList())
        } else {
            database.progressSyncDao().observe(account.space).map { rows ->
                rows.mapNotNull { journal.view(it) }
            }
        }
    }.flowOn(io)

    override fun observeBook(id: BookId): Flow<ProgressSyncBook?> = journal.account.flatMapLatest { account ->
        if (account == null || !account.settings.enabled) {
            flowOf(null)
        } else {
            database.progressSyncDao().observeBook(account.space, id.value).map { row -> row?.let { journal.view(it) } }
        }
    }.distinctUntilChanged().flowOn(io)

    override suspend fun loadSettings(): ProgressSyncSettings = withContext(io) {
        val account = store.load()
        journal.account.value = account
        account.settings
    }

    override suspend fun configure(value: ProgressSyncSettings, password: String?) = withContext(io) {
        lock.withLock {
            val account = store.save(value, password)
            journal.account.value = account
            if (account.settings.enabled) database.withTransaction { journal.seed(account) }
            state.value = state.value.copy(message = if (value.enabled) "配置已保存，等待同步" else "自动同步已暂停，本机待传进度已保留")
        }
        requestSync()
    }

    override suspend fun selectProvider(provider: ProgressSyncProvider) = withContext(io) {
        lock.withLock {
            val account = store.select(provider)
            journal.account.value = account
            if (account.settings.enabled) database.withTransaction { journal.seed(account) }
            state.value = ProgressSyncStatus(message = "已选择 " + provider.title + "，请连接账号并启用同步")
        }
        requestSync()
    }

    override suspend fun disconnect() = withContext(io) {
        lock.withLock {
            journal.account.value = store.disconnect()
            state.value = ProgressSyncStatus(message = "已断开云盘连接；本机进度和待传记录已保留")
        }
        requestSync()
    }

    override fun requestSync() {
        journal.requests.tryEmit(Unit)
    }

    @Suppress("TooGenericExceptionCaught") // Keep durable outbox entries on provider, parser or database failures.
    override suspend fun synchronize() = withContext(io) {
        lock.withLock {
            val account = store.load().also { journal.account.value = it }
            if (!account.settings.enabled) return@withLock
            state.value = state.value.copy(running = true, message = "正在同步阅读进度")
            var failed = false
            try {
                for (book in database.bookDao().getAllForProgressSync()) {
                    currentCoroutineContext().ensureActive()
                    try {
                        syncBook(account, book.idForSync())
                    } catch (
                        error: CancellationException,
                    ) {
                        throw error
                    } catch (error: IOException) {
                        failed = true
                        state.value = state.value.copy(message = safeError(error))
                        break // A provider outage must not repeat a timeout for every book on the shelf.
                    } catch (error: Exception) {
                        failed = true
                        state.value = state.value.copy(message = safeError(error))
                    }
                }
                if (!failed) state.value = ProgressSyncStatus(false, "阅读进度已同步；远端位置可在阅读页查看", System.currentTimeMillis())
            } finally {
                state.value = state.value.copy(running = false)
            }
            if (failed) throw IOException(state.value.message)
        }
    }

    private suspend fun syncBook(account: WebDavAccount, id: BookId) {
        ProgressExchange(
            database,
            journal,
            read = { current, key ->
                if (current.settings.provider == ProgressSyncProvider.WEBDAV) {
                    transport.read(current, key)
                } else {
                    cloudTransport.read(current, key)
                }
            },
            write = { current, event, previous ->
                if (current.settings.provider == ProgressSyncProvider.WEBDAV) {
                    transport.write(current, event, previous)
                } else {
                    cloudTransport.write(current, event, previous)
                }
            },
        ).synchronize(account, id)
    }
    override suspend fun choose(bookId: BookId, eventId: String, expectedHeads: Set<String>): ReadingLocator =
        withContext(io) {
            lock.withLock {
                val account = store.load()
                require(account.settings.enabled) { "请先启用阅读进度同步" }
                journal.account.value = account
                local.flushPosition(bookId)
                val shown = database.withTransaction { journal.observed(bookId, journal.storedPosition(bookId)) }
                val selected = WebProgressProtocol.selected(shown, expectedHeads, eventId)
                checkCompatible(bookId, selected.locator)
                val validateFixed = selected.locator.pageId?.let {
                    publications.prepareFixedPosition(bookId, selected.locator)
                }
                local.replacePosition(bookId) {
                    database.withTransaction {
                        val current = journal.storedPosition(bookId)
                        val canonical = journal.observed(bookId, current)
                        require(
                            canonical.positionHeadIds == expectedHeads && canonical.current == shown.current &&
                                canonical.accepted == shown.accepted && canonical.bookKey == shown.bookKey,
                        ) {
                            "阅读进度已变化，请重新选择继续位置"
                        }
                        // Parsing finished before replace/Room. Recheck only current records and the atomic pointer.
                        journal.requireCompatible(bookId, selected.locator)
                        validateFixed?.invoke()
                        if (selected.locator.epub != null) {
                            require(publications.epub(bookId)?.revision == selected.locator.revision) { "正文版本已变化" }
                        }
                        val resolve = WebProgressProtocol.requiresResolution(canonical, selected)
                        val next = if (resolve) journal.choice(canonical, selected.locator) else selected
                        journal.accept(bookId, canonical, next)
                        database.localDocumentDao().savePosition(
                            ReadingPositionEntity(bookId.value, gson.toJson(selected.locator)),
                        )
                        val title = selected.locator.chapterTitle ?: database.chapterDao()
                            .getChapter(bookId.value, selected.locator.chapterIndex)?.title
                        database.bookDao().updateProgress(bookId.value, title, System.currentTimeMillis())
                        selected.locator
                    }
                }.also { requestSync() }
            }
        }

    private suspend fun checkCompatible(id: BookId, locator: ReadingLocator) {
        journal.requireCompatible(id, locator)
        val book = requireNotNull(database.bookDao().getByUrl(id.value)) { "图书已不存在" }
        val document = database.localDocumentDao().get(id.value)
        val publication = database.localPublicationDao().get(id.value)
        val revision = document?.revision ?: if (publication?.format in setOf("epub", "mobi")) {
            publications.epub(id)?.revision
        } else {
            publication?.rawHash
        }
        if (revision != null) {
            require(revision == locator.revision) { "本机正文版本不同，请先导入对应版本的原书" }
            if (document != null) {
                val resolved = requireNotNull(local.resolve(id, locator)) { "阅读位置无法对应当前原书" }
                require(
                    resolved.offset == locator.offset && resolved.chapterIndex == locator.chapterIndex &&
                        (locator.offsetInChapter == null || resolved.offsetInChapter == locator.offsetInChapter),
                ) {
                    "阅读位置超出本机正文范围"
                }
            } else if (publication?.format in setOf("epub", "mobi")) {
                val epub = requireNotNull(publications.epub(id)) { "图书原件无法读取" }
                val location = requireNotNull(locator.epub) { "阅读位置没有原件坐标" }
                EpubEngines.create(context).open(epub.path, prepareReading = false).use {
                    require(
                        it.metadata.readingOrder.any { item ->
                            item.href.substringBefore('#') ==
                                location.href.substringBefore('#')
                        },
                    ) { "阅读位置不属于当前原书正文" }
                }
            }
        } else {
            val source = ReadingSource.key(book.origin, book.sourceBookUrl.ifBlank { book.bookUrl })
            require(locator.sourceKey == source) {
                "本机书源不同，请先切换到对应书源再接续阅读"
            }
        }
    }

    private fun io.shenread.core.database.entity.BookEntity.idForSync() = BookId(bookUrl)
    private fun safeError(error: Exception): String = error.message?.takeIf {
        it.startsWith("WebDAV") || it.startsWith("远端") || it.startsWith("不能替") ||
            it.startsWith("云盘") || it.startsWith("Google") || it.startsWith("OneDrive") || it.startsWith("Dropbox")
    } ?: "连接同步服务失败；本机进度已保存，稍后重试补传"
}
