package io.shenread.core.data.repository

import io.shenread.core.contracts.repository.LanOperationTask
import io.shenread.core.contracts.repository.LanSourceCheck
import io.shenread.core.contracts.repository.LanSourceDebug
import io.shenread.core.data.source.SourceCheckOptions
import io.shenread.core.data.source.SourceCheckResult
import io.shenread.core.data.source.SourceStage
import io.shenread.core.data.source.SourceStageResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import java.util.UUID

/** Each peer owns its results. Registration, capacity reservations and lifecycle cancellation share one lock. */
internal class LanSourceTasks(
    private val diagnostics: SourceDiagnosticsRepository,
    private val sessions: SourceSessionRepository,
    io: CoroutineDispatcher,
) {
    private data class Entry(
        val owner: String,
        val createdAt: Long,
        var task: LanOperationTask,
        var job: Job? = null,
        var released: Boolean = false,
    )
    private val scope = CoroutineScope(SupervisorJob() + io)
    private val monitor = Any()
    private val entries = linkedMapOf<String, Entry>()
    private var active = true
    private val pausedPeers = mutableSetOf<String>()

    fun check(peer: String, request: LanSourceCheck): LanOperationTask {
        require(request.urls.size in 1..MAX_SOURCES) { "每次检查 1–500 个书源" }
        require(request.urls.all { it.isNotBlank() && it.length <= MAX_URL }) { "书源地址为空或过长" }
        require(request.timeoutSeconds in 1..MAX_TIMEOUT) { "超时应为 1–120 秒" }
        require(request.keyword.length <= MAX_INPUT && request.bookUrl.length <= MAX_INPUT) { "检查参数过长" }
        val stages = request.stages.map { SourceStage.valueOf(it) }.toSet()
        require(stages.isNotEmpty() && SourceStage.RULE !in stages) { "请至少选择一个有效检查阶段" }
        require(SourceStage.SEARCH !in stages || request.keyword.isNotBlank()) { "搜索关键词不能为空" }
        return launch(peer) { entry ->
            val results = mutableListOf<Map<String, Any?>>()
            var historyFailures = 0
            execute(entry, { mapOf("checks" to results.toList()) }) {
                request.urls.forEachIndexed { index, url ->
                    currentCoroutineContext().ensureActive()
                    update(entry) { it.copy(progress = "${index + 1}/${request.urls.size} · 正在检查") }
                    val checked = checkOne(entry, url, request, stages)
                    results += checked.wire()
                    update(entry) { it.copy(result = mapOf("checks" to results.toList())) }
                    currentCoroutineContext().ensureActive()
                    saveHistory(checked)?.let { error ->
                        historyFailures++
                        results[results.lastIndex] = results.last() + ("historyError" to error)
                    }
                    currentCoroutineContext().ensureActive()
                    update(entry) {
                        it.copy(
                            result = mapOf("checks" to results.toList()),
                            error =
                                if (historyFailures > 0) "$historyFailures 个书源的检查历史保存失败；本页结果已保留" else null,
                        )
                    }
                }
            }
        }
    }

    fun debug(peer: String, request: LanSourceDebug): LanOperationTask {
        require(request.timeout in 1..MAX_TIMEOUT) { "超时应为 1–120 秒" }
        require(
            request.input.length <= MAX_INPUT && request.rule.length <= MAX_INPUT &&
                request.payload.length <= MAX_PAYLOAD,
        ) {
            "调试输入过长"
        }
        val stage = SourceStage.valueOf(request.stage)
        return launch(peer) { entry ->
            var result: Map<String, Any?>? = null
            execute(entry, { result }) {
                val value = diagnostics.debug(
                    request.url,
                    stage,
                    request.input,
                    request.rule,
                    request.payload,
                    request.timeout,
                )
                result = mapOf("output" to value.output, "logs" to value.logs, "response" to value.response)
            }
        }
    }

    fun get(peer: String, id: String): LanOperationTask = synchronized(monitor) { owned(peer, id).task }

    fun cancel(peer: String, id: String): LanOperationTask = synchronized(monitor) {
        val entry = owned(peer, id)
        cancelEntry(entry)
        entry.task
    }

    fun cancelAll(peer: String?) = synchronized(monitor) {
        if (peer == null) active = false else pausedPeers.add(peer)
        entries.values.filter { peer == null || it.owner == peer }.forEach(::cancelEntry)
    }

    fun activate(peer: String?) = synchronized(monitor) {
        if (peer == null) active = true else pausedPeers.remove(peer)
        Unit
    }

    private fun launch(peer: String, action: suspend (Entry) -> Unit): LanOperationTask {
        val entry = synchronized(monitor) {
            check(active && peer !in pausedPeers) { "局域网服务已停止或设备管理权限已撤销" }
            require(peer.isNotBlank() && peer.length <= MAX_PEER_ID) { "设备标识无效" }
            entries.entries.removeAll { (_, entry) ->
                entry.released &&
                    entry.createdAt < System.currentTimeMillis() - RETENTION_MS
            }
            require(entries.size < MAX_TASKS) { "任务数量已达上限，请稍后重试" }
            require(entries.values.count { !it.released && it.owner == peer } < MAX_PEER_TASKS) {
                "此设备已有检查任务，请等待完成或先停止"
            }
            require(entries.values.count { !it.released } < MAX_RUNNING) { "手机正在检查书源，请等待完成或先停止" }
            val entry = Entry(peer, System.currentTimeMillis(), LanOperationTask(UUID.randomUUID().toString()))
            entries[entry.task.id] = entry
            val job = scope.launch(start = CoroutineStart.LAZY) { action(entry) }
            entry.job = job
            job.invokeOnCompletion { synchronized(monitor) { entry.released = true } }
            entry
        }
        requireNotNull(entry.job).start()
        return synchronized(monitor) { entry.task }
    }

    // A deleted or malformed source is one failed row, never an aborted multi-source batch.
    @Suppress("TooGenericExceptionCaught")
    private suspend fun checkOne(
        entry: Entry,
        url: String,
        request: LanSourceCheck,
        stages: Set<SourceStage>,
    ): SourceCheckResult = try {
        diagnostics.check(
            url,
            SourceCheckOptions(request.keyword, request.bookUrl, request.timeoutSeconds, stages),
        ) { progress ->
            update(entry) { it.copy(progress = progress) }
        }
    } catch (error: CancellationException) {
        throw error
    } catch (error: Exception) {
        SourceCheckResult(
            url,
            url,
            stages.sortedBy { it.ordinal }.map {
                SourceStageResult(it, "失败", "检查未完成：${error.message.orEmpty().take(MAX_ERROR)}", 0)
            },
        )
    }

    // Saving optional local history cannot discard a completed site's result or interrupt the following sites.
    @Suppress("TooGenericExceptionCaught")
    private fun saveHistory(result: SourceCheckResult): String? = try {
        sessions.saveCheckResult(result)
        sessions.saveCheck(
            result.url,
            "${result.name}\n${java.time.Instant.ofEpochMilli(result.checkedAt)}\n" +
                result.results.joinToString("\n") {
                    "${it.stage.label} · ${it.status} · ${it.elapsedMs}ms\n${it.detail}"
                },
        )
        null
    } catch (error: CancellationException) {
        throw error
    } catch (error: Exception) {
        "历史保存失败：${error.message.orEmpty().take(MAX_ERROR)}"
    }

    private fun cancelEntry(entry: Entry) {
        if (entry.task.state == "running") {
            entry.task = entry.task.copy(state = "cancelled", progress = "已取消，已完成的结果已保留")
        }
        entry.job?.cancel()
    }

    // Task failures retain the partial result snapshot and propagate cancellation into network/rule execution.
    @Suppress("TooGenericExceptionCaught")
    private suspend fun execute(entry: Entry, result: () -> Map<String, Any?>?, action: suspend () -> Unit) {
        try {
            currentCoroutineContext().ensureActive()
            action()
            update(entry) { it.copy(state = "completed", progress = "完成", result = result()) }
        } catch (error: CancellationException) {
            synchronized(monitor) {
                entry.task = entry.task.copy(state = "cancelled", result = result(), progress = "已取消")
            }
            throw error
        } catch (error: Exception) {
            update(entry) { it.copy(state = "failed", result = result(), error = error.message ?: "检查失败，请重试") }
        }
    }

    private fun owned(peer: String, id: String): Entry = entries[id]?.takeIf { it.owner == peer } ?: error("任务不存在或已失效")
    private fun update(entry: Entry, block: (LanOperationTask) -> LanOperationTask) = synchronized(monitor) {
        if (entry.task.state == "running") entry.task = block(entry.task)
    }
    private fun SourceCheckResult.wire(): Map<String, Any?> = mapOf(
        "url" to url,
        "name" to name,
        "checkedAt" to checkedAt,
        "results" to results.map {
            mapOf(
                "stage" to it.stage.name,
                "status" to it.status,
                "detail" to it.detail,
                "elapsedMs" to it.elapsedMs,
                "failureKind" to it.failureKind,
            )
        },
    )

    private companion object {
        const val MAX_TASKS = 100
        const val MAX_PEER_TASKS = 2
        const val MAX_RUNNING = 2
        const val MAX_SOURCES = 500
        const val MAX_TIMEOUT = 120L
        const val MAX_INPUT = 32_000
        const val MAX_URL = 4096
        const val MAX_PEER_ID = 200
        const val MAX_ERROR = 512
        const val MAX_PAYLOAD = 512_000
        const val RETENTION_MS = 2 * 60 * 60 * 1000L
    }
}
