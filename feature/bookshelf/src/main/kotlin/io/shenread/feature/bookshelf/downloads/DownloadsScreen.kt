package io.shenread.feature.bookshelf.downloads

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.shenread.core.data.repository.AssetDownloadTask
import io.shenread.core.designsystem.component.Button
import io.shenread.core.designsystem.component.Card
import io.shenread.core.designsystem.component.Checkbox
import io.shenread.core.designsystem.component.FilledTonalButton
import io.shenread.core.designsystem.component.ShenDialog
import io.shenread.core.designsystem.component.ShenLinearProgress
import io.shenread.core.designsystem.component.ShenPageTopBar
import io.shenread.core.designsystem.component.TextButton
import io.shenread.core.designsystem.theme.ShenTheme
import io.shenread.sync.work.DownloadState

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DownloadsScreen(
    onBack: () -> Unit,
    viewModel: DownloadsViewModel = hiltViewModel(),
    onRead: (String, Int) -> Unit = { _, _ -> },
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val selected by viewModel.selected.collectAsStateWithLifecycle()
    val busy by viewModel.busy.collectAsStateWithLifecycle()
    val message by viewModel.message.collectAsStateWithLifecycle()
    val tasks by viewModel.visibleTasks.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val cancellableIds = tasks.filter { it.canCancel }.map { it.id }.toSet()
    val taskIds = tasks.map { it.id }.toSet()
    val selection = selected.intersect(taskIds)
    var pendingCancel by remember { mutableStateOf<Set<String>>(emptySet()) }
    var pendingDelete by remember { mutableStateOf<List<DownloadListTask>>(emptyList()) }
    var selecting by rememberSaveable { mutableStateOf(false) }
    val stopSelecting = {
        selecting = false
        viewModel.clearSelection()
    }
    BackHandler(selecting, onBack = stopSelecting)
    LaunchedEffect(tasks.isEmpty(), state.loading) {
        if (tasks.isEmpty() && !state.loading) stopSelecting()
    }
    LaunchedEffect(message) {
        message?.let {
            snackbar.showSnackbar(it)
            viewModel.clearMessage()
        }
    }
    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            ShenPageTopBar("下载管理", if (selecting) stopSelecting else onBack) {
                DownloadToolbarActions(viewModel, selecting, tasks.isNotEmpty()) {
                    if (selecting) stopSelecting() else selecting = true
                }
            }
        },
        bottomBar = {
            if (selecting && tasks.isNotEmpty()) {
                DownloadSelectionBar(
                    selection.size,
                    selection.containsAll(taskIds),
                    busy,
                    viewModel::selectAll,
                    onCancel = { pendingCancel = selection.intersect(cancellableIds) },
                    canCancel = selection.any { it in cancellableIds },
                    onDelete = { pendingDelete = tasks.filter { it.id in selection } },
                )
            }
        },
    ) { padding ->
        DownloadsContent(
            state,
            selection,
            selecting,
            busy,
            viewModel,
            tasks,
            onCancel = { pendingCancel = setOf(it) },
            onDelete = { pendingDelete = listOf(it) },
            onRead,
            Modifier.padding(padding),
        )
    }
    if (pendingCancel.isNotEmpty()) {
        ShenDialog(
            onDismissRequest = { pendingCancel = emptySet() },
            title = { Text("取消 ${pendingCancel.size} 个下载任务？") },
            text = { Text("已缓存的章节会保留；取消文件、音视频或模型任务会丢弃未完成的下载内容。") },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.cancel(pendingCancel)
                    pendingCancel = emptySet()
                }) { Text("确认取消") }
            },
            dismissButton = { TextButton(onClick = { pendingCancel = emptySet() }) { Text("返回") } },
        )
    }
    if (pendingDelete.isNotEmpty()) {
        DownloadDeleteDialog(
            pendingDelete,
            onDismiss = { pendingDelete = emptyList() },
            onDelete = { ids, deleteFiles ->
                viewModel.delete(ids, deleteFiles)
                pendingDelete = emptyList()
            },
        )
    }
}

@Composable
private fun DownloadSelectionBar(
    count: Int,
    allSelected: Boolean,
    busy: Boolean,
    onSelectAll: () -> Unit,
    onCancel: () -> Unit,
    canCancel: Boolean,
    onDelete: () -> Unit,
) {
    Surface(color = ShenTheme.colors.surface) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding()) {
            HorizontalDivider(color = ShenTheme.colors.divider)
            FlowRow(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                Text("已选 $count 个任务", style = MaterialTheme.typography.labelLarge)
                TextButton(onClick = onSelectAll, enabled = !busy) {
                    Text(if (allSelected) "取消全选" else "全选")
                }
                TextButton(onClick = onCancel, enabled = !busy && canCancel) { Text("批量取消") }
                Button(onClick = onDelete, enabled = !busy && count > 0) { Text("批量删除") }
            }
        }
    }
}

