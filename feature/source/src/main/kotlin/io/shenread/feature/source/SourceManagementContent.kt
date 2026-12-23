package io.shenread.feature.source

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.shenread.core.contracts.repository.BookSourceState
import io.shenread.core.data.source.isCurrent
import io.shenread.core.designsystem.component.Button
import io.shenread.core.designsystem.component.Checkbox
import io.shenread.core.designsystem.component.DropdownMenu
import io.shenread.core.designsystem.component.FilledTextField
import io.shenread.core.designsystem.component.FilterGroup
import io.shenread.core.designsystem.component.FilterMenu
import io.shenread.core.designsystem.component.ShenDialog
import io.shenread.core.designsystem.component.ShenDropdownMenuItem
import io.shenread.core.designsystem.component.ShenSearchField
import io.shenread.core.designsystem.component.Switch
import io.shenread.core.designsystem.component.TextButton
import io.shenread.core.ui.component.ShenLazyColumn

@Composable
internal fun SourceManagementContent(sources: List<BookSourceState>, vm: SourceViewModel, onLogin: (String) -> Unit) {
    val tools: SourceToolsViewModel = androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel()
    val sender: SourceSendViewModel = androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel()
    val qr: SourceQrViewModel = androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel()
    val management = vm.management
    val query by management.query.collectAsStateWithLifecycle()
    val options by vm.listOptions.collectAsStateWithLifecycle()
    val checks by tools.checkStates.collectAsStateWithLifecycle()
    val selection by management.selecting.collectAsStateWithLifecycle()
    val selected by management.selected.collectAsStateWithLifecycle()
    val dialogs = remember { SourceManagementDialogs() }
    var subscriptions by rememberSaveable { mutableStateOf(false) }
    val busy by vm.busy.collectAsStateWithLifecycle()
    val currentChecks = remember(sources, checks) { currentSourceChecks(sources, checks) }
    val visible = filterSourceList(sources, query, options, currentChecks)
    LaunchedEffect(tools) {
        tools.failedSelection.collect { urls ->
            management.enter(urls)
        }
    }
    BackHandler(selection, management::exit)
    Column {
        SourceManagementHeader(
            SourceControls(query, options.filter, options.reverse, selection, visible.size, sources.size),
            management::setQuery,
            {
                if ((it == "已移除") != (options.filter == "已移除")) management.exit()
                vm.setListOptions(options.copy(filter = it))
            },
            { vm.setListOptions(options.copy(reverse = !options.reverse)) },
            management::toggleMode,
            { subscriptions = true },
        )
        if (selection) {
            SourceSelectionBar(
                visible.map { it.source.url }.toSet(),
                selected.toSet(),
                busy,
                onSelect = management::setSelected,
                actions = sourceSelectionActions(selected.toSet(), vm, dialogs, tools, sender, options.filter) +
                    ("分享二维码" to { qr.prepare(selected.toSet()) }),
            )
        }
        SourceAdvancedControls(sources, options, vm::setListOptions, { dialogs.renameGroup = it })
        io.shenread.core.designsystem.component.StableLinearProgress(busy)
        if (visible.isEmpty()) Text("没有匹配的书源，可从右上角更多菜单导入", modifier = Modifier.padding(16.dp))
        SourceManagementList(
            visible,
            selection,
            selected,
            busy,
            { url, longClick ->
                if (longClick) {
                    management.enter(selected.toSet() + url)
                } else {
                    management.toggle(url)
                }
            },
            { url, enabled -> vm.setEnabled(setOf(url), enabled) },
            {
                sourceActions(it, vm, onLogin, {
                    dialogs.editGroups(it)
                }, { dialogs.delete = it }, tools, sender::open) +
                    ("分享二维码" to { qr.prepare(setOf(it.source.url)) })
            },
            checks,
        )
    }
    SourceManagementDialogsHost(dialogs, vm)
    SourceEditorHost(vm)
    if (subscriptions) SourceSubscriptionsDialog(vm) { subscriptions = false }
    SourceToolsHost(tools)
    SourceSendDialog(sender)
}

