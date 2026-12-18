package io.shenread.core.data.repository

import androidx.room.withTransaction
import io.shenread.core.common.di.IoDispatcher
import io.shenread.core.contracts.repository.BookRepository
import io.shenread.core.contracts.repository.BookSourcePurpose
import io.shenread.core.contracts.repository.BookSourceRepository
import io.shenread.core.contracts.repository.LanCatalogHit
import io.shenread.core.contracts.repository.LanCatalogReceipt
import io.shenread.core.contracts.repository.LanCatalogRepository
import io.shenread.core.contracts.repository.LanCatalogRequest
import io.shenread.core.contracts.repository.LanCatalogSelection
import io.shenread.core.contracts.repository.LanCatalogTask
import io.shenread.core.contracts.source.SourceParser
import io.shenread.core.database.ShenReadDatabase
import io.shenread.core.model.book.Book
import io.shenread.core.model.book.BookId
import io.shenread.core.model.source.BookSource
import io.shenread.core.model.source.SearchResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.net.URI
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/** Uses the phone's rule parser and preserves the phone's existing add-to-shelf semantics. */
@Singleton
class DeviceLanCatalogRepository @Inject constructor(
    private val sources: BookSourceRepository,
    private val parser: SourceParser,
    private val books: BookRepository,
    private val database: ShenReadDatabase,
    @IoDispatcher private val io: CoroutineDispatcher,
) : LanCatalogRepository {
    private data class Hit(val id: String, val source: BookSource, var result: SearchResult)
    private data class Entry(
        val owner: String,
        val createdAt: Long,
        var task: LanCatalogTask,
        val hits: MutableList<Hit> = mutableListOf(),
        val jobs: MutableSet<Job> = mutableSetOf(),
    )
    private val monitor = Any()
    private val entries = linkedMapOf<String, Entry>()
    private val pausedPeers = mutableSetOf<String>()
    private var active = true
    private val scope = CoroutineScope(SupervisorJob() + io)
    private val permits = Semaphore(CONCURRENT_SOURCES)

    override fun start(peer: String, request: LanCatalogRequest): LanCatalogTask {
        require(request.keyword.trim().length in 1..MAX_QUERY) { "搜索词应为 1–512 个字符" }
        require(request.timeoutSeconds in 1..MAX_TIMEOUT) { "单源超时应为 1–60 秒" }
        require(request.sourceUrls == null || request.sourceUrls.orEmpty().size in 1..MAX_SOURCES) { "请选择 1–100 个书源" }
        val entry = synchronized(monitor) {
            checkedOwner(peer)
            entries.entries.removeAll { (_, entry) ->
                entry.jobs.isEmpty() && entry.createdAt < System.currentTimeMillis() - RETENTION_MS
            }
            while (entries.values.sumOf { it.hits.size } >= MAX_RETAINED_HITS) {
                val oldest = entries.entries.firstOrNull { it.value.jobs.isEmpty() } ?: break
                entries.remove(oldest.key)
            }
            require(entries.size < MAX_TASKS) { "搜索记录已达上限，请稍后重试" }
            require(entries.values.count { it.owner == peer && it.task.state == "running" } < MAX_PEER_RUNNING) {
                "已有在线搜索，请等待完成或先停止"
            }
            require(entries.values.count { it.task.state == "running" } < MAX_RUNNING) { "手机正在搜索，请稍后重试" }
            Entry(peer, System.currentTimeMillis(), LanCatalogTask(UUID.randomUUID().toString())).also {
                entries[it.task.id] = it
            }
        }
        val job = scope.launch(start = CoroutineStart.LAZY) { search(entry, request) }
        synchronized(monitor) {
            if (!active || peer in pausedPeers || entry.task.state != "running") {
                job.cancel()
            } else {
                entry.jobs.add(job)
            }
        }
        job.invokeOnCompletion { synchronized(monitor) { entry.jobs.remove(job) } }
        job.start()
        return synchronized(monitor) { entry.task }
    }

    override fun task(peer: String, id: String): LanCatalogTask = synchronized(monitor) { owned(peer, id).task }

    override fun cancel(peer: String, id: String): LanCatalogTask = synchronized(monitor) {
        val entry = owned(peer, id)
        cancelEntry(entry)
        entry.task
    }

    override fun cancelAll(peer: String?) = synchronized(monitor) {
        if (peer == null) active = false else pausedPeers.add(peer)
        entries.values.filter { peer == null || it.owner == peer }.forEach(::cancelEntry)
    }

    override fun activate(peer: String?) = synchronized(monitor) {
        if (peer == null) active = true else pausedPeers.remove(peer)
        Unit
    }

    override suspend fun detail(peer: String, request: LanCatalogSelection): LanCatalogHit = operation(peer, request) {
            entry,
            hit,
        ->
        val source = checkedSource(hit)
        val result = withTimeout(DETAIL_TIMEOUT_MS) { parser.bookInfo(source, hit.result.bookUrl) }
        checkedSource(hit)
        currentCoroutineContext().ensureActive()
        synchronized(monitor) {
            checkedOwner(peer)
            if (result != null && result.name.isNotBlank()) {
                hit.result = bounded(result).copy(bookUrl = hit.result.bookUrl, type = result.type ?: hit.result.type)
            }
            entry.task = entry.task.copy(results = entry.hits.map(::wire))
            wire(hit)
        }
    }

    override suspend fun add(peer: String, request: LanCatalogSelection): LanCatalogReceipt = operation(peer, request) {
            _,
            hit,
        ->
        database.withTransaction {
            val source = checkedSource(hit)
            currentCoroutineContext().ensureActive()
            synchronized(monitor) { checkedOwner(peer) }
            val id = BookId(hit.result.bookUrl)
            val existing = books.getBook(id)
            if (existing != null) {
                hit.result.type?.let { books.updateSourceType(id, source.url, hit.result.bookUrl, it) }
                books.restoreToShelf(id)
                LanCatalogReceipt(id.value, true)
            } else {
                books.upsert(book(hit.result, source))
                LanCatalogReceipt(id.value, false)
            }
        }
    }

    // Provider failures belong to this task; cancellation must propagate into the actual source HTTP/rule engine.
    @Suppress("TooGenericExceptionCaught")
    private suspend fun search(entry: Entry, request: LanCatalogRequest) {
        try {
            withTimeout(SEARCH_TIMEOUT_MS) {
                val enabled = sources.observeAll().first().filter { it.enabled }
                val selected = request.sourceUrls?.let { urls -> enabled.filter { it.url in urls } } ?: enabled
                require(selected.isNotEmpty()) { "没有可搜索的已启用书源，请先导入或启用书源" }
                require(request.sourceUrls == null || selected.size == request.sourceUrls.orEmpty().size) {
                    "所选书源已删除或停用，请重新选择"
                }
                val candidates = selected.take(MAX_SOURCES)
                update(entry) { it.copy(totalSources = candidates.size) }
                for (batch in candidates.chunked(CONCURRENT_SOURCES)) {
                    currentCoroutineContext().ensureActive()
                    coroutineScope {
                        batch.map { source -> async { searchSource(entry, source, request) } }.awaitAll()
                    }
                    if (synchronized(monitor) { entry.hits.size >= MAX_HITS }) break
                }
                update(entry) {
                    it.copy(
                        state = "completed",
                        error = when {
                            it.results.size >= MAX_HITS -> "已显示前 500 条结果，可选择指定书源缩小范围"
                            selected.size > MAX_SOURCES -> "本次仅搜索前 100 个启用书源，可选择指定书源缩小范围"
                            else -> null
                        },
                    )
                }
            }
        } catch (_: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            update(entry) { it.copy(state = "failed", error = "搜索达到 3 分钟上限，已完成的结果已保留，请缩小书源范围后重试") }
        } catch (error: CancellationException) {
            synchronized(monitor) {
                if (entry.task.state == "running") entry.task = entry.task.copy(state = "cancelled")
            }
            throw error
        } catch (error: Exception) {
            update(entry) { it.copy(state = "failed", error = error.message.orEmpty().take(MAX_ERROR)) }
        }
    }

    @Suppress("TooGenericExceptionCaught") // Isolate one site's failure while other sources finish.
    private suspend fun searchSource(entry: Entry, source: BookSource, request: LanCatalogRequest) {
        var failed = false
        var resolved = source
        val results = try {
            permits.withPermit {
                withTimeout(request.timeoutSeconds * MILLIS_PER_SECOND) {
                    resolved = sources.resolveSource(source, BookSourcePurpose.FULL)
                    parser.search(resolved, request.keyword.trim()).distinctBy { it.bookUrl }
                        .filter { validUrl(it.bookUrl) && it.name.isNotBlank() }.take(MAX_SOURCE_HITS).map(::bounded)
                }
            }
        } catch (_: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            failed = true
            emptyList()
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            failed = true
            emptyList()
        }
        synchronized(monitor) {
            if (entry.task.state != "running") return
            results.take(MAX_HITS - entry.hits.size).forEach { result ->
                entry.hits.add(Hit(UUID.randomUUID().toString(), resolved, result))
            }
            entry.task = entry.task.copy(
                completedSources = entry.task.completedSources + 1,
                failedSources = entry.task.failedSources + if (failed) 1 else 0,
                results = entry.hits.map(::wire),
            )
        }
    }

    private suspend fun <T> operation(
        peer: String,
        request: LanCatalogSelection,
        action: suspend (Entry, Hit) -> T,
    ): T = withContext(io) {
        val job = currentCoroutineContext().job
        val (entry, hit) = synchronized(monitor) {
            checkedOwner(peer)
            val entry = owned(peer, request.taskId)
            require(entry.jobs.size < MAX_PEER_OPERATIONS) { "此搜索操作过多，请稍后重试" }
            val hit = entry.hits.firstOrNull { it.id == request.hitId } ?: error("搜索结果已失效，请重新搜索")
            entry.jobs.add(job)
            entry to hit
        }
        try {
            action(entry, hit)
        } finally {
            synchronized(monitor) { entry.jobs.remove(job) }
        }
    }

    private suspend fun checkedSource(hit: Hit): BookSource {
        val current = requireNotNull(sources.getSource(hit.source.url)) { "书源已删除，请重新搜索" }
        require(current == hit.source && current.enabled) { "书源已变化或停用，请重新搜索" }
        return current
    }

    private fun cancelEntry(entry: Entry) {
        if (entry.task.state == "running") entry.task = entry.task.copy(state = "cancelled")
        entry.jobs.toList().forEach { it.cancel() }
    }
    private fun checkedOwner(peer: String) {
        require(peer.isNotBlank() && peer.length <= MAX_PEER_ID) { "设备标识无效" }
        check(active && peer !in pausedPeers) { "局域网服务已停止或设备管理权限已撤销" }
    }
    private fun owned(peer: String, id: String): Entry =
        entries[id]?.takeIf { it.owner == peer } ?: error("搜索任务不存在或不属于当前设备")
    private fun update(entry: Entry, action: (LanCatalogTask) -> LanCatalogTask) = synchronized(monitor) {
        if (entry.task.state == "running") entry.task = action(entry.task)
    }
    private fun wire(hit: Hit) = hit.result.let {
        LanCatalogHit(
            hit.id, it.name, it.author, it.bookUrl, hit.source.url, hit.source.name,
            it.effectiveType(hit.source.type).sourceValue, it.coverUrl, it.intro,
        )
    }
    private fun bounded(result: SearchResult) = result.copy(
        name = result.name.take(MAX_NAME),
        author = result.author.take(MAX_NAME),
        intro = result.intro?.take(MAX_INTRO),
        coverUrl = result.coverUrl?.takeIf(::validUrl),
    )
    private fun validUrl(value: String): Boolean = value.length <= MAX_URL && runCatching {
        URI(value).let { it.host != null && it.scheme?.lowercase() in setOf("http", "https") }
    }.getOrDefault(false)
    private fun book(result: SearchResult, source: BookSource) = Book(
        BookId(result.bookUrl), result.name, result.author, source.url, result.coverUrl, result.intro, 0, 0,
        null, null, System.currentTimeMillis(), type = result.effectiveType(source.type),
    )

    private companion object {
        const val MAX_QUERY = 512
        const val MAX_TIMEOUT = 60L
        const val MAX_SOURCES = 100
        const val MAX_HITS = 500
        const val MAX_SOURCE_HITS = 50
        const val CONCURRENT_SOURCES = 4
        const val MAX_RUNNING = 2
        const val MAX_PEER_RUNNING = 1
        const val MAX_PEER_OPERATIONS = 4
        const val MAX_TASKS = 32
        const val MAX_PEER_ID = 200
        const val MAX_NAME = 512
        const val MAX_URL = 4096
        const val MAX_INTRO = 2048
        const val MAX_RETAINED_HITS = 2000
        const val MAX_ERROR = 180
        const val MILLIS_PER_SECOND = 1000L
        const val SEARCH_TIMEOUT_MS = 180_000L
        const val DETAIL_TIMEOUT_MS = 20_000L
        const val RETENTION_MS = 30 * 60 * 1000L
    }
}