@Composable
private fun BookTaskCard(
    book: NamedBookDownload,
    transfer: DownloadTransferMetrics?,
    selected: Boolean,
    selecting: Boolean,
    busy: Boolean,
    onSelect: () -> Unit,
    actions: DownloadTaskActions,
) {
    val task = book.task
    DownloadTaskPanel(selected) {
        TaskTitle(book.title, selecting, selected, !busy, onSelect)
        TaskMetadata(
            "章节缓存",
            task.state,
            when (task.state) {
                DownloadState.WAITING -> if (task.retryAttempt > 0) {
                    "网络波动，等待第 ${task.retryAttempt}/3 次自动重试"
                } else {
                    "等待下载（网络或系统调度）"
                }

                DownloadState.RUNNING -> "正在下载"

                DownloadState.PAUSED -> "已暂停"

                DownloadState.COMPLETED -> "已完成"

                DownloadState.FAILED -> "下载失败，可重试"

                DownloadState.CANCELLED -> "已取消"
            },
        )
        TaskDetail(downloadChapterLabel(book))
        if (book.loadingDetails) {
            TaskDetail("正在读取任务详情")
            io.shenread.core.designsystem.component.StableLinearProgress(true)
        } else {
            TaskDetail(downloadBookSizeLabel(book))
        }
        downloadTransferLabel(task.state, transfer, chapterCache = true)?.let {
            TaskDetail(it)
        }
        if (book.totalChapters > 0 && (task.state == DownloadState.RUNNING || task.state == DownloadState.PAUSED)) {
            DownloadProgress(task.completed.toFloat() / book.totalChapters)
        }
        if (!selecting) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                when (task.state) {
                    DownloadState.RUNNING, DownloadState.WAITING ->
                        TextButton(
                            onClick = actions.pause,
                            enabled = !busy,
                            modifier = Modifier.semantics { contentDescription = "暂停下载：${book.title}" },
                        ) { Text("暂停") }

                    DownloadState.PAUSED -> TextButton(
                        onClick = actions.resume,
                        enabled = !busy,
                        modifier = Modifier.semantics { contentDescription = "继续下载：${book.title}" },
                    ) { Text("继续") }

                    DownloadState.FAILED, DownloadState.CANCELLED ->
                        TextButton(onClick = actions.resume, enabled = !busy) { Text("重试") }

                    DownloadState.COMPLETED -> Unit
                }
                if (task.canCancel) TextButton(onClick = actions.cancel, enabled = !busy) { Text("取消任务") }
                DeleteTaskAction(book.title, busy, actions.delete)
            }
        }
    }
}

@Composable
private fun AssetTaskCard(
    task: AssetDownloadTask,
    transfer: DownloadTransferMetrics?,
    selected: Boolean,
    selecting: Boolean,
    busy: Boolean,
    onSelect: () -> Unit,
    actions: DownloadTaskActions,
    onOpen: () -> Unit,
) {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(task.retryAt) {
        while (task.retryAt > System.currentTimeMillis()) {
            now = System.currentTimeMillis()
            kotlinx.coroutines.delay(1000)
        }
    }
    val category = when {
        task.libraryId != null -> "书籍导入"
        task.media -> "音视频"
        else -> "文件"
    }
    DownloadTaskPanel(selected) {
        val title = task.title
        TaskTitle(title, selecting, selected, !busy, onSelect)
        TaskMetadata(
            category,
            DownloadListTask.Asset(task).state,
            when (task.status) {
                AssetDownloadTask.RUNNING -> if (task.retryAt > now) {
                    "网络波动，第 ${task.retries}/3 次重试将在 ${((task.retryAt - now) / 1000 + 1)} 秒后开始"
                } else {
                    "正在下载"
                }

                AssetDownloadTask.PAUSED -> "已暂停"

                AssetDownloadTask.COMPLETED -> "已完成"

                AssetDownloadTask.FAILED -> "下载失败，可重试"

                AssetDownloadTask.CANCELLED -> "已取消"

                AssetDownloadTask.WAITING_INPUT -> "下载完成，等待导入确认"

                else -> "等待网络或系统调度，可点击继续"
            },
        )
        AssetTaskDetails(task, transfer, now)
        if (!selecting) AssetTaskActions(task, title, busy, actions, onOpen)
    }
}