private fun currentSourceChecks(
    sources: List<BookSourceState>,
    checks: Map<String, io.shenread.core.data.source.SourceCheckSummary>,
): Map<String, Boolean> = sources.mapNotNull { item ->
    checks[item.source.url]?.takeIf { it.isCurrent(item.source) && !it.inconclusive }
        ?.let { item.source.url to it.passed }
}.toMap()

private fun sourceSelectionActions(
    selected: Set<String>,
    vm: SourceViewModel,
    dialogs: SourceManagementDialogs,
    tools: SourceToolsViewModel,
    sender: SourceSendViewModel,
    filter: String,
): List<Pair<String, () -> Unit>> = if (filter == "已移除") {
    listOf(
        "恢复选中" to { vm.setRemoved(selected, false) },
        "检查选中书源" to { tools.open(SourceTool.CHECK, selected) },
        "导出选中" to { vm.export(selected) },
        "永久删除选中" to { dialogs.delete = selected },
    )
} else {
    listOf(
        "启用" to { vm.setEnabled(selected, true) },
        "停用" to { vm.setEnabled(selected, false) },
        "设置分组" to { dialogs.editGroups(selected) },
        "追加分组" to { dialogs.editGroups(selected, "追加") },
        "移除分组" to { dialogs.editGroups(selected, "移除") },
        "启用发现" to { vm.setExploreEnabled(selected, true) },
        "停用发现" to { vm.setExploreEnabled(selected, false) },
        "置顶" to { vm.moveToEdge(selected, true) },
        "置底" to { vm.moveToEdge(selected, false) },
        "导出选中" to { vm.export(selected) },
        "导出选中的有效书源" to { vm.exportValid(selected) },
        "移到已移除" to { vm.setRemoved(selected, true) },
        "发送到设备" to { sender.open(selected) },
        "删除选中" to { dialogs.delete = selected },
        "检查选中书源" to { tools.open(SourceTool.CHECK, selected) },
    )
}

@Composable
private fun SourceEditorHost(vm: SourceViewModel) {
    val editor by vm.editor.collectAsStateWithLifecycle()
    editor?.let { SourceRuleEditor(it, vm) }
}

@Composable
private fun SourceManagementList(
    visible: List<BookSourceState>,
    selection: Boolean,
    selected: List<String>,
    busy: Boolean,
    onSelection: (String, Boolean) -> Unit,
    onToggle: (String, Boolean) -> Unit,
    actions: (BookSourceState) -> List<Pair<String, () -> Unit>>,
    checks: Map<String, io.shenread.core.data.source.SourceCheckSummary>,
) {
    ShenLazyColumn {
        items(visible, key = { it.source.url }) { item ->
            val url = item.source.url
            SourceManagementRow(
                item,
                selection,
                url in selected,
                busy,
                { onSelection(url, it) },
                { onToggle(url, it) },
                actions(item),
                checks[url],
            )
            HorizontalDivider()
        }
    }
}

private data class SourceControls(
    val query: String,
    val filter: String,
    val reverse: Boolean,
    val selection: Boolean,
    val visible: Int,
    val total: Int,
)

private val sourceStatusOptions =
    listOf("全部", "已启用", "已停用", "需登录", "发现已启用", "发现已停用", "检查失败", "检查通过", "未检查", "已移除")

