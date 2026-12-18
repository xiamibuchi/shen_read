package io.shenread.feature.bookshelf

import android.net.Uri
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.shenread.core.designsystem.component.ActionMenuSheet
import io.shenread.core.designsystem.component.Button
import io.shenread.core.designsystem.component.Checkbox
import io.shenread.core.designsystem.component.DropdownMenu
import io.shenread.core.designsystem.component.ShenCircularProgress
import io.shenread.core.designsystem.component.ShenDialog
import io.shenread.core.designsystem.component.ShenDropdownMenuItem
import io.shenread.core.designsystem.component.ShenLinearProgress
import io.shenread.core.designsystem.component.TextButton
import io.shenread.core.designsystem.component.TriStateCheckbox
import io.shenread.core.domain.localbook.LocalImportBatch
import io.shenread.core.domain.localbook.LocalImportItem
import io.shenread.core.domain.localbook.LocalImportOutcome
import io.shenread.core.model.book.BookGroup
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

internal class LocalImportActions(
    val files: (List<Uri>) -> Unit,
    val folder: (Uri) -> Unit,
    val choose: (files: () -> Unit, folder: () -> Unit) -> Unit,
)

@Composable
// Android document providers surface vendor-specific runtime failures through this UI boundary.
@Suppress("TooGenericExceptionCaught")
internal fun rememberLocalImport(viewModel: BookshelfViewModel): LocalImportActions {
    val resolver = LocalContext.current.contentResolver
    val scope = rememberCoroutineScope()
    val batch by viewModel.localImportBatch.collectAsStateWithLifecycle()
    val groups by viewModel.groups.collectAsStateWithLifecycle()
    val single by viewModel.importState.collectAsStateWithLifecycle()
    var scanning by remember { mutableStateOf<Job?>(null) }
    var preview by remember { mutableStateOf<LocalImportScan?>(null) }
    var choices by remember { mutableStateOf<Pair<() -> Unit, () -> Unit>?>(null) }
    fun scan(read: suspend () -> LocalImportScan) {
        scanning?.cancel()
        scanning = scope.launch {
            try {
                preview = read()
            } catch (error: CancellationException) {
                throw error
            } catch (error: RuntimeException) {
                preview = LocalImportScan(emptyList(), listOf(error.localizedMessage ?: "无法读取所选文件"))
            } finally {
                if (isActive) scanning = null
            }
        }
    }
    choices?.let { (files, folder) ->
        ActionMenuSheet(onDismiss = { choices = null }) {
            ShenDropdownMenuItem(text = { Text("选择文件") }, onClick = {
                choices = null
                files()
            })
            ShenDropdownMenuItem(text = { Text("选择文件夹") }, onClick = {
                choices = null
                folder()
            })
        }
    }
    if (scanning != null) {
        val cancel = {
            scanning?.cancel()
            scanning = null
        }
        ShenDialog(
            onDismissRequest = cancel,
            title = { Text("正在检查文件") },
            text = { ShenCircularProgress() },
            confirmButton = { TextButton(onClick = cancel) { Text("取消扫描") } },
        )
    }
    preview?.let { result ->
        LocalImportPreviewDialog(result, groups.filterNot { it.isPrivate }, { preview = null }) { items, group ->
            preview = null
            viewModel.importBatch(items, group)
        }
    }
    batch?.takeUnless { it.reviewing }?.let { LocalImportResultsDialog(it, viewModel) }
    return LocalImportActions(
        files = { uris ->
            when (uris.size) {
                0 -> Unit
                1 -> viewModel.importLocal(listOf(uris.single().toString()))
                else -> scan { scanImportFiles(resolver, uris) }
            }
        },
        folder = { uri -> scan { scanImportTree(resolver, uri) } },
        choose = { files, folder ->
            if (batch == null && !single.busy && single.preview == null) choices = files to folder
        },
    )
}