@Composable
private fun AssetTaskDetails(task: AssetDownloadTask, transfer: DownloadTransferMetrics?, now: Long) {
    val complete = task.status == AssetDownloadTask.COMPLETED || task.status == AssetDownloadTask.WAITING_INPUT
    TaskDetail(
        if (complete) {
            "大小：${formatDownloadBytes(task.total.takeIf { it >= 0 } ?: task.downloaded)}"
        } else {
            downloadFileSizeLabel(task.downloaded, task.total)
        },
    )
    if (task.adaptive) {
        val quality = if (task.quality > 0) "${task.quality}p 及以下" else "最高可用"
        TaskDetail(
            "离线媒体 · $quality" + if (task.percent >= 0) " · 分段下载进度 ${task.percent.toInt()}%" else "",
        )
    }
    task.message?.takeIf { task.retryAt <= now }?.let {
        TaskDetail(it)
    }
    if (task.status != AssetDownloadTask.WAITING_INPUT) {
        downloadTransferLabel(DownloadListTask.Asset(task).state, transfer, chapterCache = false)?.let {
            TaskDetail(it)
        }
    }
    if (task.status == AssetDownloadTask.RUNNING || task.status == AssetDownloadTask.PAUSED) {
        when {
            task.total > 0 -> DownloadProgress(task.downloaded.toFloat() / task.total)

            task.percent >= 0 -> DownloadProgress(task.percent / 100)

            task.status == AssetDownloadTask.RUNNING && task.retryAt <= now -> {
                ShenLinearProgress(
                    Modifier.fillMaxWidth().padding(top = 4.dp).height(4.dp),
                    color = ShenTheme.colors.primary,
                    trackColor = ShenTheme.colors.divider,
                )
            }
        }
    }
}

@Composable
private fun AssetTaskActions(
    task: AssetDownloadTask,
    title: String,
    busy: Boolean,
    actions: DownloadTaskActions,
    onOpen: () -> Unit,
) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        when (task.status) {
            AssetDownloadTask.RUNNING -> FilledTonalButton(onClick = actions.pause, enabled = !busy) { Text("暂停") }

            AssetDownloadTask.WAITING -> {
                TextButton(onClick = actions.pause, enabled = !busy) { Text("暂停") }
                TextButton(onClick = actions.resume, enabled = !busy) { Text("继续") }
            }

            AssetDownloadTask.PAUSED -> FilledTonalButton(onClick = actions.resume, enabled = !busy) { Text("继续") }

            AssetDownloadTask.FAILED, AssetDownloadTask.CANCELLED ->
                TextButton(onClick = actions.resume, enabled = !busy) { Text("重试") }

            AssetDownloadTask.WAITING_INPUT -> TextButton(onClick = actions.resume, enabled = !busy) { Text("确认导入") }

            AssetDownloadTask.COMPLETED -> {
                if (task.libraryId == null || task.bookId.isNotBlank()) {
                    TextButton(onClick = onOpen, enabled = !busy) {
                        Text(
                            if (task.libraryId != null) {
                                "阅读"
                            } else if (task.media) {
                                "离线播放"
                            } else {
                                "打开文件"
                            },
                        )
                    }
                }
            }
        }
        if (task.canCancel) TextButton(onClick = actions.cancel, enabled = !busy) { Text("取消任务") }
        DeleteTaskAction(title, busy, actions.delete)
    }
}

@Composable
private fun DownloadTaskPanel(selected: Boolean, content: @Composable ColumnScope.() -> Unit) {
    val colors = ShenTheme.colors
    Card(Modifier.fillMaxWidth(), containerColor = if (selected) colors.primarySoft else colors.surfaceHover) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 10.dp), Arrangement.spacedBy(4.dp), content = content)
    }
}

private data class DownloadTaskActions(
    val pause: () -> Unit,
    val resume: () -> Unit,
    val cancel: () -> Unit,
    val delete: () -> Unit,
)

@Composable
private fun TaskMetadata(category: String, state: DownloadState, status: String) {
    val colors = ShenTheme.colors
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), itemVerticalAlignment = Alignment.CenterVertically) {
        Surface(
            color = when (state) {
                DownloadState.RUNNING -> colors.primarySoft
                DownloadState.FAILED -> colors.dangerSoft
                else -> colors.surface
            },
            contentColor = when (state) {
                DownloadState.RUNNING -> colors.onPrimarySoft
                DownloadState.FAILED -> colors.danger
                else -> colors.textSecondary
            },
            shape = MaterialTheme.shapes.small,
        ) {
            Text(
                status,
                Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                style = MaterialTheme.typography.labelMedium,
            )
        }
        Text(category, style = MaterialTheme.typography.labelMedium, color = colors.textSecondary)
    }
}

