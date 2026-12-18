package io.shenread.core.ui.component

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.shenread.core.designsystem.component.Button
import io.shenread.core.designsystem.component.RadioButton
import io.shenread.core.designsystem.component.ShenDialog
import io.shenread.core.designsystem.component.TextButton
import io.shenread.core.model.book.*

@Composable
fun BatchSourcePreviewDialog(
    preview: BatchSourcePreview?,
    busy: Boolean,
    onSelect: (BookId, Int) -> Unit,
    onSkip: (BookId) -> Unit,
    onRetry: (BookId) -> Unit,
    onMigrate: (BatchSourcePreviewItem, SourceMigrationOptions) -> Unit,
    onDismiss: () -> Unit,
) {
    if (preview == null) return
    var optionsItem by remember { mutableStateOf<BatchSourcePreviewItem?>(null) }
    ShenDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(if (preview.pendingOnly) "搜索并替换待核对来源" else "批量换源预览") },
        text = {
            Column {
                if (preview.pendingOnly) {
                    Text("这些记录来自 URL 清单，尚未绑定可用书源；搜索成功后仍需逐项验证目录和资源。")
                }
                Text("可迁移 ${preview.matchedCount} 本 · 未找到 ${preview.notFoundCount} 本 · 跳过 ${preview.skippedCount} 本")
                ShenLazyColumn(Modifier.heightIn(max = 420.dp)) {
                    items(preview.items, key = { it.book.id.value }) { item ->
                        Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                            Text("${item.book.name} · ${item.book.author.ifBlank { "作者未知" }}")
                            Text("当前来源：${item.book.origin}")
                            when (item.status) {
                                BatchSourceStatus.MATCHED -> {
                                    item.candidates.forEachIndexed { index, candidate ->
                                        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                            RadioButton(item.selectedCandidate == index, {
                                                onSelect(item.book.id, index)
                                            })
                                            Text(
                                                "${candidate.hit.sourceName} · ${candidate.hit.result.author.ifBlank {
                                                    "作者未知"
                                                }}",
                                            )
                                        }
                                    }
                                    TextButton(onClick = { optionsItem = item }, enabled = !busy) { Text("选择携带项并迁移") }
                                    TextButton(onClick = { onSkip(item.book.id) }, enabled = !busy) { Text("跳过") }
                                }

                                BatchSourceStatus.NOT_FOUND -> {
                                    Text("未找到匹配书源，可稍后手动搜索")
                                    TextButton(onClick = { onRetry(item.book.id) }, enabled = !busy) { Text("重新查找") }
                                }

                                BatchSourceStatus.FAILED -> {
                                    Text("查找失败，可重试")
                                    TextButton(onClick = { onRetry(item.book.id) }, enabled = !busy) { Text("重试") }
                                }

                                BatchSourceStatus.SKIPPED -> Text("已跳过")
                            }
                        }
                        HorizontalDivider()
                    }
                }
            }
        },
        confirmButton = { Button(onClick = onDismiss, enabled = !busy) { Text("完成") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("关闭") } },
    )
    SourceMigrationOptionsSheet(
        show = optionsItem != null,
        onDismiss = { optionsItem = null },
        onConfirm = { options ->
            optionsItem?.let { onMigrate(it, options) }
            optionsItem = null
        },
    )
}
