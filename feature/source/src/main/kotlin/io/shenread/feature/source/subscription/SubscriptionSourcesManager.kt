package io.shenread.feature.source.subscription

import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.shenread.core.designsystem.component.Checkbox
import io.shenread.core.designsystem.component.FilledTextField
import io.shenread.core.designsystem.component.FilterGroup
import io.shenread.core.designsystem.component.FilterMenu
import io.shenread.core.designsystem.component.ShenDialog
import io.shenread.core.designsystem.component.ShenSearchField
import io.shenread.core.designsystem.component.TextButton
import io.shenread.core.model.source.ContentSource
import io.shenread.core.model.source.groups
import io.shenread.core.model.source.withGroups
import io.shenread.core.ui.component.ShenLazyColumn
import kotlinx.coroutines.launch

@Suppress("MagicNumber") // Supported update interval choices.
private val batchIntervals = listOf(0, 1, 3, 6, 12, 24)
private const val MAX_HISTORY_PAGES = 500
private const val DRAGGED_SOURCE_ALPHA = 0.5f
private val subscriptionSourceStatuses = listOf("全部", "已启用", "已停用", "更新异常")

@Composable
// Compose page and conditional actions.
@Suppress("LongMethod", "CyclomaticComplexMethod", "CognitiveComplexMethod", "TooGenericExceptionCaught")
internal fun SubscriptionSourcesManager(
    vm: SubscriptionsViewModel,
    edit: (ContentSource) -> Unit,
    add: () -> Unit,
    settings: (ContentSource) -> Unit,
    login: (String) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val share: (List<ContentSource>) -> Unit = { values ->
        scope.launch {
            try {
                shareSubscriptionRules(context, values)
            } catch (
                failure: Exception,
            ) {
                vm.report(failure.message ?: "分享失败")
            }
        }
        Unit
    }
    val sources by vm.sources.collectAsStateWithLifecycle()
    val articles by vm.allArticles.collectAsStateWithLifecycle()
    var search by rememberSaveable { mutableStateOf("") }
    var status by rememberSaveable { mutableStateOf("全部") }
    var sort by rememberSaveable { mutableStateOf("手动") }
    var group by rememberSaveable { mutableStateOf<String?>(null) }
    var selected by rememberSaveable { mutableStateOf(emptyList<String>()) }
    var deleting by remember { mutableStateOf(emptyList<ContentSource>()) }
    var grouping by remember { mutableStateOf(emptyList<ContentSource>()) }
    var groupOperation by remember { mutableStateOf("替换分组") }
    var intervalEditor by remember { mutableStateOf(false) }
    var filling by remember { mutableStateOf<ContentSource?>(null) }
    var pendingOrder by remember { mutableStateOf(emptyList<String>()) }
    var dragging by remember { mutableStateOf<String?>(null) }
    val selectedSources = sources.filter { it.sourceUrl in selected }
    val visible = filterSubscriptionSources(sources, articles, search, status, sort, group, pendingOrder)
    val reorder = sort == "手动" && search.isBlank() && status == "全部" && group == null && selected.isEmpty()
    Column(Modifier.fillMaxSize()) {
        ShenSearchField(search, { search = it }, "搜索订阅源名称或地址", Modifier.fillMaxWidth().padding(horizontal = 16.dp))
        FlowRow(Modifier.padding(horizontal = 8.dp)) {
            TextButton(onClick = add) { Text("添加") }
            SubscriptionSourceFilters(sources, status, group, { status = it }, { group = it })
            SubMenu(listOf("手动", "名称", "最近更新", "未读数量").map { it to { sort = it } }, sort)
            SubMenu(
                listOf(
                    "导出全部" to { vm.export() },
                    "更新全部" to { vm.refreshSelected(sources.filter { it.enabled }) },
                    "多选" to { selected = visible.map { it.sourceUrl } },
                ),
            )
        }
        ShenLazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 16.dp)) {
            if (visible.isEmpty()) item { Text("暂无订阅源，可添加 RSS／Atom 地址或导入规则", Modifier.padding(vertical = 32.dp)) }
            items(visible, key = { it.sourceUrl }) { source ->
                Column(
                    Modifier.fillMaxWidth().testTag("content-source:${source.sourceUrl}")
                        .alpha(if (dragging == source.sourceUrl) DRAGGED_SOURCE_ALPHA else 1f),
                ) {
                    Row(
                        Modifier.fillMaxWidth().combinedClickable(
                            onClick = {
                                if (selected.isEmpty()) {
                                    vm.select(source.sourceUrl)
                                } else {
                                    selected = toggle(
                                        selected,
                                        source.sourceUrl,
                                    )
                                }
                            },

                            onLongClick = { selected = toggle(selected, source.sourceUrl) },
                        ).padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (selected.isNotEmpty()) {
                            Checkbox(
                                source.sourceUrl in selected,
                                {
                                    selected = toggle(
                                        selected,
                                        source.sourceUrl,
                                    )
                                },
                            )
                        }
                        if (source.sourceIcon.isNotBlank()) {
                            coil3.compose.AsyncImage(
                                model = if (source.sourceIcon.startsWith("data:")) {
                                    source.sourceIcon
                                } else {
                                    io.shenread.core.model.source.BookImageRequest(
                                        io.shenread.core.data.source.ContentSourceParser.absolute(
                                            source.sourceUrl,
                                            source.sourceIcon,
                                        ),
                                        source.sourceUrl,
                                    )
                                },
                                contentDescription = null,
                                modifier = Modifier.padding(end = 12.dp).size(40.dp),
                                contentScale = androidx.compose.ui.layout.ContentScale.Fit,
                            )
                        }
                        SubscriptionSourceLabel(
                            source,
                            articles.count {
                                it.sourceUrl == source.sourceUrl && !it.read
                            },
                            Modifier.weight(1f),
                        )
                        if (reorder) {
                            SourceDragHandle(
                                start = {
                                    pendingOrder = sources.map { it.sourceUrl }
                                    dragging = source.sourceUrl
                                },
                                move = { direction ->
                                    val index = pendingOrder.indexOf(source.sourceUrl)
                                    val to = (index + direction).coerceIn(0, pendingOrder.lastIndex)
                                    pendingOrder = pendingOrder.toMutableList().apply { add(to, removeAt(index)) }
                                },
                                finish = {
                                    vm.reorder(pendingOrder) { pendingOrder = emptyList() }
                                    dragging = null
                                },
                            )
                        }
                        SubMenu(
                            listOf(
                                "阅读" to { vm.select(source.sourceUrl) },
                                "立即更新" to { vm.refreshSelected(listOf(source)) },
                                "编辑" to { edit(source) },
                                "登录" to { login(source.sourceUrl) },
                                "更新设置" to { settings(source) },
                                (if (source.pinned) "取消置顶" else "置顶") to
                                    { vm.save(source.copy(pinned = !source.pinned)) },
                                "上移" to { vm.move(source, -1) }, "下移" to { vm.move(source, 1) },
                                "编辑分组" to {
                                    groupOperation = "替换分组"
                                    grouping = listOf(source)
                                },
                                "历史文章回填" to { filling = source },
                                "置底" to { vm.edgeSources(listOf(source), false) },
                                "分享规则" to { share(listOf(source)) },
                                (if (source.enabled) "停用" else "启用") to
                                    { vm.save(source.copy(enabled = !source.enabled)) },
                                "导出" to { vm.export(listOf(source)) },
                                "删除" to { deleting = listOf(source) },
                            ),
                        )
                    }
                    HorizontalDivider(thickness = if (dragging == source.sourceUrl) 2.dp else 0.5.dp)
                }
            }
        }
        if (selected.isNotEmpty()) {
            FlowRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                TextButton(onClick = { selected = emptyList() }) { Text("取消 ${selected.size}") }
                TextButton(onClick = { selected = visible.map { it.sourceUrl } }) { Text("全选") }
                SubMenu(
                    listOf(
                        "更新" to { vm.refreshSelected(selectedSources) },
                        "启用" to { vm.updateSources(selectedSources) { it.copy(enabled = true) } },
                        "停用" to { vm.updateSources(selectedSources) { it.copy(enabled = false) } },
                        "自动更新" to { vm.updateSources(selectedSources) { it.copy(autoUpdate = true) } },
                        "仅手动更新" to { vm.updateSources(selectedSources) { it.copy(autoUpdate = false) } },
                        "仅非计费网络" to { vm.updateSources(selectedSources) { it.copy(wifiOnly = true) } },
                        "替换分组" to {
                            groupOperation = "替换分组"
                            grouping = selectedSources
                        },
                        "添加分组" to {
                            groupOperation = "添加分组"
                            grouping = selectedSources
                        },
                        "移除分组" to {
                            groupOperation = "移除分组"
                            grouping = selectedSources
                        },
                        "更新间隔" to { intervalEditor = true },
                        "置顶" to { vm.edgeSources(selectedSources, true) },
                        "置底" to { vm.edgeSources(selectedSources, false) },
                        "分享规则" to { share(selectedSources) },
                        "导出" to { vm.export(selectedSources) },
                        "删除" to { deleting = selectedSources },
                    ),
                    "操作",
                )
            }
        }
    }
    if (deleting.isNotEmpty()) {
        ShenDialog(
            onDismissRequest = { deleting = emptyList() },
            title = { Text("删除 ${deleting.size} 个订阅源？") },
            text = { Text("已保存的文章、收藏和阅读记录将保留。") },
            confirmButton = {
                TextButton(onClick = {
                    vm.remove(deleting)
                    deleting = emptyList()
                    selected = emptyList()
                }) {
                    Text("删除")
                }
            },

            dismissButton = { TextButton(onClick = { deleting = emptyList() }) { Text("取消") } },
        )
    }
    if (intervalEditor) {
        ShenDialog(onDismissRequest = { intervalEditor = false }, title = { Text("批量更新间隔") }, text = {
            Column {
                batchIntervals.forEach { hours ->
                    TextButton(onClick = {
                        vm.updateSources(selectedSources) { it.copy(intervalHours = hours) }
                        intervalEditor =
                            false
                    }) {
                        Text(if (hours == 0) "跟随全局" else "每 $hours 小时")
                    }
                }
            }
        }, confirmButton = { TextButton(onClick = { intervalEditor = false }) { Text("取消") } })
    }
    filling?.let { source ->
        SubscriptionTextDialog("历史文章回填", "最多检查页数（1–500）", "100", { filling = null }) { text ->
            val pages = text.toIntOrNull()
            if (pages != null &&
                pages in 1..MAX_HISTORY_PAGES
            ) {
                vm.historyFill(source, pages)
            } else {
                vm.report("请输入 1–500 页")
            }
            filling = null
        }
    }
    if (grouping.isNotEmpty()) {
        SubscriptionTextDialog(
            groupOperation,
            "多个分组用逗号分隔，留空清除分组",
            if (groupOperation == "替换分组") grouping.first().group else "",
            {
                grouping = emptyList()
            },
        ) { name ->
            val names = grouping.first().copy(group = name).groups()
            vm.updateSources(grouping) { source ->
                source.withGroups(
                    when (groupOperation) {
                        "添加分组" -> source.groups() + names
                        "移除分组" -> source.groups() - names.toSet()
                        else -> names
                    },
                )
            }
            grouping = emptyList()
        }
    }
}

