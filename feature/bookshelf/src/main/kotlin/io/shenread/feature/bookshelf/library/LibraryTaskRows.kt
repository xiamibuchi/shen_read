package io.shenread.feature.bookshelf.library

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.shenread.core.designsystem.component.ShenLinearProgress
import io.shenread.core.designsystem.component.TextButton
import io.shenread.core.model.book.LibraryTask
import io.shenread.core.model.book.LibraryTaskState
import io.shenread.core.ui.component.TextEncodingDialog

@Composable
internal fun LibraryTaskRow(task: LibraryTask, viewModel: LibraryViewModel, onRead: (String) -> Unit) {
    Column(
        Modifier.fillMaxWidth().testTag("library-task-${task.id}").padding(vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(task.label, style = MaterialTheme.typography.titleSmall, maxLines = 3)
        Text(
            task.message,
            color = if (task.state == LibraryTaskState.FAILED) {
                MaterialTheme.colorScheme.error
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
            style = MaterialTheme.typography.bodySmall,
        )
        if (task.state == LibraryTaskState.RUNNING) {
            if (task.total >
                0
            ) {
                ShenLinearProgress(
                    progress = { (task.bytes.toFloat() / task.total).coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth(),
                )
            } else {
                ShenLinearProgress(Modifier.fillMaxWidth())
            }
        }
        LibraryTaskActions(task, viewModel, onRead)
        HorizontalDivider()
    }
}

@Composable
private fun LibraryTaskActions(task: LibraryTask, viewModel: LibraryViewModel, onRead: (String) -> Unit) {
    FlowRow {
        when (task.state) {
            LibraryTaskState.QUEUED, LibraryTaskState.RUNNING -> TextButton(onClick = {
                viewModel.pause(task.id)
            }) { Text("暂停") }

            LibraryTaskState.PAUSED -> TextButton(onClick = { viewModel.retry(task.id) }) { Text("继续") }

            LibraryTaskState.FAILED, LibraryTaskState.CANCELLED -> TextButton(onClick = {
                viewModel.retry(task.id)
            }) { Text("重试") }

            LibraryTaskState.WAITING_INPUT -> TextButton(onClick = {
                when {
                    task.workConflict -> viewModel.retry(task.id)
                    task.archive -> viewModel.showArchive(task.id)
                    else -> viewModel.showEncoding(task.id)
                }
            }) {
                Text(
                    when {
                        task.workConflict -> "核对已有作品"
                        task.archive -> "选择包内图书"
                        else -> "确认编码并导入"
                    },
                )
            }

            LibraryTaskState.COMPLETED -> task.bookId?.let { id ->
                TextButton(onClick = { onRead(id) }) { Text("阅读") }
            }

            else -> Unit
        }
        if (task.state in
            listOf(
                LibraryTaskState.QUEUED,
                LibraryTaskState.RUNNING,
                LibraryTaskState.PAUSED,
                LibraryTaskState.WAITING_INPUT,
            )
        ) {
            TextButton(onClick = { viewModel.cancel(task.id) }) { Text("取消") }
        }
    }
}

@Composable
internal fun LibraryEncodingDialog(viewModel: LibraryViewModel) {
    val preview by viewModel.preview.collectAsStateWithLifecycle()
    val busy by viewModel.encodingBusy.collectAsStateWithLifecycle()
    preview?.let {
        TextEncodingDialog(
            it.value,
            it.value.charset,
            busy,
            null,
            null,
            viewModel::encoding,
            viewModel::confirmEncoding,
            viewModel::dismissEncoding,
        )
    }
    LibraryArchiveDialog(viewModel)
}
