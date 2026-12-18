package io.shenread.feature.settings

import android.text.format.DateUtils
import android.text.format.Formatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.shenread.core.contracts.repository.LanTransferDecision
import io.shenread.core.contracts.repository.LanTransferKind
import io.shenread.core.designsystem.component.Button
import io.shenread.core.designsystem.component.FilledTonalButton
import io.shenread.core.designsystem.component.ShenDialog
import io.shenread.core.designsystem.component.TextButton
import io.shenread.core.lan.LanHostState
import io.shenread.core.lan.LanLocalTransfer
import io.shenread.core.lan.LanTransferDirection
import io.shenread.core.lan.LanTransferState

@Composable
internal fun LanSendBookDialog(id: String, name: String, vm: LanSettingsViewModel, close: () -> Unit) {
    val books by vm.books.collectAsStateWithLifecycle()
    LaunchedEffect(vm) { vm.loadBooks() }
    ShenDialog(onDismissRequest = close, title = { Text("发送图书到 $name") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            Text("发送完整图书备份；网络书只包含已有缓存，不自动下载缺失章节。", style = MaterialTheme.typography.bodySmall)
            if (books.isEmpty()) Text("暂无可发送图书")
            books.forEach { book ->
                TextButton(onClick = {
                    vm.sendBook(id, book.id)
                    close()
                }) { Text(book.name) }
            }
        }
    }, confirmButton = { TextButton(onClick = close) { Text("关闭") } })
}

@Composable
internal fun LanTransferTasks(state: LanHostState, vm: LanSettingsViewModel) {
    if (state.tasks.isEmpty()) Text("暂无传输任务", style = MaterialTheme.typography.bodySmall)
    state.tasks.forEachIndexed { index, row ->
        key(row.ownerId, row.task.id) {
            if (index > 0) HorizontalDivider()
            LanTransferTaskRow(row, state.running, vm)
        }
    }
}

@Composable
private fun LanTransferTaskRow(row: LanLocalTransfer, running: Boolean, vm: LanSettingsViewModel) {
    val task = row.task
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        LanTransferLayout(row) { LanTransferActions(row, running, vm) }
        if (task.state == LanTransferState.PREVIEW) LanImportPreview(row, vm)
        if (task.state == LanTransferState.COMPLETED) LanCompletedReceipt(row)
    }
}

@Composable
internal fun LanTransferLayout(row: LanLocalTransfer, actions: @Composable () -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        if (maxWidth >= 440.dp) {
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.Top) {
                LanTransferSummary(row, Modifier.weight(1f))
                Column(
                    horizontalAlignment = Alignment.End,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) { actions() }
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                LanTransferSummary(row, Modifier.fillMaxWidth())
                FlowRow(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) { actions() }
            }
        }
    }
}

