package io.shenread.core.lan

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import io.shenread.core.contracts.repository.LanTransferKind
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class LanSendState(
    val visible: Boolean = false,
    val bookIds: List<String> = emptyList(),
    val sourceUrls: Set<String>? = null,
    val shelf: Boolean = false,
    val title: String = "发送到设备",
    val busy: Boolean = false,
    val attempted: Boolean = false,
    val message: String? = null,
)

/** Shelf and source menus share host pairing, foreground ownership and the durable transfer queue. */
class LanSendController(private val host: LanHost, private val scope: CoroutineScope, private val context: Context) {
    private val state = MutableStateFlow(LanSendState())
    val status = state.asStateFlow()
    val devices = host.status
    private var sending: Job? = null

    fun books(ids: List<String>) = open(
        LanSendState(
            visible = true,
            bookIds = ids.distinct(),
            title = "发送 ${ids.distinct().size} 本图书",
        ),
    )
    fun sources(urls: Set<String>) = open(
        LanSendState(
            visible = true,
            sourceUrls = urls.toSet(),
            title = "发送 ${urls.size} 个书源",
        ),
    )
    fun shelf() = open(LanSendState(visible = true, shelf = true, title = "发送书架备份"))
    fun dismiss() {
        state.update { it.copy(visible = false) }
    }
    fun stopSending() {
        sending?.cancel()
    }

    private fun open(request: LanSendState) {
        if (state.value.busy) state.update { it.copy(visible = true) } else state.value = request
        refresh()
    }

    // UI failures remain visible in this dialog and the host's task list.
    @Suppress("TooGenericExceptionCaught")
    fun refresh() {
        scope.launch {
            try {
                host.refresh()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                state.update { it.copy(message = error.message ?: "无法读取设备，请重试") }
            }
        }
    }

    @Suppress("TooGenericExceptionCaught")
    fun service(enabled: Boolean) {
        try {
            val intent = Intent(context, LanHostService::class.java)
            if (enabled) {
                ContextCompat.startForegroundService(context, intent)
            } else {
                context.startService(intent.setAction(LanHostService.STOP))
            }
        } catch (error: Exception) {
            state.update { it.copy(message = error.message ?: "服务切换失败，请在设置中重试") }
        }
    }

    @Suppress("TooGenericExceptionCaught")
    fun send(target: String, kind: LanTransferKind) {
        if (state.value.busy || state.value.attempted) return
        val request = state.value
        state.update { it.copy(busy = true, attempted = true, message = "正在连接设备") }
        sending = scope.launch {
            var completed = 0
            try {
                require(host.status.value.running) { "请先开启局域网服务" }
                if (request.shelf) {
                    host.sendShelf(target)
                    completed = 1
                } else if (request.sourceUrls != null) {
                    host.sendSources(target, request.sourceUrls)
                    completed = 1
                } else {
                    require(request.bookIds.size in 1..MAX_BOOKS) { "请选择 1–500 本图书" }
                    request.bookIds.forEachIndexed { index, id ->
                        state.update { it.copy(message = "正在发送 ${index + 1}/${request.bookIds.size} 本图书") }
                        host.sendBook(target, id, kind)
                        completed++
                    }
                }
                state.update { it.copy(message = "已发送并校验，请在对方设备预览并确认导入") }
            } catch (error: CancellationException) {
                state.update { it.copy(message = "发送已暂停，可在设置的局域网传输任务中继续") }
                throw error
            } catch (error: Exception) {
                val prefix = if (completed > 0 && request.sourceUrls == null) "已完成 $completed 本；" else ""
                state.update {
                    it.copy(
                        message = prefix + (error.message ?: "发送未完成") +
                            "。可在设置的局域网传输任务中查看或重试",
                    )
                }
            } finally {
                state.update { it.copy(busy = false) }
            }
        }
    }

    private companion object {
        const val MAX_BOOKS = 500
    }
}