@Composable
private fun SourceDragHandle(start: () -> Unit, move: (Int) -> Unit, finish: () -> Unit) {
    val currentStart by rememberUpdatedState(start)
    val currentMove by rememberUpdatedState(move)
    val currentFinish by rememberUpdatedState(finish)
    val threshold = with(LocalDensity.current) { 72.dp.toPx() }
    Text(
        "↕",
        Modifier.size(48.dp).wrapContentSize().semantics { contentDescription = "长按拖动排序" }.pointerInput(Unit) {
            var distance = 0f
            detectDragGesturesAfterLongPress(
                onDragStart = {
                    distance = 0f
                    currentStart()
                },
                onDragEnd = currentFinish,
                onDragCancel = currentFinish,
            ) { change, amount ->
                change.consume()
                distance += amount.y
                if (kotlin.math.abs(distance) >= threshold) {
                    currentMove(if (distance > 0) 1 else -1)
                    distance = 0f
                }
            }
        },
    )
}

@Composable
internal fun SubscriptionTextDialog(
    title: String,
    hint: String,
    initial: String,
    dismiss: () -> Unit,
    save: (String) -> Unit,
) {
    var value by rememberSaveable { mutableStateOf(initial) }
    ShenDialog(
        onDismissRequest = dismiss,
        title = { Text(title) },
        text = { FilledTextField(value, { value = it }, hint = hint) },
        confirmButton = { TextButton(onClick = { save(value) }) { Text("保存") } },
        dismissButton = { TextButton(onClick = dismiss) { Text("取消") } },
    )
}

