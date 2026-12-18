package io.shenread.feature.bookshelf

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import io.shenread.core.designsystem.component.Checkbox
import io.shenread.core.designsystem.component.ShenDialog
import io.shenread.core.designsystem.component.ShenDropdownMenuItem
import io.shenread.core.designsystem.component.TextButton
import io.shenread.core.model.book.BookSummary
import io.shenread.core.model.book.BookType
import io.shenread.core.ui.component.BOOK_COVER_ASPECT_RATIO
import io.shenread.core.ui.component.BookCover

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ShelfBookActions(
    book: BookSummary,
    downloading: Boolean,
    onDismiss: () -> Unit,
    onRead: () -> Unit,
    onDetail: () -> Unit,
    onSwitchSource: () -> Unit,
    onRepair: () -> Unit = {},
    onPin: () -> Unit,
    onFinish: () -> Unit,
    onTogglePrivate: () -> Unit = {},
    onRefresh: () -> Unit,
    onDownload: () -> Unit,
    onCancelDownload: () -> Unit,
    onArchive: () -> Unit,
    onRestore: () -> Unit,
    onDelete: () -> Unit,
    onClearDownloads: () -> Unit,
    onSend: () -> Unit,
    onBackup: () -> Unit,
    history: Boolean = false,
) {
    val reading = buildList<Pair<String, () -> Unit>> {
        val media = book.type == BookType.VIDEO
        add((if (media) "继续播放" else "继续阅读") to onRead)
        add((if (media) "视频详情" else "图书详情") to onDetail)
        add("发送到设备" to onSend)
        add("备份" to onBackup)
        shelfDownloadAction(book, downloading, onDownload, onCancelDownload)?.let(::add)
        if (!book.isLocal) add("换源" to onSwitchSource)
        if (book.isLocal && !book.localOriginalAvailable) add("重新选择原件" to onRepair)
        if (!book.isLocal) {
            add("检查更新" to onRefresh)
            add("清理正文缓存" to onClearDownloads)
        }
    }
    val organizing = organizingActions(book, onRestore, onPin, onFinish, onTogglePrivate)
    io.shenread.core.designsystem.component.EdgeToEdgeSheet(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().heightIn(max = 640.dp).verticalScroll(rememberScrollState()).padding(16.dp)) {
            ShelfActionHeader(book)
            ShelfPopupActions(reading, onDismiss)
            HorizontalDivider(Modifier.padding(vertical = 8.dp))
            ShelfPopupActions(organizing, onDismiss)
            HorizontalDivider()
            if (book.onShelf && !book.archived) {
                ShelfPopupActions(listOf("移出书架" to onArchive), onDismiss, destructive = true)
            }
            val deleteLabel = if (history) "删除阅读记录" else "删除书籍"
            ShelfPopupActions(listOf(deleteLabel to onDelete), onDismiss, destructive = true)
        }
    }
}

