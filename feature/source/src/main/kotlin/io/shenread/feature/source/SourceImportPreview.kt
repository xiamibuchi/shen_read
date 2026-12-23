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
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.shenread.core.data.repository.SourceImportItem
import io.shenread.core.data.repository.SourceImportOptions
import io.shenread.core.data.source.SourceCheckResult
import io.shenread.core.data.source.SourceCleanupVerdict
import io.shenread.core.designsystem.component.Button
import io.shenread.core.designsystem.component.Checkbox
import io.shenread.core.designsystem.component.ShenDialog
import io.shenread.core.designsystem.component.TextButton

@Composable
internal fun SourceImportPreview(vm: SourceViewModel) {
    val items = vm.preview.collectAsStateWithLifecycle().value ?: return
    val busy by vm.busy.collectAsStateWithLifecycle()
    val error by vm.operationError.collectAsStateWithLifecycle()
    val origin by vm.previewOrigin.collectAsStateWithLifecycle()
    val checks by vm.importChecks.collectAsStateWithLifecycle()
    val total by vm.importCheckTotal.collectAsStateWithLifecycle()
    key(items) {
        var selected by remember(items) {
            mutableStateOf(items.filter { it.canSelectFresh() }.map { it.index }.toSet())
        }
        var options by remember(items) { mutableStateOf(SourceImportOptions()) }
        var onlyConflict by remember(items) { mutableStateOf(false) }
        var includeChecked by remember(items) { mutableStateOf(false) }
        var validOnly by remember(items) { mutableStateOf(false) }
        var keepFailed by remember(items) { mutableStateOf(false) }
        val allowed = items.filter { item ->
            item.index in selected && item.canSelect(includeChecked, options.restoreRemoved)
        }.mapTo(linkedSetOf()) { it.index }
        val importing = if (validOnly) {
            allowed.filterTo(linkedSetOf()) {
                checks[it]?.verdict == SourceCleanupVerdict.USABLE
            }
        } else {
            allowed
        }
        val failedNew = items.count {
            it.original == null && checks[it.index]?.verdict == SourceCleanupVerdict.UNUSABLE
        }
        ShenDialog(onDismissRequest = vm::cancelPreview, title = { Text("导入冲突预览") }, text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                origin?.let { address ->
                    Text("订阅：$address", style = MaterialTheme.typography.labelSmall)
                    TextButton(enabled = !busy, onClick = vm::skipPreview) { Text("跳过此订阅") }
                }
                val statuses = items.groupingBy { it.status }.eachCount()
                Text(statuses.entries.joinToString(" · ") { "${it.key} ${it.value}" })
                Row {
                    TextButton(enabled = !busy, onClick = {
                        selected = items.filter { it.canSelect(includeChecked, options.restoreRemoved) }
                            .mapTo(linkedSetOf()) { it.index }
                    }) { Text("全选可导入") }
                    TextButton(enabled = !busy, onClick = { selected = emptySet() }) { Text("清空") }
                }
                ImportSelectionOverrides(
                    items,
                    busy,
                    includeChecked,
                    options.restoreRemoved,
                    { includeChecked = it },
                    { options = options.copy(restoreRemoved = it) },
                )
                ImportCheckControls(
                    busy, total, checks, allowed, validOnly, keepFailed, failedNew > 0,
                    onCheck = {
                        validOnly = true
                        vm.checkImport(allowed)
                    },
                    onStop = vm::stopImportCheck,
                    onValidOnly = { validOnly = it },
                    onKeepFailed = { keepFailed = it },
                )
                PreviewOption("仅看更新冲突", onlyConflict) { onlyConflict = it }
                PreviewOption("保留本地名称", options.keepName) { options = options.copy(keepName = it) }
                PreviewOption("保留本地分组", options.keepGroup) { options = options.copy(keepGroup = it) }
                PreviewOption("保留本地启停", options.keepEnabled) { options = options.copy(keepEnabled = it) }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                val visible = if (onlyConflict) items.filter { it.status == "更新" } else items
                ImportPreviewList(
                    visible,
                    checks,
                    allowed,
                    busy,
                    includeChecked,
                    options.restoreRemoved,
                    onSelect = { index, checked ->
                        selected = if (checked) selected + index else selected - index
                    },
                )
            }
        }, confirmButton = {
            val archiveFailed = keepFailed && validOnly && failedNew > 0
            Button(enabled = !busy && (importing.isNotEmpty() || archiveFailed), onClick = {
                vm.confirmImport(importing, options, archiveFailed)
            }) { Text(if (importing.isEmpty()) "保留失效项" else "确认导入 ${importing.size} 个") }
        }, dismissButton = { TextButton(enabled = !busy, onClick = vm::cancelPreview) { Text("取消") } })
    }
}

