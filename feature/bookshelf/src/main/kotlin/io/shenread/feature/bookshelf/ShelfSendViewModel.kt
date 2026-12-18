package io.shenread.feature.bookshelf

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import io.shenread.core.contracts.repository.LanTransferKind
import io.shenread.core.designsystem.component.DropdownMenu
import io.shenread.core.designsystem.component.ShenDropdownMenuItem
import io.shenread.core.designsystem.component.TextButton
import io.shenread.core.lan.LanHost
import io.shenread.core.lan.LanSendController
import io.shenread.core.lan.availableTransferTargets
import io.shenread.core.lan.transferTargetLabels
import io.shenread.core.model.book.BookId
import io.shenread.core.ui.component.SendToDeviceActions
import io.shenread.core.ui.component.SendToDeviceDialog
import io.shenread.core.ui.component.SendToDeviceDialogState
import javax.inject.Inject

@HiltViewModel
internal class ShelfSendViewModel @Inject constructor(host: LanHost, @ApplicationContext context: Context) :
    ViewModel() {
    val sender = LanSendController(host, viewModelScope, context)
    fun open(ids: List<BookId>) {
        sender.books(ids.map { it.value })
    }
}

@Composable
internal fun ShelfSendDialog(viewModel: ShelfSendViewModel) {
    val sender = viewModel.sender
    val state by sender.status.collectAsStateWithLifecycle()
    val devices by sender.devices.collectAsStateWithLifecycle()
    if (!state.visible) return
    var kind by rememberSaveable(state.bookIds) { mutableStateOf(LanTransferKind.BOOK) }
    SendToDeviceDialog(
        SendToDeviceDialogState(
            state.title,
            devices.enabled,
            devices.running,
            devices.message,
            devices.transferTargetLabels(),
            devices.availableTransferTargets(),
            state.busy,
            state.attempted,
            state.message,
        ),
        SendToDeviceActions(
            sender::service,
            sender::refresh,
            { sender.send(it, kind) },
            sender::stopSending,
            sender::dismiss,
        ),
    ) {
        if (state.shelf) {
            Text("包含书架整理信息和本地书备份，网络书仅包含书架信息；传输上限 2 GiB。")
        } else {
            ShelfSendKind(kind, !state.busy && !state.attempted) { kind = it }
        }
    }
}

@Composable
private fun ShelfSendKind(kind: LanTransferKind, enabled: Boolean, onSelect: (LanTransferKind) -> Unit) {
    val labels = listOf(
        LanTransferKind.BOOK to "完整图书备份",
        LanTransferKind.READING_DATA to "仅阅读数据",
        LanTransferKind.ORIGINAL to "图书原件",
    )
    var expanded by remember { mutableStateOf(false) }
    Box {
        TextButton(onClick = { expanded = true }, enabled = enabled) { Text(labels.first { it.first == kind }.second) }
        DropdownMenu(expanded, { expanded = false }) {
            labels.forEach { (value, label) ->
                ShenDropdownMenuItem(text = { Text(label) }, onClick = {
                    expanded = false
                    onSelect(value)
                })
            }
        }
    }
    Text(
        when (kind) {
            LanTransferKind.BOOK -> "包含当前已有正文和阅读数据；未下载的网络章节不会额外下载。"
            LanTransferKind.READING_DATA -> "发送进度、书签、笔记和外观；对方须已有兼容的同一本图书。"
            else -> "仅发送原文件；本地 TXT 请使用完整图书备份。"
        },
    )
}