@Composable
internal fun LanTransferSummary(row: LanLocalTransfer, modifier: Modifier = Modifier) {
    val task = row.task
    val context = LocalContext.current
    val incoming = task.direction == LanTransferDirection.IMPORT
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(task.title.ifBlank { task.fileName }, style = MaterialTheme.typography.titleSmall)
        Text(
            "${if (incoming) "接收自" else "发送至"} ${row.deviceName}",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            transferLabel(task.state),
            style = MaterialTheme.typography.labelMedium,
            color = if (task.state in setOf(LanTransferState.FAILED, LanTransferState.NEEDS_REVIEW)) {
                MaterialTheme.colorScheme.error
            } else {
                MaterialTheme.colorScheme.primary
            },
        )
        val total = Formatter.formatShortFileSize(context, task.bytes)
        val size = if (task.state == LanTransferState.RECEIVING) {
            "${Formatter.formatShortFileSize(context, task.receivedBytes)} / $total · "
        } else if (task.bytes > 0) {
            "$total · "
        } else {
            ""
        }
        Text(
            size + DateUtils.formatDateTime(
                context,
                task.createdAt,
                DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME,
            ),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        task.error?.let {
            Text(
                it,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
    }
}

@Composable
@Suppress("CognitiveComplexMethod")
private fun LanTransferActions(row: LanLocalTransfer, running: Boolean, vm: LanSettingsViewModel) {
    val task = row.task
    val incoming = task.direction == LanTransferDirection.IMPORT
    if (incoming && task.state == LanTransferState.WAITING_APPROVAL) {
        FilledTonalButton(onClick = { vm.preview(row.ownerId, task.id) }) { Text("允许接收文件") }
        FilledTonalButton(onClick = { vm.cancel(row.ownerId, task.id) }) { Text("拒绝接收") }
    }
    if (incoming && task.state in setOf(LanTransferState.VERIFIED, LanTransferState.NEEDS_REVIEW)) {
        if (task.state == LanTransferState.VERIFIED &&
            task.kind in setOf(LanTransferKind.BOOK, LanTransferKind.ORIGINAL)
        ) {
            FilledTonalButton(onClick = { vm.importBook(row.ownerId, task.id) }) { Text("导入图书") }
        } else {
            FilledTonalButton(onClick = { vm.preview(row.ownerId, task.id) }) { Text("预览导入") }
        }
    }
    if (!incoming &&
        task.state in setOf(LanTransferState.READY, LanTransferState.PAUSED, LanTransferState.PREPARING)
    ) {
        FilledTonalButton(onClick = { vm.retry(row.ownerId, task.id) }, enabled = running) { Text("继续发送") }
    }
    if (task.state !in
        setOf(LanTransferState.COMPLETED, LanTransferState.CANCELLED, LanTransferState.DELIVERED) &&
        task.state != LanTransferState.WAITING_APPROVAL
    ) {
        FilledTonalButton(onClick = { vm.cancel(row.ownerId, task.id) }) { Text("取消任务") }
    }
    if (task.state in
        setOf(LanTransferState.COMPLETED, LanTransferState.CANCELLED, LanTransferState.DELIVERED)
    ) {
        FilledTonalButton(onClick = {
            vm.deleteTransfer(row.ownerId, task.id)
        }) { Text("删除记录", color = MaterialTheme.colorScheme.error) }
    }
}

@Composable
private fun LanCompletedReceipt(row: LanLocalTransfer) {
    row.task.receipt?.let { receipt ->
        val summary = receipt.message ?: if (receipt.bookId != null) {
            "导入回执：已保存到本机书库"
        } else {
            "导入回执：新增 ${receipt.added} 项，更新 ${receipt.updated} 项"
        }
        Text(summary, style = MaterialTheme.typography.bodySmall)
        if (receipt.safetyId != null) Text("已保留恢复前的安全副本", style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun LanImportPreview(row: LanLocalTransfer, vm: LanSettingsViewModel) {
    val task = row.task
    var decision by remember(task.id) { mutableStateOf<LanTransferDecision?>(null) }
    task.preview?.let { preview ->
        Text(
            if (task.kind == LanTransferKind.SHELF) {
                "书架备份 · ${preview.count} 本"
            } else {
                "${preview.title} · ${if (preview.existing) "本机已有" else "本机缺少"}"
            },
            style = MaterialTheme.typography.bodySmall,
        )
        if (preview.count > 0 && task.kind != LanTransferKind.SHELF) {
            Text(
                "${preview.count} 项；新增 ${preview.added}，变化 ${preview.changed}",
                style = MaterialTheme.typography.bodySmall,
            )
        }
        FlowRow(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            preview.decisions.forEach { action ->
                FilledTonalButton(onClick = {
                    if (action == LanTransferDecision.ADD_NEW && !preview.existing) {
                        vm.restore(row.ownerId, task.id, preview.id, action)
                    } else {
                        decision = action
                    }
                }) { Text(decisionLabel(action)) }
            }
        }
        decision?.let { selected ->
            ShenDialog(
                onDismissRequest = { decision = null },
                title = { Text("确认导入") },
                text = {
                    Text(
                        if (selected == LanTransferDecision.RESTORE_SHELF) {
                            "恢复书架将合并整理信息并导入缺少的本地书，已有本地书和阅读进度保留。若中途中断，已恢复的图书会保留。"
                        } else {
                            "${preview.title}\n${decisionLabel(selected)}。应用将沿用恢复预览、安全副本和合并规则。"
                        },
                    )
                },
                confirmButton = {
                    Button(onClick = {
                        vm.restore(row.ownerId, task.id, preview.id, selected)
                        decision = null
                    }) { Text("确认") }
                },
                dismissButton = { TextButton(onClick = { decision = null }) { Text("取消") } },
            )
        }
    }
}

private fun transferLabel(value: LanTransferState): String = when (value) {
    LanTransferState.WAITING_APPROVAL -> "等待允许接收"
    LanTransferState.PREPARING -> "正在准备"
    LanTransferState.PAUSED -> "已暂停"
    LanTransferState.READY -> "等待发送"
    LanTransferState.RECEIVING -> "正在接收"
    LanTransferState.VERIFIED -> "已校验，等待预览"
    LanTransferState.PREVIEW -> "等待确认导入"
    LanTransferState.COMMITTING -> "正在导入"
    LanTransferState.COMPLETED -> "已导入"
    LanTransferState.CANCELLED -> "已取消"
    LanTransferState.FAILED -> "未完成，可查看原因"
    LanTransferState.NEEDS_REVIEW -> "需重新预览"
    LanTransferState.DELIVERED -> "已送达，等待对方确认导入"
}
private fun decisionLabel(value: LanTransferDecision): String = when (value) {
    LanTransferDecision.ADD_NEW -> "添加图书"
    LanTransferDecision.MERGE_NOTES -> "合并书签批注，保留本机进度"
    LanTransferDecision.REPLACE_READING_DATA -> "采用备份阅读数据"
    LanTransferDecision.KEEP_SOURCES -> "仅添加缺少的书源"
    LanTransferDecision.UPDATE_SOURCES -> "覆盖同地址书源"
    LanTransferDecision.RESTORE_SHELF -> "恢复书架"
}
