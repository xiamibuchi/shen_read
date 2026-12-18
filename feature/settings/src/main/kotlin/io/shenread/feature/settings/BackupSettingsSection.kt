package io.shenread.feature.settings

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.shenread.core.ui.component.ReadingBackupRestoreDialog

@Composable
internal fun BackupSettingsSection(viewModel: SettingsViewModel, onBookshelf: () -> Unit) {
    val controller = viewModel.backups
    val busy by controller.busy.collectAsStateWithLifecycle()
    val refreshing by controller.refreshing.collectAsStateWithLifecycle()
    val preview by controller.preview.collectAsStateWithLifecycle()
    val history by controller.history.collectAsStateWithLifecycle()
    var historyExport by rememberSaveable { mutableStateOf<String?>(null) }
    val input = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) controller.prepare(uri.toString())
    }
    val output = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        val id = historyExport
        historyExport = null
        if (uri != null && id != null) controller.exportHistory(id, uri.toString())
    }
    LaunchedEffect(controller) { controller.refresh() }
    SettingsBlock("图书备份与恢复", "在书架或阅读页选择备份。完整备份保存原件或已下载正文；阅读数据备份保存进度、书签、笔记。全局阅读设置单独选择恢复，默认保留本机。") {
        Text("恢复图书不会修改书源配置。", style = MaterialTheme.typography.bodySmall)
        SettingsAction(
            "备份一本书到本地",
            onBookshelf,
            !busy,
            true,
            Modifier.testTag("settings-book-backup"),
        )
        SettingsAction(
            "从本地文件恢复",
            { input.launch(arrayOf("*/*")) },
            !busy,
            modifier = Modifier.testTag("settings-book-restore"),
        )
        io.shenread.core.designsystem.component.StableLinearProgress(busy)
        if (busy && !refreshing) SettingsAction("取消操作", controller::cancel)
    }
    preview?.let { value ->
        ReadingBackupRestoreDialog(
            value,
            busy,
            { controller.restore(it) },
            controller::cancel,
            restoreExisting = { controller.restore(mode = it) },
            restoreTarget = { target, mode -> controller.restore(mode = mode, target = target) },
            restoreSelected = { target, options -> controller.restore(target = target, options = options) },
        )
    }
    BackupHistoryList(history, busy, controller::prepareHistory) { id ->
        historyExport = id
        output.launch("阅读数据安全副本-$id.lgrb")
    }
}

@Composable
private fun BackupHistoryList(
    history: List<io.shenread.core.model.book.BookBackupHistory>,
    busy: Boolean,
    restore: (String) -> Unit,
    export: (String) -> Unit,
) {
    SettingsBlock("恢复前的安全副本", "恢复已有书籍前自动保存阅读数据。需要长期保留时请导出；卸载应用会清除本机副本。") {
        if (history.isEmpty()) Text("暂无安全副本")
        history.forEach { item ->
            HorizontalDivider()
            Text(item.title, style = MaterialTheme.typography.titleSmall)
            Text(
                java.text.DateFormat.getDateTimeInstance().format(java.util.Date(item.createdAt)),
                style = MaterialTheme.typography.bodySmall,
            )
            SettingsAction("查看并恢复", { restore(item.id) }, enabled = !busy)
            SettingsAction("导出到文件", { export(item.id) }, enabled = !busy)
        }
    }
}