@Composable
private fun LocalImportPreviewDialog(
    scan: LocalImportScan,
    groups: List<BookGroup>,
    dismiss: () -> Unit,
    confirm: (List<LocalImportItem>, Long) -> Unit,
) {
    val eligible = remember(scan) { scan.entries.filter { it.supported }.map { it.item.uri }.toSet() }
    var selected by remember(scan) { mutableStateOf(eligible) }
    var expanded by remember(scan) { mutableStateOf(setOf("")) }
    var group by remember { mutableLongStateOf(0L) }
    val folders = remember(scan) { importFolders(scan.entries) }
    ShenDialog(
        onDismissRequest = dismiss,
        title = { Text("导入预览") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("已选 ${selected.size} / ${eligible.size} 个候选文件")
                ImportGroupPicker(groups, group) { group = it }
                ImportPreviewList(
                    scan,
                    folders,
                    expanded,
                    selected,
                    onExpand = { path -> expanded = if (path in expanded) expanded - path else expanded + path },
                    onSelection = { selected = it },
                    onFileChecked = { uri, checked -> selected = if (checked) selected + uri else selected - uri },
                )
            }
        },
        confirmButton = {
            Button(onClick = {
                confirm(
                    scan.entries.map { it.item }.filter { it.uri in selected },
                    group.takeIf { target -> groups.any { it.id == target } } ?: 0L,
                )
            }, enabled = selected.isNotEmpty()) { Text("导入 ${selected.size} 项") }
        },
        dismissButton = { TextButton(onClick = dismiss) { Text("取消") } },
    )
}

@Composable
private fun ImportPreviewList(
    scan: LocalImportScan,
    folders: Map<String, List<LocalImportCandidate>>,
    expanded: Set<String>,
    selected: Set<String>,
    onExpand: (String) -> Unit,
    onSelection: (Set<String>) -> Unit,
    onFileChecked: (String, Boolean) -> Unit,
) {
    LazyColumn(Modifier.heightIn(max = 300.dp)) {
        items(scan.warnings) { Text(it, color = MaterialTheme.colorScheme.error) }
        folders.forEach { (path, entries) ->
            val parent = path.substringBeforeLast('/', "")
            if (path.isNotEmpty() && parent !in expanded) return@forEach
            if (path.isNotEmpty()) {
                item {
                    ImportFolderRow(path, scan, selected, path in expanded, onSelection) { onExpand(path) }
                }
            }
            if (path in expanded) {
                items(entries) { entry ->
                    val uri = entry.item.uri
                    ImportFileRow(path, entry, uri in selected) { checked ->
                        onFileChecked(uri, checked)
                    }
                }
            }
        }
    }
}

@Composable
private fun ImportGroupPicker(groups: List<BookGroup>, group: Long, onGroup: (Long) -> Unit) {
    var showGroups by remember { mutableStateOf(false) }
    Box {
        TextButton(onClick = { showGroups = true }) {
            Text("导入到：${groups.firstOrNull { it.id == group }?.name ?: "书架首页"}")
        }
        DropdownMenu(expanded = showGroups, onDismissRequest = { showGroups = false }) {
            ShenDropdownMenuItem(text = { Text("书架首页") }, onClick = {
                onGroup(0L)
                showGroups = false
            })
            groups.filter { it.id > 0 }.forEach { choice ->
                ShenDropdownMenuItem(text = { Text(choice.name) }, onClick = {
                    onGroup(choice.id)
                    showGroups = false
                })
            }
        }
    }
}

@Composable
private fun ImportFolderRow(
    path: String,
    scan: LocalImportScan,
    selected: Set<String>,
    expanded: Boolean,
    onSelection: (Set<String>) -> Unit,
    onExpand: () -> Unit,
) {
    val children = remember(path, scan) {
        scan.entries.filter { it.supported && (it.folder == path || it.folder.startsWith("$path/")) }
            .map { it.item.uri }.toSet()
    }
    val checked = children.isNotEmpty() && selected.containsAll(children)
    val state = when {
        checked -> ToggleableState.On
        children.any { it in selected } -> ToggleableState.Indeterminate
        else -> ToggleableState.Off
    }
    Row(Modifier.padding(start = folderIndent(path))) {
        TriStateCheckbox(
            state = state,
            onClick = { onSelection(if (checked) selected - children else selected + children) },
            enabled = children.isNotEmpty(),
        )
        TextButton(onClick = onExpand) {
            val marker = if (expanded) "▾" else "▸"
            Text("$marker ${path.substringAfterLast('/')}（${children.size}）")
        }
    }
}

