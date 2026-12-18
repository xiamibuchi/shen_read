package io.shenread.core.ui.component

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.shenread.core.designsystem.component.Button
import io.shenread.core.designsystem.component.Checkbox
import io.shenread.core.designsystem.component.ShenDialog
import io.shenread.core.designsystem.component.TextButton
import io.shenread.core.model.source.*

@Composable
fun SourceBackupRestoreDialog(
    preview: SourceBackupPreview,
    busy: Boolean,
    message: String,
    restore: (SourceBackupRestoreMode) -> Unit,
    dismiss: () -> Unit,
) {
    var overwrite by remember(preview.id) { mutableStateOf(false) }
    ShenDialog(
        onDismissRequest = { if (!busy) dismiss() },
        title = { Text("恢复书源备份") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("共 ${preview.entries.size} 个书源，新增 ${preview.added} 个，同地址有变化 ${preview.changed} 个。")
                Text("默认只添加缺少的书源。恢复前会保存本机书源安全副本；书架、阅读进度和其他本机书源保留。")
                Row {
                    Checkbox(overwrite, { overwrite = it }, enabled = !busy && preview.changed > 0)
                    Text("覆盖同地址书源的规则、分组和启停状态")
                }
                Text("此操作不会导入独立存储的登录状态与 Cookie，也不会执行书源脚本。")
                preview.entries.take(PREVIEW_LIMIT).forEach { entry ->
                    Text(
                        entry.name + " · " + when {
                            !entry.existing -> "新增"
                            entry.changed -> "同地址有变化"
                            else -> "相同"
                        },
                    )
                }
                if (preview.entries.size > PREVIEW_LIMIT) Text("仅展示前 $PREVIEW_LIMIT 个名称，恢复范围为全部书源。")
                if (message.isNotBlank()) Text(message)
                io.shenread.core.designsystem.component.StableLinearProgress(busy)
            }
        },
        confirmButton = {
            Button(onClick = {
                restore(
                    if (overwrite) {
                        SourceBackupRestoreMode.UPDATE_MATCHING
                    } else {
                        SourceBackupRestoreMode.KEEP_EXISTING
                    },
                )
            }, enabled = !busy) { Text("确认恢复书源") }
        },
        dismissButton = { TextButton(onClick = dismiss, enabled = !busy) { Text("取消") } },
    )
}
private const val PREVIEW_LIMIT = 100