@Composable
private fun TaskDetail(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = ShenTheme.colors.textSecondary)
}

@Composable
private fun DownloadProgress(fraction: Float) {
    val progress = fraction.coerceIn(0f, 1f)
    Row(
        Modifier.fillMaxWidth().padding(top = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ShenLinearProgress(
            progress = { progress },
            modifier = Modifier.weight(1f).height(4.dp),
            color = ShenTheme.colors.primary,
            trackColor = ShenTheme.colors.divider,
            continuousTrack = true,
        )
        Text(
            "${(progress * 100).toInt()}%",
            style = MaterialTheme.typography.labelMedium,
            color = ShenTheme.colors.primary,
        )
    }
}

@Composable
private fun TaskTitle(title: String, selectable: Boolean, selected: Boolean, enabled: Boolean, onSelect: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            title,
            Modifier.weight(1f),
            style = MaterialTheme.typography.titleMedium,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        if (selectable) {
            Checkbox(
                checked = selected,
                onCheckedChange = { onSelect() },
                enabled = enabled,
                modifier = Modifier.semantics { contentDescription = "选择下载任务：$title" },
            )
        }
    }
}

@Composable
@Suppress("CognitiveComplexMethod")
private fun DownloadsContent(
    state: DownloadsUiState,
    selection: Set<String>,
    selecting: Boolean,
    busy: Boolean,
    viewModel: DownloadsViewModel,
    tasks: List<DownloadListTask>,
    onCancel: (String) -> Unit,
    onDelete: (DownloadListTask) -> Unit,
    onRead: (String, Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val filter by viewModel.filter.collectAsStateWithLifecycle()
    val resource by viewModel.resource.collectAsStateWithLifecycle()
    val sort by viewModel.sort.collectAsStateWithLifecycle()
    val library: io.shenread.feature.bookshelf.library.LibraryViewModel = hiltViewModel()
    val libraryTasks by library.tasks.collectAsStateWithLifecycle()
    val libraryMessage by library.message.collectAsStateWithLifecycle()
    io.shenread.feature.bookshelf.library.LibraryEncodingDialog(library)
    Column(modifier.fillMaxSize()) {
        if (tasks.isNotEmpty() || !state.loading) DownloadTaskCount(tasks.size, sort)
        LazyColumn(
            Modifier.weight(1f),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            state.error?.let { error -> item { Text(error, color = MaterialTheme.colorScheme.error) } }
            libraryMessage?.let { item { Text(it, color = MaterialTheme.colorScheme.error) } }
            if (!state.loading && tasks.isEmpty()) {
                item {
                    Text(
                        if (filter == DownloadFilter.ALL && resource == DownloadResourceFilter.ALL) {
                            "暂无下载任务，可从书架或书籍详情发起下载"
                        } else {
                            "暂无符合“${resource.label} · ${filter.label}”的任务"
                        },
                    )
                }
            }
            items(tasks, key = { it.id }) { entry ->
                when (entry) {
                    is DownloadListTask.Book -> BookTaskCard(
                        entry.book,
                        state.transfers[entry.id],
                        entry.id in selection,
                        selecting,
                        busy,
                        onSelect = { viewModel.toggle(entry.id) },
                        actions = DownloadTaskActions(
                            pause = { viewModel.pause(entry.book.task.id) },
                            resume = { viewModel.resume(entry.book.task.id) },
                            cancel = { onCancel(entry.id) },
                            delete = { onDelete(entry) },
                        ),
                    )

                    is DownloadListTask.Asset -> AssetTaskCard(
                        entry.task,
                        state.transfers[entry.id],
                        entry.id in selection,
                        selecting,
                        busy,
                        onSelect = { viewModel.toggle(entry.id) },
                        actions = DownloadTaskActions(
                            pause = { viewModel.pauseAsset(entry.task.id) },
                            resume = {
                                val item = libraryTasks.find { it.id == entry.task.libraryId }
                                if (entry.task.status == AssetDownloadTask.WAITING_INPUT && item != null) {
                                    if (item.archive) library.showArchive(item.id) else library.showEncoding(item.id)
                                } else {
                                    viewModel.resumeAsset(entry.task.id)
                                }
                            },
                            cancel = { onCancel(entry.id) },
                            delete = { onDelete(entry) },
                        ),
                        onOpen = {
                            val chapter = entry.task.chapterIndex
                            if (entry.task.libraryId != null) {
                                onRead(entry.task.bookId, 0)
                            } else if (entry.task.media && chapter != null) {
                                onRead(entry.task.bookId, chapter)
                            } else {
                                viewModel.openAsset(context, entry.task.id)
                            }
                        },
                    )
                }
            }
        }
    }
}
