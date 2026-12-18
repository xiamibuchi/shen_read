package io.shenread.feature.bookshelf

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import io.shenread.core.designsystem.component.DropdownMenu
import io.shenread.core.designsystem.component.ShenDialog
import io.shenread.core.designsystem.component.ShenDropdownMenuItem
import io.shenread.core.designsystem.component.TextButton
import io.shenread.core.model.book.BookId

@Composable
internal fun ShelfBatchBar(viewModel: BookshelfViewModel, dialogs: ShelfDialogActions) {
    val selection by viewModel.selection.collectAsState()
    val filter by viewModel.filter.collectAsState()
    val state by viewModel.unfilteredShelf.collectAsState()
    val folders by viewModel.selectedFolders.collectAsState()
    var deletingEmptyFolders by remember { mutableStateOf(false) }
    val ids = selection.toList()
    val hasSelection = ids.isNotEmpty() || folders.isNotEmpty()
    val options = batchOptions(viewModel, dialogs, ids)
    val canDownload = (state as? BookshelfUiState.Success)?.books.orEmpty().any {
        it.id in selection && !it.isLocal && it.type in listOf(
            io.shenread.core.model.book.BookType.TEXT,
            io.shenread.core.model.book.BookType.IMAGE,
        )
    }
    Surface(
        Modifier.testTag("shelf-global-batch-bar"),
        shadowElevation = 0.dp,
        color = MaterialTheme.colorScheme.surface,
    ) {
        Row(
            Modifier.fillMaxWidth().windowInsetsPadding(
                WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal),
            ).heightIn(min = 56.dp).padding(vertical = 4.dp),
        ) {
            ShelfBatchDownload(viewModel, ids, filter == BookshelfFilter.ARCHIVED, canDownload)
            TextButton(onClick = {
                if (ids.isEmpty()) deletingEmptyFolders = true else dialogs.delete(ids)
            }, enabled = hasSelection, modifier = Modifier.weight(1f)) {
                Text(
                    "删除",
                    color = if (!hasSelection) {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    } else {
                        MaterialTheme.colorScheme.error
                    },
                )
            }
            if (options.isNotEmpty()) {
                Box(Modifier.weight(1f)) { ShelfBatchMore(options, hasSelection) }
            }
        }
    }
    if (deletingEmptyFolders) ConfirmEmptyFolders(viewModel) { deletingEmptyFolders = false }
}

@Composable
private fun RowScope.ShelfBatchDownload(
    model: BookshelfViewModel,
    ids: List<BookId>,
    restoring: Boolean,
    canDownload: Boolean,
) {
    TextButton(
        onClick = {
            if (restoring) model.manage(ids, ShelfAction.ARCHIVE, false) else model.downloadBooks(ids)
        },
        enabled = ids.isNotEmpty() && (restoring || canDownload),
        modifier = Modifier.weight(1f),
    ) { Text(if (restoring) "恢复" else "下载") }
}

@Composable
private fun ShelfBatchMore(options: List<Pair<String, () -> Unit>>, enabled: Boolean) {
    var expanded by remember { mutableStateOf(false) }
    TextButton(onClick = { expanded = true }, enabled = enabled, modifier = Modifier.fillMaxWidth()) { Text("更多") }
    DropdownMenu(expanded, { expanded = false }) {
        options.forEach { (label, action) ->
            ShenDropdownMenuItem(text = { Text(label) }, onClick = {
                expanded = false
                action()
            })
        }
    }
}

@Composable
private fun ConfirmEmptyFolders(viewModel: BookshelfViewModel, onDismiss: () -> Unit) {
    ShenDialog(
        onDismissRequest = onDismiss,
        title = { Text("删除所选空分组？") },
        confirmButton = {
            TextButton(onClick = {
                viewModel.deleteBooks(emptyList())
                onDismiss()
            }) { Text("删除") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

private fun batchOptions(
    viewModel: BookshelfViewModel,
    dialogs: ShelfDialogActions,
    ids: List<BookId>,
): List<Pair<String, () -> Unit>> = buildList {
    if (ids.isNotEmpty()) {
        if (viewModel.selectedGroup.value > 0) add("移出分组" to { viewModel.moveBooks(ids, 0) })
        add("发送到设备" to { dialogs.send(ids) })
        add("标记读完" to { viewModel.manage(ids, ShelfAction.FINISH) })
        add("恢复在读" to { viewModel.manage(ids, ShelfAction.FINISH, false) })
        val selectedBooks = (viewModel.unfilteredShelf.value as? BookshelfUiState.Success)?.books.orEmpty()
            .filter { it.id in ids }
        if (selectedBooks.any { !it.isPrivate }) {
            add("设为私密" to { ids.forEach { viewModel.setBookPrivate(it, true) } })
        }
        if (selectedBooks.any { it.isPrivate }) {
            add("取消私密" to { ids.forEach { viewModel.setBookPrivate(it, false) } })
        }
    }
    if (ids.isNotEmpty() ||
        viewModel.selectedFolders.value.isNotEmpty()
    ) {
        add("置顶" to { viewModel.manage(ids, ShelfAction.PIN) })
    }
    if (ids.isNotEmpty() ||
        viewModel.selectedFolders.value.isNotEmpty()
    ) {
        add("取消置顶" to { viewModel.manage(ids, ShelfAction.PIN, false) })
    }
    val hasNetwork = (viewModel.unfilteredShelf.value as? BookshelfUiState.Success)?.books.orEmpty().any {
        it.id in ids && !it.isLocal
    }
    if (hasNetwork) {
        add("检查更新" to { viewModel.refreshBooks(ids) })
        add("清理正文缓存" to { dialogs.clearDownloads(ids) })
    }
    if (ids.isNotEmpty() && viewModel.selectedFolders.value.isEmpty() &&
        viewModel.filter.value != BookshelfFilter.ARCHIVED
    ) {
        add("移出书架（可恢复）" to { dialogs.archive(ids) })
    }
}
