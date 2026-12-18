package io.shenread.feature.source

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
import io.shenread.core.data.repository.SourceImportItem
import io.shenread.core.data.repository.SourceImportOptions
import io.shenread.core.designsystem.component.Button
import io.shenread.core.designsystem.component.Checkbox
import io.shenread.core.designsystem.component.ShenDialog
import io.shenread.core.designsystem.component.TextButton

@Composable
internal fun SourceImportPreview(vm: SourceViewModel) {
    val preview by vm.preview.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    val error by vm.operationError.collectAsStateWithLifecycle()
    val origin by vm.previewOrigin.collectAsStateWithLifecycle()
    preview?.let { items ->
        var selected by remember(items) {
            mutableStateOf(items.filter { it.error == null && it.status != "相同" }.map { it.index }.toSet())
        }
        var options by remember(items) { mutableStateOf(SourceImportOptions()) }
        var onlyConflict by remember(items) { mutableStateOf(false) }
        ShenDialog(onDismissRequest = vm::cancelPreview, title = { Text("导入冲突预览") }, text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                origin?.let { address ->
                    Text("订阅：$address", style = MaterialTheme.typography.labelSmall)
                    TextButton(enabled = !busy, onClick = vm::skipPreview) { Text("跳过此订阅") }
                }
                Text(items.groupingBy { it.status }.eachCount().entries.joinToString(" · ") { "${it.key} ${it.value}" })
                Row {
                    TextButton(enabled = !busy, onClick = {
                        selected =
                            items.filter { it.error == null }.map { it.index }.toSet()
                    }) { Text("全选有效") }
                    TextButton(enabled = !busy, onClick = { selected = emptySet() }) { Text("清空") }
                }
                PreviewOption("仅看更新冲突", onlyConflict) { onlyConflict = it }
                PreviewOption("保留本地名称", options.keepName) { options = options.copy(keepName = it) }
                PreviewOption("保留本地分组", options.keepGroup) { options = options.copy(keepGroup = it) }
                PreviewOption("保留本地启停", options.keepEnabled) { options = options.copy(keepEnabled = it) }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                LazyColumn(modifier = Modifier.fillMaxWidth().heightIn(max = 260.dp)) {
                    items(items.filter { !onlyConflict || it.status == "更新" }, key = { it.index }) { item ->
                        ImportPreviewRow(item, item.index in selected, !busy) { checked ->
                            selected = if (checked) selected + item.index else selected - item.index
                        }
                    }
                }
            }
        }, confirmButton = {
            Button(enabled = !busy && selected.isNotEmpty(), onClick = {
                vm.confirmImport(selected, options)
            }) { Text("确认导入 ${selected.size} 个") }
        }, dismissButton = { TextButton(enabled = !busy, onClick = vm::cancelPreview) { Text("取消") } })
    }
}

@Composable
internal fun PreviewOption(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row {
        Checkbox(checked, onCheckedChange = onChange)
        Text(label, modifier = Modifier.align(androidx.compose.ui.Alignment.CenterVertically))
    }
}

@Composable
private fun ImportPreviewRow(item: SourceImportItem, selected: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Row {
        Checkbox(selected, onCheckedChange = onChange, enabled = enabled && item.error == null)
        Column(modifier = Modifier.weight(1f)) {
            Text("${item.status} · ${item.name.ifBlank { "无名称" }}")
            Text(item.url, style = MaterialTheme.typography.labelSmall)
            item.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            if (item.differences.isNotEmpty()) {
                TextButton(onClick = { expanded = !expanded }) { Text(if (expanded) "收起差异" else "查看字段差异") }
                if (expanded) item.differences.forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
            }
        }
    }
    HorizontalDivider()
}