@Composable
private fun ImportFileRow(path: String, entry: LocalImportCandidate, checked: Boolean, onChecked: (Boolean) -> Unit) {
    Row(Modifier.padding(start = if (path.isEmpty()) 0.dp else folderIndent(path) + 12.dp)) {
        Checkbox(checked = checked, onCheckedChange = onChecked, enabled = entry.supported)
        Text(
            entry.item.name + if (entry.supported) "" else "（未列入候选）",
            Modifier.padding(top = 12.dp),
        )
    }
}

private const val MAX_IMPORT_FOLDER_INDENT_LEVEL = 5
private const val IMPORT_FOLDER_INDENT_STEP_DP = 10

private fun folderIndent(path: String) =
    (path.count { it == '/' }.coerceAtMost(MAX_IMPORT_FOLDER_INDENT_LEVEL) * IMPORT_FOLDER_INDENT_STEP_DP).dp

private fun importFolders(entries: List<LocalImportCandidate>): Map<String, List<LocalImportCandidate>> {
    val folders = sortedMapOf<String, MutableList<LocalImportCandidate>>()
    entries.forEach { entry ->
        var parent = entry.folder
        folders.getOrPut(parent) { mutableListOf() }.add(entry)
        while (parent.isNotEmpty()) {
            parent = parent.substringBeforeLast('/', "")
            folders.getOrPut(parent) { mutableListOf() }
        }
    }
    return folders
}

@Composable
private fun LocalImportResultsDialog(batch: LocalImportBatch, viewModel: BookshelfViewModel) {
    val counts = batch.rows.groupingBy { it.outcome }.eachCount()
    ShenDialog(
        onDismissRequest = { if (!batch.running) viewModel.dismissImportBatch() },
        title = { Text(if (batch.running) "正在批量导入" else "批量导入结果") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("${batch.finishedCount} / ${batch.rows.size} 项已处理")
                if (batch.running) {
                    ShenLinearProgress(progress = { batch.finishedCount.toFloat() / batch.rows.size })
                    if (batch.stopRequested) Text("当前项处理完后停止")
                }
                Text(counts.entries.joinToString(" · ") { (outcome, count) -> "${outcome.label()} $count" })
                LazyColumn(Modifier.heightIn(max = 280.dp)) {
                    itemsIndexed(batch.rows) { index, row ->
                        Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                            Text(row.item.name, style = MaterialTheme.typography.bodyMedium)
                            Text(
                                listOfNotNull(row.outcome.label(), row.message).joinToString(" · "),
                                style = MaterialTheme.typography.bodySmall,
                            )
                            if (!batch.running && row.outcome == LocalImportOutcome.NEEDS_REVIEW) {
                                TextButton(onClick = { viewModel.reviewImportItem(index) }) { Text("处理此项") }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            when {
                batch.running -> TextButton(onClick = viewModel::stopImportBatch, enabled = !batch.stopRequested) {
                    Text("取消剩余项")
                }

                counts.containsKey(LocalImportOutcome.FAILED) -> Button(onClick = viewModel::retryImportBatch) {
                    Text("重试失败项")
                }
            }
        },
        dismissButton = {
            if (!batch.running) TextButton(onClick = viewModel::dismissImportBatch) { Text("关闭") }
        },
    )
}

private fun LocalImportOutcome.label() = when (this) {
    LocalImportOutcome.QUEUED -> "等待"
    LocalImportOutcome.RUNNING -> "处理中"
    LocalImportOutcome.IMPORTED -> "已导入"
    LocalImportOutcome.EXISTING -> "已存在"
    LocalImportOutcome.NEEDS_REVIEW -> "待确认"
    LocalImportOutcome.SKIPPED -> "已跳过"
    LocalImportOutcome.FAILED -> "失败"
    LocalImportOutcome.CANCELLED -> "已取消"
}
