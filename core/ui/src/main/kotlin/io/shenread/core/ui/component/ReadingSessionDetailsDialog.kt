package io.shenread.core.ui.component

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.shenread.core.designsystem.component.Button
import io.shenread.core.designsystem.component.Checkbox
import io.shenread.core.designsystem.component.ShenDialog
import io.shenread.core.designsystem.component.TextButton
import io.shenread.core.model.book.ReadingSession
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private const val SESSION_MINUTES_DIVISOR = 60_000L
private val SESSION_DATE_FORMATTER = DateTimeFormatter.ofPattern("yyyy年M月d日 HH:mm")

@Composable
fun ReadingSessionDetailsDialog(
    sessions: List<ReadingSession>?,
    onDelete: (Set<String>) -> Unit,
    onDismiss: () -> Unit,
) {
    if (sessions == null) return
    var selected by remember(sessions) { mutableStateOf(emptySet<String>()) }
    ShenDialog(
        onDismissRequest = onDismiss,
        title = { Text("阅读会话记录") },
        text = {
            ShenLazyColumn(Modifier.heightIn(max = 420.dp)) {
                items(sessions, key = { it.id }) { session ->
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(
                            session.id in selected,
                            { checked -> selected = if (checked) selected + session.id else selected - session.id },
                        )
                        Column {
                            Text(formatSessionTime(session.startedAt))
                            Text("设备：${session.deviceId}")
                            Text("时长：${formatSessionDuration(session.durationMs)}")
                            Text("状态：${session.status.displayName()}")
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(onClick = {
                onDelete(selected)
                selected = emptySet()
            }, enabled = selected.isNotEmpty()) {
                Text("删除选中会话")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("关闭") } },
    )
}

private fun formatSessionTime(time: Long): String =
    Instant.ofEpochMilli(time).atZone(ZoneId.systemDefault()).format(SESSION_DATE_FORMATTER)

private fun formatSessionDuration(durationMs: Long): String {
    val minutes = durationMs / SESSION_MINUTES_DIVISOR
    return if (minutes <= 0) "不足 1 分钟" else "$minutes 分钟"
}

private fun io.shenread.core.model.book.ReadingSessionStatus.displayName(): String = when (this) {
    io.shenread.core.model.book.ReadingSessionStatus.COMPLETED -> "已完成"
    io.shenread.core.model.book.ReadingSessionStatus.INTERRUPTED -> "已中断"
    io.shenread.core.model.book.ReadingSessionStatus.RECOVERED -> "已恢复"
}
