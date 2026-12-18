package io.shenread.core.ui.component

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.shenread.core.designsystem.component.OutlinedButton
import io.shenread.core.designsystem.component.ShenDialog
import io.shenread.core.designsystem.component.TextButton
import io.shenread.core.model.book.ProgressEvent
import io.shenread.core.model.book.ProgressSyncBook
import java.text.DateFormat
import java.util.Date

@Composable
fun ProgressSyncChoices(
    book: ProgressSyncBook,
    busy: Boolean,
    onChoose: (ProgressEvent) -> Unit,
    onDismiss: () -> Unit,
    error: String? = null,
) {
    ShenDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (book.conflict) "选择继续阅读的位置" else "其他设备的阅读位置") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(book.title)
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                Text("不同设备的离线位置都会保留。请选择要继续的位置，确认后才会更新本机。")
                book.choices.forEach { event -> ProgressChoice(event, busy, event.locator == book.current, onChoose) }
                val history = book.history.filter { old -> book.choices.none { it.id == old.id } }
                if (history.isNotEmpty()) {
                    HorizontalDivider()
                    Text("历史位置（选择后将作为新的阅读进度同步）")
                    history.asReversed().forEach { event ->
                        ProgressChoice(event, busy, event.locator == book.current, onChoose)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss, enabled = !busy) { Text("稍后处理") } },
    )
}

@Composable
private fun ProgressChoice(event: ProgressEvent, busy: Boolean, current: Boolean, choose: (ProgressEvent) -> Unit) {
    OutlinedButton(onClick = { choose(event) }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth()) {
            Text(if (current) "留在这里 · ${event.deviceName}" else "继续阅读 · ${event.deviceName}")
            val position = event.locator
            Text(position.chapterTitle ?: "第 ${position.chapterIndex + 1} ${if (position.pageId == null) "章" else "页"}")
            if (position.pageId == null) Text("章内位置 ${position.offsetInChapter ?: position.offset}")
            Text(DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(event.recordedAt)))
        }
    }
}