@Composable
private fun ImportSelectionOverrides(
    items: List<SourceImportItem>,
    busy: Boolean,
    includeChecked: Boolean,
    restoreRemoved: Boolean,
    onIncludeChecked: (Boolean) -> Unit,
    onRestoreRemoved: (Boolean) -> Unit,
) {
    if (items.any { it.alreadyChecked }) {
        PreviewOption("允许导入已校验书源", includeChecked) { if (!busy) onIncludeChecked(it) }
    }
    if (items.any { it.removed }) {
        PreviewOption("允许恢复已移除书源", restoreRemoved) { if (!busy) onRestoreRemoved(it) }
    }
}

@Composable
private fun ImportCheckControls(
    busy: Boolean,
    total: Int,
    checks: Map<Int, SourceCheckResult>,
    selected: Set<Int>,
    validOnly: Boolean,
    keepFailed: Boolean,
    hasFailed: Boolean,
    onCheck: () -> Unit,
    onStop: () -> Unit,
    onValidOnly: (Boolean) -> Unit,
    onKeepFailed: (Boolean) -> Unit,
) {
    if (busy && total > checks.size) {
        TextButton(onClick = onStop) { Text("停止校验（${checks.size}/$total）") }
    } else {
        TextButton(enabled = !busy && selected.any { it !in checks }, onClick = onCheck) { Text("校验选中书源") }
    }
    if (total == 0) return
    val counts = checks.values.groupingBy { it.verdict }.eachCount()
    Text(counts.entries.joinToString(" · ") { "${it.key?.label} ${it.value}" })
    PreviewOption("仅导入本次校验有效的书源", validOnly) { if (!busy) onValidOnly(it) }
    if (hasFailed) {
        PreviewOption("保留失效书源到「已移除」", keepFailed) { if (!busy) onKeepFailed(it) }
    }
}

@Composable
private fun ImportPreviewList(
    rows: List<SourceImportItem>,
    checks: Map<Int, SourceCheckResult>,
    selected: Set<Int>,
    busy: Boolean,
    includeChecked: Boolean,
    restoreRemoved: Boolean,
    onSelect: (Int, Boolean) -> Unit,
) {
    LazyColumn(modifier = Modifier.fillMaxWidth().heightIn(max = 260.dp)) {
        items(rows, key = { it.index }) { item ->
            val selectable = !busy && item.canSelect(includeChecked, restoreRemoved)
            ImportPreviewRow(item, checks[item.index], item.index in selected, selectable) { checked ->
                onSelect(item.index, checked)
            }
        }
    }
}

private val SourceImportItem.alreadyChecked: Boolean
    get() = listedAsChecked || priorVerdict == SourceCleanupVerdict.USABLE ||
        priorVerdict == SourceCleanupVerdict.UNUSABLE

private fun SourceImportItem.canSelectFresh(): Boolean = status != "相同" && canSelect(false, false)

private fun SourceImportItem.canSelect(includeChecked: Boolean, restoreRemoved: Boolean): Boolean =
    error == null && (includeChecked || !alreadyChecked) && (restoreRemoved || !removed)

@Composable
internal fun PreviewOption(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row {
        Checkbox(checked, onCheckedChange = onChange)
        Text(label, modifier = Modifier.align(androidx.compose.ui.Alignment.CenterVertically))
    }
}

@Composable
private fun ImportPreviewRow(
    item: SourceImportItem,
    check: SourceCheckResult?,
    selected: Boolean,
    enabled: Boolean,
    onChange: (Boolean) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Row {
        Checkbox(selected, onCheckedChange = onChange, enabled = enabled && item.error == null)
        Column(modifier = Modifier.weight(1f)) {
            Text("${item.status} · ${item.name.ifBlank { "无名称" }}")
            Text(item.url, style = MaterialTheme.typography.labelSmall)
            item.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            ImportRowCheck(item, check)
            if (item.differences.isNotEmpty()) {
                TextButton(onClick = { expanded = !expanded }) { Text(if (expanded) "收起差异" else "查看字段差异") }
                if (expanded) item.differences.forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
            }
        }
    }
    HorizontalDivider()
}

@Composable
private fun ImportRowCheck(item: SourceImportItem, check: SourceCheckResult?) {
    if (check == null) {
        if (item.alreadyChecked) {
            val label = if (item.listedAsChecked) "已在校验地址清单" else "同版规则已校验 · ${item.priorVerdict?.label}"
            Text(label, style = MaterialTheme.typography.labelSmall)
        }
        return
    }
    var expanded by remember { mutableStateOf(false) }
    TextButton(onClick = { expanded = !expanded }) {
        Text(if (expanded) "收起校验结果" else "校验${check.verdict?.label} · 查看各阶段")
    }
    if (expanded) {
        check.results.forEach { result ->
            Text(
                "${result.stage.label} · ${result.status}\n${result.detail}",
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

