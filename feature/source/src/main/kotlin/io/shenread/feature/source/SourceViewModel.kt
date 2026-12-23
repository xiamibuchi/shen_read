package io.shenread.feature.source

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.shenread.core.contracts.repository.BookSourceRepository
import io.shenread.core.contracts.repository.BookSourceState
import io.shenread.core.contracts.source.RemoteSourceFetcher
import io.shenread.core.data.repository.RoomBookSourceRepository
import io.shenread.core.data.repository.SourceImportItem
import io.shenread.core.data.repository.SourceImportManager
import io.shenread.core.data.repository.SourceImportOptions
import io.shenread.core.data.repository.SourceSessionRepository
import io.shenread.core.data.repository.SourceSubscriptionRepository
import io.shenread.core.data.source.SourceCheckOptions
import io.shenread.core.data.source.SourceCheckResult
import io.shenread.core.data.source.SourceCleanupVerdict
import io.shenread.core.data.source.isCurrent
import io.shenread.core.data.source.summary
import io.shenread.core.domain.share.ShareLinkParser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

@HiltViewModel
@Suppress("TooManyFunctions") // Screen actions share operation state and the current import preview.
class SourceViewModel @Inject constructor(
    private val repository: BookSourceRepository,
    private val remote: RemoteSourceFetcher,
    private val subscriptionRepository: SourceSubscriptionRepository,
    private val importManager: SourceImportManager,
    private val listPreferences: SourceListPreferences,
    private val diagnostics: io.shenread.core.data.repository.SourceDiagnosticsRepository,
    private val sessions: SourceSessionRepository,
    savedStateHandle: SavedStateHandle,
) : ViewModel() {
    val management = SourceManagementState(savedStateHandle)
    val listOptions = listPreferences.options
    fun setListOptions(options: SourceListOptions) = listPreferences.save(options)
    private val _preview = MutableStateFlow<List<SourceImportItem>?>(null)
    val preview = _preview.asStateFlow()
    private val _importChecks = MutableStateFlow<Map<Int, SourceCheckResult>>(emptyMap())
    val importChecks = _importChecks.asStateFlow()
    private val _importCheckTotal = MutableStateFlow(0)
    val importCheckTotal = _importCheckTotal.asStateFlow()
    private var operationJob: Job? = null
    private val subscriptionQueue = java.util.ArrayDeque<String>()
    private var previewSubscription: String? = null
    private var previewSubscriptionPayload: String? = null
    private val _previewOrigin = MutableStateFlow<String?>(null)
    val previewOrigin = _previewOrigin.asStateFlow()

    fun cancelPreview() {
        if (_busy.value) return
        _preview.value = null
        subscriptionQueue.clear()
        previewSubscription = null
        previewSubscriptionPayload = null
        _previewOrigin.value = null
    }

    fun skipPreview() = perform {
        _preview.value = null
        previewSubscription?.let { subscriptionRepository.recordResult(it, "已跳过，未导入") }
        nextSubscriptionPreview()
    }

    fun confirmImport(selected: Set<Int>, options: SourceImportOptions, keepFailed: Boolean = false) = perform {
        val items = _preview.value ?: return@perform
        val failed = if (keepFailed) {
            _importChecks.value.filterValues { it.verdict == SourceCleanupVerdict.UNUSABLE }.keys
        } else {
            emptySet()
        }
        val result = importManager.save(items, selected, options, failed)
        attachImportCheckRevisions(items, selected + failed)
        _preview.value = null
        previewSubscription?.let { url ->
            previewSubscriptionPayload?.let { payload ->
                subscriptionRepository.markApplied(
                    url,
                    payload,
                    items.filter {
                        it.index in selected
                    }.map { it.url }.toSet(),
                )
            }
        }
        _events.send(SourceEvent.Imported(result.imported, result.skipped, result.failures))
        nextSubscriptionPreview()
    }

    fun checkImport(selected: Set<Int>) {
        val items = _preview.value?.filter { it.index in selected && it.error == null }.orEmpty()
        if (_busy.value || items.isEmpty()) return
        val pending = items.filterNot { it.index in _importChecks.value }
        if (pending.isEmpty()) return
        _importCheckTotal.value = pending.size + _importChecks.value.size
        perform {
            val options = SourceCheckOptions(cleanup = true)
            pending.chunked(IMPORT_CHECK_WORKERS).forEach { batch ->
                coroutineScope {
                    batch.map { item ->
                        async {
                            val source = withContext(Dispatchers.IO) {
                                RoomBookSourceRepository.parseSourceDefinition(item.json).copy(localRevision = null)
                            }
                            val result = diagnostics.checkDefinition(source, options)
                            withContext(Dispatchers.IO) {
                                sessions.saveCheckResult(result)
                                sessions.saveCheck(item.url, formatCheck(result))
                            }
                            _importChecks.value = _importChecks.value + (item.index to result)
                        }
                    }.awaitAll()
                }
            }
        }
    }

    fun stopImportCheck() {
        if (_importCheckTotal.value > _importChecks.value.size) operationJob?.cancel()
    }

    private suspend fun attachImportCheckRevisions(items: List<SourceImportItem>, selected: Set<Int>) =
        withContext(Dispatchers.IO) {
            items.filter { it.index in selected }.forEach { item ->
                val check = _importChecks.value[item.index] ?: return@forEach
                val source = repository.getSource(item.url) ?: return@forEach
                if (check.summary().isCurrent(source)) {
                    sessions.saveCheckResult(check.copy(sourceRevision = source.localRevision))
                }
            }
        }

    private fun clearImportChecks() {
        _importChecks.value = emptyMap()
        _importCheckTotal.value = 0
    }

    private suspend fun nextSubscriptionPreview() {
        previewSubscription = null
        previewSubscriptionPayload = null
        _previewOrigin.value = null
        while (subscriptionQueue.isNotEmpty()) {
            val url = subscriptionQueue.removeFirst()
            val outcome = runCatching {
                val payload = subscriptionRepository.prepareCandidate(subscriptionRepository.download(url)).json
                payload to importManager.preview(payload)
            }
            val candidate = outcome.getOrNull()
            if (candidate != null) {
                previewSubscription = url
                previewSubscriptionPayload = candidate.first
                _previewOrigin.value = url
                clearImportChecks()
                _preview.value = candidate.second
                return
            }
            val error = outcome.exceptionOrNull()
            if (error is CancellationException) throw error
            subscriptionRepository.recordResult(url, "更新失败：" + error?.message)
            _events.send(SourceEvent.Message("订阅更新失败：" + error?.message + "，请重试"))
        }
    }

    val subscriptions = subscriptionRepository.subscriptions.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(FIVE_SECONDS),
        emptyList(),
    )
    fun viewSubscriptionUpdate(url: String) = perform {
        val candidate = subscriptionRepository.pending(url) ?: error("暂无待确认更新，请先检查订阅")
        val items = importManager.preview(candidate.json)
        subscriptionQueue.clear()
        previewSubscription = url
        previewSubscriptionPayload = candidate.json
        _previewOrigin.value = url
        clearImportChecks()
        _preview.value = items
    }
    private val _busy = MutableStateFlow(false)
    val busy = _busy.asStateFlow()
    private val _editor = MutableStateFlow<SourceEditor?>(null)
    val editor = _editor.asStateFlow()
    private val _operationError = MutableStateFlow<String?>(null)
    val operationError = _operationError.asStateFlow()
    var pendingExport: String? = null
    private val _draftRunning = MutableStateFlow(false)
    val draftRunning = _draftRunning.asStateFlow()
    private val _draftDebug = MutableStateFlow<io.shenread.core.data.source.SourceDebugResult?>(null)
    val draftDebug = _draftDebug.asStateFlow()
    private val _draftError = MutableStateFlow<String?>(null)
    val draftError = _draftError.asStateFlow()
    private var draftJob: kotlinx.coroutines.Job? = null
    private var draftGeneration = 0L

    @Suppress("TooGenericExceptionCaught")
    fun debugDraft(json: String, request: DebugRequest) {
        if (_draftRunning.value || _busy.value) return
        _draftRunning.value = true
        _draftDebug.value = null
        _draftError.value = null
        val generation = ++draftGeneration
        draftJob = viewModelScope.launch {
            try {
                val result = diagnostics.debugDraft(
                    json,
                    request.stage,
                    request.input,
                    request.rule,
                    request.payload,
                    request.timeout,
                )
                if (generation == draftGeneration) _draftDebug.value = result
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                if (generation == draftGeneration) _draftError.value = error.message ?: "草稿调试失败，请检查规则后重试"
            } finally {
                if (generation == draftGeneration) _draftRunning.value = false
            }
        }
    }

    fun stopDraftDebug() {
        draftGeneration++
        draftJob?.cancel()
        _draftRunning.value = false
    }

    fun closeEditor() {
        stopDraftDebug()
        _draftDebug.value = null
        _draftError.value = null
        _editor.value = null
    }

    fun edit(url: String, replace: Boolean = false) = perform {
        closeEditor()
        val json = repository.exportSelected(setOf(url))
        // 导出数组的外壳去掉后即为单个对象，保留未建模字段。
        _editor.value = SourceEditor(url, if (replace) "" else json.trim().removePrefix("[").removeSuffix("]").trim())
    }

    fun saveEditor(json: String) = perform {
        val current = _editor.value ?: return@perform
        if (current.creating) repository.create(json) else repository.replace(current.url, json)
        _editor.value = null
        _events.send(SourceEvent.Message("书源已保存"))
    }

    fun setEnabled(urls: Set<String>, enabled: Boolean) = perform { repository.setEnabled(urls, enabled) }
    fun delete(urls: Set<String>) = perform { repository.delete(urls) }
    fun setGroup(urls: Set<String>, group: String) = perform { repository.setGroup(urls, group) }
    fun changeGroups(urls: Set<String>, groups: String, remove: Boolean) =
        perform { repository.changeGroups(urls, groups, remove) }
    fun renameGroup(old: String, new: String) = perform {
        repository.renameGroup(old, new)
        if (listOptions.value.group == old) setListOptions(listOptions.value.copy(group = new.trim()))
    }
    fun setExploreEnabled(urls: Set<String>, enabled: Boolean) = perform { repository.setExploreEnabled(urls, enabled) }
    fun moveToEdge(urls: Set<String>, toTop: Boolean) = perform {
        repository.moveToEdge(urls, toTop)
        setListOptions(listOptions.value.copy(sort = SourceSort.MANUAL, reverse = false))
    }
    fun moveBy(url: String, delta: Int) = perform {
        repository.moveBy(url, delta)
        setListOptions(listOptions.value.copy(sort = SourceSort.MANUAL, reverse = false))
    }
    fun newSource() {
        if (_busy.value) return
        closeEditor()
        _operationError.value = null
        _editor.value = SourceEditor("", """{"bookSourceUrl":"","bookSourceName":"","enabled":true}""", true)
    }
    fun copySource(url: String) = perform {
        closeEditor()
        val array = kotlinx.serialization.json.Json.parseToJsonElement(repository.exportSelected(setOf(url)))
            as kotlinx.serialization.json.JsonArray
        val original = array.single() as kotlinx.serialization.json.JsonObject
        val node = kotlinx.serialization.json.JsonObject(
            original + mapOf(
                "bookSourceUrl" to kotlinx.serialization.json.JsonPrimitive(""),
                "bookSourceName" to kotlinx.serialization.json.JsonPrimitive(repository.getSource(url)!!.name + "（副本）"),
            ),
        )
        _editor.value = SourceEditor("", node.toString(), true)
    }
    fun export(urls: Set<String>) = perform {
        val json = repository.exportSelected(urls)
        if (json == "[]") error("没有可导出的书源")
        _exported.send(json)
    }

    fun saveSubscription(name: String, url: String, original: String?, onSaved: () -> Unit) = perform {
        subscriptionRepository.save(name, url, original)
        onSaved()
        _events.send(SourceEvent.Message("订阅已保存，可点击更新导入书源"))
    }
    fun deleteSubscription(url: String) = perform { subscriptionRepository.delete(url) }
    fun refreshSubscriptions(urls: List<String>) = perform {
        subscriptionQueue.clear()
        subscriptionQueue.addAll(urls)
        nextSubscriptionPreview()
    }

    // 页面错误边界：仓库、JSON 和网络错误统一展示；取消仍向上传播。
    @Suppress("TooGenericExceptionCaught")
    private fun perform(action: suspend () -> Unit) {
        if (_busy.value) return
        _busy.value = true
        _operationError.value = null
        operationJob = viewModelScope.launch {
            try {
                action()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                _operationError.value = error.message ?: "操作失败，请重试"
                _events.send(SourceEvent.Message(error.message ?: "操作失败，请重试"))
            } finally {
                _busy.value = false
            }
        }
    }

    private val sourceReload = MutableStateFlow(0)

    val reloadSources: () -> Unit = {
        sourceReload.value++
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val uiState: StateFlow<SourceUiState> = sourceReload.flatMapLatest {
        repository.observeAllIncludingDisabled()
            .map<List<BookSourceState>, SourceUiState> { list ->
                management.reconcileAvailable(list.map { it.source.url }.toSet())
                SourceUiState.Ready(list)
            }
            .catch { error -> emit(SourceUiState.Failed(error.message ?: "书源列表读取失败，请重试")) }
    }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(FIVE_SECONDS),
            initialValue = SourceUiState.Loading,
        )

    private val _events = Channel<SourceEvent>(Channel.BUFFERED)
    val events = _events.receiveAsFlow()

    /** 导入对话框显隐由 UI 持有，这里只记录最近一次导入的原始文本便于重试。 */
    private val _lastImportInput = MutableStateFlow("")
    val lastImportInput: StateFlow<String> = _lastImportInput.asStateFlow()

    fun import(json: String) {
        if (json.isBlank()) return
        _lastImportInput.value = json
        perform {
            previewSubscription = null
            _previewOrigin.value = null
            clearImportChecks()
            _preview.value = importManager.preview(json)
        }
    }

    /**
     * 关联导入：接受任意分享文本。
     *
     * 用户复制的可能是 `yuedu://` 一键导入链接、直链、整段 JSON，
     * 或带说明文字的混合内容 —— 统一交给用例去识别，UI 不做判断。
     */
    fun importSharedText(text: String) {
        if (text.isBlank()) {
            viewModelScope.launch { _events.send(SourceEvent.Message("剪贴板是空的")) }
            return
        }
        perform {
            val json = when (val parsed = ShareLinkParser.parse(text)) {
                is ShareLinkParser.Result.InlineJson -> parsed.json
                is ShareLinkParser.Result.RemoteUrl -> remote.fetch(parsed.url) ?: error("下载失败，请检查网络或链接后重试")
                ShareLinkParser.Result.Unrecognized -> error("没有识别到书源 JSON 或下载链接")
            }
            previewSubscription = null
            _previewOrigin.value = null
            clearImportChecks()
            _preview.value = importManager.preview(json)
        }
    }

    /** 供 UI 层上报自身错误（如读文件失败），复用同一条事件通道。 */
    fun reportError(message: String) {
        viewModelScope.launch { _events.send(SourceEvent.Message(message)) }
    }

    fun importCheckedAddresses(text: String) = perform {
        val added = withContext(Dispatchers.IO) {
            val addresses = text.removePrefix("\uFEFF").lineSequence().map(String::trim)
                .filter(String::isNotBlank).toSet()
            require(addresses.isNotEmpty() && addresses.none { it.startsWith('[') || it.startsWith('{') }) {
                "请选择已校验地址清单，每行一个书源地址"
            }
            sessions.addCheckedAddresses(addresses)
        }
        _events.send(SourceEvent.Message("新增 $added 个已校验地址，后续导入默认跳过"))
    }

    fun setEnabled(sourceUrl: String, enabled: Boolean) = setEnabled(setOf(sourceUrl), enabled)

    /** 待导出的 JSON；UI 收到后打开系统文件保存。 */
    private val _exported = Channel<String>(Channel.BUFFERED)
    val exported = _exported.receiveAsFlow()

    fun exportAll() = perform {
        val json = repository.exportAll()
        require(json.isNotBlank() && json != "[]") { "没有可导出的书源" }
        _exported.send(json)
    }

    fun exportValid(urls: Set<String>? = null) = perform {
        val checks = sessions.checkStates.value
        val rows = (uiState.value as? SourceUiState.Ready)?.sources.orEmpty()
        val approved = withContext(Dispatchers.IO) {
            rows.filter { !it.removed && (urls == null || it.source.url in urls) }.mapNotNull { row ->
                val check = checks[row.source.url]?.takeIf { it.verdict == SourceCleanupVerdict.USABLE }
                    ?: return@mapNotNull null
                repository.getSource(row.source.url)?.takeIf(check::isCurrent)?.url
            }.toSet()
        }
        require(approved.isNotEmpty()) { "没有通过清理校验的书源" }
        _exported.send(repository.exportSelected(approved))
    }

    fun setRemoved(urls: Set<String>, removed: Boolean) = perform {
        importManager.setRemoved(urls, removed)
        management.exit()
    }

    fun delete(sourceUrl: String) = delete(setOf(sourceUrl))

    private companion object {
        const val FIVE_SECONDS = 5_000L
        const val IMPORT_CHECK_WORKERS = 4
    }
}

data class SourceEditor(val url: String, val json: String, val creating: Boolean = false)

