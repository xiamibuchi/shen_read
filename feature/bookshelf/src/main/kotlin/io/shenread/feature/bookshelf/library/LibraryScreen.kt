package io.shenread.feature.bookshelf.library

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.shenread.core.designsystem.component.Button
import io.shenread.core.designsystem.component.Checkbox
import io.shenread.core.designsystem.component.DropdownMenu
import io.shenread.core.designsystem.component.FilledTextField
import io.shenread.core.designsystem.component.ShenPageTopBar
import io.shenread.core.designsystem.component.ShenSearchField
import io.shenread.core.designsystem.component.TextButton
import io.shenread.core.model.book.BookUrlMode
import io.shenread.core.model.book.LibraryEntry
import io.shenread.core.model.book.LibraryServer
import io.shenread.core.model.book.LibraryTaskState
import java.text.DateFormat
import java.util.Date

@Composable
internal fun LibraryScreen(
    remote: Boolean,
    onBack: () -> Unit,
    onRead: (String) -> Unit,
    viewModel: LibraryViewModel = hiltViewModel(),
) {
    val state by viewModel.browse.collectAsStateWithLifecycle()
    val servers by viewModel.servers.collectAsStateWithLifecycle()
    val tasks by viewModel.tasks.collectAsStateWithLifecycle()
    val links by viewModel.links.collectAsStateWithLifecycle()
    val message by viewModel.message.collectAsStateWithLifecycle()
    var editing by remember { mutableStateOf<LibraryServer?>(null) }
    var serverDialog by remember { mutableStateOf(false) }
    var uploading by remember { mutableStateOf(false) }
    val snackbar = remember { SnackbarHostState() }
    DisposableEffect(viewModel) { onDispose { viewModel.clearMessage() } }
    val back = { if (remote && state.path.isNotEmpty()) viewModel.up() else onBack() }
    BackHandler(onBack = back)
    LaunchedEffect(message) {
        message?.let {
            snackbar.showSnackbar(it)
            viewModel.clearMessage()
        }
    }
    val serverLinks = links.filter { it.serverId == state.serverId }.associateBy { it.path }
    val visible = state.visibleEntries()
    val visibleTasks = tasks.filter {
        if (remote) {
            it.serverId == state.serverId && it.serverId != null
        } else {
            it.serverId ==
                null
        }
    }
    Scaffold(
        topBar = { ShenPageTopBar(if (remote) "远程书库" else "网址加书", back) },
        snackbarHost = { SnackbarHost(snackbar) },
        bottomBar = {
            if (remote && state.selection.isNotEmpty()) {
                Button(
                    onClick = { viewModel.download(state.entries.filter { it.path in state.selection }) },
                    modifier = Modifier.fillMaxWidth().navigationBarsPadding().padding(12.dp),
                ) {
                    Text("下载导入 ${state.selection.size} 本")
                }
            }
        },
    ) { padding ->
        LazyColumn(
            Modifier.fillMaxSize().padding(padding).testTag("library-list"),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (!remote) {
                item { UrlInput(viewModel) }
            } else {
                libraryBrowser(
                    state,
                    servers,
                    serverLinks,
                    visible,
                    viewModel,
                    onRead,
                    {
                        editing = it
                        serverDialog = true
                    },
                    { uploading = true },
                )
            }
            if (visibleTasks.isNotEmpty()) {
                item {
                    HorizontalDivider()
                    Text(
                        "处理结果 · ${visibleTasks.count {
                            it.state == LibraryTaskState.COMPLETED
                        }} 完成 / ${visibleTasks.size} 项",
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Text("离开页面后继续处理，也可在下载管理查看。", style = MaterialTheme.typography.bodySmall)
                }
                items(visibleTasks, key = { "task:${it.id}" }) { LibraryTaskRow(it, viewModel, onRead) }
            }
        }
    }
    LibraryEncodingDialog(viewModel)
    if (serverDialog) LibraryServerDialog(editing, viewModel, { serverDialog = false })
    if (uploading) LibraryUploadDialog(viewModel) { uploading = false }
}

@Composable
private fun UrlInput(viewModel: LibraryViewModel) {
    val input by viewModel.input.collectAsStateWithLifecycle()
    val mode by viewModel.urlMode.collectAsStateWithLifecycle()
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("每行一个详情网址或图书文件直链；详情网址需要对应书源。", style = MaterialTheme.typography.bodyMedium)
        FilledTextField(
            input,
            viewModel::input,
            "粘贴网址，每行一个",
            Modifier.fillMaxWidth().testTag("library-url-input"),
            minLines = 3,
            maxLines = 6,
        )
        FlowRow {
            BookUrlMode.entries.forEach { item ->
                TextButton(onClick = { viewModel.mode(item) }) {
                    Text(
                        (if (mode == item) "✓ " else "") + when (item) {
                            BookUrlMode.AUTO -> "自动识别"
                            BookUrlMode.DETAIL -> "详情网址"
                            BookUrlMode.FILE -> "文件直链"
                        },
                    )
                }
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = viewModel::addUrls, enabled = input.isNotBlank()) { Text("开始添加") }
            TextButton(onClick = viewModel::retryFailures) { Text("重试失败项") }
        }
    }
}

private fun LibraryBrowseState.visibleEntries() = entries.filter { it.name.contains(query, true) }.sortedWith(
    compareBy<LibraryEntry> { !it.directory }.then(
        Comparator { a, b ->
            val result = when (sort) {
                1 -> a.modified.compareTo(b.modified)
                2 -> a.size.compareTo(b.size)
                else -> a.name.lowercase().compareTo(b.name.lowercase())
            }
            if (ascending) result else -result
        },
    ),
)
