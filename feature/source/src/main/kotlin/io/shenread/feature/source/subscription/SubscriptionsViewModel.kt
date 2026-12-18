package io.shenread.feature.source.subscription

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import dagger.hilt.android.lifecycle.HiltViewModel
import io.shenread.core.contracts.repository.*
import io.shenread.core.contracts.source.RemoteSourceFetcher
import io.shenread.core.data.source.ContentArticleWebViews
import io.shenread.core.data.source.ContentSourceCodec
import io.shenread.core.data.source.ContentSourceParser
import io.shenread.core.model.source.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import javax.inject.Inject

@HiltViewModel
@Suppress("TooManyFunctions") // Explicit workspace commands; persistence stays in repositories.
@OptIn(ExperimentalCoroutinesApi::class)
class SubscriptionsViewModel @Inject constructor(
    private val contents: ContentSubscriptions,
    private val downloads: DownloadSubscriptions,
    private val scheduler: SubscriptionScheduler,
    private val fetcher: RemoteSourceFetcher,
    books: BookRepository,
    private val savedState: SavedStateHandle,
    val webViews: ContentArticleWebViews,
    private val parser: ContentSourceParser,
    private val diagnostics: io.shenread.core.data.source.ContentSourceDiagnostics,
    private val preferences: io.shenread.core.data.repository.ContentReadingPreferences,
    private val offlineQueue: io.shenread.core.data.repository.ContentOfflineQueue,
    private val archive: io.shenread.core.data.repository.ContentSubscriptionArchive,
    private val sync: io.shenread.core.data.sync.ContentSubscriptionSync,
    val resources: io.shenread.core.data.source.ContentArticleResources,
) : ViewModel() {
    val favoriteGroups = contents.observeFavoriteGroups().stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5000),
        emptyList(),
    )
    val offlineTasks = offlineQueue.tasks.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val syncStatus = sync.status.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5000),
        io.shenread.core.data.sync.ContentSyncStatus(),
    )
    private val _backupFile = MutableStateFlow<String?>(null)
    val backupFile = _backupFile.asStateFlow()
    private val _restorePreview = MutableStateFlow<io.shenread.core.data.repository.ContentArchivePreview?>(null)
    val restorePreview = _restorePreview.asStateFlow()
    private val _backupHistory = MutableStateFlow<List<String>>(emptyList())
    val backupHistory = _backupHistory.asStateFlow()
    private val _syncDestination = MutableStateFlow("")
    val syncDestination = _syncDestination.asStateFlow()
    fun loadBackupStatus() = action {
        _backupHistory.value = archive.history()
        _syncDestination.value =
            sync.destination()
    }
    fun createBackup() = action {
        _backupFile.value = archive.create()
        _backupHistory.value = archive.history()
    }
    fun exportBackup(id: String, uri: String) = action {
        archive.export(id, uri)
        _backupFile.value = null
    }
    fun selectBackup(id: String?) {
        _backupFile.value = id
    }
    fun prepareBackup(uri: String) = action { _restorePreview.value = archive.prepare(uri) }
    fun restoreBackup(replace: Boolean) = action {
        val preview = _restorePreview.value ?: return@action
        _error.value = archive.restore(preview.id, replace)
        _restorePreview.value = null
        _backupHistory.value = archive.history()
    }
    fun dismissRestore() {
        val id = _restorePreview.value?.id
        _restorePreview.value = null
        if (id != null) viewModelScope.launch { archive.discard(id) }
    }
    fun configureSync(enabled: Boolean) = action { sync.configure(enabled) }
    fun syncNow() = action { _error.value = sync.exchange(manual = true) }
    fun pauseOffline(id: String) = scheduler.pauseArticle(id)
    fun resumeOffline(id: String) = scheduler.resumeArticle(id)
    fun retryOffline() = scheduler.retryArticles()
    fun favoriteGroup(from: String?, to: String?) = action { contents.editFavoriteGroup(from, to) }
    fun cleanOrphans(includeStarred: Boolean) = action {
        _error.value =
            "已清理 ${contents.cleanupOrphans(includeStarred)} 篇遗留文章"
    }
    fun historyFill(value: ContentSource, pages: Int) = action {
        _error.value = "已回填 ${contents.catchUp(value.sourceUrl, history = true, maxPages = pages).size} 篇文章"
    }
    fun edgeSources(values: List<ContentSource>, top: Boolean) = action {
        val ids = values.map { it.sourceUrl }.toSet()
        val rest = sources.value.filter { it.sourceUrl !in ids }
        val ordered = if (top) values + rest else rest + values
        contents.saveAll(
            ordered.mapIndexed { index, item ->
                item.copy(
                    order = index,
                    pinned = if (item.sourceUrl in ids) top else item.pinned,
                )
            },
        )
    }
    val readerZoom = preferences.zoom.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 100)
    val globalInterval = preferences.interval.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 1)
    fun updatePreferences(zoom: Int = readerZoom.value, interval: Int = globalInterval.value) =
        viewModelScope.launch { preferences.update(zoom, interval) }
    private val positionSaveDelay = 400L
    private val sharing = SharingStarted.WhileSubscribed(5000)
    val sources = contents.observeSources().stateIn(viewModelScope, sharing, emptyList())
    val allArticles = contents.observeArticles("").stateIn(viewModelScope, sharing, emptyList())
    val follows = downloads.observe().stateIn(viewModelScope, sharing, emptyList())
    val shelf = books.observeBookshelf().map { it.filterNot { book -> book.isLocal } }
        .stateIn(viewModelScope, sharing, emptyList())
    private val _source = savedState.getStateFlow<String?>("contentSource", null)
    val source: StateFlow<String?> = _source
    private val _query = MutableStateFlow(ContentQuery(savedState["category"], savedState["keyword"]))
    val query = _query.asStateFlow()
    private val _categories = MutableStateFlow<List<ContentCategory>>(emptyList())
    val categories = _categories.asStateFlow()
    private val _article = MutableStateFlow<SubscriptionArticle?>(null)
    val article = _article.asStateFlow()
    private val _error = MutableStateFlow<String?>(null)
    val error = _error.asStateFlow()
    private val _busy = MutableStateFlow(false)
    val busy = _busy.asStateFlow()
    private val _exported = MutableStateFlow<String?>(null)
    val exported = _exported.asStateFlow()
    private val _more = MutableStateFlow(false)
    val more = _more.asStateFlow()
    private val _preview = MutableStateFlow<List<ContentSource>>(emptyList())
    val preview = _preview.asStateFlow()
    private val _importIssues = MutableStateFlow<List<String>>(emptyList())
    val importIssues = _importIssues.asStateFlow()
    private val _importSample = MutableStateFlow<List<String>>(emptyList())
    val importSample = _importSample.asStateFlow()
    private val _debug = MutableStateFlow("")
    val debug = _debug.asStateFlow()
    private val _debugPreview = MutableStateFlow<io.shenread.core.data.source.ContentDebugResult?>(null)
    val debugPreview = _debugPreview.asStateFlow()
    private var nextUrl: String? = null
    private var job: Job? = null
    private var positionJob: Job? = null
    private var generation = 0
    private val pages = mutableSetOf<String>()
    val articles = combine(source, query) { url, q -> url to q }.flatMapLatest { (url, q) ->
        if (url.isNullOrBlank()) contents.observeArticles("") else contents.observeQuery(url, q)
    }.stateIn(viewModelScope, sharing, emptyList())

    init {
        savedState.get<String>("articleId")?.let { id -> action { _article.value = contents.loadArticle(id) } }
        source.value?.takeIf(String::isNotBlank)?.let { url ->
            action {
                _categories.value = contents.categories(url)
                refreshPage(false)
            }
        }
    }

    fun select(url: String?) {
        job?.cancel()
        generation++
        _busy.value = false
        _article.value = null
        savedState["contentSource"] = url
        nextUrl = null
        pages.clear()
        _more.value = false
        _categories.value = emptyList()
        updateQuery(ContentQuery())
        if (!url.isNullOrBlank()) {
            action {
                _categories.value = contents.categories(url)
                refreshPage(false)
            }
        }
    }
    private fun updateQuery(value: ContentQuery) {
        _query.value = value
        savedState["category"] = value.categoryUrl
        savedState["keyword"] = value.keyword
    }
    fun chooseCategory(value: String?) {
        if (_busy.value) return
        updateQuery(ContentQuery(categoryUrl = value))
        refresh()
    }
    fun search(value: String) {
        if (_busy.value) return
        updateQuery(ContentQuery(keyword = value.trim().takeIf(String::isNotBlank)))
        refresh()
    }
    fun refresh(loadMore: Boolean = false) = action {
        if (source.value.isNullOrBlank()) refreshSources(sources.value.filter { it.enabled }) else refreshPage(loadMore)
    }
    private suspend fun refreshPage(loadMore: Boolean) {
        val url = source.value?.takeIf(String::isNotBlank) ?: return
        if (loadMore && !_more.value) return
        val candidate = query.value.copy(page = if (loadMore) query.value.page + 1 else 1)
        val page = contents.refreshQuery(url, candidate, if (loadMore) nextUrl else null)
        if (!loadMore) pages.clear()
        val signature = page.articles.joinToString { it.id }
        val fresh = page.articles.isNotEmpty() && pages.add(signature)
        updateQuery(candidate)
        nextUrl = page.nextUrl
        _more.value = nextUrl != null && fresh
    }
    fun open(value: SubscriptionArticle, offline: Boolean = false, refresh: Boolean = false) = action {
        _article.value = if (offline) {
            requireNotNull(contents.article(value.id)?.takeIf { !it.content.isNullOrBlank() }) { "此文章尚未保存正文" }
        } else {
            contents.loadArticle(value.id, refresh)
        }
    }
    fun displayed(id: String) {
        viewModelScope.launch {
            contents.markRead(
                id,
                true,
            )
            contents.position(
                id,
                article.value?.scrollFraction ?: 0f,
            )
        }
    }
    fun position(id: String, value: Float) {
        positionJob?.cancel()
        positionJob = viewModelScope.launch {
            delay(positionSaveDelay)
            contents.position(id, value)
        }
    }
    fun closeArticle() {
        job?.cancel()
        generation++
        _article.value = null
        _busy.value = false
    }
    fun star(value: SubscriptionArticle) = action {
        contents.star(value.id, !value.starred)
        if (article.value?.id == value.id) _article.value = value.copy(starred = !value.starred)
    }
    fun save(value: ContentSource) = action { contents.save(value) }
    fun remove(values: List<ContentSource>) = action { values.forEach { contents.remove(it.sourceUrl) } }
    fun updateSources(values: List<ContentSource>, transform: (ContentSource) -> ContentSource) = action {
        contents.saveAll(values.map(transform))
    }
    fun move(value: ContentSource, delta: Int) = action {
        val list = sources.value.toMutableList()
        val from = list.indexOfFirst { it.sourceUrl == value.sourceUrl }
        if (from < 0) return@action
        val to = (from + delta).coerceIn(0, list.lastIndex)
        list.add(to, list.removeAt(from))
        list.forEachIndexed { index, item -> contents.save(item.copy(order = index)) }
    }
    fun reorder(ids: List<String>, done: () -> Unit) {
        if (_busy.value) {
            done()
            return
        }
        action {
            ids.forEachIndexed { index, id ->
                sources.value.find { it.sourceUrl == id }?.let { contents.save(it.copy(order = index)) }
            }
            done()
        }
    }
    fun loadCategories(value: ContentSource) = action { _categories.value = contents.categories(value.sourceUrl) }
    fun batchArticles(values: List<SubscriptionArticle>, operation: String, group: String = "") = action {
        if (operation in listOf("body", "images", "full")) {
            scheduler.downloadArticles(
                values.map { it.id },
                when (operation) {
                    "body" -> "BODY"
                    "full" -> "FULL"
                    else -> "IMAGES"
                },
            )
            _error.value = "已加入离线任务，可在任务列表查看或暂停"
            return@action
        }
        values.forEach { value ->
            when (operation) {
                "read" -> contents.markRead(value.id, true)
                "unread" -> contents.markRead(value.id, false)
                "star" -> contents.star(value.id, true)
                "unstar" -> contents.star(value.id, false)
                "body" -> contents.saveOffline(value.id)
                "images" -> contents.saveOffline(value.id, true)
            }
        }
        when (operation) {
            "group" -> contents.favoriteGroup(values.map { it.id }, group)
            "clear" -> contents.clearOffline(values.map { it.id })
            "history" -> contents.clearHistory(values.map { it.id })
            "delete" -> contents.deleteArticles(values.map { it.id })
        }
        article.value?.let { _article.value = contents.article(it.id) }
    }
    fun refreshSelected(values: List<ContentSource>) = action { refreshSources(values) }

    @Suppress("TooGenericExceptionCaught") // Report each independent source failure.
    private suspend fun refreshSources(values: List<ContentSource>) {
        val failures = mutableListOf<String>()
        values.forEach { source ->
            try {
                contents.catchUp(source.sourceUrl)
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (failure: Exception) {
                failures += "${source.sourceName}：${failure.message}"
            }
        }
        _error.value = if (failures.isEmpty()) "已更新 ${values.size} 个订阅源" else failures.joinToString("\n")
    }
    fun save(value: DownloadSubscription) = action { downloads.save(value) }
    fun remove(value: DownloadSubscription) = action { downloads.remove(value.bookId) }
    fun follow(bookId: String, includeExisting: Boolean) = action {
        downloads.follow(bookId, includeExisting)
        scheduler.checkNow()
    }
    fun checkNow() = scheduler.checkNow()
    fun export(values: List<ContentSource> = sources.value) = action {
        _exported.value = JsonArray().apply { values.forEach { add(ContentSourceCodec.encode(it, true)) } }.toString()
    }

    @Suppress("TooGenericExceptionCaught") // Preview failure does not prevent importing a valid rule.
    fun prepareImport(text: String) = action {
        val raw = text.trim()
        val json = if (raw.startsWith("http://") || raw.startsWith("https://")) {
            val remote = requireNotNull(fetcher.fetch(raw)) { "无法获取地址内容，请检查网络或登录状态" }
            if (remote.trimStart().startsWith("{") || remote.trimStart().startsWith("[")) {
                remote
            } else {
                JsonObject().apply {
                    addProperty("sourceUrl", raw)
                    addProperty("sourceName", java.net.URI(raw).host)
                    val feed = remote.contains(Regex("<(rss|feed|rdf:RDF)\\b", RegexOption.IGNORE_CASE))
                    addProperty("singleUrl", !feed)
                    addProperty("cacheFirst", false)
                }.toString()
            }
        } else {
            raw
        }
        val result = ContentSourceCodec.inspect(json)
        _preview.value = result.sources
        _importIssues.value = result.issues
        _importSample.value = emptyList()
        if (result.sources.size == 1) {
            try {
                _importSample.value = parser.page(result.sources.single()).articles.take(3).map { it.title }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                _error.value = "规则已识别，文章预览暂不可用；仍可导入后检查登录或规则。"
            }
        }
    }
    fun dismissPreview() {
        _preview.value = emptyList()
        _importIssues.value = emptyList()
        _importSample.value = emptyList()
    }
    fun confirmImport(values: List<ContentSource>, done: () -> Unit) = action {
        val json = JsonArray().apply { values.forEach { add(ContentSourceCodec.encode(it)) } }.toString()
        val count = contents.import(json)
        _preview.value = emptyList()
        _error.value = "已导入 $count 个内容订阅"
        done()
    }
    fun saveDraft(json: String, original: ContentSource?, done: () -> Unit) = action {
        val parsed = ContentSourceCodec.parse(json).single()
        require(original == null || original.sourceUrl == parsed.sourceUrl) { "修改地址后请使用「另存为新源」" }
        val value = original?.let {
            parsed.copy(
                enabled = it.enabled, wifiOnly = it.wifiOnly, autoUpdate = it.autoUpdate,
                pinned = it.pinned, checkedAt = it.checkedAt, error = it.error, intervalHours = it.intervalHours,
                updateCategories = it.updateCategories,
                offlinePolicy = it.offlinePolicy,
                downloadLimit = it.downloadLimit,
                cacheLimitMiB = it.cacheLimitMiB, lastAttemptAt = it.lastAttemptAt, failureCount = it.failureCount,
                cachedCategories = it.cachedCategories,
            )
        } ?: parsed
        contents.save(value)
        done()
    }
    fun debugDraft(
        json: String,
        keyword: String,
        page: Int,
        mode: String,
        category: String = "",
        articleUrl: String = "",
    ) = action {
        val draft = ContentSourceCodec.parse(json).single()
        val q =
            ContentQuery(
                categoryUrl = category.takeIf(String::isNotBlank),
                keyword = keyword.takeIf(String::isNotBlank),
                page = page.coerceAtLeast(1),
            )
        val result = diagnostics.run(draft, q, mode, articleUrl)
        _debug.value = result.text
        _debugPreview.value = result
    }
    fun clearDebug() {
        _debugPreview.value = null
        _debug.value = ""
    }
    fun clearMessage() {
        _error.value = null
    }
    fun exportedConsumed() {
        _exported.value = null
    }
    fun report(message: String) {
        _error.value = message
    }

    @Suppress("TooGenericExceptionCaught")
    private fun action(block: suspend () -> Unit) {
        if (_busy.value) return
        _busy.value = true
        val ticket = ++generation
        _error.value = null
        job = viewModelScope.launch {
            try {
                block()
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (failure: Exception) {
                _error.value = failure.message ?: "操作失败，请重试"
            } finally {
                if (generation == ticket) _busy.value = false
            }
        }
    }
    fun cancel() {
        job?.cancel()
        generation++
        _busy.value = false
    }
}
