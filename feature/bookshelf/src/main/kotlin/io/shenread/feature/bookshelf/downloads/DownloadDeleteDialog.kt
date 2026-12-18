package io.shenread.feature.bookshelf.downloads

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.shenread.core.designsystem.component.Checkbox
import io.shenread.core.designsystem.component.ShenDialog
import io.shenread.core.designsystem.component.TextButton
import io.shenread.sync.work.DownloadState

@Composable
internal fun DeleteTaskAction(title: String, busy: Boolean, onDelete: () -> Unit) {
    TextButton(
        onClick = onDelete,
        enabled = !busy,
        modifier = Modifier.semantics { contentDescription = "删除下载任务：$title" },
    ) { Text("删除任务") }
}

@Composable
internal fun DownloadDeleteDialog(
    tasks: List<DownloadListTask>,
    onDismiss: () -> Unit,
    onDelete: (Set<String>, Set<String>) -> Unit,
) {
    val deletion = DownloadDeletion(tasks)
    var deleteFiles by rememberSaveable { mutableStateOf(false) }
    ShenDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (tasks.size == 1) "删除下载任务？" else "删除 ${tasks.size} 个下载任务？") },
        text = { DeleteDownloadOptions(deletion, deleteFiles) { deleteFiles = it } },
        confirmButton = {
            TextButton(onClick = {
                onDelete(
                    tasks.map { it.id }.toSet(),
                    if (deleteFiles) deletion.completed.map { it.id }.toSet() else emptySet(),
                )
            }) { Text(deletion.confirmLabel(deleteFiles)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("返回") } },
    )
}

private class DownloadDeletion(tasks: List<DownloadListTask>) {
    val completed = tasks.filter { it.canDeleteCompletedFiles }
    private val unfinished = tasks.any { it.state != DownloadState.COMPLETED }
    private val chapterCache = completed.any { it is DownloadListTask.Book }
    private val downloadedFiles = completed.any { it is DownloadListTask.Asset }
    val notes = buildList {
        if (unfinished) add("未完成的下载将停止，临时文件会一并删除。")
        if (tasks.any { it is DownloadListTask.Asset && it.task.libraryId != null }) {
            add("已导入书架的图书不会删除。")
        }
        if (tasks.any { it is DownloadListTask.Book }) {
            add(if (chapterCache) "仅删除任务会保留已缓存的章节。" else "已缓存的章节会保留。")
        }
        if (downloadedFiles) add("仅删除任务会保留已下载的文件。")
    }
    val checkboxLabel = when {
        chapterCache && downloadedFiles -> "同时删除已下载的文件和章节缓存"
        chapterCache -> "同时删除该书的章节缓存"
        else -> "同时删除已下载的文件"
    }

    fun confirmLabel(deleteFiles: Boolean): String = when {
        deleteFiles && chapterCache -> "删除任务及下载内容"
        deleteFiles -> "删除任务及文件"
        completed.isNotEmpty() && !unfinished -> "仅删除任务"
        else -> "确认删除"
    }
}

@Composable
private fun DeleteDownloadOptions(deletion: DownloadDeletion, checked: Boolean, onCheck: (Boolean) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        deletion.notes.forEach { Text(it) }
        if (deletion.completed.isNotEmpty()) {
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    .toggleable(checked, role = Role.Checkbox, onValueChange = onCheck),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Checkbox(checked = checked, onCheckedChange = null)
                Text(deletion.checkboxLabel, Modifier.padding(start = 8.dp))
            }
        }
    }
}
