package io.shenread.core.ui.component

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.shenread.core.designsystem.component.Button
import io.shenread.core.designsystem.component.Checkbox
import io.shenread.core.designsystem.component.EdgeToEdgeSheet
import io.shenread.core.designsystem.component.TextButton
import io.shenread.core.model.book.SourceMigrationOptions

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SourceMigrationOptionsSheet(
    show: Boolean,
    initial: SourceMigrationOptions = SourceMigrationOptions(),
    onDismiss: () -> Unit,
    onConfirm: (SourceMigrationOptions) -> Unit,
) {
    if (!show) return
    var options by remember(show) { mutableStateOf(initial) }
    EdgeToEdgeSheet(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().padding(16.dp)) {
            Text("换源携带项")
            Text("目标目录会重新校验；未勾选的字段保留目标当前值。")
            Option("章节目录", options.migrateChapters) { options = options.copy(migrateChapters = it) }
            Option("阅读进度", options.migrateProgress) { options = options.copy(migrateProgress = it) }
            Option("分组和排序", options.migrateGroup) { options = options.copy(migrateGroup = it) }
            Option("自定义封面", options.migrateCover) { options = options.copy(migrateCover = it) }
            Option("书名", options.migrateName) { options = options.copy(migrateName = it) }
            Option("作者", options.migrateAuthor) { options = options.copy(migrateAuthor = it) }
            Option("简介／备注", options.migrateIntro) { options = options.copy(migrateIntro = it) }
            Option("分类／标签", options.migrateCategory) { options = options.copy(migrateCategory = it) }
            Text("阅读设置由全局设置管理，不随单本换源覆盖当前设备配置。")
            Option("删除旧下载正文", options.deleteDownloadedChapters) {
                options = options.copy(deleteDownloadedChapters = it)
            }
            Button(onClick = { onConfirm(options) }, modifier = Modifier.fillMaxWidth()) { Text("确认并校验") }
            TextButton(onClick = onDismiss, modifier = Modifier.fillMaxWidth()) { Text("取消") }
        }
    }
}

@Composable
private fun Option(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    androidx.compose.foundation.layout.Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
        Checkbox(checked, onChange)
        Text(label)
    }
}