@Composable
private fun SourceManagementHeader(
    state: SourceControls,
    onQuery: (String) -> Unit,
    onFilter: (String) -> Unit,
    onReverse: () -> Unit,
    onSelection: () -> Unit,
    onSubscriptions: () -> Unit,
) {
    val keyboard = LocalSoftwareKeyboardController.current
    FlowRow(Modifier.padding(horizontal = 4.dp)) {
        TextButton(onClick = onSubscriptions) { Text("订阅管理") }
        TextButton(onClick = onSelection) { Text(if (state.selection) "完成" else "批量管理") }
        FilterMenu(
            groups = listOf(
                FilterGroup("书源状态", sourceStatusOptions, sourceStatusOptions.indexOf(state.filter).coerceAtLeast(0)) {
                    onFilter(sourceStatusOptions[it])
                },
            ),
        )
    }
    ShenSearchField(
        value = state.query,
        onValueChange = onQuery,
        hint = "搜索名称、网址、分组",
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        imeAction = ImeAction.Done,
        keyboardActions = KeyboardActions(onDone = { keyboard?.hide() }),
    )
    Row(Modifier.padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            "${state.filter} · ${state.visible}/${state.total} 个",
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        TextButton(onClick = onReverse) { Text(if (state.reverse) "反向排序" else "正向排序") }
    }
}

private fun sourceActions(
    item: BookSourceState,
    vm: SourceViewModel,
    onLogin: (String) -> Unit,
    onGroup: (Set<String>) -> Unit,
    onDelete: (Set<String>) -> Unit,
    tools: SourceToolsViewModel,
    onSend: (Set<String>) -> Unit,
): List<Pair<String, () -> Unit>> {
    val url = item.source.url
    if (item.removed) {
        return listOf(
            "恢复书源" to { vm.setRemoved(setOf(url), false) },
            "有效性检查" to { tools.open(SourceTool.CHECK, setOf(url)) },
            "规则调试" to { tools.open(SourceTool.DEBUG, setOf(url)) },
            "导出此书源" to { vm.export(setOf(url)) },
            "永久删除" to { onDelete(setOf(url)) },
        )
    }
    return listOf(
        "编辑规则" to { vm.edit(url) },
        "复制为新书源" to { vm.copySource(url) },
        "替换规则" to { vm.edit(url, true) },
        "导出此书源" to { vm.export(setOf(url)) },
        "发送到设备" to { onSend(setOf(url)) },
        "设置分组" to { onGroup(setOf(url)) },
        (if (item.source.enabledExplore) "停用发现" else "启用发现") to {
            vm.setExploreEnabled(setOf(url), !item.source.enabledExplore)
        },
        "置顶" to { vm.moveToEdge(setOf(url), true) },
        "置底" to { vm.moveToEdge(setOf(url), false) },
        "按手动顺序上移" to { vm.moveBy(url, -1) },
        "按手动顺序下移" to { vm.moveBy(url, 1) },
        "删除" to { onDelete(setOf(url)) },
        "移到已移除" to { vm.setRemoved(setOf(url), true) },
        "有效性检查" to { tools.open(SourceTool.CHECK, setOf(url)) },
        "规则调试" to { tools.open(SourceTool.DEBUG, setOf(url)) },
        "Cookie 管理" to { tools.open(SourceTool.COOKIES, setOf(url)) },
        "变量管理" to { tools.open(SourceTool.VARIABLES, setOf(url)) },
    ) + if (item.source.loginUrl.isNullOrBlank() && item.source.loginUi.isNullOrBlank()) {
        emptyList()
    } else {
        listOf("登录" to { onLogin(url) })
    }
}

internal fun filterSources(
    sources: List<BookSourceState>,
    query: String,
    filter: String,
    reverse: Boolean,
): List<BookSourceState> = filterSourceList(sources, query, SourceListOptions(filter = filter, reverse = reverse))

internal fun sourceGroup(item: BookSourceState): String = item.source.group ?: runCatching {
    kotlinx.serialization.json.Json.parseToJsonElement(item.source.rawJson.orEmpty())
        .let { it as? kotlinx.serialization.json.JsonObject }
        ?.get("bookSourceGroup")?.let { it as? kotlinx.serialization.json.JsonPrimitive }?.content.orEmpty()
}.getOrDefault("")

