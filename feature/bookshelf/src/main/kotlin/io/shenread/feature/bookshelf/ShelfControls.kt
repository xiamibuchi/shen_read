package io.shenread.feature.bookshelf

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.shenread.core.designsystem.component.ShenDropdownMenuItem
import io.shenread.core.designsystem.component.ShenIconButton
import io.shenread.core.model.book.BookshelfSort

@Composable
internal fun ShelfMoreMenu(
    onSource: () -> Unit,
    onDownloads: () -> Unit = {},
    onRefresh: () -> Unit = {},
    onSelect: () -> Unit = {},
    onSearch: () -> Unit = {},
    onBackupPage: () -> Unit = {},
    onAddUrl: () -> Unit = {},
    onRemoteLibrary: () -> Unit = {},
    onCleanup: () -> Unit = {},
    onSettings: () -> Unit = {},
) {
    var expanded by remember { mutableStateOf(false) }
    io.shenread.core.designsystem.component.MoreMenu(expanded, { expanded = false }, trigger = {
        ShenIconButton(onClick = {
            expanded = !expanded
        }, Modifier.size(48.dp)) {
            io.shenread.core.designsystem.component.ShenIcon(
                io.shenread.core.designsystem.component.ShenIcon.MORE,
                "更多操作",
                Modifier.size(20.dp),
            )
        }
    }) {
        listOf(
            "网址加书" to onAddUrl,
            "远程书库" to onRemoteLibrary,
            "选择图书" to onSelect,
            "检查更新" to onRefresh,
            "搜索网络图书" to onSearch,
            "书源管理" to onSource,
            "下载管理" to onDownloads,
            "书架设置" to onSettings,
            "备份与恢复" to onBackupPage,
            "清理重复作品" to onCleanup,
        ).forEach { (label, action) ->
            if (label == "备份与恢复") HorizontalDivider()
            ShenDropdownMenuItem(text = { Text(label) }, onClick = {
                expanded = false
                action()
            })
        }
    }
}

@Composable
internal fun ShelfBackupPage(
    onBack: () -> Unit,
    onSendShelf: () -> Unit,
    onBackup: () -> Unit,
    onRestore: () -> Unit,
    onReadingRestore: () -> Unit,
    onBatchSource: () -> Unit = {},
    onPendingSource: () -> Unit = {},
) {
    Scaffold(topBar = {
        io.shenread.core.designsystem.component.ShenPageTopBar(title = "备份与恢复", onBack = onBack)
    }) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).padding(horizontal = 16.dp)) {
            listOf(
                "发送书架" to onSendShelf,
                "备份书架清单" to onBackup,
                "恢复书架清单" to onRestore,
                "恢复阅读备份" to onReadingRestore,
                "批量换源预览" to onBatchSource,
                "搜索并替换待核对来源" to onPendingSource,
            ).forEachIndexed { index, (label, action) ->
                if (index > 0) HorizontalDivider()
                ShenDropdownMenuItem(text = { Text(label) }, onClick = action)
            }
        }
    }
}
