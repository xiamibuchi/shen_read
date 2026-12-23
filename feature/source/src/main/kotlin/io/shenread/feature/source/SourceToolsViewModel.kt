package io.shenread.feature.source

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.google.gson.JsonObject
import dagger.hilt.android.lifecycle.HiltViewModel
import io.shenread.core.common.di.IoDispatcher
import io.shenread.core.data.repository.SourceDiagnosticsRepository
import io.shenread.core.data.repository.SourceSessionRepository
import io.shenread.core.data.source.SourceCheckOptions
import io.shenread.core.data.source.SourceCheckResult
import io.shenread.core.data.source.SourceCleanupVerdict
import io.shenread.core.data.source.SourceDebugResult
import io.shenread.core.data.source.SourceStage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

enum class SourceTool { CHECK, DEBUG, COOKIES, VARIABLES }
private const val MAX_TIMEOUT_SECONDS = 120L
data class SourceToolTarget(val tool: SourceTool, val urls: Set<String>)
data class DebugRequest(
    val stage: SourceStage,
    val input: String,
    val rule: String,
    val payload: String,
    val timeout: Long,
)

@HiltViewModel
class SourceToolsViewModel @Inject constructor(
    private val diagnostics: SourceDiagnosticsRepository,
    private val sessions: SourceSessionRepository,
    @IoDispatcher private val dispatcher: CoroutineDispatcher,
    private val sourceDns: io.shenread.core.data.repository.SourceDnsRepository,
) : ViewModel() {
    private val _target = MutableStateFlow<SourceToolTarget?>(null)
    val target = _target.asStateFlow()
    val draft = MutableStateFlow("")
    private val _error = MutableStateFlow<String?>(null)
    val error = _error.asStateFlow()
    private val _running = MutableStateFlow(false)
    val running = _running.asStateFlow()
    private val _progress = MutableStateFlow("")
    val progress = _progress.asStateFlow()
    private val _checks = MutableStateFlow<List<SourceCheckResult>>(emptyList())
    val checks = _checks.asStateFlow()
    private val _debug = MutableStateFlow<SourceDebugResult?>(null)
    val debug = _debug.asStateFlow()
    private val _history = MutableStateFlow("")
    val history = _history.asStateFlow()
    val checkStates = sessions.checkStates
    private val _failedSelection = Channel<Set<String>>(Channel.BUFFERED)
    val failedSelection = _failedSelection.receiveAsFlow()
    val dnsPolicies = sourceDns.policies
    val dnsManagerOpen = MutableStateFlow(false)
    val dnsCandidates = MutableStateFlow<List<io.shenread.core.data.repository.SourceDnsCandidate>>(emptyList())
    fun showDnsManager() {
        dnsManagerOpen.value = true
    }
    fun approveDns(domains: Set<String>) = run {
        withContext(dispatcher) { sourceDns.approve(dnsCandidates.value.filter { it.answer.domain in domains }) }
        dnsCandidates.value = emptyList()
    }
    fun dismissDnsCandidates() {
        dnsCandidates.value = emptyList()
    }
    fun enableDns(domain: String, enabled: Boolean) =
        run { withContext(dispatcher) { sourceDns.setEnabled(domain, enabled) } }
    fun removeDns(domain: String) = run { withContext(dispatcher) { sourceDns.remove(domain) } }
    fun refreshDns(domain: String, provider: String) = run {
        val answer = withContext(dispatcher) { sourceDns.resolve(domain, provider, fresh = true) }
        _progress.value = "$domain · ${answer.provider} · ${answer.addresses.joinToString()}（仅解析；站点可用性请重新检查书源）"
    }
    private var job: Job? = null
    private var generation = 0L

    fun open(tool: SourceTool, urls: Set<String>) {
        close()
        if (urls.isEmpty()) return
        _target.value = SourceToolTarget(tool, urls)
        _checks.value = emptyList()
        _debug.value = null
        _history.value = ""
        draft.value = ""
        run {
            val url = urls.first()
            draft.value = withContext(dispatcher) {
                when (tool) {
                    SourceTool.COOKIES -> sessions.cookies(url)

                    SourceTool.VARIABLES -> JsonObject().apply {
                        sessions.variables(url).forEach { (key, value) -> addProperty(key, value) }
                    }.toString()

                    else -> ""
                }
            }
            _history.value =
                withContext(dispatcher) {
                    urls.map { sessions.checkHistory(it) }.filter { it.isNotBlank() }.joinToString("\n\n")
                }
        }
    }

    fun close() {
        generation++
        job?.cancel()
        _target.value = null
        dnsCandidates.value = emptyList()
        _error.value = null
        _running.value = false
        _progress.value = ""
    }

    fun stop() {
        job?.cancel()
        _progress.value = "已停止，已完成的结果已保留"
    }

    fun selectFailed() {
        if (_running.value) return
        val failed = failedUrls(includePending = false)
        if (failed.isEmpty()) return
        close()
        viewModelScope.launch { _failedSelection.send(failed) }
    }

    private fun failedUrls(includePending: Boolean = true): Set<String> = _checks.value
        .filter { check ->
            when (check.verdict) {
                SourceCleanupVerdict.USABLE -> false
                SourceCleanupVerdict.UNUSABLE -> true
                SourceCleanupVerdict.REVIEW -> includePending
                null -> check.results.any { stage -> stage.status == "失败" }
            }
        }
        .map { it.url }.toSet()

    fun saveSession() = run {
        val target = _target.value ?: return@run
        withContext(dispatcher) {
            when (target.tool) {
                SourceTool.COOKIES -> sessions.saveCookies(target.urls.first(), draft.value)
                SourceTool.VARIABLES -> sessions.saveVariables(target.urls.first(), draft.value)
                else -> error("当前不是会话编辑")
            }
        }
        _target.value = null
    }

    fun check(options: SourceCheckOptions, onlyFailed: Boolean = false) = run {
        val target = _target.value ?: return@run
        val urls = if (onlyFailed) failedUrls().intersect(target.urls) else target.urls
        require(urls.isNotEmpty()) { "没有需要重新检查的失败书源" }
        require(options.stages.isNotEmpty()) { "请至少选择一个检查阶段" }
        require(options.timeoutSeconds in 1..MAX_TIMEOUT_SECONDS) { "超时应为 1–120 秒" }
        require(SourceStage.SEARCH !in options.stages || options.useSourceKeyword || options.keyword.isNotBlank()) {
            "搜索关键词不能为空"
        }
        if (!onlyFailed) _checks.value = emptyList()
        dnsCandidates.value = emptyList()
        var savedFailures = 0
        for (url in urls) {
            val result = runCatching { diagnostics.check(url, options) { _progress.value = it } }.getOrElse {
                if (it is CancellationException) throw it
                io.shenread.core.data.source.SourceCheckResult(
                    url,
                    url,
                    listOf(
                        io.shenread.core.data.source.SourceStageResult(
                            options.stages.minBy { stage -> stage.ordinal },
                            "失败",
                            it.message.orEmpty(),
                            0,
                        ),
                    ),
                )
            }
            _checks.value = _checks.value.filterNot { it.url == result.url } + result
            dnsCandidates.value =
                (dnsCandidates.value + result.dnsCandidates).groupBy { it.answer.domain }.values.map { group ->
                    group.first().copy(
                        sourceName = group.map { it.sourceName }.distinct().joinToString("、"),
                        stage = group.map { it.stage }.distinct().joinToString("、"),
                    )
                }
            val summary = formatCheck(result)
            val saved = runCatching {
                withContext(dispatcher) {
                    sessions.saveCheckResult(result)
                    sessions.saveCheck(url, summary)
                }
            }
            saved.exceptionOrNull()?.let { error ->
                if (error is CancellationException) throw error
                savedFailures++
                _error.value = "$savedFailures 个书源的检查历史保存失败，本次结果已保留：${error.message.orEmpty()}"
            }
        }
        _progress.value = "检查完成"
    }

    fun debug(request: DebugRequest) = run {
        val url = _target.value?.urls?.first() ?: return@run
        _debug.value = null
        _progress.value = "正在调试…"
        _debug.value =
            diagnostics.debug(url, request.stage, request.input, request.rule, request.payload, request.timeout)
        _progress.value = "调试完成"
    }

    // 页面错误边界，取消单独处理；网络、JSON、Cookie 和脚本异常均展示给用户。
    @Suppress("TooGenericExceptionCaught")
    private fun run(action: suspend () -> Unit) {
        if (_running.value) return
        _running.value = true
        _error.value = null
        val currentGeneration = ++generation
        job = viewModelScope.launch {
            try {
                action()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                if (currentGeneration == generation) _error.value = error.message ?: "操作失败，请重试"
            } finally {
                if (currentGeneration == generation) _running.value = false
            }
        }
    }
}

internal fun formatCheck(result: SourceCheckResult): String =
    "${result.name} · ${java.text.DateFormat.getDateTimeInstance().format(java.util.Date(result.checkedAt))}\n" +
        result.verdict?.let { "校验结论 · ${it.label}\n" }.orEmpty() +
        result.results.joinToString("\n") { "${it.stage.label} · ${it.status} · ${it.elapsedMs}ms\n${it.detail}" }

