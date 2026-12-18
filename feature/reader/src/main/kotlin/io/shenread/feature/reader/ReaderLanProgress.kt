package io.shenread.feature.reader

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import io.shenread.core.contracts.repository.LanProgressLink
import io.shenread.core.contracts.repository.LanProgressSnapshot
import io.shenread.core.designsystem.component.OutlinedButton
import io.shenread.core.designsystem.component.ShenDialog
import io.shenread.core.designsystem.component.ShenLinearProgress
import io.shenread.core.designsystem.component.Switch
import io.shenread.core.designsystem.component.TextButton
import io.shenread.core.lan.LanHost
import io.shenread.core.lan.LanHostService
import io.shenread.core.model.book.BookId
import io.shenread.core.model.book.ProgressSyncBook
import io.shenread.core.model.book.ReadingLocator
import io.shenread.core.ui.component.ProgressSyncChoices
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

internal val LocalReaderLanProgress = staticCompositionLocalOf<(() -> Unit)?> { null }

@HiltViewModel
internal class ReaderLanProgressViewModel @Inject constructor(
    private val host: LanHost,
    @ApplicationContext private val context: Context,
) : ViewModel() {
    val status = host.status
    private val linkState = MutableStateFlow<List<LanProgressLink>>(emptyList())
    val links = linkState.asStateFlow()
    private val snapshotState = MutableStateFlow<LanProgressSnapshot?>(null)
    val snapshot = snapshotState.asStateFlow()
    private val messageState = MutableStateFlow<String?>(null)
    val message = messageState.asStateFlow()
    private val busyState = MutableStateFlow(false)
    val busy = busyState.asStateFlow()
    fun service(on: Boolean) {
        if (on) {
            ContextCompat.startForegroundService(context, Intent(context, LanHostService::class.java))
        } else {
            context.startService(Intent(context, LanHostService::class.java).setAction(LanHostService.STOP))
        }
    }
    fun refresh(id: BookId) = action {
        host.refresh()
        linkState.value = host.readingProgressLinks().filter { it.localBookId == id.value }
    }
    fun enable(link: LanProgressLink) = action {
        host.enableReadingProgress(link.deviceId, link.localBookId, true)
        linkState.value = host.readingProgressLinks().filter { it.localBookId == link.localBookId }
    }
    fun sync(link: LanProgressLink) = action {
        host.syncReadingProgressBook(link.deviceId, link.localBookId)
        linkState.value = host.readingProgressLinks().filter { it.localBookId == link.localBookId }
        messageState.value = host.status.value.message
    }
    fun candidates(link: LanProgressLink) = action {
        snapshotState.value = host.readingProgressCandidates(link.deviceId, link.localBookId)
    }
    fun clear() {
        snapshotState.value = null
    }
    fun choose(link: LanProgressLink, event: String, applied: (ReadingLocator) -> Unit) = action {
        val snapshot = requireNotNull(snapshotState.value)
        val locator = host.chooseReadingProgress(
            link.deviceId,
            link.localBookId,
            event,
            snapshot.heads.map { it.id }.toSet(),
            snapshot.current,
        )
        snapshotState.value = null
        applied(locator)
    }

    @Suppress("TooGenericExceptionCaught")
    private fun action(block: suspend () -> Unit) {
        if (busyState.value) return
        viewModelScope.launch {
            busyState.value = true
            try {
                messageState.value = null
                block()
            } catch (
                error: CancellationException,
            ) {
                throw error
            } catch (
                error: Exception,
            ) {
                messageState.value = error.message ?: "操作失败，请重试"
            } finally {
                busyState.value = false
            }
        }
    }
}

@Composable
@Suppress("LongMethod", "CyclomaticComplexMethod", "CognitiveComplexMethod")
internal fun ReaderLanProgress(
    id: BookId,
    flush: () -> Unit,
    beforeChoose: () -> Unit,
    applied: (ReadingLocator) -> Unit,
    content: @Composable () -> Unit,
) {
    val vm: ReaderLanProgressViewModel = hiltViewModel()
    var show by remember(id) { mutableStateOf(false) }
    var selectedLink by remember(id) { mutableStateOf<LanProgressLink?>(null) }
    val state by vm.status.collectAsStateWithLifecycle()
    val allLinks by vm.links.collectAsStateWithLifecycle()
    val links = allLinks.filter { it.localBookId == id.value }
    val snapshot by vm.snapshot.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    val message by vm.message.collectAsStateWithLifecycle()
    CompositionLocalProvider(
        LocalReaderLanProgress provides {
            flush()
            vm.refresh(id)
            show = true
        },
    ) { content() }
    if (show) {
        ShenDialog(
            onDismissRequest = {
                show = false
                vm.clear()
            },
            title = { Text("接续阅读") },
            text = {
                Column(
                    Modifier.heightIn(max = 440.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text("局域网服务", Modifier.weight(1f))
                        Switch(state.enabled, { vm.service(it) })
                    }
                    if (!state.running) {
                        Text(if (state.enabled) state.message else "开启服务后，可连接已关联的设备。")
                    } else if (links.isEmpty()) {
                        Text("本书尚未关联设备，请在设置的局域网页面关联同一本书。")
                    }
                    if (state.running) {
                        links.forEach { link ->
                            val remote = state.remotes.find { it.id == link.deviceId }
                            Column {
                                HorizontalDivider()
                                Text(
                                    remote?.name ?: link.deviceId.take(SHORT_DEVICE_ID),
                                    style = MaterialTheme.typography.titleSmall,
                                )
                                Text(
                                    if (remote?.connection ==
                                        "ONLINE"
                                    ) {
                                        link.message
                                    } else {
                                        "设备离线，请开启对方局域网服务"
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                )
                                if (!link.enabled) {
                                    TextButton(onClick = { vm.enable(link) }, enabled = !busy) { Text("开启本书接续") }
                                } else {
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        OutlinedButton(
                                            onClick = {
                                                flush()
                                                vm.sync(link)
                                            },
                                            enabled =
                                                !busy && remote?.connection == "ONLINE",
                                        ) { Text("同步") }
                                        OutlinedButton(onClick = {
                                            selectedLink = link
                                            vm.candidates(link)
                                        }, enabled = !busy) { Text("接续") }
                                    }
                                }
                            }
                        }
                    }
                    if (busy) ShenLinearProgress(Modifier.fillMaxWidth())
                    message?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    show = false
                    vm.clear()
                }) { Text("关闭") }
            },
            dismissButton = { TextButton(onClick = { vm.refresh(id) }, enabled = !busy) { Text("刷新") } },
        )
    }
    val current = snapshot
    val link = selectedLink
    if (show && current != null && link != null) {
        ProgressSyncChoices(
            ProgressSyncBook(
                id,
                current.book.title,
                false,
                current.heads,
                current.heads.isNotEmpty(),
                current.history,
                current.current,
            ),
            busy,
            onChoose = { event ->
                beforeChoose()
                vm.choose(link, event.id) { locator ->
                    applied(locator)
                    show = false
                }
            },
            onDismiss = vm::clear,
        )
    }
}

private const val SHORT_DEVICE_ID = 8
