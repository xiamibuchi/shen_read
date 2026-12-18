package io.shenread.feature.bookshelf.library

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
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
import io.shenread.core.designsystem.component.ShenDropdownMenuItem
import io.shenread.core.designsystem.component.ShenLinearProgress
import io.shenread.core.designsystem.component.ShenPageTopBar
import io.shenread.core.designsystem.component.ShenSearchField
import io.shenread.core.designsystem.component.TextButton
import io.shenread.core.model.book.BookUrlMode
import io.shenread.core.model.book.LibraryEntry
import io.shenread.core.model.book.LibraryServer
import io.shenread.core.model.book.LibraryTaskState
import io.shenread.core.model.book.RemoteBookLink
import java.text.DateFormat
import java.util.Date

internal fun LazyListScope.libraryBrowser(
    state: LibraryBrowseState,
    servers: List<LibraryServer>,
    serverLinks: Map<String, RemoteBookLink>,
    visible: List<LibraryEntry>,
    viewModel: LibraryViewModel,
    onRead: (String) -> Unit,
    edit: (LibraryServer?) -> Unit,
    upload: () -> Unit,
) {
    item {
        LibraryServerPicker(
            servers,
            state.serverId,
            viewModel::select,
            {
                edit(null)
            },
            {
                edit(servers.find { it.id == state.serverId })
            },
        )
    }
    if (state.serverId == null) {
        item {
            Text("添加 NAS 或其他 WebDAV 书库，也可复用阅读同步账号。支持只读目录；图书下载到本地后阅读。")
        }
    } else {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(Uri.decode(state.path).ifEmpty { "/" }, style = MaterialTheme.typography.bodySmall)
                FlowRow {
                    TextButton(onClick = {
                        viewModel.enter("")
                    }, enabled = state.path.isNotEmpty()) { Text("根目录") }
                    TextButton(onClick = viewModel::up, enabled = state.path.isNotEmpty()) { Text("上一级") }
                    TextButton(onClick = viewModel::refresh, enabled = !state.busy) { Text("刷新 / 测试连接") }
                    TextButton(onClick = {
                        upload()
                    }, enabled = !state.busy && state.error == null) { Text("上传本地图书") }
                }
                ShenSearchField(state.query, viewModel::query, "搜索当前目录", Modifier.fillMaxWidth())
                FlowRow {
                    TextButton(onClick = viewModel::sort) {
                        Text("排序：" + listOf("名称", "修改时间", "大小")[state.sort])
                    }
                    TextButton(onClick = viewModel::direction) { Text(if (state.ascending) "升序" else "降序") }
                    TextButton(onClick = {
                        viewModel.selectAll(
                            visible.filter {
                                !it.directory &&
                                    it.path !in serverLinks
                            }
                                .map { it.path }.toSet(),
                        )
                    }) { Text("全选未导入") }
                }
            }
        }
        if (state.busy) item { ShenLinearProgress(Modifier.fillMaxWidth()) }
        state.error?.let { error -> item { Text(error, color = MaterialTheme.colorScheme.error) } }
        if (!state.busy && state.error == null && visible.isEmpty()) item { Text("当前目录没有匹配的图书或子目录") }
        items(visible, key = { "entry:${it.path}" }) { entry ->
            LibraryEntryRow(
                entry,
                entry.path in state.selection,
                serverLinks[entry.path]?.bookId,
                { viewModel.enter(entry.path) },
                { viewModel.toggle(entry.path) },
                {
                    viewModel.download(listOf(entry))
                },
                { viewModel.download(listOf(entry), update = true) },
                onRead,
            )
        }
    }
}

@Composable
private fun LibraryServerPicker(
    servers: List<LibraryServer>,
    selected: String?,
    select: (String) -> Unit,
    add: () -> Unit,
    edit: () -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    FlowRow(verticalArrangement = Arrangement.Center) {
        Box {
            TextButton(onClick = { expanded = true }, enabled = servers.isNotEmpty()) {
                Text(servers.find { it.id == selected }?.name ?: "选择书库")
            }
            DropdownMenu(expanded, { expanded = false }) {
                servers.forEach { server ->
                    ShenDropdownMenuItem(
                        text = { Text(server.name) },
                        onClick = {
                            expanded = false
                            select(server.id)
                        },
                    )
                }
            }
        }
        TextButton(onClick = add) { Text("添加服务器") }
        if (selected != null) TextButton(onClick = edit) { Text("编辑服务器") }
    }
}

@Composable
private fun LibraryEntryRow(
    entry: LibraryEntry,
    selected: Boolean,
    bookId: String?,
    enter: () -> Unit,
    toggle: () -> Unit,
    download: () -> Unit,
    update: () -> Unit,
    read: (String) -> Unit,
) {
    val click = if (entry.directory) {
        enter
    } else if (bookId == null) {
        toggle
    } else {
        ({ read(bookId) })
    }
    Column(
        Modifier.fillMaxWidth().clickable(onClick = click).padding(vertical = 6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (!entry.directory) Checkbox(selected, { toggle() }, enabled = bookId == null)
            Column(Modifier.weight(1f)) {
                Text((if (entry.directory) "目录 · " else "") + entry.name, style = MaterialTheme.typography.titleSmall)
                if (!entry.directory) {
                    Text(
                        entry.description(),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                if (bookId !=
                    null
                ) {
                    Text(
                        "已导入",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
        }
        LibraryEntryActions(entry.directory, bookId, download, update, read)
        HorizontalDivider()
    }
}

private fun LibraryEntry.description(): String = buildString {
    if (size >= 0) append("${size / BYTES_PER_KIB} KiB  ")
    if (modified > 0) append(DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(modified)))
}

private const val BYTES_PER_KIB = 1024

@Composable
private fun LibraryEntryActions(
    directory: Boolean,
    bookId: String?,
    download: () -> Unit,
    update: () -> Unit,
    read: (String) -> Unit,
) {
    if (!directory) {
        FlowRow {
            if (bookId == null) {
                TextButton(onClick = download) { Text("下载导入") }
            } else {
                TextButton(onClick = { read(bookId) }) { Text("阅读") }
                TextButton(onClick = update) { Text("检查并更新原件") }
            }
        }
    }
}