@Composable
private fun SubscriptionSourceLabel(source: ContentSource, unread: Int, modifier: Modifier) {
    Column(modifier) {
        Text((if (source.pinned) "↑ " else "") + source.sourceName, style = MaterialTheme.typography.titleMedium)
        val update = when {
            !source.enabled -> "已停用"
            !source.autoUpdate -> "手动更新"
            source.intervalHours == 0 -> "跟随全局检查"
            else -> "约每 " + source.intervalHours + " 小时检查"
        }
        Text(
            listOf(source.group.ifBlank { "未分组" }, unread.toString() + " 篇未读", update).joinToString(" · "),
            style = MaterialTheme.typography.bodySmall,
        )
        val time = if (source.checkedAt > 0) {
            "上次更新 " + java.text.DateFormat.getDateTimeInstance(
                java.text.DateFormat.SHORT,
                java.text.DateFormat.SHORT,
            ).format(java.util.Date(source.checkedAt))
        } else {
            "尚未更新"
        }
        Text(source.error ?: time, style = MaterialTheme.typography.labelSmall, maxLines = 2)
    }
}

@Composable
private fun SubscriptionSourceFilters(
    sources: List<ContentSource>,
    status: String,
    group: String?,
    onStatus: (String) -> Unit,
    onGroup: (String?) -> Unit,
) {
    val sourceGroups = sources.flatMap { it.groups().ifEmpty { listOf("") } }
    val groups = listOf(null) + (sourceGroups + listOfNotNull(group)).distinct()
    val groupLabels = groups.map { it?.ifBlank { "未分组" } ?: "全部分组" }
    FilterMenu(
        groups = listOf(
            FilterGroup("订阅状态", subscriptionSourceStatuses, subscriptionSourceStatuses.indexOf(status)) {
                onStatus(subscriptionSourceStatuses[it])
            },
            FilterGroup("分组", groupLabels, groups.indexOf(group)) { onGroup(groups[it]) },
        ),
        onClear = {
            onStatus(subscriptionSourceStatuses.first())
            onGroup(null)
        },
    )
}

private fun filterSubscriptionSources(
    sources: List<ContentSource>,
    articles: List<io.shenread.core.model.source.SubscriptionArticle>,
    search: String,
    status: String,
    sort: String,
    group: String?,
    pending: List<String>,
): List<ContentSource> {
    val matching = sources.filter { source ->
        val matchesSearch =
            search.isBlank() || source.sourceName.contains(search, true) || source.sourceUrl.contains(search, true)
        val matchesGroup =
            group == null || (if (group.isBlank()) source.groups().isEmpty() else group in source.groups())
        val matchesState = when (status) {
            "已启用" -> source.enabled
            "已停用" -> !source.enabled
            "更新异常" -> source.error != null
            else -> true
        }
        matchesSearch && matchesGroup && matchesState
    }
    return when (sort) {
        "名称" -> matching.sortedBy { it.sourceName }

        "最近更新" -> matching.sortedByDescending { it.checkedAt }

        "未读数量" -> matching.sortedByDescending { source ->
            articles.count { it.sourceUrl == source.sourceUrl && !it.read }
        }

        else -> if (pending.isNotEmpty()) matching.sortedBy { pending.indexOf(it.sourceUrl) } else matching
    }
}