@Composable
private fun SourceManagementRow(
    item: BookSourceState,
    selection: Boolean,
    selected: Boolean,
    busy: Boolean,
    onSelection: (Boolean) -> Unit,
    onToggle: (Boolean) -> Unit,
    actions: List<Pair<String, () -> Unit>>,
    check: io.shenread.core.data.source.SourceCheckSummary?,
) {
    Row(
        modifier = Modifier.fillMaxWidth().combinedClickable(
            onClick = { if (selection) onSelection(!selected) else actions.first().second() },
            onLongClick = { onSelection(true) },
        ).padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (selection) Checkbox(checked = selected, onCheckedChange = { checked -> onSelection(checked) })
        Column(modifier = Modifier.weight(1f)) {
            Text(
                item.source.name,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                item.source.url,
                style = MaterialTheme.typography.labelSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val group = sourceGroup(item)
            if (group.isNotBlank()) Text(group, style = MaterialTheme.typography.labelSmall)
            Text(
                "${sourceTypeLabel(item.source.type)} · 发现${if (item.source.enabledExplore) "已启用" else "已停用"}",
                style = MaterialTheme.typography.labelSmall,
            )
            check?.let {
                val status = when {
                    !it.isCurrent(item.source) -> "规则已更改，请重新检查"
                    it.inconclusive -> "检查待交互验证"
                    it.passed -> "检查通过"
                    else -> "检查失败"
                }
                Text(
                    "$status · 上次检查耗时 ${it.elapsedMs}ms · " +
                        java.text.DateFormat.getDateTimeInstance().format(java.util.Date(it.checkedAt)),
                    style = MaterialTheme.typography.labelSmall,
                )
            }
            val comment = item.comment.orEmpty()
            if (comment.isNotBlank()) {
                Text(
                    comment,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
        if (!selection) {
            if (!item.removed) Switch(item.enabled, onCheckedChange = onToggle, enabled = !busy)
            SourceActionMenu("操作", actions, !busy)
        }
    }
}

@Composable
internal fun SourceActionMenu(label: String, actions: List<Pair<String, () -> Unit>>, enabled: Boolean = true) {
    var expanded by remember { mutableStateOf(false) }
    Column {
        TextButton(enabled = enabled, onClick = { expanded = true }) { Text(label) }
        DropdownMenu(expanded, onDismissRequest = { expanded = false }) {
            actions.forEach { (text, action) ->
                ShenDropdownMenuItem(text = { Text(text) }, onClick = {
                    expanded = false
                    action()
                })
            }
        }
    }
}

@Composable
private fun SourceSelectionBar(
    visible: Set<String>,
    selected: Set<String>,
    busy: Boolean,
    onSelect: (Set<String>) -> Unit,
    actions: List<Pair<String, () -> Unit>>,
) {
    FlowRow(Modifier.padding(horizontal = 4.dp), itemVerticalAlignment = Alignment.CenterVertically) {
        Text(
            "已选 ${selected.size}",
            modifier = Modifier.padding(start = 12.dp, end = 8.dp),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        TextButton(onClick = { onSelect(selected + visible) }) { Text("全选") }
        SourceActionMenu(
            "选择",
            listOf(
                "清空" to { onSelect(emptySet()) },
                "反选筛选结果" to { onSelect((selected - visible) + (visible - selected)) },
            ),
        )
        SourceActionMenu("批量操作", actions, selected.isNotEmpty() && !busy)
    }
}

@Composable
internal fun SourceTextDialog(
    title: String,
    hint: String,
    initial: String,
    onDismiss: () -> Unit,
    onSave: (String) -> Unit,
    busy: Boolean = false,
) {
    var text by remember(initial) { mutableStateOf(initial) }
    ShenDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(hint, style = MaterialTheme.typography.labelSmall)
                FilledTextField(text, {
                    text = it
                }, hint = hint, modifier = Modifier.fillMaxWidth().heightIn(min = 120.dp, max = 360.dp))
            }
        },
        confirmButton = { Button(enabled = !busy, onClick = { onSave(text) }) { Text("保存") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