@Composable
internal fun ShelfRemoveHistoryDialog(count: Int, onDismiss: () -> Unit, onConfirm: (Boolean) -> Unit) {
    var clearCache by rememberSaveable { mutableStateOf(false) }
    ShenDialog(
        onDismissRequest = onDismiss,
        title = { Text("删除 $count 条阅读记录？") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("书籍、阅读进度、书签和笔记会保留。再次阅读时会生成新记录。")
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(clearCache, role = Role.Checkbox) {
                        clearCache = it
                    },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Checkbox(checked = clearCache, onCheckedChange = null)
                    Text("同时清理网络书籍的本地目录和正文缓存")
                }
            }
        },
        confirmButton = { TextButton(onClick = { onConfirm(clearCache) }) { Text("删除记录") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

@Composable
internal fun ShelfArchiveDialog(count: Int, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    ShenDialog(
        onDismissRequest = onDismiss,
        title = { Text("移出 $count 本书？") },
        text = { Text("会保留文件、阅读进度、书签和笔记。可通过“已移出”筛选恢复，也可在移出后撤销。") },
        confirmButton = { TextButton(onClick = onConfirm) { Text("移出书架", color = MaterialTheme.colorScheme.error) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

@Composable
internal fun ShelfDeleteDialog(count: Int, onDismiss: () -> Unit, onConfirm: () -> Unit, groups: Int = 0) {
    ShenDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (groups > 0) "删除 $groups 个分组及 $count 本书？" else "删除 $count 本书？") },
        text = { Text("将永久删除所选书籍的应用内记录、目录、正文缓存、阅读进度、书签和笔记，无法撤销。外部导入原文件保留。若只想暂时隐藏，请使用“移出书架”。") },
        confirmButton = { TextButton(onClick = onConfirm) { Text("永久删除", color = MaterialTheme.colorScheme.error) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

@Composable
internal fun ShelfClearDialog(count: Int, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    ShenDialog(
        onDismissRequest = onDismiss,
        title = { Text("清理所选 $count 本书的正文缓存？") },
        text = { Text("仅处理网络书籍的正文缓存；本地书、目录、进度、书签和笔记保留。再次阅读可能需要联网。正在进行的下载会停止。") },
        confirmButton = { TextButton(onClick = onConfirm) { Text("清理缓存") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

@Composable
private fun ShelfActionHeader(book: BookSummary) {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        BookCover(
            name = book.name,
            coverUrl = book.effectiveCoverUrl,
            bookId = book.id,
            type = book.type,
            origin = book.origin,
            fileName = book.fileName,
            modifier = Modifier.width(48.dp).aspectRatio(BOOK_COVER_ASPECT_RATIO),
        )
        Column(Modifier.weight(1f)) {
            Text(book.name, style = MaterialTheme.typography.titleMedium)
            Text(book.author, style = MaterialTheme.typography.bodySmall)
            Text(
                when {
                    book.type == BookType.VIDEO -> "视频"
                    book.isLocal -> "本地书籍"
                    else -> "已缓存 ${book.cachedChapters} 章"
                },
                style = MaterialTheme.typography.labelSmall,
            )
        }
    }
    book.refreshError?.let {
        Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
    }
}

// The actions are kept in the order in which they appear in the menu.
@Suppress("CognitiveComplexMethod")
private fun organizingActions(
    book: BookSummary,
    restore: () -> Unit,
    pin: () -> Unit,
    finish: () -> Unit,
    togglePrivate: () -> Unit,
): List<Pair<String, () -> Unit>> = buildList {
    if (!book.onShelf || book.archived) {
        add("加入书架" to restore)
    } else {
        add((if (book.isPrivate) "取消私密" else "设为私密") to togglePrivate)
        add((if (book.pinned) "取消置顶" else "置顶") to pin)
        add(
            (
                if (book.type == BookType.VIDEO) {
                    if (book.finished) "恢复播放" else "标记看完"
                } else {
                    if (book.finished) "恢复在读" else "标记已读"
                }
                ) to finish,
        )
    }
}

@Composable
private fun ShelfPopupActions(
    actions: List<Pair<String, () -> Unit>>,
    onDismiss: () -> Unit,
    destructive: Boolean = false,
) {
    actions.forEach { (label, action) ->
        ShenDropdownMenuItem(text = {
            Text(
                label,
                color = if (destructive) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
            )
        }, onClick = {
            onDismiss()
            action()
        }, contentPadding = PaddingValues(0.dp))
    }
}

private fun shelfDownloadAction(
    book: BookSummary,
    downloading: Boolean,
    download: () -> Unit,
    cancel: () -> Unit,
): Pair<String, () -> Unit>? {
    if (book.isLocal) return null
    return when {
        downloading -> "取消下载" to cancel
        book.type in listOf(BookType.TEXT, BookType.IMAGE) -> "离线下载" to download
        else -> null
    }
}
