package io.shenread.feature.source

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.shenread.core.data.repository.SourceSubscription
import io.shenread.core.designsystem.component.Button
import io.shenread.core.designsystem.component.FilledTextField
import io.shenread.core.designsystem.component.ShenDialog
import io.shenread.core.designsystem.component.Switch
import io.shenread.core.designsystem.component.TextButton
import java.text.DateFormat
import java.util.Date

@Composable
internal fun SourceSubscriptionsDialog(vm: SourceViewModel, onDismiss: () -> Unit) {
    val entries by vm.subscriptions.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    val error by vm.operationError.collectAsStateWithLifecycle()
    var editing by remember { mutableStateOf<SourceSubscription?>(null) }
    var adding by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<SourceSubscription?>(null) }
    ShenDialog(onDismissRequest = onDismiss, title = { Text("书源订阅") }, text = {
        SourceSubscriptionContents(entries, vm, busy, { adding = true }, { editing = it }, { deleting = it }, onDismiss)
    }, confirmButton = { TextButton(onClick = onDismiss) { Text("关闭") } })
    if (adding || editing != null) {
        SubscriptionEditor(editing, busy, error, onDismiss = {
            adding = false
            editing = null
        }, onSave = { name, url ->
            vm.saveSubscription(name, url, editing?.url) {
                adding = false
                editing = null
            }
        })
    }
    deleting?.let { entry ->
        ShenDialog(
            onDismissRequest = { deleting = null },
            title = { Text("删除订阅") },
            text = { Text("删除「${entry.name}」的订阅地址？已导入的书源会保留。") },
            confirmButton = {
                TextButton(onClick = {
                    vm.deleteSubscription(entry.url)
                    deleting = null
                }) { Text("删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("取消") } },
        )
    }
}

@Composable
private fun SourceSubscriptionContents(
    entries: List<SourceSubscription>,
    vm: SourceViewModel,
    busy: Boolean,
    onAdd: () -> Unit,
    onEdit: (SourceSubscription) -> Unit,
    onDelete: (SourceSubscription) -> Unit,
    onDismiss: () -> Unit,
) {
    val automaticVm: SourceSubscriptionsViewModel = androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel()
    val automatic by automaticVm.settings.collectAsStateWithLifecycle()
    val automaticBusy by automaticVm.busy.collectAsStateWithLifecycle()
    val automaticError by automaticVm.error.collectAsStateWithLifecycle()
    val error by vm.operationError.collectAsStateWithLifecycle()
    Column(Modifier.heightIn(max = 520.dp).verticalScroll(rememberScrollState())) {
        Text("自动更新未被本地修改的规则并新增书源；本地修改、首次冲突或多订阅分歧会保留为待确认更新。")
        Text("名称、分组、启停与排序保留，远端移除的书源不会删除。")
        SourceSubscriptionAutoControls(automatic, busy || automaticBusy, automaticVm::save)
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        automaticError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        Row {
            TextButton(enabled = !busy, onClick = onAdd) { Text("添加订阅") }
            TextButton(enabled = !busy && entries.isNotEmpty(), onClick = {
                vm.refreshSubscriptions(entries.map { it.url })
                onDismiss()
            }) { Text(if (busy) "更新中…" else "更新全部") }
        }
        if (entries.isEmpty()) Text("暂无订阅。普通链接导入不会自动创建订阅。")
        LazyColumn(modifier = Modifier.heightIn(max = 360.dp)) {
            items(entries, key = { it.url }) { entry ->
                SourceSubscriptionEntry(entry, busy || automaticBusy, automaticVm)
                val pending = if (entry.pendingJson == null) {
                    emptyList()
                } else {
                    listOf(
                        "查看冲突更新" to {
                            vm.viewSubscriptionUpdate(entry.url)
                            onDismiss()
                        },
                    )
                }
                SourceActionMenu(
                    "管理",
                    pending + listOf(
                        "立即更新" to {
                            vm.refreshSubscriptions(listOf(entry.url))
                            onDismiss()
                        },
                        "编辑订阅" to { onEdit(entry) },
                        "删除订阅" to { onDelete(entry) },
                    ),
                    !busy,
                )
                HorizontalDivider()
            }
        }
    }
}

@Composable
private fun SourceSubscriptionEntry(entry: SourceSubscription, busy: Boolean, vm: SourceSubscriptionsViewModel) {
    Text(entry.name, style = MaterialTheme.typography.titleSmall)
    Text(entry.url, style = MaterialTheme.typography.labelSmall)
    Text(entry.result, style = MaterialTheme.typography.bodySmall)
    Row {
        Text("参与自动更新", Modifier.weight(1f))
        Switch(entry.autoEnabled, { vm.setEnabled(entry.url, it) }, enabled = !busy)
    }
    listOf("上次尝试" to entry.updatedAt, "最近成功" to entry.lastSuccessAt).forEach { (label, time) ->
        if (time > 0) {
            Text(
                "$label：${DateFormat.getDateTimeInstance().format(Date(time))}",
                style = MaterialTheme.typography.labelSmall,
            )
        }
    }
}

@Composable
private fun SubscriptionEditor(
    entry: SourceSubscription?,
    busy: Boolean,
    error: String?,
    onDismiss: () -> Unit,
    onSave: (String, String) -> Unit,
) {
    var name by remember(entry) { mutableStateOf(entry?.name.orEmpty()) }
    var url by remember(entry) { mutableStateOf(entry?.url.orEmpty()) }
    ShenDialog(onDismissRequest = onDismiss, title = { Text("编辑书源订阅") }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            FilledTextField(name, { name = it }, hint = "名称", modifier = Modifier.fillMaxWidth())
            FilledTextField(url, {
                url = it
            }, hint = "HTTP(S) JSON 地址", modifier = Modifier.fillMaxWidth())
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        }
    }, confirmButton = {
        Button(enabled = !busy && name.isNotBlank() && url.isNotBlank(), onClick = {
            onSave(name, url)
        }) { Text("保存") }
    }, dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } })
}
